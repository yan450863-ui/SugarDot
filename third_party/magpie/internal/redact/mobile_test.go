package redact

import (
	"strings"
	"testing"
)

func TestMobileUpgradeChecksPriorRouteAgain(t *testing.T) {
	const address = "38 Osborne Avenue, Boston"
	text := "Meet me at " + address + "."
	blind := &fakeModel{values: map[string]string{}}
	sees := &fakeModel{values: map[string]string{address: "private_address"}}
	o := Options{Personal: true, Route: "mobile-upgrade", MobileLevel: 1, Model: blind.find}
	if got, _ := Mask(text, o); got != text {
		t.Fatal(got)
	}
	o.MobileLevel, o.Model = 3, sees.find
	if got, _ := Mask(text, o); strings.Contains(got, address) {
		t.Fatal("strict mode kept a previous lightweight result")
	}
}

func TestMobileLevelsAndCounters(t *testing.T) {
	const sample = "验证码：382 917，收件人：欧阳娜娜，地址：北京市海淀区春风路18号3栋506室，账号：user_927，住在上海市长宁路23号，我叫李明。"
	text := sample + strings.Repeat(" ", ruleMemoMin)
	for _, tc := range []struct{ level, want int }{{1, 1}, {2, 3}, {3, 4}} {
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
	if got := ImageRanges(sample, nil, 0); len(got) != 4 {
		t.Fatalf("image: %v", got)
	}
}

func TestMobileKeepsNamesAndOrdinaryNumbers(t *testing.T) {
	const name = "Marina Kowalski"
	const text = "收件人：欧阳娜娜，我叫林小雨，" + name + "。周三下午三点见，2027-01-01，数量：482913，版本 4.2.1，12000元，订单号：4111111111111111，编号：11010519491231002X，3.13800138000，6222021234567890123，01234567"
	model := &fakeModel{values: map[string]string{name: "private_person", "欧阳娜娜": "private_person", "林小雨": "private_person", "周三下午三点": "private_date", "2027-01-01": "account_number", "482913": "account_number", "01234567": "private_phone"}}
	peer := Peer("host:legacy-name")
	legacy := Options{Personal: true, Model: model.find}
	Mask(name, legacy)
	tag, n := peer.Mask(name, legacy)
	if n != 1 || tag == name {
		t.Fatal("missing legacy mapping")
	}
	for level := 1; level <= 3; level++ {
		o := Options{Personal: true, Secrets: true, MobileLevel: level, Model: model.find}
		if got, n := Mask(text, o); n != 0 || got != text {
			t.Fatal(level, got)
		}
		const count = `{"count":13800138000}`
		if got, n := Mask(count, o); n != 0 || got != count {
			t.Fatal(level, got)
		}
		if got, n := peer.Mask(text, o); n != 0 || got != text || peer.Restore(tag) != name {
			t.Fatal(level, got)
		}
	}
	if got := ImageRanges(text, model.find([]string{text})[0], 0); len(got) > 0 {
		t.Fatal(got)
	}
}

func TestMobileProtectsOnlySensitiveValues(t *testing.T) {
	const text = "姓名：陈晨，密码：592718，验证码：482913，身份证：11010519491231002X，地址：北京市朝阳区星河路18号，银行卡：4111111111111111，数量：482913"
	want := []string{"592718", "482913", "11010519491231002X", "北京市朝阳区星河路18号", "4111111111111111"}
	got := ImageRanges(text, nil, 0)
	if len(got) != len(want) {
		t.Fatal(got)
	}
	for i, span := range got {
		if text[span[0]:span[1]] != want[i] {
			t.Fatal(i, text[span[0]:span[1]])
		}
	}
	o := Options{Secrets: true, Personal: true, MobileLevel: 2}
	for i := 0; i < 2; i++ {
		masked, n := Mask(text, o)
		if n != len(want) || !strings.HasPrefix(masked, "姓名：陈晨，密码：") || !strings.HasSuffix(masked, "数量：482913") || Restore(masked, false) != text {
			t.Fatal(masked)
		}
	}
}

func TestMobileRechecksCachedVerificationCodeInContext(t *testing.T) {
	o := Options{Secrets: true, Personal: true, MobileLevel: 2}
	for name, maskText := range map[string]func(string, Options) (string, int){
		"request": Mask, "peer": Peer("host:code-context").Mask,
	} {
		t.Run(name, func(t *testing.T) {
			const code = "验证码：59271845"
			first, n := maskText(code, o)
			if n != 1 || strings.Contains(first, "59271845") {
				t.Fatal(first)
			}
			for _, plain := range []string{"数量：59271845", "59271845件", "59271845"} {
				if got, n := maskText(plain, o); n != 0 || got != plain {
					t.Fatal(got)
				}
			}
			if got, n := maskText(code, o); n != 1 || got != first {
				t.Fatal(got)
			}
		})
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
