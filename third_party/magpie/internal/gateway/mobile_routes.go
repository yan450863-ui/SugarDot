package gateway

import (
	"github.com/yetone/magpie/internal/catalog"
	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/settings"
	"strings"
)

// MobileModels reads the local catalog only. Use the same capability checks as the desktop pickers.
func MobileModels(kind string) []string {
	var refs []string
	switch kind {
	case "vision":
		for _, e := range provider.NewestFirst(provider.Served()) {
			if e.Images && (e.ImageInput == nil || *e.ImageInput) && (e.Group != "" || e.Provider.Ready()) {
				refs = append(refs, e.ID)
			}
		}
	case "search":
		for _, c := range Searchers() {
			if c.Service {
				refs = append(refs, c.Provider.ID)
				continue
			}
			if c.Search {
				refs = append(refs, c.Provider.ID+"/"+codexSearchModel)
			}
			for _, m := range c.Models {
				refs = append(refs, c.Provider.ID+"/"+m.ID)
			}
		}
	case "image", "video":
		st := settings.Shared()
		for _, p := range provider.All() {
			if !p.On() || p.DecideOnly() {
				continue
			}
			if kind == "image" {
				for _, m := range catalog.NewestFirst(Drawers(p)) {
					ref := p.ID + "/" + m.ID
					if !p.DrawerHidden(m.ID) || ListedDrawer(st.ImageGen) == ref {
						refs = append(refs, ref)
					}
				}
			} else {
				for _, m := range catalog.NewestFirst(Videomakers(p)) {
					ref := p.ID + "/" + m.ID
					if !p.VideomakerHidden(m.ID) || st.VideoGen == ref {
						refs = append(refs, ref)
					}
				}
			}
		}
	}
	return refs
}

// Reconcile against today's catalog. Never mutate slices held in shared Settings.
func MobilePlan(saved settings.MobileRoute, refs []string) settings.MobileRoute {
	disabled := saved.Disabled
	saved.Disabled = false
	enableNew := saved.Strategy == "" && saved.Auto && (len(saved.Vendors) == 0 || len(saved.Targets()) > 0)
	available := map[string]string{}
	for _, ref := range refs {
		id, _, _ := strings.Cut(ref, "/")
		available[ref] = id
	}
	out := settings.MobileRoute{Strategy: saved.Strategy, FreeOnly: saved.FreeOnly, Order: saved.Order, Priority: saved.Priority, PreferNative: saved.PreferNative, Auto: saved.Auto, Vendors: []settings.MobileVendor{}}
	pos := map[string]int{}
	for _, v := range saved.Vendors {
		if _, seen := pos[v.ID]; seen || v.ID == "" {
			continue
		}
		pos[v.ID] = len(out.Vendors)
		row := settings.MobileVendor{ID: v.ID, On: v.On}
		for _, m := range v.Models {
			if available[m.ID] == v.ID {
				row.Models = append(row.Models, m)
				delete(available, m.ID)
			}
		}
		out.Vendors = append(out.Vendors, row)
	}
	for _, ref := range refs {
		id, ok := available[ref]
		if !ok {
			continue
		}
		delete(available, ref)
		i, seen := pos[id]
		if !seen {
			i = len(out.Vendors)
			pos[id] = i
			out.Vendors = append(out.Vendors, settings.MobileVendor{ID: id, On: enableNew})
		}
		v := &out.Vendors[i]
		v.Models = append(v.Models, settings.MobileModel{ID: ref, On: enableNew})
	}
	rows := out.Vendors[:0]
	for _, v := range out.Vendors {
		if len(v.Models) > 0 {
			rows = append(rows, v)
		}
	}
	out.Vendors = rows
	if !saved.Auto {
		before, after := saved.Targets(), out.Targets()
		if len(before) > 0 && (len(after) == 0 || after[0] != before[0]) {
			for i := range out.Vendors {
				out.Vendors[i].On = false
			}
		}
	}
	out.Disabled = disabled
	return out
}

func mobileTargets(kind string) ([]string, bool) {
	plan, ok := settings.Shared().MobileRoutes[kind]
	if !ok {
		return nil, false
	}
	refs := MobilePlan(plan, MobileModels(kind)).Targets()
	if kind == "vision" && plan.FreeOnly {
		allowed := map[string]bool{}
		st := settings.Shared()
		for _, e := range provider.Served() {
			if e.Group == "" && e.Provider != nil && e.Images {
				allowed[e.ID] = e.Provider.PricedFree(st, e.Model)
			}
		}
		filtered := refs[:0]
		for _, id := range refs {
			if allowed[id] {
				filtered = append(filtered, id)
			}
		}
		refs = filtered
	}
	return refs, true
}
func mobileFirst(kind string) (string, bool) {
	refs, ok := mobileTargets(kind)
	if len(refs) == 0 {
		return "", ok
	}
	return refs[0], true
}
