package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"github.com/yetone/magpie/internal/provider"
	"os"
	"path/filepath"
	"strings"
)

// Only metadata crosses the scan pipe. Resolve the selected source again
// at start, with the same endpoint and protocol as the user saw.
type sourceInfo struct {
	Source, Name, Protocol, Endpoint, Reference string
	key                                         string
}

func hasReferences(items []config) bool {
	for _, s := range items {
		if s.Reference != "" {
			return true
		}
	}
	return false
}
func resolve(c *config, items []sourceInfo) bool {
	if c.Reference == "" {
		return true
	}
	for _, s := range items {
		if s.Reference == c.Reference && s.Endpoint == c.Endpoint && s.Protocol == c.Protocol && c.Key == "" {
			c.Key = s.key
			return true
		}
	}
	return false
}
func scanSources() ([]sourceInfo, []string) {
	result := []sourceInfo{}
	warnings := []string{}
	seen := map[[32]byte]bool{}
	skipped := 0
	add := func(source, ref string, p provider.Provider) {
		if p.Off || p.Hidden || p.NoModels {
			return
		}
		name := strings.TrimSpace(p.Name)
		if name == "" {
			name = p.ID
		}
		key := strings.TrimSpace(p.Key)
		if name == "" || key == "" || strings.EqualFold(key, "PROXY_MANAGED") || strings.HasPrefix(key, "$") || strings.ContainsAny(key, "\r\n") || p.Proxy != "" || len(p.Headers) > 0 {
			skipped++
			return
		}
		protocol, endpoint := "openai", strings.TrimRight(p.Chat, "/")
		if endpoint == "" || p.KeyProtocol == provider.Anthropic {
			protocol, endpoint = "anthropic", strings.TrimRight(p.Anthropic, "/")
			if endpoint != "" && !strings.HasSuffix(endpoint, "/v1") {
				endpoint += "/v1"
			}
		}
		if p.KeyProtocol != "" && !(protocol == "openai" && p.KeyProtocol == provider.Chat || protocol == "anthropic" && p.KeyProtocol == provider.Anthropic) {
			skipped++
			return
		}
		c := config{Protocol: protocol, Endpoint: endpoint, Key: key, Bind: "127.0.0.1"}
		if !c.valid() {
			skipped++
			return
		}
		unique := sha256.Sum256([]byte(protocol + "\x00" + endpoint + "\x00" + key))
		if seen[unique] {
			return
		}
		seen[unique] = true
		id := sha256.Sum256([]byte(strings.Join([]string{source, ref, name, protocol, endpoint}, "\x00")))
		result = append(result, sourceInfo{source, name, protocol, endpoint, hex.EncodeToString(id[:]), key})
	}
	home, err := os.UserHomeDir()
	if err != nil {
		return result, []string{"无法读取本机配置目录"}
	}
	base := os.Getenv("SUGARDOT_SOURCE_CONFIG")
	if !filepath.IsAbs(base) {
		base = filepath.Join(home, ".config")
	}
	folder := os.Getenv("SUGARDOT_PORTABLE_MAGPIE")
	if !filepath.IsAbs(folder) {
		folder = filepath.Join(base, "magpie")
	}
	raw, err := os.ReadFile(filepath.Join(folder, "providers.json"))
	var m struct{ Providers []provider.Provider }
	if err == nil && json.Unmarshal(bytes.TrimPrefix(raw, []byte{239, 187, 191}), &m) == nil {
		for _, p := range m.Providers {
			add("喜鹊", p.ID, p)
		}
	} else if !os.IsNotExist(err) {
		warnings = append(warnings, "喜鹊配置不可读")
	}
	entries, err := provider.ReadCCSwitchProviders()
	if err != nil && !os.IsNotExist(err) {
		warnings = append(warnings, "CC Switch 配置不可读")
	}
	for _, it := range entries {
		if it.Skip != "" || it.Off != "" {
			skipped++
			continue
		}
		add("CC Switch", it.Ref, it.Provider)
	}
	if skipped > 0 {
		warnings = append(warnings, "已略过需原客户端、特殊协议或缺少直连配置的项目")
	}
	return result, warnings
}
