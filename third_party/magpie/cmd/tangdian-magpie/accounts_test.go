package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/settings"
)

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
