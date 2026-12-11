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

	bodies := make(chan string, 8)
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		bodies <- string(body)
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
	const prompt = `{"model":"privacy-fixture/sample","stream":true,"messages":[{"role":"user","content":"orchard-canary"}]}`
	send := func(privacyJSON string, expected int) {
		t.Helper()
		if err := os.WriteFile(config, []byte(privacyJSON), 0600); err != nil {
			t.Fatal(err)
		}
		r := httptest.NewRequest(http.MethodPost, "/v1/chat/completions", strings.NewReader(prompt))
		r.Host = "dsh-magpie.internal"
		r.Header.Set("Authorization", "Bearer "+appToken)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != expected {
			t.Fatalf("request status %d, want %d", w.Code, expected)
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
	send(`{"version":1,"enabled":true,"personal":false}`, http.StatusOK)
	if sent := take(); strings.Contains(sent, word) || !strings.Contains(sent, "{{TERM_") {
		t.Fatal("custom word was not masked at the upstream boundary")
	}
	send(`{"version":1,"enabled":false,"personal":true}`, http.StatusOK)
	if sent := take(); !strings.Contains(sent, word) {
		t.Fatal("master switch did not suspend custom words")
	}
	send(`{"version":1,"personal":false}`, http.StatusServiceUnavailable)
	select {
	case <-bodies:
		t.Fatal("invalid privacy configuration allowed a request to leave the device")
	default:
	}
}
