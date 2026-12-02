package gui

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/yetone/magpie/internal/provider"
)

func TestKeyConcurrencyGroupRoutes(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	t.Setenv("USERPROFILE", home)
	t.Setenv("XDG_CONFIG_HOME", home)
	t.Setenv("XDG_CACHE_HOME", home)
	for _, p := range []provider.Provider{
		{ID: "gpt-test", Chat: "https://example.invalid/v1", Key: "gpt-private"},
		{ID: "claude-test", Anthropic: "https://example.invalid/v1", Key: "claude-private"},
	} {
		if err := provider.Save(p); err != nil {
			t.Fatal(err)
		}
	}
	mux := http.NewServeMux()
	providerRoutes(mux, nil)
	post := func(path string, body any, wantOK bool) *httptest.ResponseRecorder {
		t.Helper()
		data, err := json.Marshal(body)
		if err != nil {
			t.Fatal(err)
		}
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, httptest.NewRequest("POST", "/api/provider/"+path, bytes.NewReader(data)))
		if (w.Code == http.StatusOK) != wantOK {
			t.Fatalf("%s: %d %s", path, w.Code, w.Body)
		}
		return w
	}
	gpt := provider.ConcurrencyKey{Provider: "gpt-test", Key: provider.KeyID("gpt-private")}
	claude := provider.ConcurrencyKey{Provider: "claude-test", Key: provider.KeyID("claude-private")}
	allocations := []provider.KeyConcurrencyAllocation{{ConcurrencyKey: gpt, Limit: 6}, {ConcurrencyKey: claude, Limit: 4}}
	group := map[string]any{"name": "One account", "limit": 10, "allocations": allocations}
	group["limit"] = 9
	post("concurrency-group", group, false)
	group["limit"] = 10
	w := post("concurrency-group", group, true)
	var state providersJSON
	if err := json.Unmarshal(w.Body.Bytes(), &state); err != nil {
		t.Fatal(err)
	}
	if len(state.KeyConcurrencyGroups) != 1 || bytes.Contains(w.Body.Bytes(), []byte("gpt-private")) || bytes.Contains(w.Body.Bytes(), []byte("claude-private")) {
		t.Fatal("expected one group and key fingerprints only")
	}
	id := state.KeyConcurrencyGroups[0].ID
	post("concurrency-group", group, false)
	group["id"] = id
	allocations[0].Limit = 8
	post("concurrency-group", group, false)
	limitOf := func(providerID string) int {
		t.Helper()
		p, err := provider.Find(providerID)
		if err != nil {
			t.Fatal(err)
		}
		return p.LaneLimit()
	}
	if first, second := limitOf(gpt.Provider), limitOf(claude.Provider); first != 6 || second != 4 {
		t.Fatalf("rejected save changed the allocations to %d and %d", first, second)
	}
	for _, limit := range []any{nil, 0, 7, 5} {
		post("accountconcurrency", map[string]any{"id": gpt.Provider, "account": gpt.Key, "limit": limit}, limit == 5)
	}
	_, newKey, err := provider.ReplaceKey(gpt.Provider, gpt.Key, "new-gpt-private")
	if err != nil {
		t.Fatal(err)
	}
	if err := provider.Rename(claude.Provider, "claude-renamed"); err != nil {
		t.Fatal(err)
	}
	groups := provider.KeyConcurrencyGroups()
	if len(groups) != 1 || len(groups[0].Keys) != 2 || groups[0].Keys[0].Key != newKey || groups[0].Keys[1].Provider != "claude-renamed" || limitOf(gpt.Provider) != 5 {
		t.Fatalf("rotation or rename lost the group or allocation: %+v", groups)
	}
	if err := provider.Delete("claude-renamed"); err != nil {
		t.Fatal(err)
	}
	groups = provider.KeyConcurrencyGroups()
	if len(groups) != 1 || len(groups[0].Keys) != 1 {
		t.Fatalf("provider deletion left the wrong members: %+v", groups)
	}
	post("concurrency-group", map[string]any{"id": id, "remove": true}, true)
	if len(provider.KeyConcurrencyGroups()) != 0 || limitOf(gpt.Provider) != 5 {
		t.Fatal("removing the group should keep its former key's limit")
	}
}
