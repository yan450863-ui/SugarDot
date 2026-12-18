package main

import (
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/yetone/magpie/internal/usage"
)

func TestAndroidTimelineFeatures(t *testing.T) {
	now := time.Now()
	rows := []usage.Record{{Time: now, Model: "a", Kind: "vision", Input: 20}, {Time: now, Model: "a", Kind: "image", Input: 10}}
	got := usageTimeline(rows, now.Add(time.Hour), time.UTC, "day", func(usage.Record) (float64, bool) { return 1, true })
	if len(got) != 2 || got[0].Feature != "vision" || got[1].Feature != "image" || got[1].USD != 1 {
		t.Fatal(got)
	}
}

func TestAndroidTimeline(t *testing.T) {
	z := time.FixedZone("UTC+8", 28800)
	end := time.Date(2026, 12, 14, 0, 0, 0, 0, z)
	r := usage.Record{Time: end.Add(-time.Minute), Model: "asked", Served: "actual", Wire: "wire", Provider: "demo", Agent: "phone/1", Input: 110, Output: 200, CacheRead: 30, CacheWrite: 10, UpBytes: 100, DownBytes: 2048, TTFT: 500, Millis: 4500, Host: "secret-host", ProviderAccount: "secret-account"}
	failed := r
	failed.Status = 500
	failed.Error = "secret-error"
	failed.Input = 0
	failed.Output = 0
	failed.CacheRead = 0
	failed.CacheWrite = 0
	canceled := failed
	canceled.Status = 499
	canceled.Error = usage.AgentCanceled
	retry := failed
	retry.HandedOn = true
	empty := usage.Record{Time: end.Add(-2 * time.Minute), Model: "actual", Provider: "demo", Agent: "phone/1"}
	next := r
	next.Time = end
	other := r
	other.Time = end.Add(-23 * time.Hour)
	other.Served = ""
	other.Agent = "other"
	other.CacheUnknown = true
	rows := []usage.Record{r, failed, canceled, retry, empty, next, other}
	cost := func(r usage.Record) (float64, bool) { return .25, r.Served != "" }
	pts := usageTimeline(rows, end, z, "hour", cost)
	if len(pts) != 2 {
		t.Fatal(pts)
	}
	p := pts[0]
	if p.Bucket != "23" || p.Model != "actual" || p.Calls != 4 || p.Failed != 1 || p.Canceled != 1 || p.Bytes != 8592 || p.Timed != 1 || p.TTFT != 500 || p.DecodeN != 1 || p.DecodeOut != 200 || p.USD != .25 || p.Unpriced != 0 || *p.Input != 150 || *p.CacheRead != 30 || p.CacheInput != 150 {
		t.Fatalf("%+v", p)
	}
	if pts[1].Model != "wire" || pts[1].Bucket != "01" || pts[1].Unpriced != 1 || pts[1].CacheRead != nil {
		t.Fatalf("%+v", pts[1])
	}
	b, _ := json.Marshal(pts)
	if strings.Contains(string(b), "secret-") || !strings.Contains(string(b), `"model":"actual"`) {
		t.Fatal(string(b))
	}
	if usageTimeline(rows, end, z, "day", cost)[0].Bucket != "2026-12-13" || usageTimeline(rows, end, z, "month", cost)[0].Bucket != "2026-12" {
		t.Fatal("wrong date")
	}
}
func TestAndroidBounds(t *testing.T) {
	for _, query := range []string{"since=-1", "bucket=hour&until=1&since=2", "bucket=hour&until=86401&zone=UTC", "bucket=hour&since=1&until=172800&zone=UTC", "bucket=bad&until=1460", "bucket=month&zone=wrong&until=1400", "bucket=day&zone=UTC"} {
		w := httptest.NewRecorder()
		modelUsage(w, httptest.NewRequest("GET", "/usage?"+query, nil))
		if w.Code != 400 {
			t.Error(query, w.Code)
		}
	}
}
