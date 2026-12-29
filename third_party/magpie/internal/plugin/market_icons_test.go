package plugin

import "testing"

func TestMarketIconNames(t *testing.T) {
	l, err := parseMarket(builtinMarket)
	if err != nil {
		t.Fatal(err)
	}
	for _, x := range l {
		if x.Icon == "" && x.Kind != "middleware" {
			t.Errorf("%s: missing provider icon name", x.Package)
		}
	}
	for k, ic := range otherIcons {
		if ic == "" {
			t.Errorf("%s: missing fallback icon name", k)
		}
	}
}
