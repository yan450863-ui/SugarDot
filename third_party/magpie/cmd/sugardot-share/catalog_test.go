package main

import (
	"github.com/tidwall/gjson"
	"github.com/yetone/magpie/internal/access"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
)

func TestSameNameRouting(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "SugarDotModelShare")
	t.Setenv("XDG_CONFIG_HOME", dir)
	t.Setenv("XDG_CACHE_HOME", filepath.Join(dir, "cache"))
	if err := access.ConfigureLAN(true, true); err != nil {
		t.Fatal(err)
	}
	defer access.ConfigureLAN(false, false)
	key := access.LANSecret()
	c := config{Bind: "127.0.0.1"}
	for _, name := range []string{"east", "west"} {
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Header.Get("Authorization") != "Bearer "+name {
				t.Error("wrong upstream key")
			}
			w.Header().Set("Content-Type", "application/"+"json")
			if r.Method == "GET" {
				io.WriteString(w, `{"data":[{"id":"vendor/shared"},{"id":"hidden"}]}`)
				return
			}
			b, _ := io.ReadAll(r.Body)
			if gjson.GetBytes(b, "model").Str != "vendor/shared" {
				t.Error("model")
			}
			io.WriteString(w, name)
		}))
		defer srv.Close()
		c.Sources = append(c.Sources, config{Alias: name, Key: name, Endpoint: srv.URL + "/v1", Models: []string{"vendor/shared"}})
	}
	if err := c.prepare(); err != nil {
		t.Fatal(err)
	}
	h := c.handler(key)
	for _, name := range []string{"east", "west", "wrong"} {
		r := httptest.NewRequest("POST", "/v1/chat/completions", strings.NewReader(`{"model":"`+name+`/vendor/shared","messages":[]}`))
		r.RemoteAddr = "192.168.2.1:1234"
		r.Header.Set("Authorization", "Bearer "+key)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if name == "wrong" {
			if w.Code != 400 {
				t.Fatal("fallback")
			}
		} else if w.Body.String() != name {
			t.Fatal(w.Code)
		}
	}
	c.Sources[1].Alias = "east"
	if c.prepare() == nil {
		t.Fatal("duplicate alias")
	}
}
