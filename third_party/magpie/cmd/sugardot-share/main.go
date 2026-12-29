// Standalone LAN service. No agent setup, proxy installation or management routes.
package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"github.com/yetone/magpie/internal/access"
	"github.com/yetone/magpie/internal/settings"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

type defaults struct {
	Context int
	Effort  string
}
type config struct {
	Operation, Reference          string
	Defaults                      map[string]defaults
	Sources                       []config
	Alias                         string
	routes                        map[string]route
	Bind, Endpoint, Key, Protocol string
	Models                        []string
}

var modelID = regexp.MustCompile("^[a-zA-Z0-9_.:/-]{1,192}$")
var pathRE = regexp.MustCompile("^/([a-zA-Z0-9_-]+/)*v1/?$")
var client = &http.Client{Transport: &http.Transport{Proxy: nil, ResponseHeaderTimeout: 90 * time.Second, IdleConnTimeout: 30 * time.Second}, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

func (c config) valid() bool {
	u, e := url.Parse(c.Endpoint)
	ip, err := netip.ParseAddr(c.Bind)
	if e != nil || err != nil || !ip.Is4() || !(ip.IsPrivate() || ip.IsLoopback()) || u.User != nil || u.ForceQuery || u.RawQuery != "" || strings.Contains(c.Endpoint, "#") || !pathRE.MatchString(u.EscapedPath()) {
		return false
	}
	switch c.Protocol {
	case "", "local":
		return u.Scheme == "http" && u.Hostname() == "127.0.0.1" && u.Port() != ""
	case "openai", "anthropic":
		return u.Scheme == "https" && u.Hostname() != "" && c.Key != ""
	default:
		return false
	}
}
func (c config) call(ctx context.Context, path string, body io.Reader) (*http.Response, error) {
	method := "GET"
	if body != nil {
		method = "POST"
	}
	r, e := http.NewRequestWithContext(ctx, method, strings.TrimSuffix(c.Endpoint, "/")+path, body)
	if e != nil {
		return nil, e
	}
	if c.Protocol == "anthropic" {
		r.Header.Set("x-api-key", c.Key)
		r.Header.Set("anthropic-version", "2023-06-01")
	} else if c.Key != "" {
		r.Header.Set("Authorization", "Bearer "+c.Key)
	}
	if body != nil {
		r.Header.Set("Content-Type", "application/json")
	}
	return client.Do(r)
}
func (c config) discover() ([]string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 7*time.Second)
	defer cancel()
	path := "/models"
	if c.Protocol == "anthropic" {
		path += "?limit=1000"
	}
	r, e := c.call(ctx, path, nil)
	if e != nil {
		return nil, e
	}
	defer r.Body.Close()
	var list struct{ Data []struct{ ID string } }
	if r.StatusCode != 200 || json.NewDecoder(io.LimitReader(r.Body, 4<<20)).Decode(&list) != nil {
		return nil, errors.New("catalog")
	}
	ids := []string{}
	seen := map[string]bool{}
	for _, m := range list.Data {
		if modelID.MatchString(m.ID) && !seen[m.ID] {
			ids = append(ids, m.ID)
			seen[m.ID] = true
		}
	}
	if len(ids) == 0 {
		return nil, errors.New("empty")
	}
	return ids, nil
}
func run() error {
	in := bufio.NewReaderSize(os.Stdin, 1<<20)
	line, err := in.ReadSlice('\n')
	var c config
	if err != nil || json.Unmarshal(bytes.TrimPrefix(line, []byte{239, 187, 191}), &c) != nil {
		return errors.New("configuration")
	}
	out := json.NewEncoder(os.Stdout)
	if c.Operation == "scan" || c.Reference != "" || hasReferences(c.Sources) {
		dir := os.Getenv("XDG_CONFIG_HOME")
		if !filepath.IsAbs(dir) || settings.Dir() != filepath.Join(dir, "magpie") || filepath.Base(dir) != "SugarDotModelShare" {
			return errors.New("isolated profile required")
		}
		found, warnings := scanSources()
		if c.Operation == "scan" {
			return out.Encode(map[string]any{"Items": found, "Warnings": warnings})
		}
		if !resolve(&c, found) {
			return errors.New("source changed")
		}
		for i := range c.Sources {
			if !resolve(&c.Sources[i], found) {
				return errors.New("source changed")
			}
		}
	}
	if c.Operation != "" {
		return errors.New("unknown operation")
	}
	if len(c.Sources) == 0 && len(c.Models) == 0 {
		if !c.valid() {
			return errors.New("configuration")
		}
		ids, err := c.discover()
		if err != nil {
			return err
		}
		return out.Encode(map[string]any{"models": ids})
	}
	if err := c.prepare(); err != nil {
		return err
	}
	dir := os.Getenv("XDG_CONFIG_HOME")
	if !filepath.IsAbs(dir) || settings.Dir() != filepath.Join(dir, "magpie") || filepath.Base(dir) != "SugarDotModelShare" {
		return errors.New("isolated profile required")
	}
	ln, err := net.Listen("tcp4", net.JoinHostPort(c.Bind, "0"))
	if err != nil {
		return err
	}
	defer ln.Close()
	if err = access.ConfigureLAN(true, true); err != nil {
		return err
	}
	defer access.ConfigureLAN(false, false)
	secret := access.LANSecret()
	if secret == "" {
		return errors.New("key unavailable")
	}
	srv := http.Server{Handler: c.handler(secret), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 45 * time.Second, WriteTimeout: 16 * time.Minute, IdleTimeout: 45 * time.Second, MaxHeaderBytes: 32 << 10}
	if err = out.Encode(map[string]string{"url": "http://" + ln.Addr().String() + "/v1", "key": secret}); err != nil {
		return err
	}
	go func() { in.ReadByte(); srv.Close() }()
	err = srv.Serve(ln)
	if errors.Is(err, http.ErrServerClosed) {
		return nil
	}
	return err
}
func main() {
	if run() != nil {
		os.Exit(1)
	}
}
