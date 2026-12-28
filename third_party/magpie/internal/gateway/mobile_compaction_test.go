package gateway

import (
	"testing"
	"time"

	"github.com/yetone/magpie/internal/provider"
)

func TestAndroidCompactAutomatic(t *testing.T) {
	p := provider.Provider{ID: "vendor", Key: "fixture", Responses: "https://example.org/v1"}
	if !MobileNativeCompaction(p, "m") || p.CompactsOn("m") {
		t.Fatal("automatic mobile eligibility must be independent of desktop opt-in")
	}
	p.NativeCompaction = true
	p.Chat = "https://example.org/v1"
	if MobileNativeCompaction(p, "m") {
		t.Fatal("mixed protocols")
	}
	p.Chat = ""
	p.MobileModelLimits = map[string]provider.MobileModelLimit{"m": {RequestProtocol: provider.Chat}}
	if MobileNativeCompaction(p, "m") || !MobileNativeCompaction(p, "other") {
		t.Fatal("model protocol override")
	}
	p.Key = ""
	if MobileNativeCompaction(p, "other") {
		t.Fatal("missing key")
	}
}

func TestAndroidCompactBinding(t *testing.T) {
	p := provider.Provider{ID: "vendor", Key: "fixture", Responses: "https://example.org/v1"}
	body := []byte(`{"input":[{"type":"compaction","encrypted_content":"fixture"}]}`)
	cp := checkpointWriter{Who: (candidate{p: p}).who(), Model: "m", Provider: p.ID, At: time.Now(), Endpoint: checkpointKey(p.Base(provider.Responses))}
	if !mobileCheckpointOK(p, "m", body, body, cp, true, false) || mobileCheckpointOK(p, "m", body, body, cp, false, false) ||
		mobileCheckpointOK(p, "m2", body, body, cp, true, false) || mobileCheckpointOK(p, "m", body, nil, cp, true, false) {
		t.Fatal("mobile checkpoint identity mismatch")
	}
	p.Key = "rotated"
	if mobileCheckpointOK(p, "m", body, body, cp, true, false) {
		t.Fatal("checkpoint followed a different key")
	}
	p.Key, p.Responses = "fixture", "https://other.example.org/v1"
	if mobileCheckpointOK(p, "m", body, body, cp, true, false) {
		t.Fatal("checkpoint followed a different endpoint")
	}
}
