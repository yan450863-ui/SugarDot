package main

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/klauspost/compress/zstd"

	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/settings"
	"github.com/yetone/magpie/internal/testenv"
)

func TestMain(m *testing.M) {
	testenv.Offline()
	testenv.Main(m)
}

func TestAndroidAccountSignInBoundary(t *testing.T) {
	useFixtureStore(t)
	t.Setenv("MAGPIE_NO_ACCOUNTS", "")
	if err := settings.Edit(func(s *settings.Settings) error { s.NoAccountDiscovery = false; return nil }); err != nil {
		t.Fatal(err)
	}
	defer provider.SIWCForTest("https://signin-fixture.invalid", "https://api-fixture.invalid")()
	handler := surface(startup{Management: "manage", Model: "model"}, http.NotFoundHandler(), http.NotFoundHandler())
	call := func(method, path, token, body string, want int) string {
		t.Helper()
		req := httptest.NewRequest(method, "http://dsh-magpie.internal"+path, strings.NewReader(body))
		req.Header.Set("Authorization", "Bearer "+token)
		res := httptest.NewRecorder()
		handler.ServeHTTP(res, req)
		if res.Code != want {
			t.Fatalf("%s got %d, want %d", path, res.Code, want)
		}
		return res.Body.String()
	}
	call("GET", "/android/accounts", "model", "", http.StatusUnauthorized)
	call("POST", "/android/accounts/models", "model", `{"agent":"codex"}`, http.StatusUnauthorized)
	call("POST", "/android/accounts/models", "manage", `{"agent":"claude"}`, http.StatusBadRequest)
	call("POST", "/android/accounts/signin", "manage", `{"agent":"claude"}`, http.StatusBadRequest)
	call("POST", "/android/accounts/signin", "manage", `{"agent":"chatgpt-api","site":"device"}`, http.StatusBadRequest)
	call("POST", "/android/accounts", "manage", `{"agent":"codex","user":"missing","action":"remove"}`, http.StatusNotFound)
	var started provider.SignInState
	if err := json.Unmarshal([]byte(call("POST", "/android/accounts/signin", "manage", `{"agent":"chatgpt-api"}`, http.StatusOK)), &started); err != nil {
		t.Fatal(err)
	}
	if started.ID == "" || started.State != "waiting" || !strings.HasPrefix(started.URL, "https://signin-fixture.invalid/") {
		t.Fatal("sign-in did not start against the isolated issuer")
	}
	t.Cleanup(func() { provider.CancelSignIn(started.ID) })
	call("GET", "/android/accounts/signin?id="+started.ID, "model", "", http.StatusUnauthorized)
	call("POST", "/android/accounts/signin/cancel", "manage", `{"id":"`+started.ID+`"}`, http.StatusOK)
	var canceled provider.SignInState
	json.Unmarshal([]byte(call("GET", "/android/accounts/signin?id="+started.ID, "manage", "", http.StatusOK)), &canceled)
	if canceled.State != "canceled" {
		t.Fatal("cancel did not end the account flow")
	}
	accounts := call("GET", "/android/accounts", "manage", "", http.StatusOK)
	if strings.Contains(accounts, "access_token") || strings.Contains(accounts, "refresh_token") || strings.Contains(accounts, "verifier") {
		t.Fatal("account response exposed credentials")
	}
}

func TestAndroidCodexCatalogWithoutCLICache(t *testing.T) {
	useMobileCodex(t)
	var listStatus atomic.Int32
	listStatus.Store(http.StatusOK)
	var listed, chatted atomic.Int32
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("chatgpt-account-id") != "fixture-account" || !strings.HasPrefix(r.Header.Get("Authorization"), "Bearer ") {
			http.Error(w, "missing fixture sign-in", http.StatusUnauthorized)
			return
		}
		switch r.URL.Path {
		case "/backend-api/codex/models":
			listed.Add(1)
			if status := int(listStatus.Load()); status != http.StatusOK {
				http.Error(w, "fixture-private-token-must-not-escape", status)
				return
			}
			if r.URL.Query().Get("client_version") == "" {
				http.Error(w, "missing client version", http.StatusBadRequest)
				return
			}
			io.WriteString(w, `{"models":[{"slug":"gpt-fixture","display_name":"Fixture GPT","visibility":"list","context_window":128000,"supported_reasoning_levels":[{"effort":"low"}]},{"slug":"hidden-fixture","visibility":"hide"}]}`)
		case "/backend-api/codex/responses":
			if r.Method != http.MethodPost {
				http.Error(w, "fixture uses HTTP", http.StatusBadRequest)
				return
			}
			chatted.Add(1)
			var body io.Reader = r.Body
			if r.Header.Get("Content-Encoding") == "zstd" {
				decoded, err := zstd.NewReader(r.Body)
				if err != nil {
					http.Error(w, "invalid compressed request", http.StatusBadRequest)
					return
				}
				defer decoded.Close()
				body = decoded
			}
			var input struct {
				Model string
				Tools []struct{ Name string }
			}
			if json.NewDecoder(body).Decode(&input) != nil || input.Model != "gpt-fixture" ||
				!slices.ContainsFunc(input.Tools, func(tool struct{ Name string }) bool { return tool.Name == "dsh_connection_check" }) {
				http.Error(w, "wrong model or tool", http.StatusBadRequest)
				return
			}
			w.Header().Set("Content-Type", "text/event-stream")
			io.WriteString(w, "data: "+`{"type":"response.created","response":{"id":"fixture-r","object":"response","status":"in_progress","model":"gpt-fixture","output":[]}}`+"\n\n"+
				"data: "+`{"type":"response.output_item.added","output_index":0,"item":{"id":"fixture-f","type":"function_call","call_id":"fixture-call","name":"dsh_connection_check","arguments":""}}`+"\n\n"+
				"data: "+`{"type":"response.function_call_arguments.delta","item_id":"fixture-f","output_index":0,"delta":"{}"}`+"\n\n"+
				"data: "+`{"type":"response.function_call_arguments.done","item_id":"fixture-f","output_index":0,"arguments":"{}"}`+"\n\n"+
				"data: "+`{"type":"response.output_item.done","output_index":0,"item":{"id":"fixture-f","type":"function_call","call_id":"fixture-call","name":"dsh_connection_check","arguments":"{}","status":"completed"}}`+"\n\n"+
				"data: "+`{"type":"response.completed","response":{"id":"fixture-r","object":"response","status":"completed","model":"gpt-fixture","output":[{"id":"fixture-f","type":"function_call","call_id":"fixture-call","name":"dsh_connection_check","arguments":"{}"}]}}`+"\n\n")
		default:
			http.NotFound(w, r)
		}
	}))
	defer upstream.Close()
	previous := provider.CodexBase
	provider.CodexBase = upstream.URL + "/backend-api/codex"
	t.Cleanup(func() { provider.CodexBase = previous })
	handler := surface(startup{Management: "manage", Model: "model"}, gateway.New().Handler(), http.NotFoundHandler())
	call := func(method, path, token, body string) string {
		t.Helper()
		request := httptest.NewRequest(method, "http://dsh-magpie.internal"+path, strings.NewReader(body))
		request.Header.Set("Authorization", "Bearer "+token)
		response := httptest.NewRecorder()
		handler.ServeHTTP(response, request)
		if response.Code != http.StatusOK {
			t.Fatalf("%s: %d %s", path, response.Code, response.Body.String())
		}
		return response.Body.String()
	}
	var initial struct {
		Entries              []modelEntry `json:"entries"`
		AccountModelsPending bool         `json:"accountModelsPending"`
	}
	before := httptest.NewRecorder()
	snapshot(before, httptest.NewRequest("GET", "/android/settings", nil))
	if err := json.Unmarshal(before.Body.Bytes(), &initial); err != nil || !initial.AccountModelsPending || len(initial.Entries) != 0 {
		t.Fatalf("uncached account should await discovery: %s", before.Body.String())
	}
	var ready struct {
		Entries              []modelEntry `json:"entries"`
		Drawers              []string     `json:"drawers"`
		AccountModelsPending bool         `json:"accountModelsPending"`
	}
	if err := json.Unmarshal([]byte(call("GET", "/android/settings", "manage", "")), &ready); err != nil {
		t.Fatal(err)
	}
	if len(ready.Entries) != 1 || ready.Entries[0].ID != "codex/gpt-fixture" || ready.AccountModelsPending ||
		!slices.Contains(ready.Drawers, "codex/gpt-image-2") || listed.Load() != 1 {
		t.Fatalf("discovery did not publish chat and preserve images: %+v (lists %d)", ready, listed.Load())
	}
	call("GET", "/android/settings", "manage", "")
	if listed.Load() != 1 {
		t.Fatal("reading settings fetched an already listed account again")
	}
	reply := call("POST", "/v1/chat/completions", "model", `{"model":"codex/gpt-fixture","stream":false,"messages":[{"role":"user","content":"Call dsh_connection_check"}],"tools":[{"type":"function","function":{"name":"dsh_connection_check","description":"Check connectivity","parameters":{"type":"object","properties":{}}}}],"tool_choice":{"type":"function","function":{"name":"dsh_connection_check"}}}`)
	var chat struct {
		Choices []struct {
			Message struct {
				ToolCalls []struct {
					Function struct{ Name string }
				} `json:"tool_calls"`
			}
		}
	}
	if err := json.Unmarshal([]byte(reply), &chat); err != nil || len(chat.Choices) == 0 ||
		len(chat.Choices[0].Message.ToolCalls) == 0 || chat.Choices[0].Message.ToolCalls[0].Function.Name != "dsh_connection_check" || chatted.Load() != 1 {
		t.Fatalf("listed model did not complete the chat/tool path: %s", reply)
	}
	listStatus.Store(http.StatusForbidden)
	failed := call("POST", "/android/accounts/models", "manage", `{"agent":"codex"}`)
	var kept struct {
		Entries            []modelEntry      `json:"entries"`
		AccountModelErrors map[string]string `json:"accountModelErrors"`
	}
	if err := json.Unmarshal([]byte(failed), &kept); err != nil || kept.AccountModelErrors["codex"] != "denied" ||
		len(kept.Entries) != 1 || strings.Contains(failed, "fixture-private-token") {
		t.Fatalf("failed refresh lost models or error safety: %s", failed)
	}
}

func useMobileCodex(t *testing.T) {
	t.Helper()
	useFixtureStore(t)
	t.Setenv("MAGPIE_NO_ACCOUNTS", "")
	if err := settings.Edit(func(s *settings.Settings) error { s.NoAccountDiscovery = false; return nil }); err != nil {
		t.Fatal(err)
	}
	home, err := os.UserHomeDir()
	if err != nil {
		t.Fatal(err)
	}
	jwt := func(claims any) string {
		body, _ := json.Marshal(claims)
		return "h." + base64.RawURLEncoding.EncodeToString(body) + ".sig"
	}
	credential, err := json.Marshal(map[string]any{"auth_mode": "chatgpt", "tokens": map[string]any{
		"access_token": jwt(map[string]any{"exp": time.Now().Add(time.Hour).Unix()}),
		"id_token": jwt(map[string]any{"email": "fixture@example.invalid", "https://api.openai.com/auth": map[string]any{
			"chatgpt_account_id": "fixture-account", "chatgpt_plan_type": "plus",
		}}), "account_id": "fixture-account", "refresh_token": "fixture-refresh",
	}})
	if err != nil {
		t.Fatal(err)
	}
	dir := filepath.Join(home, ".codex")
	if err := os.MkdirAll(dir, 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "auth.json"), credential, 0600); err != nil {
		t.Fatal(err)
	}
}

func TestMobileModelFailuresAreSafeCategories(t *testing.T) {
	for _, test := range []struct {
		err  error
		want string
	}{
		{fmt.Errorf("wrapped: %w", context.DeadlineExceeded), "timeout"},
		{fmt.Errorf("wrapped: %w", provider.ErrSIWCSignIn), "auth"},
		{errors.New("ChatGPT models: 401 Unauthorized"), "auth"},
		{errors.New("ChatGPT models: 403 Forbidden private-token"), "denied"},
		{errors.New("ChatGPT models: 429 Too Many Requests"), "quota"},
		{errors.New("ChatGPT listed no Codex models"), "empty"},
		{errors.New("unexpected private-token"), "failed"},
	} {
		if got := mobileModelError(test.err); got != test.want {
			t.Errorf("got %q, want %q", got, test.want)
		}
	}
}
