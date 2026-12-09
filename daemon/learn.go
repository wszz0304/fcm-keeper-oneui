package main

import (
	"encoding/json"
	"os"
	"sort"
	"strconv"
	"time"
)

// Learn 记录「一天里哪些时段容易失活」。
//
// 自适应模式空闲时几乎不管，只在发现失活后转入保活；每次失活都按小时累计一次，
// 累计到 riskNeed 次的小时视为高风险时段，下一轮到点就提前保活并开循环心跳。
// 只留 24 个计数和最近 20 条事件，文件很小，也不会无限长。
type Learn struct {
	path  string             `json:"-"`
	Hours map[string]int     `json:"hours"` // "0".."23" → 失活次数
	Last  []string           `json:"last"`  // 最近的事件，方便事后对时间
	Times map[string][]int64 `json:"times"` // 每小时最近的时间戳，用于 14 天衰减
}

const riskNeed = 2

func openLearn(dir string) *Learn {
	l := &Learn{path: dir + "/learn.json", Hours: map[string]int{}, Times: map[string][]int64{}}
	if b, err := os.ReadFile(l.path); err == nil {
		_ = json.Unmarshal(b, l)
	}
	if l.Hours == nil {
		l.Hours = map[string]int{}
	}
	if l.Times == nil {
		l.Times = map[string][]int64{}
	}
	return l
}

func (l *Learn) save() {
	b, _ := json.MarshalIndent(l, "", "  ")
	tmp := l.path + ".tmp"
	if os.WriteFile(tmp, b, 0644) == nil {
		_ = os.Rename(tmp, l.path)
	}
}

// decay 丢掉 14 天前的记录：老习惯不值得一直惩罚下去。
func (l *Learn) decay(now time.Time) bool {
	cut := now.Add(-14 * 24 * time.Hour).Unix()
	changed := false
	for k, ts := range l.Times {
		keep := ts[:0]
		for _, t := range ts {
			if t >= cut {
				keep = append(keep, t)
			}
		}
		if len(keep) != len(ts) {
			changed = true
			l.Times[k] = keep
			l.Hours[k] = len(keep)
		}
	}
	if changed {
		l.save()
	}
	return changed
}

// add 记一次失活，返回这个小时累计到几次。
func (l *Learn) add(t time.Time, reason string) (hour, count int) {
	hour = t.Hour()
	k := strconv.Itoa(hour)
	l.Times[k] = append(l.Times[k], t.Unix())
	l.Hours[k] = len(l.Times[k])
	l.Last = append(l.Last, t.Format("01-02 15:04")+" "+reason)
	if len(l.Last) > 20 {
		l.Last = l.Last[len(l.Last)-20:]
	}
	l.save()
	return hour, l.Hours[k]
}

// riskHours 返回失活 ≥ riskNeed 次的小时，升序。
func (l *Learn) riskHours() []int {
	out := []int{}
	for k, n := range l.Hours {
		if n >= riskNeed {
			if h, err := strconv.Atoi(k); err == nil {
				out = append(out, h)
			}
		}
	}
	sort.Ints(out)
	return out
}

// risky 判断当前小时是否高风险，并给出该小时的历史次数。
func (l *Learn) risky(h int) (bool, int) {
	n := l.Hours[strconv.Itoa(h)]
	return n >= riskNeed, n
}

// total 是累计失活次数，写进状态给 App 显示。
func (l *Learn) total() int {
	n := 0
	for _, v := range l.Hours {
		n += v
	}
	return n
}