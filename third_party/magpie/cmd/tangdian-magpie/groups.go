package main

import (
	"bytes"
	"compress/gzip"
	"encoding/json"
	"io"
	"mime"
	"mime/multipart"
	"net/http"
	"slices"
	"strings"

	"github.com/klauspost/compress/zstd"
	"github.com/yetone/magpie/internal/gwmw"
	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/settings"
)

// Hold the upstream plug-in gate for the lifetime of the phone process. Gate
// before switching off discovery so a saved nested group cannot pin an auto
// group. Keep the user's definitions, accounts and per-provider key policies.
func directModelsOnly() (func(), error) {
	release := provider.GateGroups(nil)
	if err := provider.SetAutoGroups(false); err != nil {
		release()
		return nil, err
	}
	remove := gwmw.Use(directOnly{})
	return func() { remove(); release() }, nil
}

func groupRef(ref string) bool {
	prefix, _, _ := strings.Cut(strings.TrimSpace(ref), "/")
	return prefix == "group" || (prefix == "auto" && provider.AutoRefsOn()) || prefix == "magpie-core-group"
}

// MobilePlan normally enables new providers when the selected one disappears.
// Disable a retired selection first so it cannot silently become a different one.
func retireGroupPicks(st *settings.Settings) {
	st.BareModelIDs, st.BareModelIDsOnly = false, false
	for kind, selected := range map[string]*string{"vision": &st.Vision, "image": &st.ImageGen, "video": &st.VideoGen, "search": &st.Searcher} {
		plan, exists := st.MobileRoutes[kind]
		if groupRef(*selected) || slices.ContainsFunc(plan.Targets(), groupRef) {
			*selected = "off"
			if kind == "video" {
				*selected = ""
			}
			plan.Disabled = true
			exists = true
		}
		if exists {
			plan.Vendors = slices.DeleteFunc(plan.Vendors, func(v settings.MobileVendor) bool { return groupRef(v.ID) })
			plan.Order = slices.DeleteFunc(plan.Order, groupRef)
			plan.Priority = slices.DeleteFunc(plan.Priority, groupRef)
			if st.MobileRoutes == nil {
				st.MobileRoutes = make(map[string]settings.MobileRoute)
			}
			st.MobileRoutes[kind] = plan
		}
	}
}

// Desktop substitutes a provider for vanished auto groups. Check decoded chat
// requests before routing, without copying the conversation a second time.
const selectDirect = "routing groups are disabled; select a direct provider/model"

func directModel(model string) bool {
	vendor, name, qualified := strings.Cut(model, "/")
	if !qualified || name == "" || vendor == "" || groupRef(model) || provider.ThroughSelf(model) != model {
		return false
	}
	// Unknown prefixes can otherwise resolve as a bare ID at another vendor.
	p, err := provider.Find(vendor)
	return err == nil && p.ID == vendor && p.On()
}

type directOnly struct{}

func (d directOnly) Begin(info gwmw.Info) gwmw.Run {
	if directModel(info.Model) {
		return nil
	}
	return d
}
func (directOnly) Request([]byte) ([]byte, *gwmw.Reject) {
	return nil, &gwmw.Reject{Status: http.StatusBadRequest, Message: selectDirect}
}
func (directOnly) Wrap(w http.ResponseWriter) (http.ResponseWriter, func()) { return w, func() {} }
func (directOnly) End()                                                     {}

// Media and some Responses paths (Codex and compaction) bypass middleware.
func directModelRequest(w http.ResponseWriter, r *http.Request) bool {
	media := strings.HasPrefix(r.URL.Path, "/v1/images/") || r.URL.Path == "/v1/videos"
	if r.Method != http.MethodPost || (!media && r.URL.Path != "/v1/responses") {
		return true
	}
	const limit = 512 << 20 // same bound as gateway.requestBody
	var input io.Reader = http.MaxBytesReader(w, r.Body, limit)
	switch strings.ToLower(strings.TrimSpace(r.Header.Get("Content-Encoding"))) {
	case "", "identity":
	case "gzip", "x-gzip":
		gz, err := gzip.NewReader(input)
		if err != nil {
			http.Error(w, "invalid gzip request", 400)
			return false
		}
		defer gz.Close()
		input = gz
	case "zstd":
		decoder, err := zstd.NewReader(input, zstd.WithDecoderConcurrency(1), zstd.WithDecoderMaxMemory(limit))
		if err != nil {
			http.Error(w, "invalid zstd request", 400)
			return false
		}
		defer decoder.Close()
		input = decoder
	default:
		http.Error(w, "unsupported content encoding", http.StatusUnsupportedMediaType)
		return false
	}
	var body bytes.Buffer
	if _, err := body.ReadFrom(io.LimitReader(input, limit+1)); err != nil || body.Len() > limit {
		http.Error(w, "invalid or oversized model request", http.StatusBadRequest)
		return false
	}
	r.Header.Del("Content-Encoding")
	r.ContentLength = int64(body.Len())
	r.Body = io.NopCloser(&body)
	model, ok := modelField(r.Header.Get("Content-Type"), body.Bytes(), media)
	if ok && ((media && model == "") || directModel(model)) {
		return true
	}
	http.Error(w, selectDirect, http.StatusBadRequest)
	return false
}

func modelField(contentType string, data []byte, media bool) (string, bool) {
	if ct, params, _ := mime.ParseMediaType(contentType); media && ct == "multipart/form-data" {
		reader := multipart.NewReader(bytes.NewReader(data), params["boundary"])
		for {
			part, err := reader.NextPart()
			if err == io.EOF {
				return "", true
			}
			if err != nil {
				return "", false
			}
			if part.FormName() == "model" && part.FileName() == "" {
				name, err := io.ReadAll(io.LimitReader(part, 4097))
				return strings.TrimSpace(string(name)), err == nil && len(name) <= 4096
			}
		}
	}
	var input struct{ Model string }
	err := json.Unmarshal(data, &input)
	return strings.TrimSpace(input.Model), err == nil
}
