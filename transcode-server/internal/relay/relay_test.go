package relay

import (
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

// TestPlaylistThroughRelay covers the two things that stop ffmpeg from playing a spider's playlist:
// entries that name the phone's own loopback, and entries that carry no file extension.
func TestPlaylistThroughRelay(t *testing.T) {
	base := startRelay(t)
	var requested []string

	phone := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requested = append(requested, r.URL.RequestURI())
		switch {
		case strings.HasPrefix(r.URL.Path, "/seg"):
			w.Header().Set("Content-Type", "video/mp2t")
			_, _ = w.Write([]byte("segment-bytes"))
		case r.URL.Path == "/init.mp4":
			_, _ = w.Write([]byte("init-bytes"))
		default:
			w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
			_, _ = fmt.Fprintf(w, "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:7\n"+
				"#EXT-X-MAP:URI=\"/init.mp4\"\n"+
				"#EXTINF:4.000000,\n/seg?path=out1&type=0\n"+
				"#EXTINF:4.000000,\n/seg?path=out2&type=1\n")
		}
	}))
	defer phone.Close()

	// The app rewrites the phone's loopback to its LAN address before handing the source over, so the
	// source host is the phone and the playlist's own entries are the loopback ones.
	playlist := base + link(phone.URL+"/proxy?do=WexAiYueYue&type=wexfnw.m3u8", "127.0.0.1")
	body := get(t, playlist)
	if !strings.Contains(body, "#EXTINF:4.000000,") || !strings.Contains(body, "#EXT-X-VERSION:3") {
		t.Fatalf("playlist tags were dropped:\n%s", body)
	}
	for _, want := range []string{extParam + "=.ts", extParam + "=.mp4"} {
		if !strings.Contains(body, want) {
			t.Errorf("no entry was marked %q:\n%s", want, body)
		}
	}
	if strings.Contains(body, "/seg?path=out1") {
		t.Errorf("an entry was left pointing at the phone instead of back at this listener:\n%s", body)
	}

	// The first segment entry, followed the way ffmpeg would follow it.
	segment := ""
	for _, line := range strings.Split(body, "\n") {
		if strings.Contains(line, extParam+"=.ts") {
			segment = line
			break
		}
	}
	if segment == "" {
		t.Fatalf("no segment entry in:\n%s", body)
	}
	if got := get(t, base+segment); got != "segment-bytes" {
		t.Errorf("segment body = %q", got)
	}
	if want := "/seg?path=out1&type=0"; requested[len(requested)-1] != want {
		t.Errorf("the phone saw %q, want %q (the real address must arrive untouched)",
			requested[len(requested)-1], want)
	}
}

// TestRelayFollowsNestedPlaylists: a master playlist's entries are playlists, and the media playlist
// they lead to still needs its segments relayed and marked.
func TestRelayFollowsNestedPlaylists(t *testing.T) {
	base := startRelay(t)
	phone := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
		if r.URL.Path == "/master.m3u8" {
			_, _ = io.WriteString(w, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nmedia.m3u8\n")
			return
		}
		_, _ = io.WriteString(w, "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\nout.ts\n")
	}))
	defer phone.Close()

	master := get(t, base+link(phone.URL+"/master.m3u8", "127.0.0.1"))
	if !strings.Contains(master, extParam+"=.m3u8") {
		t.Fatalf("the variant playlist was not marked as a playlist:\n%s", master)
	}
	variant := ""
	for _, line := range strings.Split(master, "\n") {
		if strings.Contains(line, extParam+"=.m3u8") {
			variant = line
			break
		}
	}
	media := get(t, base+variant)
	if !strings.Contains(media, extParam+"=.ts") {
		t.Errorf("the nested segment was not marked:\n%s", media)
	}
	if strings.Contains(media, "\nout.ts") {
		t.Errorf("the nested segment was left relative:\n%s", media)
	}
}

// TestRelayPointsLoopbackEntriesAtThePhone: a playlist entry on 127.0.0.1 means the phone's proxy,
// which is not what 127.0.0.1 means here.
func TestRelayPointsLoopbackEntriesAtThePhone(t *testing.T) {
	base := startRelay(t)
	var requested []string
	phone := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requested = append(requested, r.Host+r.URL.RequestURI())
		_, _ = io.WriteString(w, "bytes")
	}))
	defer phone.Close()
	port := strings.TrimPrefix(phone.URL, "http://127.0.0.1:")

	entry := base + link(fmt.Sprintf("http://127.0.0.1:%s/proxy?do=x&type=0", port), "127.0.0.1")
	if got := get(t, entry); got != "bytes" {
		t.Fatalf("body = %q", got)
	}
	if want := "/proxy?do=x&type=0"; requested[0] != requested[0] || !strings.HasSuffix(requested[0], want) {
		t.Errorf("the phone saw %q, want it to end with %q", requested[0], want)
	}
}

// TestRouteSkipsSourcesItCannotRelay: without a remote address there is nothing to rewrite for.
func TestRouteSkipsSourcesItCannotRelay(t *testing.T) {
	for _, source := range []string{
		"http://127.0.0.1:9978/proxy?do=x",
		"C:/media/episode.mkv",
		"",
	} {
		got, release := Route(source)
		release()
		if got != source {
			t.Errorf("Route(%q) = %q, want it unchanged", source, got)
		}
	}
}

func TestRouteSendsRemoteSourcesThroughTheListener(t *testing.T) {
	source := "http://192.168.0.4:8099/hls/abc/index.m3u8"
	relayed, release := Route(source)
	defer release()
	if !strings.Contains(relayed, path+"?") || !strings.Contains(relayed, innerParam+"=") {
		t.Fatalf("relayed source = %q, want a link back to this listener", relayed)
	}
	inner, err := decode(parseQuery(t, relayed), innerParam)
	if err != nil || inner != source {
		t.Fatalf("relayed source carries %q (%v), want %q", inner, err, source)
	}
	if phone, _ := decode(parseQuery(t, relayed), phoneParam); phone != "192.168.0.4" {
		t.Errorf("relayed source names phone %q, want 192.168.0.4", phone)
	}
}

func TestUnloopbackKeepsEverythingElse(t *testing.T) {
	cases := map[string]string{
		"http://127.0.0.1:9978/proxy?do=x": "http://192.168.0.3:9978/proxy?do=x",
		"http://localhost:9978/x":          "http://192.168.0.3:9978/x",
		"http://127.0.0.1/x":               "http://192.168.0.3/x",
		"https://cdn.example.com/x.ts":     "https://cdn.example.com/x.ts",
	}
	for address, want := range cases {
		if got := unloopback(address, "192.168.0.3"); got != want {
			t.Errorf("unloopback(%q) = %q, want %q", address, got, want)
		}
	}
}

// TestRelayFollowsRedirectsWithCookies: providers answer a playable address with a redirect that
// also sets a cookie, and the address it points at refuses a client that does not bring it back.
func TestRelayFollowsRedirectsWithCookies(t *testing.T) {
	base := startRelay(t)
	var sawCookie bool
	provider := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/start.m3u8":
			http.SetCookie(w, &http.Cookie{Name: "edge", Value: "ok", Path: "/"})
			http.Redirect(w, r, "/real.m3u8", http.StatusFound)
		case "/real.m3u8":
			if cookie, err := r.Cookie("edge"); err != nil || cookie.Value != "ok" {
				w.WriteHeader(http.StatusPaymentRequired)
				return
			}
			sawCookie = true
			_, _ = io.WriteString(w, "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\nout.ts\n")
		default:
			_, _ = io.WriteString(w, "bytes")
		}
	}))
	defer provider.Close()

	body := get(t, base+link(provider.URL+"/start.m3u8", "127.0.0.1"))
	if !sawCookie {
		t.Fatalf("the redirect target was asked without its cookie:\n%s", body)
	}
	if !strings.Contains(body, extParam+"=.ts") {
		t.Errorf("the playlist behind the redirect was not rewritten:\n%s", body)
	}
}

// TestRelayRetriesRefusedRequestsAsABrowser: some CDNs refuse a player's agent (ffmpeg's "Lavf/..."
// and the phone's own) and accept a browser's, which is what this retry is for.
func TestRelayRetriesRefusedRequestsAsABrowser(t *testing.T) {
	base := startRelay(t)
	var agents []string
	provider := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		agent := r.Header.Get("User-Agent")
		agents = append(agents, agent)
		if strings.HasPrefix(agent, "Lavf/") {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		w.Header().Set("Content-Type", "video/mp2t")
		_, _ = io.WriteString(w, "segment-bytes")
	}))
	defer provider.Close()

	// ffmpeg identifies itself this way, and it is what the relay forwards.
	relayed := base + link(provider.URL+"/seg.ts", "127.0.0.1")
	request, err := http.NewRequest(http.MethodGet, relayed, nil)
	if err != nil {
		t.Fatalf("building the request: %v", err)
	}
	request.Header.Set("User-Agent", "Lavf/60.16.100")
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatalf("GET %s: %v", relayed, err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil || string(body) != "segment-bytes" {
		t.Fatalf("body = %q (%v), want the segment after the browser retry", body, err)
	}
	if len(agents) != 2 || !strings.HasPrefix(agents[0], "Lavf/") || strings.Contains(agents[1], "Lavf/") {
		t.Errorf("agents tried = %q, want the refused one first and a browser second", agents)
	}
}

func startRelay(t *testing.T) string {
	t.Helper()
	base, err := defaultManager.retain()
	if err != nil {
		t.Fatalf("retain: %v", err)
	}
	t.Cleanup(defaultManager.release)
	return base
}

func parseQuery(t *testing.T, address string) map[string][]string {
	t.Helper()
	parsed, err := url.Parse(address)
	if err != nil {
		t.Fatalf("parsing %q: %v", address, err)
	}
	return parsed.Query()
}

func get(t *testing.T, address string) string {
	t.Helper()
	response, err := http.Get(address)
	if err != nil {
		t.Fatalf("GET %s: %v", address, err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("reading %s: %v", address, err)
	}
	return string(body)
}
