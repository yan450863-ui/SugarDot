package main

import (
	"encoding/json"
	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/settings"
	"net/http/httptest"
	"slices"
	"strconv"
	"strings"
	"testing"
)

func TestMobileRoutePriority(t *testing.T) {
	plan := settings.MobileRoute{Auto: true, Vendors: []settings.MobileVendor{
		{ID: "a", On: true, Models: []settings.MobileModel{{ID: "a/2", On: true}, {ID: "a/1", On: false}}},
		{ID: "b", On: true, Models: []settings.MobileModel{{ID: "b/1", On: true}}},
	}}
	refs := []string{"b/1", "a/1", "a/2", "a/3"}
	native := false
	plan.PreferNative = &native
	plan.Disabled = true
	plan = gateway.MobilePlan(plan, refs)
	if plan.PreferNative == nil || *plan.PreferNative {
		t.Fatal("lost dedicated vision preference")
	}
	if len(plan.Targets()) != 0 {
		t.Fatal("disabled route returned targets")
	}
	plan.Disabled = false
	if got := gateway.MobilePlan(plan, refs).Targets(); !slices.Equal(got, []string{"a/2", "a/3", "b/1"}) {
		t.Fatal(got)
	}
	plan.Auto = false
	if got := gateway.MobilePlan(plan, refs).Targets(); !slices.Equal(got, []string{"a/2"}) {
		t.Fatal(got)
	}
	if got := gateway.MobilePlan(plan, refs[:2]).Targets(); len(got) != 0 {
		t.Fatal(got)
	}
	plan.Auto = true
	for i := range plan.Vendors {
		plan.Vendors[i].On = false
	}
	if got := gateway.MobilePlan(plan, refs).Targets(); len(got) != 0 {
		t.Fatal(got)
	}
}

func TestMobileRouteSave(t *testing.T) {
	useFixtureStore(t)
	checkNativeCatalog(t)
	body := `{"kind":"image","plan":{"auto":false,"vendors":[{"id":"fixture","on":true,"models":[{"id":"fixture/picture","on":true}]}]}}`
	w := httptest.NewRecorder()
	saveFunction(w, httptest.NewRequest("POST", "/android/function", strings.NewReader(body)))
	if w.Code != 200 || gateway.Drawer() != "fixture/picture" || settings.Load().MobileRoutes["image"].Auto {
		t.Fatalf("save %d: %s", w.Code, w.Body.String())
	}
}

func TestMobileVideoRouteToggle(t *testing.T) {
	useFixtureStore(t)
	checkNativeCatalog(t)
	for _, disabled := range []bool{false, true, false} {
		body := `{"kind":"video","plan":{"disabled":` + strconv.FormatBool(disabled) + `,"auto":false,"vendors":[{"id":"fixture","on":true,"models":[{"id":"fixture/clip","on":true}]}]}}`
		w := httptest.NewRecorder()
		saveFunction(w, httptest.NewRequest("POST", "/android/function", strings.NewReader(body)))
		want := "fixture/clip"
		if disabled {
			want = ""
		}
		st := settings.Load()
		if w.Code != 200 || st.MobileRoutes["video"].Disabled != disabled || st.VideoGen != want || gateway.MobileVideomaker() != want {
			t.Fatalf("disabled=%t status=%d model=%q route=%q", disabled, w.Code, st.VideoGen, gateway.MobileVideomaker())
		}
	}
}

func TestMobileVisionReadinessInSettings(t *testing.T) {
	useFixtureStore(t)
	if err := provider.Save(provider.Provider{ID: "relay", Name: "Relay", Chat: "http://127.0.0.1:1/v1", Key: "fixture", Models: []string{"gpt-6.3-astra", "text"}}); err != nil {
		t.Fatal(err)
	}
	for _, disabled := range []bool{false, true, false} {
		body := `{"kind":"vision","plan":{"disabled":` + strconv.FormatBool(disabled) + `,"preferNative":true,"auto":false,"vendors":[{"id":"relay","on":true,"models":[{"id":"relay/gpt-6.3-astra","on":true}]}]}}`
		w := httptest.NewRecorder()
		saveFunction(w, httptest.NewRequest("POST", "/android/function", strings.NewReader(body)))
		var snapshot struct {
			VisionReady *bool        `json:"visionReady"`
			Entries     []modelEntry `json:"entries"`
		}
		if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &snapshot) != nil || snapshot.VisionReady == nil || *snapshot.VisionReady == disabled {
			t.Fatalf("disabled=%v: %d %s", disabled, w.Code, w.Body)
		}
		if len(snapshot.Entries) != 2 {
			t.Fatal(snapshot.Entries)
		}
		for _, e := range snapshot.Entries {
			if e.Images != (e.Model == "gpt-6.3-astra") {
				t.Fatalf("route changed native capabilities: %+v", e)
			}
		}
	}
}
