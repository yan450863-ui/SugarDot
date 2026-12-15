package main

import (
	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/settings"
	"net/http/httptest"
	"slices"
	"strings"
	"testing"
)

func TestMobileRoutePriority(t *testing.T) {
	plan := settings.MobileRoute{Auto: true, Vendors: []settings.MobileVendor{
		{ID: "a", On: true, Models: []settings.MobileModel{{ID: "a/2", On: true}, {ID: "a/1", On: false}}},
		{ID: "b", On: true, Models: []settings.MobileModel{{ID: "b/1", On: true}}},
	}}
	refs := []string{"b/1", "a/1", "a/2", "a/3"}
	plan.Disabled = true
	plan = gateway.MobilePlan(plan, refs)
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
