#!/bin/sh
set -eu

# Public (HTTPS) deployment preflight for the PickTV Watch Party server.
# Usage: ./deploy/check-public.sh [path/to/.env]
# Run it on the server from the watchparty-server directory.

env_file=".env"
if [ "$#" -ge 1 ]; then env_file="$1"; fi

fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
pass() { printf 'OK: %s\n' "$*"; }
info() { printf 'INFO: %s\n' "$*"; }

[ -f "$env_file" ] || fail "$env_file not found; pass the path as the first argument"

# Docker bind mounts need regular files; a missing source path is silently
# created as a directory and then fails with "mount a directory onto a file".
for required in deploy/Caddyfile deploy/livekit.yaml; do
    if [ ! -f "$required" ]; then
        fail "$required is missing or is not a regular file. Remove it if it is a directory and restore it from the repo; Docker cannot bind-mount a directory onto the container file."
    fi
done

# Every network lookup is bounded so a slow NSS/mDNS/resolver module cannot hang the script.
run_timeout() {
    if command -v timeout >/dev/null 2>&1; then timeout "$@"; else "$@"; fi
}

value_of() { sed -n "s/^$1=//p" "$env_file" | tail -n 1 | tr -d '\r'; }
strip_target() { printf '%s' "$1" | sed -E 's#^[A-Za-z][A-Za-z0-9+.-]*://##; s#/.*$##; s#:[0-9]+$##' | tr -d '[:space:]'; }

# Converts a Unicode (IDN) host to its punycode A-label. dig, Caddy and ACME need
# the ASCII form: tp.阚雨聪.fun -> tp.xn--vz0a275bxra.fun.
to_ascii() {
    name="$1"
    if printf '%s' "$name" | LC_ALL=C grep -q '[^ -~]'; then :; else printf '%s' "$name"; return 0; fi
    if command -v idn2 >/dev/null 2>&1; then
        out="$(printf '%s' "$name" | idn2 2>/dev/null || true)"
        if [ -n "$out" ]; then printf '%s' "$out"; return 0; fi
    fi
    if command -v python3 >/dev/null 2>&1; then
        out="$(python3 -c 'import sys
try:
    print(sys.argv[1].encode("idna").decode("ascii"))
except Exception:
    sys.exit(1)' "$name" 2>/dev/null || true)"
        if [ -n "$out" ]; then printf '%s' "$out"; return 0; fi
    fi
    printf '%s' "$name"
}

RAW_PARTY="$(value_of PARTY_DOMAIN)"
RAW_LIVEKIT="$(value_of LIVEKIT_DOMAIN)"
STRIPPED_PARTY="$(strip_target "$RAW_PARTY")"
STRIPPED_LIVEKIT="$(strip_target "$RAW_LIVEKIT")"
PARTY_DOMAIN="$(to_ascii "$STRIPPED_PARTY")"
LIVEKIT_DOMAIN="$(to_ascii "$STRIPPED_LIVEKIT")"

[ -n "$PARTY_DOMAIN" ] || fail "PARTY_DOMAIN is not set in $env_file"
[ -n "$LIVEKIT_DOMAIN" ] || fail "LIVEKIT_DOMAIN is not set in $env_file"
case "$RAW_PARTY$RAW_LIVEKIT" in
    *replace-*) fail "PARTY_DOMAIN / LIVEKIT_DOMAIN still contain example values" ;;
esac
[ "$RAW_PARTY" = "$STRIPPED_PARTY" ] || fail "PARTY_DOMAIN must be a bare host name (no scheme, path or port): got '$RAW_PARTY'"
[ "$RAW_LIVEKIT" = "$STRIPPED_LIVEKIT" ] || fail "LIVEKIT_DOMAIN must be a bare host name (no scheme, path or port): got '$RAW_LIVEKIT'"
[ "$PARTY_DOMAIN" != "$LIVEKIT_DOMAIN" ] || fail "PARTY_DOMAIN and LIVEKIT_DOMAIN must be different names"

info "$env_file: PARTY_DOMAIN=$PARTY_DOMAIN LIVEKIT_DOMAIN=$LIVEKIT_DOMAIN"
if [ "$STRIPPED_PARTY" != "$PARTY_DOMAIN" ] || [ "$STRIPPED_LIVEKIT" != "$LIVEKIT_DOMAIN" ]; then
    info "IDN -> punycode. Put the ASCII form in .env: PARTY_DOMAIN=$PARTY_DOMAIN LIVEKIT_DOMAIN=$LIVEKIT_DOMAIN"
fi

if ! command -v getent >/dev/null 2>&1 && ! command -v dig >/dev/null 2>&1 && ! command -v host >/dev/null 2>&1 && ! command -v nslookup >/dev/null 2>&1; then
    fail "no DNS lookup tool found (need getent, dig, host or nslookup)"
fi

is_ip() {
    printf '%s' "$1" | grep -Eq '^([0-9]{1,3}\.){3}[0-9]{1,3}$' && return 0
    printf '%s' "$1" | grep -Eq '^[0-9A-Fa-f:]*:[0-9A-Fa-f:]*$' && return 0
    return 1
}

# dig first: it is deterministic and bounded, unlike getent which may consult slow NSS modules.
resolve() {
    name="$1"
    if command -v dig >/dev/null 2>&1; then
        out="$(run_timeout 6 dig +short +time=3 +tries=1 "$name" A 2>/dev/null | head -n 1 || true)"
        if [ -n "$out" ] && is_ip "$out"; then printf '%s' "$out"; return 0; fi
        out="$(run_timeout 6 dig +short +time=3 +tries=1 "$name" AAAA 2>/dev/null | head -n 1 || true)"
        if [ -n "$out" ] && is_ip "$out"; then printf '%s' "$out"; return 0; fi
    fi
    if command -v getent >/dev/null 2>&1; then
        out="$(run_timeout 6 getent hosts "$name" 2>/dev/null | awk '{print $1}' | head -n 1 || true)"
        if [ -n "$out" ] && is_ip "$out"; then printf '%s' "$out"; return 0; fi
    fi
    if command -v host >/dev/null 2>&1; then
        out="$(run_timeout 6 host "$name" 2>/dev/null | awk '/has address/{print $NF; exit}' || true)"
        if [ -n "$out" ] && is_ip "$out"; then printf '%s' "$out"; return 0; fi
    fi
    if command -v nslookup >/dev/null 2>&1; then
        out="$(run_timeout 6 nslookup -type=A "$name" 2>/dev/null | awk -F'Address: ' '/Address: /{print $2; exit}' | sed 's/#.*//' || true)"
        if [ -n "$out" ] && is_ip "$out"; then printf '%s' "$out"; return 0; fi
    fi
    return 1
}

public_resolve() {
    server="$1"; name="$2"
    run_timeout 6 dig +short +time=3 +tries=1 @"$server" "$name" A 2>/dev/null | head -n 1 || true
}

# Prints the DNS status (NOERROR / NXDOMAIN / SERVFAIL / ...) for diagnostics.
dig_status() {
    name="$1"; server="$2"
    if ! command -v dig >/dev/null 2>&1; then return 0; fi
    if [ -n "$server" ]; then
        run_timeout 6 dig +time=3 +tries=1 @"$server" "$name" 2>/dev/null | grep -m 1 'status:' | sed 's/.*status: //; s/,.*//'
    else
        run_timeout 6 dig +time=3 +tries=1 "$name" 2>/dev/null | grep -m 1 'status:' | sed 's/.*status: //; s/,.*//'
    fi
}

for domain in "$PARTY_DOMAIN" "$LIVEKIT_DOMAIN"; do
    info "resolving $domain"
    ip="$(resolve "$domain" || true)"
    if [ -z "$ip" ]; then
        public=""
        if command -v dig >/dev/null 2>&1; then
            for server in 223.5.5.5 119.29.29.29 1.1.1.1 8.8.8.8; do
                public="$(public_resolve "$server" "$domain" || true)"
                [ -n "$public" ] && break
            done
        fi
        if [ -n "$public" ]; then
            fail "$domain resolves via public DNS ($public) but this server's resolver fails. Fix the host DNS before Caddy can obtain a certificate. Test: dig @223.5.5.5 $domain"
        fi
        local_status="$(dig_status "$domain" "" || true)"
        [ -n "$local_status" ] || local_status="unknown"
        public_status="$(dig_status "$domain" 223.5.5.5 || true)"
        [ -n "$public_status" ] || public_status="unknown"
        auth_summary=""
        if command -v dig >/dev/null 2>&1; then
            for ns in $(run_timeout 6 dig +short +time=3 +tries=1 @223.5.5.5 NS "$domain" 2>/dev/null | sed 's/\.$//' | head -n 2); do
                ns_ip="$(run_timeout 6 dig +short +time=3 +tries=1 @223.5.5.5 A "$ns" 2>/dev/null | head -n 1 || true)"
                if [ -z "$ns_ip" ]; then
                    auth_summary="$auth_summary $ns=ns-ip-unresolved"
                    continue
                fi
                auth="$(run_timeout 6 dig +short +time=3 +tries=1 @"$ns_ip" A "$domain" 2>/dev/null | head -n 1 || true)"
                [ -n "$auth" ] || auth="none"
                auth_summary="$auth_summary $ns=$auth"
            done
        fi
        [ -n "$auth_summary" ] || auth_summary=" unknown"
        fail "$domain has no A/AAAA answer (local=$local_status, @223.5.5.5=$public_status). Authoritative A:$auth_summary. Interpretation: \"ns=none\" means the record is missing in the zone that nameserver serves (wrong zone or name); an IP means the record exists and this is propagation/negative-cache on public resolvers; \"ns-ip-unresolved\" means the nameserver name itself does not resolve. If the nameservers are not your provider's, the domain is not delegated there."
    fi
    pass "$domain -> $ip"
done

info "checking room API https://$PARTY_DOMAIN/healthz"
party_code="$(run_timeout 20 curl --silent --output /dev/null --write-out '%{http_code}' --max-time 15 "https://$PARTY_DOMAIN/healthz" || true)"
[ "$party_code" = "200" ] || fail "https://$PARTY_DOMAIN/healthz returned '$party_code' (TLS or room API problem)"
pass "room API https://$PARTY_DOMAIN/healthz -> 200"

# The WebSocket upgrade must reach LiveKit through Caddy. An invalid token may be
# rejected after the upgrade (101) or before it (400/401/403); a transport error
# means the livekit vhost is not proxied correctly.
info "checking LiveKit WSS https://$LIVEKIT_DOMAIN/rtc"
ws_code="$(run_timeout 20 curl --silent --output /dev/null --write-out '%{http_code}' --max-time 15 --http1.1 \
    --header 'Connection: Upgrade' --header 'Upgrade: websocket' \
    --header 'Sec-WebSocket-Version: 13' --header 'Sec-WebSocket-Key: SGVsbG9Xb3JsZA==' \
    "https://$LIVEKIT_DOMAIN/rtc?access_token=invalid&protocol=15" || true)"
case "$ws_code" in
    101|400|401|403) pass "LiveKit WSS https://$LIVEKIT_DOMAIN/rtc -> $ws_code" ;;
    *) fail "LiveKit WSS https://$LIVEKIT_DOMAIN/rtc returned '$ws_code'; check the $LIVEKIT_DOMAIN block in deploy/Caddyfile, DNS and the certificate" ;;
esac

info "checking published ports"
port_listening() {
    proto="$1"; port="$2"
    if [ "$proto" = tcp ]; then
        ss -H -ltn 2>/dev/null | awk -v s=":$port" '$4 ~ s "$" { f = 1 } END { exit !f }'
    else
        ss -H -lun 2>/dev/null | awk -v s=":$port" '$4 ~ s "$" { f = 1 } END { exit !f }'
    fi
}

for port in 80 443 7881; do
    if port_listening tcp "$port"; then pass "tcp/$port listening"; else fail "tcp/$port is not listening (firewall or docker publish missing)"; fi
done
for port in 443 3478 50000; do
    if port_listening udp "$port"; then pass "udp/$port listening"; else fail "udp/$port is not listening (firewall or docker publish missing)"; fi
done

if command -v docker >/dev/null 2>&1; then
    info "scanning livekit/caddy logs"
    if run_timeout 20 docker compose logs --tail=400 livekit 2>/dev/null | grep -qiE 'could not determine external ip|failed to determine.*ip|no external ip'; then
        fail "LiveKit could not determine its external IP; check that STUN is reachable or map the media ports to the host"
    fi
    if run_timeout 20 docker compose logs --tail=400 caddy 2>/dev/null | grep -qiE 'could not get certificate|no such host|tls-alpn'; then
        fail "Caddy reported a certificate/DNS problem; fix DNS before retrying"
    fi
    pass "no LiveKit external-IP or Caddy certificate error in recent logs"
fi

printf '\nAll public deployment checks passed. If the app still fails, the toast now shows the exact livekitUrl it tried to open.\n'
