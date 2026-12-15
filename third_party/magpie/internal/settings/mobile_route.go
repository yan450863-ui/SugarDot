package settings

// MobileRoute stores only catalog identifiers. Order and switches are independent.
type MobileRoute struct {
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
				if !r.Auto {
					return out
				}
			}
		}
	}
	return out
}
