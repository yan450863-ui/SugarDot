package main

import (
	"github.com/yetone/magpie/internal/gateway"
	"testing"
	"time"
)

func TestSessionMeterMatch(t *testing.T) {
	in := meterRequest{Sessions: []string{"chat"}, Start: 10000, End: 13000, Provider: "vendor", Model: "model", Input: 300, Output: 100}
	row := gateway.Route{Session: "chat", Status: 200, Time: time.UnixMilli(11000), Provider: "vendor", Model: "model", Tokens: 400, Output: 100}
	other := row
	other.Session = "elsewhere"
	other.Time = time.UnixMilli(12000)
	if got := in.latest([]gateway.Route{row, other}); got == nil || got.Session != "chat" {
		t.Fatal("wrong session")
	}
	if in.legacy([]gateway.Route{other}) != nil {
		t.Fatal("other chat")
	}
	row.Session = ""
	if in.legacy([]gateway.Route{row}) == nil || in.legacy([]gateway.Route{row, row}) != nil {
		t.Fatal("ambiguous history")
	}
	row.Output++
	if in.legacy([]gateway.Route{row}) != nil {
		t.Fatal("wrong output")
	}
}
