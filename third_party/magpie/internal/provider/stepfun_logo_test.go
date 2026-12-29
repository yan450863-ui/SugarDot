package provider

import (
	"strings"
	"testing"
)

func TestStepFunPresetIcons(t *testing.T) {
	for _, p := range Presets() {
		if strings.HasPrefix(p.ID, "stepfun") && p.Icon != "stepfun" {
			t.Errorf("preset %s icon = %q", p.ID, p.Icon)
		}
	}
}
