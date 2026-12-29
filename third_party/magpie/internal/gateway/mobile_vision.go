package gateway

import (
	"encoding/base64"
	"encoding/json"
	"net/http"
	"strings"
)

// MobileVision returns a description for first-party adapters that bypass the
// chat gateway. Only accept an inline attachment, never a URL, path or model ID.
func (s *Server) MobileVision(w http.ResponseWriter, r *http.Request) {
	var image struct {
		MediaType string `json:"mediaType"`
		Data      string `json:"data"`
	}
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4<<20)).Decode(&image) != nil || image.Data == "" {
		http.Error(w, "invalid attachment", 400)
		return
	}
	switch image.MediaType {
	case "image/jpeg", "image/png", "image/webp", "image/gif":
	default:
		http.Error(w, "unsupported image", 415)
		return
	}
	if _, err := base64.StdEncoding.DecodeString(image.Data); err != nil {
		http.Error(w, "invalid image data", 400)
		return
	}
	model, ok := seer()
	if !ok {
		http.Error(w, "vision unavailable", 409)
		return
	}
	src := "data:" + image.MediaType + ";base64," + image.Data
	text, _, err := s.describe(withDescribeFor(r.Context(), "SugarDot", "direct", "", false), model, src)
	if err != nil || strings.TrimSpace(text) == "" {
		http.Error(w, "image not described", 502)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]string{"text": text})
}
