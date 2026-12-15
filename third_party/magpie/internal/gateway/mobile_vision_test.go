package gateway

import (
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/yetone/magpie/internal/catalog"
	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/settings"
)

func TestAndroidNativeVisionPreference(t *testing.T) {
	s, chat := eyed(t)
	vision := &eyeUp{}
	srv := httptest.NewServer(vision)
	t.Cleanup(srv.Close)
	if err := provider.Save(provider.Provider{ID: "other", Name: "Other", Chat: srv.URL + "/v1", Key: "key", Models: []string{"bigeye"}}); err != nil {
		t.Fatal(err)
	}
	if err := catalog.SaveLive("other", srv.URL+"/v1", []catalog.Model{{ID: "bigeye", Images: true, ImageInput: imageInputBool(true)}}); err != nil {
		t.Fatal(err)
	}
	for i, native := range []bool{true, false, true} {
		st := settings.Load()
		st.MobileRoutes = map[string]settings.MobileRoute{"vision": {PreferNative: &native, Vendors: []settings.MobileVendor{{ID: "other", On: true, Models: []settings.MobileModel{{ID: "other/bigeye", On: true}}}}}}
		if err := settings.Save(st); err != nil {
			t.Fatal(err)
		}
		code, body := postAs(t, s, "", `{"model":"probe/eye","messages":[{"role":"user","content":[{"type":"image_url","image_url":{"url":"data:image/png;base64,aGVsbG8="}}]}]}`)
		if code != 200 {
			t.Fatalf("%d %s", code, body)
		}
		got := chat.sent("eye")
		if len(got) != i+1 || strings.Contains(got[i], "aGVsbG8=") != native || strings.Contains(got[i], "other/bigeye describes it") == native {
			t.Fatalf("native=%t requests=%v", native, got)
		}
	}
	if got := vision.sent("bigeye"); len(got) != 1 || !strings.Contains(got[0], "aGVsbG8=") {
		t.Fatalf("describer requests=%v", got)
	}
}
