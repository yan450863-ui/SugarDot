package main

import (
	"archive/zip"
	"bytes"
	"encoding/json"
	"io"
	"io/fs"
	"path"
	"path/filepath"
	"strings"
)

const (
	maxLocalZip    = 8 << 20
	maxLocalBytes  = 32 << 20
	maxLocalManage = 256 << 10
)

// Only these fields reach the installed manifest. In particular, a desktop
// page or a package manager script never becomes an Android entry point.
type requestManifest struct {
	Name    string `json:"name"`
	Version string `json:"version"`
	Type    string `json:"type,omitempty"`
	Magpie  struct {
		Hooks                                           string          `json:"hooks,omitempty"`
		Middleware                                      string          `json:"middleware,omitempty"`
		Gateway                                         string          `json:"gateway,omitempty"`
		Options                                         map[string]any  `json:"options,omitempty"`
		Agent, Provider, Providers, PrivacyModels, Main json.RawMessage `json:",omitempty"`
	} `json:"magpie"`
	Main, Exports, Provider, Providers, Pi, Module json.RawMessage `json:",omitempty"`
}

func parseRequestManifest(data []byte) (requestManifest, string) {
	var m requestManifest
	if len(data) > maxLocalManage || json.Unmarshal(data, &m) != nil ||
		len(m.Name) > 214 || !npmPackageName.MatchString(m.Name) ||
		strings.TrimSpace(m.Version) == "" || len(m.Version) > 128 {
		return m, "invalid_manifest"
	}
	g := &m.Magpie
	if _, reserved := mobilePluginByPackage(m.Name); reserved ||
		m.Main != nil || m.Exports != nil || m.Provider != nil || m.Providers != nil || m.Pi != nil || m.Module != nil ||
		g.Agent != nil || g.Provider != nil || g.Providers != nil || g.PrivacyModels != nil || g.Main != nil {
		return m, "unsupported_plugin"
	}
	if g.Middleware == "" {
		g.Middleware = g.Gateway
	}
	g.Gateway = "" // middleware wins when both aliases are present, as in plugin.Middleware
	if g.Hooks == "" && g.Middleware == "" {
		return m, "unsupported_plugin"
	}
	for _, entry := range []*string{&g.Hooks, &g.Middleware} {
		if *entry == "" {
			continue
		}
		*entry = strings.TrimPrefix(*entry, "./")
		if !safeArchivePath(*entry) || strings.TrimSpace(*entry) != *entry {
			return m, "unsafe_path"
		}
		ext := path.Ext(*entry)
		if ext != ".js" && ext != ".mjs" && !(entry == &g.Hooks && (ext == ".ts" || ext == ".mts" || ext == ".cjs")) {
			return m, "unsupported_plugin"
		}
	}
	if g.Options == nil {
		g.Options = map[string]any{}
	}
	return m, ""
}

func safeArchivePath(name string) bool {
	if name == "." || !fs.ValidPath(name) || strings.ContainsAny(name, "\\:\x00") {
		return false
	}
	_, err := filepath.Localize(name)
	return err == nil
}

// Inspect and install run the same bounded static pass. No package manager,
// JS compiler or host is involved, even for a previously enabled package.
func inspectRequestZIP(body io.Reader) (requestManifest, map[string][]byte, string) {
	var m requestManifest
	data, err := io.ReadAll(io.LimitReader(body, maxLocalZip+1))
	if len(data) > maxLocalZip {
		return m, nil, "too_large"
	}
	if err != nil {
		return m, nil, "invalid_zip"
	}
	z, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
	if err != nil {
		return m, nil, "invalid_zip"
	}
	if len(z.File) > 512 {
		return m, nil, "too_large"
	}
	prefix := ""
	found := false
	for _, f := range z.File {
		name := strings.TrimSuffix(f.Name, "/")
		if !safeArchivePath(name) || (!f.Mode().IsRegular() && !f.Mode().IsDir()) {
			return m, nil, "unsafe_path"
		}
		if !f.Mode().IsDir() && path.Base(name) == "package.json" {
			if found || strings.Count(name, "/") > 1 {
				return m, nil, "invalid_manifest"
			}
			prefix = strings.TrimSuffix(name, "package.json")
			found = true
		}
	}
	if !found {
		return m, nil, "invalid_manifest"
	}
	files := make(map[string][]byte)
	seen := map[string]bool{}
	left := maxLocalBytes
	for _, f := range z.File {
		if !strings.HasPrefix(f.Name, prefix) {
			return m, nil, "unsafe_path"
		}
		if f.Mode().IsDir() {
			continue
		}
		name := strings.TrimPrefix(f.Name, prefix)
		key := strings.ToLower(name)
		if seen[key] {
			return m, nil, "unsafe_path"
		}
		seen[key] = true
		switch key {
		case "index.ts", "index.tsx", "index.js", "index.mjs", "index.cjs":
			return m, nil, "unsupported_plugin"
		}
		if f.UncompressedSize64 > uint64(left) {
			return m, nil, "too_large"
		}
		r, err := f.Open()
		if err != nil {
			return m, nil, "invalid_zip"
		}
		b, err := io.ReadAll(io.LimitReader(r, int64(left)+1))
		r.Close()
		if err != nil {
			return m, nil, "invalid_zip"
		}
		left -= len(b)
		if left < 0 {
			return m, nil, "too_large"
		}
		files[name] = b
	}
	m, code := parseRequestManifest(files["package.json"])
	if code != "" {
		return m, nil, code
	}
	for _, entry := range []string{m.Magpie.Hooks, m.Magpie.Middleware} {
		if entry != "" && len(files[entry]) == 0 {
			return m, nil, "invalid_manifest"
		}
	}
	files["package.json"], err = json.Marshal(m)
	if err != nil || len(files["package.json"]) > maxLocalManage {
		return m, nil, "invalid_manifest"
	}
	return m, files, ""
}
