package provider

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
