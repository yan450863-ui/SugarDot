package provider

import (
	"testing"

	"github.com/yetone/magpie/internal/catalog"
	"github.com/yetone/magpie/internal/settings"
)

func TestMobileVisionDefaultsAndOverrides(t *testing.T) {
	for _, id := range []string{"gpt-6.3-astra", "relay/openai/GPT-6.3-Astra", "openai/gpt-5.1"} {
		m := catalog.Model{ID: id}
		p := Provider{ID: "relay"}
		check := func(want bool, explicit bool) {
			t.Helper()
			got, declared := imagesIn(&p, m, settings.Settings{})
			if got != want || (declared != nil) != explicit || (declared != nil && *declared != want) {
				t.Fatalf("%s image input %v, declared %v", id, got, declared)
			}
		}
		check(true, false)
		m.ImageInput = new(bool)
		check(false, true)
		yes := true
		p.MobileModelLimits = map[string]MobileModelLimit{id: {Images: &yes}}
		check(true, true)
		m.ImageInput = nil
		p.MobileModelLimits[id] = MobileModelLimit{Images: new(bool)}
		check(false, true)
		p.MobileModelLimits[id] = MobileModelLimit{DetectedImages: new(bool)}
		check(false, true)
	}
	for _, id := range []string{"gpt-6/unknown", "gpt-60", "gpt-image-2", "custom-text"} {
		if gptImageDefault(id) {
			t.Fatal(id)
		}
	}
}
