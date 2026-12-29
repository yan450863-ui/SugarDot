package main

import (
	"database/sql"
	"encoding/json"
	"github.com/tidwall/gjson"
	"github.com/yetone/magpie/internal/access"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestSelectedSources(t *testing.T) {
	home := t.TempDir()
	for _, k := range []string{"HOME", "USERPROFILE"} {
		t.Setenv(k, home)
	}
	t.Setenv("XDG_CONFIG_HOME", filepath.Join(home, "SugarDotModelShare"))
	t.Setenv("SUGARDOT_SOURCE_CONFIG", "")
	t.Setenv("SUGARDOT_PORTABLE_MAGPIE", "")
	dir := filepath.Join(home, ".config", "magpie")
	os.MkdirAll(dir, 0700)
	data := []byte(`{"providers":[{"name":"one","id":"a","key":"fixture-key","chat":"https://one.example/v1"},{"name":"hidden","off":true,"key":"x","chat":"https://off.example/v1"},{"name":"proxy","key":"PROXY_MANAGED","chat":"https://proxy.example/v1"},{"name":"plain","key":"unused","chat":"http://plain.example/v1"}]}`)
	if err := os.WriteFile(filepath.Join(dir, "providers.json"), data, 0600); err != nil {
		t.Fatal(err)
	}
	cc := filepath.Join(home, ".cc-switch")
	os.MkdirAll(cc, 0700)
	db, err := sql.Open("sqlite", filepath.Join(cc, "cc-switch.db"))
	if err != nil {
		t.Fatal(err)
	}
	_, err = db.Exec(`CREATE TABLE providers(id TEXT, app_type TEXT, name TEXT, settings_config TEXT, website_url TEXT, category TEXT, sort_index INTEGER, created_at INTEGER);INSERT INTO providers VALUES('two','claude','two','{"env":{"ANTHROPIC_BASE_URL":"https://two.example","ANTHROPIC_API_KEY":"fixture-second"}}','','',0,1);`)
	db.Close()
	if err != nil {
		t.Fatal(err)
	}
	items, w := scanSources()
	if len(items) != 2 || len(w) == 0 || items[1].Endpoint != "https://two.example/v1" {
		t.Fatal(len(items), w)
	}
	b, _ := json.Marshal(items)
	if strings.Contains(string(b), "fixture") {
		t.Fatal("key in discovery")
	}
	for _, p := range items {
		c := config{Reference: p.Reference, Endpoint: p.Endpoint, Protocol: p.Protocol}
		if !resolve(&c, items) || !strings.HasPrefix(c.Key, "fixture-") {
			t.Fatal("lookup")
		}
		c.Key = ""
		c.Endpoint = "https://other.example/v1"
		if resolve(&c, items) {
			t.Fatal("changed endpoint")
		}
	}
	if b, _ := os.ReadFile(filepath.Join(dir, "providers.json")); string(b) != string(data) {
		t.Fatal("write")
	}
}
func TestDesktopPreference(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "SugarDotModelShare")
	t.Setenv("XDG_CONFIG_HOME", dir)
	t.Setenv("XDG_CACHE_HOME", filepath.Join(dir, "cache"))
	if err := access.ConfigureLAN(true, true); err != nil {
		t.Fatal(err)
	}
	defer access.ConfigureLAN(false, false)
	up := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/"+"json")
		b, _ := io.ReadAll(r.Body)
		io.WriteString(w, gjson.GetBytes(b, "reasoning_effort").Str)
	}))
	defer up.Close()
	h := config{Endpoint: up.URL + "/v1", Models: []string{"x"}, Defaults: map[string]defaults{"x": {272000, "medium"}}}.handler(access.LANSecret())
	for _, tc := range []struct{ extra, want string }{{"", "medium"}, {`,"reasoning_effort":"high"`, "high"}} {
		r := httptest.NewRequest("POST", "/v1/chat/completions", strings.NewReader(`{"model":"x","messages":[]`+tc.extra+"}"))
		r.RemoteAddr = "127.0.0.1:9999"
		r.Header.Set("Authorization", "Bearer "+access.LANSecret())
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Body.String() != tc.want {
			t.Fatal(w.Code)
		}
	}
	r := httptest.NewRequest("GET", "/v1/models", nil)
	r.RemoteAddr = "127.0.0.1:9999"
	r.Header.Set("Authorization", "Bearer "+access.LANSecret())
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if gjson.Get(w.Body.String(), "data.0.context_window").Int() != 272000 {
		t.Fatal("context")
	}
}
