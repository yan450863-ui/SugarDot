package main

import (
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/gwmw"
	"github.com/yetone/magpie/internal/masking"
	"github.com/yetone/magpie/internal/settings"
)

func TestMobilePrivacyAppliesAtModelBoundary(t *testing.T) {
	useFixtureStore(t)
	defer gwmw.Mask(masking.Masker{})()

	const word = "orchard-canary"
	if err := settings.Save(settings.Settings{RedactWords: []string{word}}); err != nil {
		t.Fatal(err)
	}

	bodies := make(chan string, 12)
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		bodies <- string(body)
		w.Header().Set(privacyResult, "9999")
		w.Header().Set("Content-Type", "text/event-stream")
		io.WriteString(w, "data: {\"id\":\"c\",\"model\":\"sample\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
	}))
	defer upstream.Close()

	saved := httptest.NewRecorder()
	edit := `{"id":"privacy-fixture","name":"Test provider","chat":"` + upstream.URL + `/v1","models":["sample"],"key":"test-local"}`
	saveVendor(saved, httptest.NewRequest(http.MethodPost, "/android/provider", strings.NewReader(edit)))
	if saved.Code != http.StatusOK {
		t.Fatalf("fixture provider could not be saved: %d", saved.Code)
	}

	config := filepath.Join(t.TempDir(), "privacy.json")
	const appToken = "fixture-model-token"
	h := surface(startup{Model: appToken, PrivacyConfig: config}, gateway.New().Handler(), http.NotFoundHandler())
	prompt := `{"model":"privacy-fixture/sample","stream":true,"messages":[{"role":"user","content":"orchard-canary"}]}`
	path := "/v1/chat/completions"
	send := func(privacyJSON string, expected int, report string) {
		t.Helper()
		if err := os.WriteFile(config, []byte(privacyJSON), 0600); err != nil {
			t.Fatal(err)
		}
		r := httptest.NewRequest(http.MethodPost, path, strings.NewReader(prompt))
		r.Host = "dsh-magpie.internal"
		r.Header.Set("Authorization", "Bearer "+appToken)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != expected {
			t.Fatalf("request status %d, want %d", w.Code, expected)
		}
		if got := w.Result().Header.Get(privacyResult); got != report {
			t.Fatalf("%s privacy result %q, want %q", path, got, report)
		}
		if expected == http.StatusOK && !strings.Contains(w.Body.String(), "ok") {
			t.Fatal("missing stream content")
		}
	}
	take := func() string {
		t.Helper()
		select {
		case body := <-bodies:
			return body
		default:
			t.Fatal("fixture upstream did not receive a request")
			return ""
		}
	}
	send(`{"version":1,"enabled":true,"personal":false}`, http.StatusOK, "1")
	if sent := take(); strings.Contains(sent, word) || !strings.Contains(sent, "{{TERM_") {
		t.Fatal("custom word was not masked at the upstream boundary")
	}
	send(`{"version":1,"enabled":false,"personal":true}`, http.StatusOK, "disabled")
	if sent := take(); !strings.Contains(sent, word) {
		t.Fatal("master switch did not suspend custom words")
	}
	prompt = strings.Replace(prompt, word, "联系电话 13800138000，邮箱 orchard.person@outlook.com", 1)
	send(`{"version":3,"enabled":true,"personal":false,"protectionLevel":2}`, http.StatusOK, "0")
	if s := take(); !strings.Contains(s, "13800138000") || !strings.Contains(s, "orchard.person@") {
		t.Fatal("unexpected personal masking")
	}
	send(`{"version":3,"enabled":true,"personal":true,"protectionLevel":2}`, http.StatusOK, "2")
	if s := take(); strings.Contains(s, "13800138000") || strings.Contains(s, "orchard.person@") {
		t.Fatal("personal data was sent unchanged")
	}
	for _, path = range []string{"/v1/messages", "/v1/responses"} {
		prompt = `{"model":"privacy-fixture/sample","stream":true,"max_tokens":32,"messages":[{"role":"user","content":"orchard-canary"}]}`
		if path == "/v1/responses" {
			prompt = `{"model":"privacy-fixture/sample","stream":true,"input":"orchard-canary"}`
		}
		send(`{"version":3,"enabled":true,"personal":false}`, http.StatusOK, "1")
		if s := take(); strings.Contains(s, word) || !strings.Contains(s, "{{TERM_") {
			t.Fatalf("%s did not mask at upstream", path)
		}
	}
	send(`{"version":1,"personal":false}`, http.StatusServiceUnavailable, "")
	select {
	case <-bodies:
		t.Fatal("invalid privacy configuration allowed a request to leave the device")
	default:
	}
}

func TestMobilePrivacyNoReportCannotBeForged(t *testing.T) {
	w := httptest.NewRecorder()
	serveMobileModel(w, httptest.NewRequest("POST", "/v1/responses", nil), http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header()["x-dsh-local-privacy"] = []string{"42"}
		w.(http.Flusher).Flush()
		io.WriteString(w, "data: [DONE]\n\n")
	}))
	if !w.Flushed || w.Result().Header.Get(privacyResult) != "" || len(w.Result().Header) != 0 || !strings.Contains(w.Body.String(), "[DONE]") {
		t.Fatal("untrusted report or lost stream")
	}
}
