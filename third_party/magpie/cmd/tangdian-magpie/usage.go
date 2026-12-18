package main

import (
	"net/http"
	"sort"
	"strconv"
	"time"

	"github.com/yetone/magpie/internal/fx"
	"github.com/yetone/magpie/internal/usage"
)

type modelTotal struct {
	Provider   string `json:"provider"`
	Model      string `json:"model"`
	Input      *int64 `json:"input"`
	Output     *int64 `json:"output"`
	CacheRead  *int64 `json:"cacheRead"`
	CacheWrite *int64 `json:"cacheWrite"`
	Partial    bool   `json:"partial"`
	CacheInput int64  `json:"cacheInput"`
}

func modelUsage(w http.ResponseWriter, r *http.Request) {
	var since time.Time
	if raw := r.URL.Query().Get("since"); raw != "" {
		seconds, err := strconv.ParseInt(raw, 10, 64)
		if err != nil || seconds <= 0 {
			http.Error(w, "invalid usage period", http.StatusBadRequest)
			return
		}
		since = time.Unix(seconds, 0)
	}
	if bucket := r.URL.Query().Get("bucket"); bucket != "" {
		end, err := strconv.ParseInt(r.URL.Query().Get("until"), 10, 64)
		zone, zoneErr := time.LoadLocation(r.URL.Query().Get("zone"))
		until := time.Unix(end, 0)
		if err != nil || zoneErr != nil || !until.After(since) || (bucket != "hour" && bucket != "day" && bucket != "month") ||
			(bucket == "hour" && (since.IsZero() || since.In(zone).Format("2006-01-02") != until.Add(-time.Second).In(zone).Format("2006-01-02"))) {
			http.Error(w, "invalid usage range", http.StatusBadRequest)
			return
		}
		acc := newUsageTimeline(until, zone, bucket, usage.NewCoster())
		usage.Visit(since, acc.add)
		rate := fx.Soon()
		writeJSON(w, map[string]any{"points": acc.out, "rate": rate.CNYPerUSD, "fallback": rate.At.IsZero()})
		return
	}
	result, summary := summarizeModelUsage(usage.Load(since))
	writeJSON(w, map[string]any{"usageModels": result, "summary": summary})
}

// The phone receives additive counters only, never request bodies, account or key identifiers.
type usagePoint struct {
	modelTotal
	Feature   string  `json:"feature"`
	Bucket    string  `json:"bucket"`
	Agent     string  `json:"agent"`
	Calls     int     `json:"calls"`
	Failed    int     `json:"failed,omitempty"`
	Canceled  int     `json:"canceled,omitempty"`
	Bytes     int64   `json:"bytes,omitempty"`
	TTFT      int64   `json:"ttft,omitempty"`
	Timed     int     `json:"timed,omitempty"`
	DecodeMS  int64   `json:"decodeMs,omitempty"`
	DecodeOut int64   `json:"decodeOut,omitempty"`
	DecodeN   int     `json:"decodeN,omitempty"`
	USD       float64 `json:"usd,omitempty"`
	Priced    int     `json:"priced,omitempty"`
	Unpriced  int     `json:"unpriced,omitempty"`
}

func usageTimeline(rows []usage.Record, until time.Time, zone *time.Location, bucket string, cost func(usage.Record) (float64, bool)) []*usagePoint {
	acc := newUsageTimeline(until, zone, bucket, cost)
	for _, r := range rows {
		acc.add(r)
	}
	return acc.out
}

type usageTimelineAccumulator struct {
	until  time.Time
	zone   *time.Location
	format string
	groups map[[5]string]*usagePoint
	out    []*usagePoint
	cost   func(usage.Record) (float64, bool)
}

func newUsageTimeline(until time.Time, zone *time.Location, bucket string, cost func(usage.Record) (float64, bool)) *usageTimelineAccumulator {
	format := map[string]string{"hour": "15", "day": "2006-01-02", "month": "2006-01"}[bucket]
	return &usageTimelineAccumulator{until: until, zone: zone, format: format, groups: make(map[[5]string]*usagePoint), cost: cost}
}

func (a *usageTimelineAccumulator) add(r usage.Record) {
	if !r.Time.Before(a.until) || r.Time.IsZero() || r.IsProbe() {
		return
	}
	model := r.Served
	if model == "" {
		model = r.Wire
	}
	if model == "" {
		model = r.Model
	}
	agent := usage.AgentOf(r.Agent)
	stamp := r.Time.In(a.zone).Format(a.format)
	feature := r.Kind
	if feature == "" {
		feature = r.Operation
	}
	if r.Source == usage.SourceSearch {
		feature = "web_search"
	}
	key := [5]string{stamp, model, r.Provider, agent, feature}
	p := a.groups[key]
	if p == nil {
		p = &usagePoint{modelTotal: modelTotal{Model: model, Provider: r.Provider}, Bucket: stamp, Agent: agent, Feature: feature}
		a.groups[key] = p
		a.out = append(a.out, p)
	}
	p.Bytes += int64(r.UpBytes) + int64(r.DownBytes)
	if !r.HandedOn {
		p.Calls++
		if r.Failed() {
			p.Failed++
		}
		if r.Canceled() {
			p.Canceled++
		}
	}
	if r.TriedOnly() {
		return
	}
	p.add(r)
	if r.Input+r.Output > 0 {
		if amount, ok := a.cost(r); ok {
			p.USD += amount
			p.Priced++
		} else {
			p.Unpriced++
		}
	} else if r.CacheRead+r.CacheWrite > 0 {
		// A successful request is not itself evidence of billable usage.
		// Only token-bearing records without a usable token price belong
		// in the unpriced count.
		p.Unpriced++
	}
	if r.Answered() && r.TTFT > 0 {
		p.Timed++
		p.TTFT += r.TTFT
		if n, ms := r.Decode(); ms > 0 {
			p.DecodeOut += int64(n)
			p.DecodeMS += ms
			p.DecodeN++
		}
	}
}

func summarizeModelUsage(rows []usage.Record) ([]modelTotal, modelTotal) {
	models := make(map[[2]string]*modelTotal)
	var summary modelTotal
	for _, row := range rows {
		model := row.Served
		if model == "" {
			model = row.Wire
		}
		if model == "" {
			model = row.Model
		}
		if row.Provider == "" || model == "" {
			continue
		}
		id := [2]string{row.Provider, model}
		total := models[id]
		if total == nil {
			total = &modelTotal{Provider: id[0], Model: id[1]}
			models[id] = total
		}
		total.add(row)
		summary.add(row)
	}
	result := make([]modelTotal, 0, len(models))
	for _, total := range models {
		result = append(result, *total)
	}
	sort.Slice(result, func(i, j int) bool {
		if result[i].Provider != result[j].Provider {
			return result[i].Provider < result[j].Provider
		}
		return result[i].Model < result[j].Model
	})
	return result, summary
}

func (total *modelTotal) add(row usage.Record) {
	input := row.Input + row.CacheRead + row.CacheWrite
	if input+row.Output == 0 {
		total.Partial = true
		return
	}
	addCounter(&total.Input, input)
	addCounter(&total.Output, row.Output)
	if row.CacheUnknown || (row.CacheRead+row.CacheWrite == 0 && usage.CountsNoCache(row.Provider)) {
		total.Partial = true
		return
	}
	addCounter(&total.CacheRead, row.CacheRead)
	addCounter(&total.CacheWrite, row.CacheWrite)
	total.CacheInput += int64(input)
}

func addCounter(total **int64, value int) {
	if *total == nil {
		*total = new(int64)
	}
	**total += int64(value)
}
