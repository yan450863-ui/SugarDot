package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"

	"github.com/yetone/magpie/internal/redact"
)

func TestImageSpans(t *testing.T) {
	if imageSpans(nil, [][]redact.Found{nil}, 0.8) != nil || imageSpans([]string{"line"}, nil, 0.8) != nil {
		t.Fatal("accepted mismatched OCR and model lines")
	}
	hits := [][]redact.Found{nil, {
		{Start: 0, End: 6, Label: "private_address", Score: 0.3},
		{Start: 7, End: 20, Label: "private_address", Score: 0.8},
		{Start: 22, End: 36, Label: "private_address", Score: 0.95},
	}}
	data, err := json.Marshal(imageSpans([]string{"", "London 15 South Road, 22 North Drive"}, hits, 0.8))
	if err != nil || string(data) != "[[],[[7,20],[22,36]]]" {
		t.Fatalf("unexpected image spans %s: %v", data, err)
	}
}

func TestImageRulesSupplementModel(t *testing.T) {
	const prefix = "📞电话："
	const number = "138-0013-8000"
	texts := []string{prefix + number, "订单号是 " + number, "联系 138 0013 8000"}
	hits := [][]redact.Found{{{Start: len(prefix), End: len(prefix) + 3, Score: 1}}, {{Start: len("订单号是 "), End: len(texts[1]), Label: "private_phone", Score: 1}}, nil}
	got := imageSpans(texts, hits, 0.9)
	if len(got[0]) != 1 || got[0][0] != [2]int{len(prefix), len(texts[0])} || len(got[1]) != 0 || len(got[2]) != 1 || got[2][0] != [2]int{len("联系 "), len(texts[2])} {
		t.Fatalf("incomplete or overlapping rule ranges: %v", got)
	}
}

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
