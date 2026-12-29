package main

import (
	"github.com/yetone/magpie/internal/access"
	"github.com/yetone/magpie/internal/settings"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
)

func TestLoopback(t *testing.T) {
	c := config{Bind: "192.168.1.23", Endpoint: "http://127.0.0.1:3425/v1"}
	if !c.valid() {
		t.Fatal("local")
	}
	for _, addr := range []string{"0.0.0.0", "8.8.8.8", "::"} {
		x := c
		x.Bind = addr
		if x.valid() {
			t.Fatal(addr)
		}
	}
	for _, u := range []string{"http://localhost:22/v1", "http://10.2.2.2:444/v1", "http://127.0.0.1:3425/admin", "http://127.0.0.1:3425/v1?", "http://127.0.0.1:3425/v1?x=1"} {
		x := c
		x.Endpoint = u
		if x.valid() {
			t.Fatal(u)
		}
	}
}
func TestSharedSurface(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "SugarDotModelShare")
	t.Setenv("XDG_CONFIG_HOME", dir)
	t.Setenv("XDG_CACHE_HOME", filepath.Join(dir, "cache"))
	if settings.Dir() != filepath.Join(dir, "magpie") {
		t.Fatal("profile")
	}
	if e := access.ConfigureLAN(true, true); e != nil {
		t.Fatal(e)
	}
	defer access.ConfigureLAN(false, false)
	key := access.LANSecret()
	if key == "" {
		t.Fatal("empty")
	}
	up := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer local-only" {
			t.Error("credential isolation")
		}
		b, _ := io.ReadAll(r.Body)
		if strings.Contains(string(b), "extra_body") {
			t.Error("unfiltered")
		}
		if strings.Contains(string(b), "offline") {
			http.Error(w, "private details", 503)
			return
		}
		w.Header().Set("Content-Type", "text/event-stream")
		io.WriteString(w, "data: [DONE]")
	}))
	defer up.Close()
	h := config{Endpoint: up.URL + "/v1", Key: "local-only", Models: []string{"local"}}.handler(key)
	for _, tc := range []struct {
		path, token, body, origin string
		status                    int
		want                      string
	}{
		{"/v1/models", "", "", "", 401, ""}, {"/v1/models", "wrong", "", "", 401, ""}, {"/v1/models", key, "", "null", 403, ""}, {"/v1/models", key, "", "", 200, "local"}, {"/android/settings", key, "", "", 404, ""}, {"/v1/responses", key, "{}", "", 404, ""}, {"/v1/chat/completions", key, "{\"model\":\"other\",\"messages\":[]}", "", 400, ""}, {"/v1/chat/completions", key, "{\"model\":\"local\",\"messages\":[\"offline\"]}", "", 503, ""}, {"/v1/chat/completions", key, "{\"model\":\"local\",\"messages\":[],\"extra_body\":{}}", "", 200, "[DONE]"},
	} {
		m := "GET"
		if tc.body != "" {
			m = "POST"
		}
		r := httptest.NewRequest(m, tc.path, strings.NewReader(tc.body))
		r.RemoteAddr = "192.168.1.99:12345"
		if tc.token != "" {
			r.Header.Set("Authorization", "Bearer "+tc.token)
		}
		r.Header.Set("Origin", tc.origin)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != tc.status || !strings.Contains(w.Body.String(), tc.want) || strings.Contains(w.Body.String(), "private details") || tc.want == "[DONE]" && !w.Flushed {
			t.Errorf("%s got %d want %d", tc.path, w.Code, tc.status)
		}
	}
}
