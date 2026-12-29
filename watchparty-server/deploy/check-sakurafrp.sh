#!/bin/sh
set -eu

mode="${1:---local}"

fail() {
    printf 'ERROR: %s\n' "$*" >&2
    exit 1
}

pass() {
    printf 'OK: %s\n' "$*"
}

require_value() {
    eval "value=\${$1:-}"
    [ -n "$value" ] || fail "$1 is not set"
    case "$value" in
        replace-*) fail "$1 still contains an example value" ;;
    esac
}

valid_ipv4() {
    awk -F. '
        NF != 4 { exit 1 }
        {
            for (i = 1; i <= 4; i++) {
                if ($i !~ /^[0-9]+$/ || $i < 0 || $i > 255) exit 1
            }
        }
    ' <<EOF
$1
EOF
}

valid_port() {
    case "$1" in
        ''|*[!0-9]*) return 1 ;;
    esac
    [ "$1" -ge 1 ] && [ "$1" -le 65535 ]
}

tcp_listening() {
    ss -H -ltn | awk -v suffix=":$1" '$4 ~ suffix "$" { found = 1 } END { exit !found }'
}

udp_listening() {
    ss -H -lun | awk -v suffix=":$1" '$4 ~ suffix "$" { found = 1 } END { exit !found }'
}

udp_listening_on() {
    ss -H -lun | awk -v endpoint="$1:$2" '$4 == endpoint { found = 1 } END { exit !found }'
}

rtc_status() {
    curl --silent --output /dev/null --write-out '%{http_code}' --max-time 10 --http1.1 \
        --header 'Connection: Upgrade' \
        --header 'Upgrade: websocket' \
        --header 'Sec-WebSocket-Version: 13' \
        --header 'Sec-WebSocket-Key: SGVsbG9Xb3JsZA==' \
        "$1/rtc?access_token=invalid&protocol=15" || true
}

case "$mode" in
    --local|--external) ;;
    *) fail "usage: $0 [--local|--external]" ;;
esac

for name in SAKURA_PUBLIC_HOST SAKURA_WEB_PORT SAKURA_NODE_IP SAKURA_LOCAL_IP SAKURA_RTC_UDP_PORT SAKURA_RTC_TCP_PORT; do
    require_value "$name"
done
if [ -n "${SAKURA_FRPC_STARTUP:-}" ]; then
    case "$SAKURA_FRPC_STARTUP" in
        replace-*) fail "SAKURA_FRPC_STARTUP still contains an example value" ;;
        *:*,*) ;;
        *) fail "SAKURA_FRPC_STARTUP must contain an access key and comma-separated tunnel IDs" ;;
    esac
fi

case "$SAKURA_PUBLIC_HOST" in
    *://*|*/*|*:*|'') fail "SAKURA_PUBLIC_HOST must be a hostname without a scheme, path, or port" ;;
esac
valid_ipv4 "$SAKURA_NODE_IP" || fail "SAKURA_NODE_IP must be an IPv4 literal"
valid_ipv4 "$SAKURA_LOCAL_IP" || fail "SAKURA_LOCAL_IP must be an IPv4 literal"
for port in "$SAKURA_WEB_PORT" "$SAKURA_RTC_UDP_PORT" "$SAKURA_RTC_TCP_PORT"; do
    valid_port "$port" || fail "invalid port: $port"
done
[ "$SAKURA_WEB_PORT" != "$SAKURA_RTC_UDP_PORT" ] || fail "web and RTC UDP ports must differ"
[ "$SAKURA_WEB_PORT" != "$SAKURA_RTC_TCP_PORT" ] || fail "web and RTC TCP ports must differ"
[ "$SAKURA_RTC_UDP_PORT" != "$SAKURA_RTC_TCP_PORT" ] || fail "RTC UDP and TCP ports must differ"
pass "environment and port values are valid"

for command in curl getent ip ss; do
    command -v "$command" >/dev/null 2>&1 || fail "$command is required"
done

resolved="$(getent ahostsv4 "$SAKURA_PUBLIC_HOST" | awk '{ print $1 }' | sort -u)"
[ -n "$resolved" ] || fail "cannot resolve $SAKURA_PUBLIC_HOST to IPv4"
printf '%s\n' "$resolved" | grep -Fx "$SAKURA_NODE_IP" >/dev/null || fail "$SAKURA_PUBLIC_HOST does not resolve to SAKURA_NODE_IP"
pass "$SAKURA_PUBLIC_HOST resolves to $SAKURA_NODE_IP"

ip -4 -o address show | awk '{ print $4 }' | cut -d/ -f1 | grep -Fx "$SAKURA_LOCAL_IP" >/dev/null || fail "SAKURA_LOCAL_IP is not assigned to this server"
pass "$SAKURA_LOCAL_IP is assigned to a local network interface"

curl --fail --silent --show-error --max-time 5 http://127.0.0.1:18080/healthz >/dev/null || fail "local gateway health check failed"
pass "local gateway and Watch Party API are healthy"

tcp_listening "$SAKURA_RTC_TCP_PORT" || fail "LiveKit is not listening on TCP $SAKURA_RTC_TCP_PORT"
udp_listening "$SAKURA_RTC_UDP_PORT" || fail "LiveKit is not listening on UDP $SAKURA_RTC_UDP_PORT"
udp_listening_on "$SAKURA_LOCAL_IP" "$SAKURA_RTC_UDP_PORT" || fail "LiveKit UDP is not reachable through SAKURA_LOCAL_IP"
pass "LiveKit RTC TCP and UDP listeners are ready"

status="$(rtc_status http://127.0.0.1:18080)"
[ "$status" = "401" ] || fail "local WebSocket probe returned unexpected HTTP status ${status:-none}"
pass "local /rtc WebSocket route reaches LiveKit"

if [ "$mode" = "--external" ]; then
    public_url="https://${SAKURA_PUBLIC_HOST}:${SAKURA_WEB_PORT}"
    curl --fail --silent --show-error --max-time 10 "$public_url/healthz" >/dev/null || fail "external HTTPS health check failed: $public_url"
    pass "external HTTPS certificate, tunnel, gateway, and API are healthy"

    status="$(rtc_status "$public_url")"
    [ "$status" = "401" ] || fail "external WebSocket probe returned unexpected HTTP status ${status:-none}"
    pass "external /rtc WebSocket route reaches LiveKit"
fi

printf 'SakuraFrp checks passed. Verify UDP and TCP ICE candidates with two remote LiveKit clients.\n'
