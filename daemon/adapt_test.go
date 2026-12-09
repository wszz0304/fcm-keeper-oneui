package main

import (
	"testing"
	"time"
)

func TestLearnRiskHours(t *testing.T) {
	l := openLearn(t.TempDir())
	base := time.Date(2026, 12, 9, 22, 10, 0, 0, time.Local)

	if ok, n := l.risky(22); ok || n != 0 {
		t.Fatalf("还没记录就不该判定高风险：ok=%v n=%d", ok, n)
	}
	l.add(base, "未连接")
	if ok, _ := l.risky(22); ok {
		t.Fatal("只失活 1 次不该算高风险")
	}
	l.add(base.Add(20*time.Minute), "未连接")
	ok, n := l.risky(22)
	if !ok || n != 2 {
		t.Fatalf("同一小时两次应算高风险：ok=%v n=%d", ok, n)
	}
	hours := l.riskHours()
	if len(hours) != 1 || hours[0] != 22 {
		t.Fatalf("高失活小时应是 [22]，实际 %v", hours)
	}
	if l.total() != 2 {
		t.Fatalf("累计次数应为 2，实际 %d", l.total())
	}
}

func TestLearnDecay(t *testing.T) {
	l := openLearn(t.TempDir())
	now := time.Now()
	l.add(now.Add(-20*24*time.Hour), "未连接") // 20 天前，早该衰减掉
	l.add(now, "未连接")
	if l.total() != 2 {
		t.Fatalf("衰减前应有 2 次，实际 %d", l.total())
	}
	l.decay(now)
	if l.total() != 1 {
		t.Fatalf("14 天前的记录应被丢掉，实际还剩 %d 次", l.total())
	}
}

func TestAdaptiveIntervals(t *testing.T) {
	k := &Keeper{cfg: defaultConfig()}
	k.cfg.Adaptive = 15 * time.Minute
	k.cfg.RiskInterval = 5 * time.Minute
	k.cfg.RescueInterval = time.Minute
	k.adaptive = true

	if got := k.pickInterval(); got != 15*time.Minute {
		t.Fatalf("空闲档应是 15 分钟，实际 %v", got)
	}

	k.rescue = true
	if got := k.pickInterval(); got != time.Minute {
		t.Fatalf("保活档应是 1 分钟，实际 %v", got)
	}

	// 造一个当前小时的高风险记录
	k.rescue = false
	k.learn = openLearn(t.TempDir())
	now := time.Now()
	k.learn.add(now, "未连接")
	k.learn.add(now, "未连接")
	if got := k.pickInterval(); got != 5*time.Minute {
		t.Fatalf("高风险时段应是 5 分钟，实际 %v", got)
	}
}

func TestAdaptiveDisabledFallsBack(t *testing.T) {
	k := &Keeper{cfg: defaultConfig()}
	if k.adaptive {
		t.Fatal("默认不该开着自适应")
	}
	k.cfg.Interval = 3 * time.Minute
	k.cfg.MaxInterval = 6 * time.Minute
	k.st.Connected = true
	// 没到 ecoHealthyRuns 轮，应该还是基础周期
	if got := k.pickInterval(); got != 3*time.Minute {
		t.Fatalf("未健康够轮数应是基础周期，实际 %v", got)
	}
}