package main

import (
	"encoding/base64"
	"io"
	"net/http"
	"os"
	"strings"

	"github.com/yetone/magpie/internal/provider"
)

// Reuse Magpie's guarded fetcher, content validation and content-addressed cache.
// The management socket serves image data, never arbitrary local file paths.
func mobileProviderIcon(w http.ResponseWriter, r *http.Request) {
	var in struct{ URL, Name, Data, IconURL string }
	if !decodeInputSize(w, r, &in, 2<<20) {
		return
	}
	var icon string
	var err error
	if in.Data != "" {
		var data []byte
		data, err = base64.StdEncoding.DecodeString(in.Data)
		if err == nil {
			icon, err = provider.StoreIcon(data)
		}
	} else if in.IconURL != "" {
		var failed string
		icon, failed, err = provider.IconFromURL(r.Context(), in.IconURL, in.Name, in.URL)
		if failed != "" {
			http.Error(w, "icon unavailable", http.StatusBadRequest)
			return
		}
	} else {
		icon, err = provider.FaviconFor(r.Context(), in.URL, in.Name)
	}
	if err != nil {
		http.Error(w, "icon unavailable", http.StatusBadRequest)
		return
	}
	writeJSON(w, map[string]string{"icon": icon, "iconData": mobileIconData(icon)})
}

func mobileIconData(icon string) string {
	name, ok := strings.CutPrefix(icon, "file:")
	if !ok {
		return ""
	}
	path, kind := provider.IconServed(name)
	if path == "" {
		return ""
	}
	f, err := os.Open(path)
	if err != nil {
		return ""
	}
	defer f.Close()
	data, err := io.ReadAll(io.LimitReader(f, provider.MaxIcon+1))
	if err != nil || len(data) == 0 || len(data) > provider.MaxIcon {
		return ""
	}
	if kind == "" {
		kind = http.DetectContentType(data)
	}
	return "data:" + kind + ";base64," + base64.StdEncoding.EncodeToString(data)
}
