package provider

import "strings"

// New GPT chat releases can precede the bundled catalog. Only match the
// model segment, never a relay name. Explicit capabilities still win.
func gptImageDefault(id string) bool {
	id = strings.ToLower(strings.TrimSpace(id[strings.LastIndexByte(id, '/')+1:]))
	id = strings.TrimPrefix(id, "~")
	for _, prefix := range []string{"gpt-6", "gpt-5", "gpt-4o", "gpt-4.1", "gpt-4-turbo", "chatgpt-4o"} {
		if tail, ok := strings.CutPrefix(id, prefix); ok {
			return tail == "" || strings.ContainsRune(".-_:", rune(tail[0]))
		}
	}
	return false
}

// MobileModelLimit stores the model listing's facts separately from the
// overrides in the SugarDot provider editor.
type MobileModelLimit struct {
	ContextWindow         int      `json:"contextWindow,omitempty"`
	MaxTokens             int      `json:"maxTokens,omitempty"`
	DetectedContextWindow int      `json:"detectedContextWindow,omitempty"`
	DetectedMaxTokens     int      `json:"detectedMaxTokens,omitempty"`
	CompactionPercent     int      `json:"compactionPercent,omitempty"`
	Images                *bool    `json:"images,omitempty"`
	DetectedImages        *bool    `json:"detectedImages,omitempty"`
	RequestProtocol       Protocol `json:"requestProtocol,omitempty"`
}

func (m MobileModelLimit) Valid() bool {
	return (m.ContextWindow == 0 || m.ContextWindow >= 4096 && m.ContextWindow <= 10_000_000) &&
		(m.MaxTokens == 0 || m.MaxTokens >= 256 && m.MaxTokens <= 5_000_000) &&
		m.DetectedContextWindow >= 0 && m.DetectedMaxTokens >= 0 &&
		(m.CompactionPercent == 0 || m.CompactionPercent >= 20 && m.CompactionPercent <= 95) &&
		(m.RequestProtocol == "" || m.RequestProtocol == Chat || m.RequestProtocol == Responses)
}

func (p Provider) MobileModelAPI(model string) Protocol {
	proto := p.MobileModelLimits[model].RequestProtocol
	if proto == Chat || proto == Responses {
		return proto
	}
	return ""
}
