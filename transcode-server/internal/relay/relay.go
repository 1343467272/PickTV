// Package relay rewrites an HLS source so ffmpeg can play it.
//
// Spiders hand the app playlists that a phone plays fine and a desktop ffmpeg refuses:
//
//   - their entries often name the phone's own proxy, "http://127.0.0.1:<port>/...", which on this
//     machine is ffmpeg itself, so every segment fetch fails before a byte is decoded;
//   - their entries often carry no file extension at all (for example "...&type=0"), and the HLS
//     demuxer treats an extension outside its allow-list as a fatal error, not a warning.
//
// This package serves the playlist from a listener on this machine instead. Every URI in it is
// replaced by a link back to that listener that carries the real address, so the fetch happens here:
// loopback addresses are pointed at the phone, playlists are rewritten again as they are relayed, and
// each link is given an extension the demuxer accepts. The real URL travels in a query parameter and
// is never touched, which matters because spider URLs are signed and an extra parameter on the CDN
// request would invalidate them.
package relay

import (
	"bufio"
	"bytes"
	"encoding/base64"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/cookiejar"
	"net/url"
	"strings"
	"sync"
	"time"
)

// innerParam carries the real address (base64url, so no escaping can alter it) and phoneParam the
// address of the phone, used whenever a playlist entry names the phone's own loopback.
const (
	innerParam = "u"
	phoneParam = "p"
	path       = "/play"
	extParam   = "__picktv_ext"
)

// defaultUserAgent is the agent the phone's player sends; providers that refuse ffmpeg's "Lavf/..."
// accept this one.
const defaultUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36"

// maxPlaylistBytes bounds how much of a playlist is buffered for rewriting. Playlists are small;
// anything larger is treated as a segment and streamed straight through.
const maxPlaylistBytes = 8 << 20

// Manager owns the single loopback listener every session's source is played through.
type Manager struct {
	mu     sync.Mutex
	server *http.Server
	base   string
	refs   int
	client *http.Client
	// said remembers what was already reported, so a refusal is not logged once per segment of an
	// episode: the line is useful the first time, noise the next three hundred.
	said map[string]time.Time
}

var defaultManager = &Manager{client: newClient(), said: map[string]time.Time{}}

// Route prepares a source for ffmpeg and returns the URL to play plus a release function.
//
// Sources that need no rewriting (local files, a loopback address, an unusable address) come back
// unchanged with a no-op release.
func Route(sourceURL string) (string, func()) {
	u, err := url.Parse(sourceURL)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return sourceURL, func() {}
	}
	phone := u.Hostname()
	if phone == "" || isLoopback(phone) {
		// Nothing to forward to: the only address in play is this machine's own.
		return sourceURL, func() {}
	}
	base, err := defaultManager.retain()
	if err != nil {
		// Not fatal: sources that need no rewriting still play, and the create handler reports a real
		// failure to the app so it can fall back to its direct connection.
		log.Printf("relay: cannot start on this machine (%v); playing the source directly", err)
		return sourceURL, func() {}
	}
	relayed := base + link(u.String(), phone)
	log.Printf("relay: playing %s through %s -> %s", u.Path, base, u.Host)
	return relayed, func() { defaultManager.release() }
}

// link is the address of one playlist entry, as ffmpeg should see it: this machine's listener, an
// extension the demuxer accepts, and the real address carried untouched.
func link(inner, phone string) string {
	query := url.Values{}
	query.Set(innerParam, base64.RawURLEncoding.EncodeToString([]byte(inner)))
	if phone != "" {
		query.Set(phoneParam, base64.RawURLEncoding.EncodeToString([]byte(phone)))
	}
	return path + "?" + query.Encode()
}

func isLoopback(host string) bool {
	if strings.EqualFold(host, "localhost") {
		return true
	}
	ip := net.ParseIP(strings.Trim(host, "[]"))
	return ip != nil && ip.IsLoopback()
}

func newClient() *http.Client {
	// Redirects are followed here rather than handed to ffmpeg: providers answer a playable address
	// with a 302 that also sets a cookie, and an expired or rejected one with a 302 to their web
	// page. Following them with a cookie jar is what the phone's player does, and it keeps ffmpeg
	// out of the provider's business entirely.
	jar, err := cookiejar.New(nil)
	if err != nil {
		log.Printf("relay: no cookie jar (%v)", err)
	}
	return &http.Client{
		Jar: jar,
		// No overall timeout: segments are streamed and a long episode must not be cut off.
		Transport: &http.Transport{
			DialContext:           (&net.Dialer{Timeout: 10 * time.Second}).DialContext,
			ResponseHeaderTimeout: 30 * time.Second,
			MaxIdleConnsPerHost:   8,
		},
	}
}

// retain starts the listener on first use and returns its base address.
func (m *Manager) retain() (string, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.server == nil {
		listener, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			return "", err
		}
		// The goroutine keeps its own reference: a session that ends immediately would otherwise race
		// with it through the field release clears.
		server := &http.Server{Handler: m, ReadHeaderTimeout: 15 * time.Second}
		m.server = server
		m.base = "http://" + listener.Addr().String()
		go func() {
			if err := server.Serve(listener); err != nil && err != http.ErrServerClosed {
				log.Printf("relay: listener stopped: %v", err)
			}
		}()
		log.Printf("relay: listening on %s", m.base)
	}
	m.refs++
	return m.base, nil
}

func (m *Manager) release() {
	m.mu.Lock()
	m.refs--
	close := m.refs <= 0 && m.server != nil
	var server *http.Server
	if close {
		server, m.server, m.base = m.server, nil, ""
	}
	m.mu.Unlock()
	if close {
		_ = server.Close()
	}
}

// ServeHTTP relays one playlist entry: it fetches the real address and rewrites the answer when it is
// itself a playlist.
func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != path {
		http.NotFound(w, r)
		return
	}
	inner, err := decode(r.URL.Query(), innerParam)
	if err != nil || inner == "" {
		http.Error(w, "relay: no address", http.StatusBadRequest)
		return
	}
	phone, _ := decode(r.URL.Query(), phoneParam)
	// A playlist entry that names the phone's loopback is the phone's proxy in disguise; the loopback
	// the client would otherwise use is this machine.
	target := unloopback(inner, phone)

	req, err := http.NewRequestWithContext(r.Context(), r.Method, target, nil)
	if err != nil {
		log.Printf("relay: bad address %q: %v", target, err)
		http.Error(w, "relay: "+err.Error(), http.StatusBadGateway)
		return
	}
	copyHeaders(req.Header, r.Header)
	req.Host = ""
	resp, err := m.client.Do(req)
	if err != nil {
		log.Printf("relay: %s %s failed: %v", r.Method, target, err)
		http.Error(w, "relay: "+err.Error(), http.StatusBadGateway)
		return
	}
	if isRefusal(resp.StatusCode) {
		// Providers commonly refuse a player's own agent — ffmpeg's "Lavf/..." and the phone's
		// agent are both rejected by some CDNs, a browser's is not — so one retry as a browser turns
		// "取流失败" into playback. The address is the one the redirect chain settled on.
		resp = m.retryAsBrowser(r, req, resp)
	}
	defer resp.Body.Close()

	reader := bufio.NewReaderSize(resp.Body, 32*1024)
	if resp.StatusCode >= 400 || isDocument(resp.Header.Get("Content-Type")) {
		// Worth reporting: the client only sees "4XX Client Error" or "Invalid data", and the usual
		// cause — an expired signature answered with a redirect to the provider's web page — is
		// invisible from there.
		log.Printf("relay: %s -> %s: %d %s", target, resp.Request.URL, resp.StatusCode, resp.Header.Get("Content-Type"))
	}
	if isPlaylist(resp.Header.Get("Content-Type"), reader) {
		body, err := io.ReadAll(io.LimitReader(reader, maxPlaylistBytes))
		if err != nil {
			log.Printf("relay: reading the playlist from %s failed: %v", target, err)
			http.Error(w, "relay: reading the playlist failed: "+err.Error(), http.StatusBadGateway)
			return
		}
		w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(statusOr(resp.StatusCode, http.StatusOK))
		_, _ = w.Write(m.rewrite(body, target, phone))
		return
	}

	copyHeaders(w.Header(), resp.Header)
	w.Header().Del("Content-Length")
	w.WriteHeader(statusOr(resp.StatusCode, http.StatusOK))
	_, _ = io.Copy(w, reader)
}

// rewrite replaces every address in a playlist with a link back to this listener, so that the next
// fetch is relayed too and its answer can be rewritten in turn. A master playlist's entries are other
// playlists, a media playlist's entries are segments; that is what decides each extension.
func (m *Manager) rewrite(body []byte, target, phone string) []byte {
	master := bytes.Contains(body, []byte("#EXT-X-STREAM-INF"))
	lines := strings.Split(strings.ReplaceAll(string(body), "\r\n", "\n"), "\n")

	var out strings.Builder
	out.Grow(len(body) + len(lines)*48)
	for index, line := range lines {
		if index > 0 {
			out.WriteByte('\n')
		}
		trimmed := strings.TrimSpace(line)
		switch {
		case trimmed == "":
			out.WriteString(line)
		case strings.HasPrefix(trimmed, "#"):
			out.WriteString(rewriteAttributes(trimmed, target, phone))
		case master:
			out.WriteString(entry(trimmed, target, phone, ".m3u8"))
		default:
			out.WriteString(entry(trimmed, target, phone, ".ts"))
		}
	}
	return []byte(out.String())
}

// rewriteAttributes handles the tags that carry an address in an attribute, each with its own
// extension: the init segment, the decryption key and the alternative renditions.
func rewriteAttributes(line, target, phone string) string {
	var ext string
	switch {
	case strings.HasPrefix(line, "#EXT-X-MAP"):
		ext = ".mp4"
	case strings.HasPrefix(line, "#EXT-X-KEY"), strings.HasPrefix(line, "#EXT-X-SESSION-KEY"):
		ext = ".key"
	case strings.HasPrefix(line, "#EXT-X-MEDIA"), strings.HasPrefix(line, "#EXT-X-I-FRAME-STREAM-INF"):
		ext = ".m3u8"
	default:
		return line
	}
	return rewriteURI(line, ext, target, phone)
}

// rewriteURI replaces the URI="..." attribute of one playlist tag.
func rewriteURI(line, ext, target, phone string) string {
	const marker = `URI="`
	start := strings.Index(line, marker)
	if start < 0 {
		return line
	}
	valueStart := start + len(marker)
	end := strings.Index(line[valueStart:], `"`)
	if end < 0 {
		return line
	}
	value := line[valueStart : valueStart+end]
	return line[:valueStart] + entry(value, target, phone, ext) + line[valueStart+end:]
}

// entry turns one playlist address into a link back to this listener.
func entry(raw, target, phone, ext string) string {
	resolved := absolute(raw, target)
	if resolved == "" {
		return raw
	}
	return mark(link(unloopback(resolved, phone), phone), ext)
}

// mark appends the extension marker the demuxer reads. It only ever lands on a link this package
// serves, so the real address the CDN receives is exactly the one the spider produced.
func mark(address, ext string) string {
	separator := "?"
	if strings.Contains(address, "?") {
		separator = "&"
	}
	return address + separator + extParam + "=" + ext
}

// unloopback points an address that names this machine's loopback at the phone instead, which is what
// such an address means in a spider's playlist.
func unloopback(address, phone string) string {
	if phone == "" {
		return address
	}
	parsed, err := url.Parse(address)
	if err != nil || !isLoopback(parsed.Hostname()) {
		return address
	}
	port := parsed.Port()
	if port == "" {
		parsed.Host = phone
	} else {
		parsed.Host = net.JoinHostPort(phone, port)
	}
	return parsed.String()
}

// absolute resolves a possibly relative playlist entry against the playlist's own address.
func absolute(raw, target string) string {
	if raw == "" {
		return ""
	}
	if strings.HasPrefix(raw, "//") {
		raw = "http:" + raw
	}
	ref, err := url.Parse(raw)
	if err != nil {
		return ""
	}
	if ref.IsAbs() || target == "" {
		return ref.String()
	}
	base, err := url.Parse(target)
	if err != nil {
		return ""
	}
	return base.ResolveReference(ref).String()
}

func decode(query url.Values, key string) (string, error) {
	raw := query.Get(key)
	if raw == "" {
		return "", nil
	}
	decoded, err := base64.RawURLEncoding.DecodeString(raw)
	if err != nil {
		return "", err
	}
	return string(decoded), nil
}

func isPlaylist(contentType string, reader *bufio.Reader) bool {
	lowered := strings.ToLower(contentType)
	if strings.Contains(lowered, "mpegurl") || strings.Contains(lowered, "m3u") {
		return true
	}
	head, err := reader.Peek(7)
	if err != nil && len(head) == 0 {
		return false
	}
	return bytes.HasPrefix(bytes.TrimLeft(head, "\xef\xbb\xbf \r\n\t"), []byte("#EXTM3U"))
}

// isRefusal reports whether a provider answered "not for you", the status that a different agent
// routinely turns into a plain 200.
func isRefusal(status int) bool {
	switch status {
	case http.StatusUnauthorized, http.StatusPaymentRequired, http.StatusForbidden, http.StatusUnavailableForLegalReasons:
		return true
	default:
		return false
	}
}

// retryAsBrowser asks again with a browser agent, at the address a redirect chain ended on.
func (m *Manager) retryAsBrowser(original *http.Request, req *http.Request, refused *http.Response) *http.Response {
	final := req.URL
	if refused.Request != nil && refused.Request.URL != nil {
		final = refused.Request.URL
	}
	_ = refused.Body.Close()
	retry := req.Clone(original.Context())
	retry.URL = final
	retry.Header.Set("User-Agent", defaultUserAgent)
	response, err := m.client.Do(retry)
	if err != nil {
		log.Printf("relay: retry as a browser for %s failed: %v", final, err)
		return refused
	}
	if response.StatusCode < 400 {
		m.reportOnce(refused.StatusCode, final.String())
		return response
	}
	return response
}

// reportOnce logs a line about a provider at most once a minute for the same directory. A refusal
// happens on every segment of an episode, and the first line carries all the information.
func (m *Manager) reportOnce(status int, address string) {
	parsed, err := url.Parse(address)
	if err != nil {
		return
	}
	directory := parsed.Host + parsed.Path[:strings.LastIndex(parsed.Path, "/")+1]
	key := directory
	m.mu.Lock()
	last, seen := m.said[key]
	fresh := !seen || time.Since(last) > time.Minute
	if fresh {
		m.said[key] = time.Now()
	}
	m.mu.Unlock()
	if fresh {
		log.Printf("relay: %s refused the request (%d); the same request as a browser worked", address, status)
	}
}

// isDocument reports whether a response is a web page, which is what a provider sends when it
// refuses the request: an expired link is answered with a 302 to the provider's own site.
func isDocument(contentType string) bool {
	return strings.HasPrefix(strings.ToLower(contentType), "text/html")
}

func statusOr(code int, fallback int) int {
	if code == 0 {
		return fallback
	}
	return code
}

func copyHeaders(dst, src http.Header) {
	for key, values := range src {
		switch http.CanonicalHeaderKey(key) {
		case "Host", "Connection", "Keep-Alive", "Transfer-Encoding", "Upgrade", "Proxy-Connection",
			"Te", "Trailer", "Content-Length", "Accept-Encoding":
			continue
		}
		for _, value := range values {
			dst.Add(key, value)
		}
	}
}

// Reset stops the listener; used by tests.
func Reset() {
	defaultManager.mu.Lock()
	server := defaultManager.server
	defaultManager.server, defaultManager.base, defaultManager.refs = nil, "", 0
	defaultManager.mu.Unlock()
	if server != nil {
		_ = server.Close()
	}
}
