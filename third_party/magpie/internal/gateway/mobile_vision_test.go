package gateway

import (
	"net/http"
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

func TestAndroidTextOnlyUsesSelectedVisionEvenWhenNativePreferred(t *testing.T) {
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
	native := true
	st := settings.Load()
	st.MobileRoutes = map[string]settings.MobileRoute{"vision": {PreferNative: &native, Vendors: []settings.MobileVendor{{ID: "other", On: true, Models: []settings.MobileModel{{ID: "other/bigeye", On: true}}}}}}
	if err := settings.Save(st); err != nil {
		t.Fatal(err)
	}
	const request = `{"model":"probe/text","messages":[{"role":"user","content":[{"type":"text","text":"read this"},{"type":"image_url","image_url":{"url":"data:image/png;base64,aGVsbG8="}}]}]}`
	code, body := postAs(t, s, "", request)
	if code != 200 {
		t.Fatalf("%d %s", code, body)
	}
	if got := vision.sent("bigeye"); len(got) != 1 || !strings.Contains(got[0], "aGVsbG8=") {
		t.Fatalf("describer: %v", got)
	}
	if got := chat.sent("text"); len(got) != 1 || strings.Contains(got[0], "aGVsbG8=") || !strings.Contains(got[0], "HELLO") || !strings.Contains(got[0], "read this") {
		t.Fatalf("main: %v", got)
	}
	if len(chat.sent("eye")) != 0 {
		t.Fatal("ignored chosen route")
	}
	st.MobileRoutes["vision"] = settings.MobileRoute{Disabled: true}
	if err := settings.Save(st); err != nil {
		t.Fatal(err)
	}
	if code, _ := postAs(t, s, "", request); code != 400 || len(vision.sent("bigeye")) != 1 || len(chat.sent("text")) != 1 {
		t.Fatalf("disabled: %d", code)
	}
}

func TestMobileVisionDirectAdapter(t *testing.T) {
	s, up := eyed(t)
	send := func(payload string, want int) {
		t.Helper()
		rec := httptest.NewRecorder()
		s.MobileVision(rec, httptest.NewRequest(http.MethodPost, "/android/vision", strings.NewReader(payload)))
		if rec.Code != want || want == 200 && !strings.Contains(rec.Body.String(), "HELLO") {
			t.Fatalf("%d %s", rec.Code, rec.Body)
		}
	}
	const image = `{"mediaType":"image/jpeg","data":"aGVsbG8="}`
	send(`{"mediaType":"image/jpeg","data":"https://example.org"}`, 400)
	send(`{"mediaType":"text/plain","data":"aGVsbG8="}`, 415)
	send(image, 200)
	send(image, 200)
	noVision(t)
	send(image, 409)
	if len(up.sent("eye")) != 1 || len(up.sent("text")) != 0 {
		t.Fatal("incorrect direct routing or cache reuse")
	}
}
