package provider

import (
	"errors"
	"slices"
	"strings"
)

// MobileKeyDraft uses fingerprints for saved credentials. Only new rows carry a secret.
type MobileKeyDraft struct {
	Original []string       `json:"original"`
	Rows     []MobileKeyRow `json:"rows"`
}

type MobileKeyRow struct {
	Ref      string   `json:"ref"`
	Secret   string   `json:"secret"`
	Name     string   `json:"name"`
	Protocol Protocol `json:"protocol"`
	On       bool     `json:"on"`
}

// ApplyMobileKeys edits only the local provider copy used for listing, probing or saving.
func (p *Provider) ApplyMobileKeys(d MobileKeyDraft) error {
	if p.Account != nil || p.IsPlugin() {
		return errors.New("not a key provider")
	}
	old := p.Keys
	if p.Key != "" {
		old = append([]KeyAccount{p.first()}, old...)
	}
	byRef := make(map[string]KeyAccount, len(old))
	refs := make([]string, 0, len(old))
	for _, k := range old {
		ref := KeyID(k.Key)
		refs = append(refs, ref)
		byRef[ref] = k
	}
	if !slices.Equal(refs, d.Original) || len(byRef) != len(old) {
		return errors.New("key list changed")
	}
	seen := make(map[string]bool)
	keys := make([]KeyAccount, 0, len(d.Rows))
	for _, row := range d.Rows {
		k, found := byRef[row.Ref]
		if row.Ref == "" {
			k.Key = strings.TrimSpace(row.Secret)
		} else if !found || row.Secret != "" {
			return errors.New("unknown key reference")
		}
		if k.Key == "" || seen[k.Key] || keyProtocolOK(row.Protocol) != nil {
			return errors.New("invalid key row")
		}
		seen[k.Key] = true
		k.Name, k.Protocol, k.Off = strings.TrimSpace(row.Name), row.Protocol, !row.On
		keys = append(keys, k)
	}
	first := slices.IndexFunc(keys, func(k KeyAccount) bool { return !k.Off })
	if first < 0 {
		if len(old) == 0 && len(keys) == 0 {
			return nil
		}
		return errors.New("one enabled key required")
	}
	p.setFirst(keys[first])
	p.Keys = slices.Delete(keys, first, first+1)
	return nil
}
