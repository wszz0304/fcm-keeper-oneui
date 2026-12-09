package main

import (
	"fmt"
	"os"
	"path/filepath"
	"testing"
	"time"
)

// prune 应把推送压到 maxPushes 条，且保留最新的那些；采样记录不受条数影响。
func TestPruneCapsPushes(t *testing.T) {
	dir := t.TempDir()
	p := filepath.Join(dir, "history.jsonl")
	f, err := os.Create(p)
	if err != nil {
		t.Fatal(err)
	}
	now := time.Now().Unix()
	total := maxPushes + 200
	for i := 0; i < total; i++ {
		fmt.Fprintf(f, `{"k":"p","t":%d,"i":"m%d","p":"com.x","d":1}`+"\n", now-int64(total-i), i)
		fmt.Fprintf(f, `{"k":"s","t":%d,"c":true}`+"\n", now-int64(total-i))
	}
	f.Close()

	h := openHistory(dir)
	h.prune()

	recs := h.read(0)
	pushes, samples := 0, 0
	newest, oldest := "", ""
	for _, r := range recs {
		switch r.K {
		case "p":
			pushes++
			if oldest == "" {
				oldest = r.I
			}
			newest = r.I
		case "s":
			samples++
		}
	}
	if pushes != maxPushes {
		t.Fatalf("pushes=%d, want %d", pushes, maxPushes)
	}
	if samples != total {
		t.Fatalf("samples=%d, want %d", samples, total)
	}
	if want := fmt.Sprintf("m%d", total-maxPushes); oldest != want {
		t.Fatalf("oldest kept=%s, want %s", oldest, want)
	}
	if want := fmt.Sprintf("m%d", total-1); newest != want {
		t.Fatalf("newest=%s, want %s", newest, want)
	}
}
