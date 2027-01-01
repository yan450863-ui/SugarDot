package redact

import (
	"strings"
	"testing"
)

func TestMobileUpgradeChecksPriorRouteAgain(t *testing.T) {
	const name = "Marina Kowalski"
	text := "Ask " + name + " about the release."
	blind := &fakeModel{values: map[string]string{}}
	sees := &fakeModel{values: map[string]string{name: "private_person"}}
	o := Options{Personal: true, Route: "mobile-upgrade", MobileLevel: 1, Model: blind.find}
	if got, _ := Mask(text, o); got != text {
		t.Fatal(got)
	}
	o.MobileLevel, o.Model = 3, sees.find
	if got, _ := Mask(text, o); strings.Contains(got, name) {
		t.Fatal("strict mode kept a previous lightweight result")
	}
}

func TestMobileLevelsAndCounters(t *testing.T) {
	const sample = "验证码：382 917，收件人：欧阳娜娜，地址：北京市海淀区春风路18号3栋506室，账号：user_927，住在上海市长宁路23号，我叫李明。"
	text := sample + strings.Repeat(" ", ruleMemoMin)
	for _, tc := range []struct{ level, want int }{{1, 1}, {2, 4}, {3, 6}} {
		o := Options{Secrets: true, Personal: true, MobileLevel: tc.level, Metrics: &MobileMetrics{}}
		got, n := Mask(text, o)
		if n != tc.want || Restore(got, false) != text {
			t.Fatalf("level %d: %d %q", tc.level, n, got)
		}
		o.Metrics = &MobileMetrics{}
		again, _ := Mask(text, o)
		if got != again || o.Metrics.Hits.Load() != 1 || o.Metrics.Reused.Load() != int64(n) {
			t.Fatalf("unstable level %d: %q", tc.level, again)
		}
	}
	if _, n := Mask(sample, Options{Secrets: true, MobileLevel: 3}); n != 1 {
		t.Fatalf("personal disabled: %d", n)
	}
	if got, n := Mask("订单号：138 0000 9933，姓名：未设置，地址：https://example.org，验证码：123456789", Options{Secrets: true, Personal: true, MobileLevel: 3}); n != 0 {
		t.Fatal(got)
	}
	if got := ImageRanges(sample, nil, 0); len(got) != 6 {
		t.Fatalf("image: %v", got)
	}
}

func TestShapedReuseMetrics(t *testing.T) {
	o := Options{Secrets: true, Shape: true, MobileLevel: 1, Metrics: &MobileMetrics{}}
	const text = "OPENAI_API_KEY=" + shapeKey
	Mask(text, o)
	o.Metrics = &MobileMetrics{}
	masked, n := Mask(text, o)
	if n != 1 || strings.Contains(masked, "{{") || o.Metrics.Tokens.Load() != 1 || o.Metrics.Reused.Load() != 1 || o.Metrics.Lookups.Load() != 0 {
		t.Fatal(masked, n)
	}
}

func TestMobileStandInMetrics(t *testing.T) {
	for kind, value := range map[string]string{"IP": "203.0.113.197", "USERNAME": "mobile-test-usr", "SECRET": "mobile-test-value"} {
		metrics := &MobileMetrics{}
		put := Options{Metrics: metrics}.put()
		first := put(kind, value)
		if first == value || put(kind, value) != first || metrics.Tokens.Load() != 2 || metrics.Reused.Load() != 1 {
			t.Fatalf("unexpected %s replacement counts", kind)
		}
	}
}
