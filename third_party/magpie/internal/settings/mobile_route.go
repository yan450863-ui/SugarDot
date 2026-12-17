package settings

import "sort"

// MobileRoute stores only catalog identifiers. Order and switches are independent.
type MobileRoute struct {
	Strategy     string         `json:"strategy,omitempty"`
	FreeOnly     bool           `json:"freeOnly,omitempty"`
	Order        []string       `json:"order,omitempty"`
	Priority     []string       `json:"priority,omitempty"`
	PreferNative *bool          `json:"preferNative,omitempty"`
	Disabled     bool           `json:"disabled,omitempty"`
	Auto         bool           `json:"auto"`
	Vendors      []MobileVendor `json:"vendors"`
}
type MobileVendor struct {
	ID     string        `json:"id"`
	On     bool          `json:"on"`
	Models []MobileModel `json:"models"`
}
type MobileModel struct {
	ID string `json:"id"`
	On bool   `json:"on"`
}

func (r MobileRoute) Targets() []string {
	if r.Disabled {
		return nil
	}
	var out []string
	for _, v := range r.Vendors {
		if !v.On {
			continue
		}
		for _, m := range v.Models {
			if m.On {
				out = append(out, m.ID)

			}
		}
	}
	rank := map[string]int{}
	for i, id := range r.Priority {
		rank[id] = i + 1
	}
	if len(rank) > 0 {
		sort.SliceStable(out, func(i, j int) bool { a, b := rank[out[i]], rank[out[j]]; return a > 0 && (b == 0 || a < b) })
	}
	if !r.Auto && len(out) > 1 {
		out = out[:1]
	}
	return out
}
