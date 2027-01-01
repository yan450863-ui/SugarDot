package catalog

import "testing"

func TestMobileFacts(t *testing.T) {
	freshCache(t)
	shipped(t, true)
	id := "relay/minimax/MiniMax-M4"
	if !SeesImages(id) || !CallsTools(id) || !Thinks(id) || ContextOf(id) != 1000000 {
		t.Fatalf("M4: %v %v %v %d", InputsOf(id), CallsTools(id), Thinks(id), ContextOf(id))
	}
	if SeesImages("MiniMax-M2.5") || !CallsTools("MiniMax-M2.5") || !Thinks("MiniMax-M2.5") {
		t.Fatal("M2.5 should support tools and reasoning only")
	}
	var m Model
	liveModel{Parameters: []any{"tools"}, SupportsReasoning: false}.chatCapabilities(&m)
	if m.ToolCall == nil || !*m.ToolCall || m.ReasoningDeclared == nil || *m.ReasoningDeclared {
		t.Fatal("provider feature flags")
	}
	liveModel{ToolCall: false, Parameters: []any{"tools"}}.chatCapabilities(&m)
	if m.ToolCall == nil || *m.ToolCall || m.ReasoningDeclared != nil {
		t.Fatal("explicit false must win and unknown reasoning must stay unknown")
	}
}
