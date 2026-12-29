package main

import (
	"errors"
	"regexp"
	"sync"
)

type route struct {
	provider config
	id       string
}

var aliasPattern = regexp.MustCompile("^[A-Za-z0-9_-]{1,48}$")

func (c *config) prepare() error {
	for _, d := range c.Defaults {
		if (d.Context != 0 && (d.Context < 1024 || d.Context > 10000000)) || (d.Effort != "" && d.Effort != "low" && d.Effort != "medium" && d.Effort != "high") {
			return errors.New("invalid model defaults")
		}
	}
	sources := c.Sources
	multi := len(sources) > 0
	if !multi {
		sources = []config{*c}
	}
	if len(sources) > 128 {
		return errors.New("too many sources")
	}
	c.Models = nil
	c.routes = map[string]route{}
	seen := map[string]bool{}
	for i := range sources {
		s := &sources[i]
		s.Bind = c.Bind
		if !s.valid() || len(s.Models) == 0 || len(s.Sources) != 0 || multi && (!aliasPattern.MatchString(s.Alias) || seen[s.Alias]) {
			return errors.New("invalid source")
		}
		seen[s.Alias] = true
	}
	catalogs := make([]map[string]bool, len(sources))
	var wg sync.WaitGroup
	slots := make(chan struct{}, 6)
	for i, s := range sources {
		slots <- struct{}{}
		wg.Add(1)
		go func() {
			defer wg.Done()
			defer func() { <-slots }()
			ids, err := s.discover()
			if err != nil {
				return
			}
			known := map[string]bool{}
			for _, id := range ids {
				known[id] = true
			}
			catalogs[i] = known
		}()
	}
	wg.Wait()
	for i, s := range sources {
		for _, id := range s.Models {
			if !catalogs[i][id] {
				return errors.New("unavailable: " + s.Alias)
			}
			public := id
			if multi {
				public = s.Alias + "/" + id
			}
			if _, ok := c.routes[public]; ok {
				continue
			}
			c.Models = append(c.Models, public)
			c.routes[public] = route{s, id}
		}
	}
	return nil
}
