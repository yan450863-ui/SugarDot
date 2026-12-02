package main

import (
	"net/http"
	"sort"
	"strconv"
	"time"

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
	result, summary := summarizeModelUsage(usage.Load(since))
	writeJSON(w, map[string]any{"usageModels": result, "summary": summary})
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
