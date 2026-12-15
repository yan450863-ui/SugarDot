package main

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestMobileImagePrivacyRequiresExplicitEnablement(t *testing.T) {
	config := filepath.Join(t.TempDir(), "privacy.json")
	called := false
	handler := withMobileImagePrivacy(config, http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		called = true
		w.WriteHeader(http.StatusNoContent)
	}))
	request := httptest.NewRequest(http.MethodPost, "/android/privacy/scan", nil)

	for _, test := range []struct {
		name   string
		config string
		status int
	}{
		{name: "image masking is off", config: `{"version":2,"enabled":true,"personal":false,"imageEnabled":false}`, status: http.StatusForbidden},
		{name: "master switch is off", config: `{"version":2,"enabled":false,"personal":false,"imageEnabled":true}`, status: http.StatusForbidden},
		{name: "legacy config has no image opt-in", config: `{"version":1,"enabled":true,"personal":true}`, status: http.StatusForbidden},
		{name: "image masking is enabled", config: `{"version":2,"enabled":true,"personal":false,"imageEnabled":true}`, status: http.StatusNoContent},
	} {
		t.Run(test.name, func(t *testing.T) {
			if err := os.WriteFile(config, []byte(test.config), 0600); err != nil {
				t.Fatal(err)
			}
			called = false
			response := httptest.NewRecorder()
			handler.ServeHTTP(response, request)
			if response.Code != test.status {
				t.Fatalf("status = %d, want %d", response.Code, test.status)
			}
			if called != (test.status == http.StatusNoContent) {
				t.Fatalf("scan handler called = %t for status %d", called, test.status)
			}
		})
	}
}
