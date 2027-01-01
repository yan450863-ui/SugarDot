package main

import (
	"encoding/json"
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

func TestMobilePeerPrivacy(t *testing.T) {
	useFixtureStore(t)
	const word = "orchard-canary"
	if err := settings.Save(settings.Settings{RedactWords: []string{word}, RedactModelOff: true}); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(t.TempDir(), "privacy.json")
	config := startup{Management: "test-management", Model: "test-model", PrivacyConfig: path}
	h := surface(config, http.NotFoundHandler(), http.NotFoundHandler())
	send := func(scope, text string, reply bool, auth string, want int) string {
		t.Helper()
		body, _ := json.Marshal(map[string]any{"scope": scope, "text": text, "reply": reply})
		r := httptest.NewRequest(http.MethodPost, "/android/privacy/peer", strings.NewReader(string(body)))
		r.Host = "dsh-magpie.internal"
		r.Header.Set("Authorization", "Bearer "+auth)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != want {
			t.Fatalf("status %d, want %d", w.Code, want)
		}
		if want != 200 {
			return ""
		}
		var result struct{ Text string }
		if err := json.Unmarshal(w.Body.Bytes(), &result); err != nil {
			t.Fatal(err)
		}
		return result.Text
	}
	const scope = "host:SHA256:sample/+"
	auth := config.Management
	send(scope, word, false, config.Model, 401)
	send(scope, word, false, auth, 503)
	set := func(enabled bool) {
		b, _ := json.Marshal(map[string]any{"version": 3, "enabled": enabled, "personal": false})
		if err := os.WriteFile(path, b, 0600); err != nil {
			t.Fatal(err)
		}
	}
	set(true)
	for _, invalid := range []string{"", "host:two words", "room:" + strings.Repeat("x", 124)} {
		send(invalid, word, false, auth, 400)
	}
	tag := send(scope, word, false, auth, 200)
	if tag == "" || strings.Contains(tag, word) || send(scope, tag, true, auth, 200) != word || send("room:b", tag, true, auth, 200) != tag {
		t.Fatal("peer round trip failed")
	}
	if err := settings.Save(settings.Settings{RedactWords: []string{word}, RedactModelOff: true, RedactActions: map[string]string{"TERM": "block"}}); err != nil {
		t.Fatal(err)
	}
	send(scope, word, false, auth, 503)
	set(false)
	if send(scope, word, false, auth, 200) != word || send(scope, tag, true, auth, 200) != tag {
		t.Fatal("disabled privacy altered text")
	}
}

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
		w.Header().Set(privacyDetails, "9999")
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
		details := w.Result().Header.Get(privacyDetails)
		if report == "" || report == "disabled" {
			if details != "" {
				t.Fatalf("unexpected metrics %q", details)
			}
		} else if fields := strings.Fields(details); len(fields) != 6 || fields[1] != report {
			t.Fatalf("bad metrics %q for %s", details, report)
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
		w.Header()["x-dsh-privacy-metrics"] = []string{"1 2 3 4 5 1"}
		w.(http.Flusher).Flush()
		io.WriteString(w, "data: [DONE]\n\n")
	}))
	if !w.Flushed || w.Result().Header.Get(privacyResult) != "" || len(w.Result().Header) != 0 || !strings.Contains(w.Body.String(), "[DONE]") {
		t.Fatal("untrusted report or lost stream")
	}
}
