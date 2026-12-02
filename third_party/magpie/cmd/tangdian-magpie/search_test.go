package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/settings"
)

func TestMobileSearchRequiresSourceAndPreservesUpstreamOutcome(t *testing.T) {
	useFixtureStore(t)
	if err := settings.Edit(func(s *settings.Settings) error { s.Searcher = "off"; return nil }); err != nil {
		t.Fatal(err)
	}
	const key = "test-search-key"
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/search" || r.Header.Get("Authorization") != "Bearer "+key {
			t.Error("unexpected search path or credentials")
			http.Error(w, "unexpected request", http.StatusBadRequest)
			return
		}
		var input struct{ Query string }
		if err := json.NewDecoder(r.Body).Decode(&input); err != nil {
			t.Error(err)
			http.Error(w, "invalid body", http.StatusBadRequest)
			return
		}
		if input.Query == "rate limit" {
			http.Error(w, "upstream confidential error", http.StatusTooManyRequests)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		fmt.Fprintln(w, `{"results":[{"url":"https://example.test/article","title":"Result","content":"Snippet"}]}`)
	}))
	t.Cleanup(upstream.Close)
	core := gateway.New()
	handler := surface(startup{Management: "manage", Model: "model"}, core.Handler(), http.HandlerFunc(core.MobileSearch))
	check := func(method, body, token string, status int, fragment string) {
		t.Helper()
		r := httptest.NewRequest(method, "/android/search", strings.NewReader(body))
		r.Host = "dsh-magpie.internal"
		r.Header.Set("Authorization", "Bearer "+token)
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, r)
		if w.Code != status || !strings.Contains(w.Body.String(), fragment) || strings.Contains(w.Body.String(), "confidential") {
			t.Fatalf("search returned %d %s", w.Code, w.Body.String())
		}
	}
	check(http.MethodGet, "", "manage", http.StatusUnauthorized, "")
	check(http.MethodGet, "", "model", http.StatusOK, `"ready":false`)
	check(http.MethodPost, `{"query":"topic","count":3}`, "model", http.StatusServiceUnavailable, `"code":"no_source"`)
	if err := provider.SetSearchAPI(provider.SearchAPI{Vendor: "tavily", URL: upstream.URL, Key: key}); err != nil {
		t.Fatal(err)
	}
	check(http.MethodGet, "", "model", http.StatusOK, `"ready":true`)
	check(http.MethodPost, `{"query":"topic","count":3}`, "model", http.StatusOK, `https://example.test/article`)
	check(http.MethodPost, `{"query":"rate limit","count":3}`, "model", http.StatusTooManyRequests, `"code":"rate_limited"`)
}
