package provider

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"os"
	"slices"
	"strings"

	"github.com/yetone/magpie/internal/filelock"
	"github.com/yetone/magpie/internal/steady"
)

type ConcurrencyKey struct {
	Provider string `json:"provider"`
	Key      string `json:"key"`
}

type KeyConcurrencyGroup struct {
	ID    string           `json:"id"`
	Name  string           `json:"name"`
	Limit int              `json:"limit"`
	Keys  []ConcurrencyKey `json:"keys"`
}

type KeyConcurrencyAllocation struct {
	ConcurrencyKey
	Limit int `json:"limit"`
}

func KeyConcurrencyGroups() []KeyConcurrencyGroup {
	groups := slices.Clone(storedFile().KeyConcurrencyGroups)
	for index := range groups {
		groups[index].Keys = slices.Clone(groups[index].Keys)
	}
	return groups
}

func SaveKeyConcurrencyGroup(id, name string, limit int, allocations []KeyConcurrencyAllocation) error {
	name = strings.TrimSpace(name)
	if name == "" || limit < 1 || limit > MaxLimit || len(allocations) == 0 {
		return fmt.Errorf("give the concurrency group a name, a total from 1 to %d and at least one key", MaxLimit)
	}
	f, err := read()
	if err != nil {
		return err
	}
	index := -1
	if id == "" {
		id = Slug(name)
		if id == "" {
			id = "concurrency"
		}
		base := id
		for suffix := 2; f.concurrencyGroupIndex(id) >= 0; suffix++ {
			id = fmt.Sprintf("%s-%d", base, suffix)
		}
	} else if index = f.concurrencyGroupIndex(id); index < 0 {
		return fmt.Errorf("no concurrency group %q", id)
	}
	keys := f.concurrencyKeys()
	group := KeyConcurrencyGroup{ID: id, Name: name, Limit: limit}
	for _, allocation := range allocations {
		ref := allocation.ConcurrencyKey
		p := keys[ref]
		if p == nil {
			return fmt.Errorf("no such key in provider %q", ref.Provider)
		}
		if allocation.Limit < 1 || allocation.Limit > MaxLimit {
			return fmt.Errorf("each grouped key needs a fixed allocation from 1 to %d", MaxLimit)
		}
		if p.AccountConcurrency == nil {
			p.AccountConcurrency = make(map[string]int)
		}
		p.AccountConcurrency[ref.Key] = allocation.Limit
		group.Keys = append(group.Keys, ref)
	}
	if index < 0 {
		f.KeyConcurrencyGroups = append(f.KeyConcurrencyGroups, group)
	} else {
		f.KeyConcurrencyGroups[index] = group
	}
	return store(f)
}

func DeleteKeyConcurrencyGroup(id string) error {
	f, err := read()
	if err != nil {
		return err
	}
	index := f.concurrencyGroupIndex(id)
	if index < 0 {
		return fmt.Errorf("no concurrency group %q", id)
	}
	f.KeyConcurrencyGroups = slices.Delete(f.KeyConcurrencyGroups, index, index+1)
	return store(f)
}

func (f file) concurrencyGroupIndex(id string) int {
	return slices.IndexFunc(f.KeyConcurrencyGroups, func(group KeyConcurrencyGroup) bool { return group.ID == id })
}

func (f file) concurrencyKeys() map[ConcurrencyKey]*Provider {
	keys := make(map[ConcurrencyKey]*Provider)
	for index := range f.Providers {
		p := &f.Providers[index]
		if p.Key != "" {
			keys[ConcurrencyKey{p.ID, KeyID(p.Key)}] = p
		}
		for _, key := range p.Keys {
			if key.Key != "" {
				keys[ConcurrencyKey{p.ID, KeyID(key.Key)}] = p
			}
		}
	}
	return keys
}

func (f file) checkKeyConcurrencyGroups() error {
	if len(f.KeyConcurrencyGroups) == 0 {
		return nil
	}
	keys := f.concurrencyKeys()
	assigned := make(map[ConcurrencyKey]string)
	ids := make(map[string]bool)
	for _, group := range f.KeyConcurrencyGroups {
		if group.ID == "" || ids[group.ID] || strings.TrimSpace(group.Name) == "" || group.Limit < 1 || group.Limit > MaxLimit || len(group.Keys) == 0 {
			return fmt.Errorf("invalid key concurrency group %q", group.Name)
		}
		ids[group.ID] = true
		total := 0
		for _, ref := range group.Keys {
			if name, exists := assigned[ref]; exists {
				return fmt.Errorf("a key can belong to only one concurrency group (%q)", name)
			}
			assigned[ref] = group.Name
			p := keys[ref]
			if p == nil {
				return fmt.Errorf("no such key in provider %q", ref.Provider)
			}
			limit := p.AccountConcurrency[ref.Key]
			if limit < 1 || limit > MaxLimit {
				return fmt.Errorf("each key in %q needs a fixed allocation from 1 to %d", group.Name, MaxLimit)
			}
			total += limit
			if total > group.Limit {
				return fmt.Errorf("the key allocations in %q exceed its total of %d", group.Name, group.Limit)
			}
		}
	}
	return nil
}

func (f *file) pruneKeyConcurrencyGroups() {
	if len(f.KeyConcurrencyGroups) == 0 {
		return
	}
	keys := f.concurrencyKeys()
	for index, group := range f.KeyConcurrencyGroups {
		group.Keys = slices.DeleteFunc(group.Keys, func(ref ConcurrencyKey) bool { return keys[ref] == nil })
		f.KeyConcurrencyGroups[index] = group
	}
	f.KeyConcurrencyGroups = slices.DeleteFunc(f.KeyConcurrencyGroups, func(group KeyConcurrencyGroup) bool { return len(group.Keys) == 0 })
}

func (f *file) moveConcurrencyKey(was, now ConcurrencyKey) {
	for _, group := range f.KeyConcurrencyGroups {
		for index, ref := range group.Keys {
			if ref.Provider == was.Provider && (was.Key == "" || ref.Key == was.Key) {
				group.Keys[index].Provider = now.Provider
				if now.Key != "" {
					group.Keys[index].Key = now.Key
				}
			}
		}
	}
}

func (f file) keepConcurrencyAllocations(p *Provider, was Provider, oldKey, newKey string) {
	for _, group := range f.KeyConcurrencyGroups {
		for _, ref := range group.Keys {
			if ref.Provider != p.ID {
				continue
			}
			key := ref.Key
			if key == oldKey {
				key = newKey
			}
			if p.AccountConcurrency == nil {
				p.AccountConcurrency = make(map[string]int)
			}
			p.AccountConcurrency[key] = was.AccountConcurrency[ref.Key]
		}
	}
}

func (f file) lockConcurrencyWrite(path string) (func(), error) {
	unlock, locked := filelock.Lock(path+".lock", filelock.Wait)
	current, err := steady.ReadFile(path)
	var generation [sha256.Size]byte
	if err == nil {
		generation = sha256.Sum256(current)
	} else if !errors.Is(err, os.ErrNotExist) {
		unlock()
		return nil, err
	}
	if generation != f.generation || !locked {
		latest, _ := parseProviders(current)
		if len(f.KeyConcurrencyGroups) > 0 || len(latest.KeyConcurrencyGroups) > 0 {
			unlock()
			return nil, errors.New("provider settings changed or are being saved; reload and try again")
		}
	}
	return unlock, nil
}
