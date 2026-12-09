package main

import (
	"testing"
	"time"
)

// 空闲且健康两轮后放宽，出问题立刻回到基础周期。
func TestPickInterval(t *testing.T) {
	cfg := defaultConfig()
	k := &Keeper{cfg: cfg}
	k.st.Connected = true
	for i := 1; i < ecoHealthyRuns; i++ {
		if d := k.pickInterval(); d != cfg.Interval {
			t.Fatalf("第 %d 轮应为基础周期，得到 %s", i, d)
		}
	}
	if d := k.pickInterval(); d != cfg.MaxInterval {
		t.Fatalf("连续 %d 轮健康后应放宽到 %s，得到 %s", ecoHealthyRuns, cfg.MaxInterval, d)
	}
	// 三星在拦截 → 保持基础周期
	k.st.SamsungLimit = true
	if d := k.pickInterval(); d != cfg.Interval {
		t.Fatalf("拦截中应保持基础周期，得到 %s", d)
	}
	// 断线 → 基础周期
	k.st.SamsungLimit = false
	k.st.Connected = false
	if d := k.pickInterval(); d != cfg.Interval {
		t.Fatalf("未连接应保持基础周期，得到 %s", d)
	}
	// 刚修过东西的 10 分钟热期内不放宽
	k.st.Connected = true
	k.hotUntil = time.Now().Add(5 * time.Minute)
	k.healthy = 99
	if d := k.pickInterval(); d != cfg.Interval {
		t.Fatalf("热期内应保持基础周期，得到 %s", d)
	}
}

// 港版把上限也一起放宽，避免把 5 分钟的检测窗口再翻倍到 20 分钟。
func TestEcoCapHK(t *testing.T) {
	cfg := defaultConfig()
	cfg.Interval = 5 * time.Minute
	cfg.MaxInterval = 10 * time.Minute
	k := &Keeper{cfg: cfg, healthy: 99}
	k.st.Connected = true
	if d := k.pickInterval(); d != 10*time.Minute {
		t.Fatalf("港版上限应为 10 分钟，得到 %s", d)
	}
}
