package main

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"

	"golang.org/x/sys/unix"
)

const version = "0.9.0"

// ecoHealthyRuns 是进入低功耗档所需的连续健康轮数（轮数 × 基础周期 ≈ 20 分钟）。
const ecoHealthyRuns = 4

// procRoot 为 true 表示守护程序以 root 运行（完整能力）；否则多半是以 shell 用户
// 经 Shizuku 启动，只能读取状态和发广播，改防火墙 / hosts / 杀连接都做不了。
var procRoot = os.Geteuid() == 0

type Config struct {
	Interval      time.Duration // 基础检查周期
	MaxInterval   time.Duration // 低功耗上限：连接健康且没有新推送时放宽到这个周期
	Adaptive      time.Duration // 自适应空闲周期：只瞄一眼连接，不做修复
	AdaptiveStale time.Duration // 空闲档下多久没收到服务器数据就认为可疑，转入保活
	RiskInterval  time.Duration // 学习到的高失活时段用的周期（走完整巡检 + 心跳）
	RescueInterval time.Duration // 失活后的保活周期
	FreshWindow   time.Duration // 这段时间内收到过服务器数据就视为存活，不再发心跳
	AckWait       time.Duration // 发心跳后等 Ack 的时间
	ReconnectWait time.Duration // 强制重连后等 Connected 的时间
	FailSwitch    int           // 连续重连失败多少次后换 IP
	DropSwitch    int           // 同一 IP 一小时内被判死多少次后换 IP
	AutoHosts     bool
	Dir           string
}

func defaultConfig() Config {
	return Config{
		Interval:      3 * time.Minute,
		MaxInterval:   6 * time.Minute,
		Adaptive:      10 * time.Minute,
		AdaptiveStale: 30 * time.Minute,
		RiskInterval:  3 * time.Minute,
		RescueInterval: 60 * time.Second,
		FreshWindow:   90 * time.Second,
		AckWait:       15 * time.Second,
		ReconnectWait: 20 * time.Second,
		FailSwitch:    3,
		DropSwitch:    4,
		AutoHosts:     true,
		Dir:           "/data/adb/fcm-keeper",
	}
}

type Status struct {
	Version         string    `json:"version"`
	Updated         time.Time `json:"updated"`
	Connected       bool      `json:"connected"`
	Host            string    `json:"host"`
	IP              string    `json:"ip"`
	Port            int       `json:"port"`
	Network         string    `json:"network"`
	VPN             bool      `json:"vpn"`
	LastServerRx    time.Time `json:"last_server_rx"`
	LastCheck       string    `json:"last_check"`
	Wakeable        bool      `json:"wakeable_timer"`
	Checks          int       `json:"checks"`
	Heartbeats      int       `json:"heartbeats"`
	Zombies         int       `json:"zombies"`
	Reconnects      int       `json:"reconnects"`
	ReconnectFail   int       `json:"reconnect_fail"`
	FirewallFixes   int       `json:"firewall_fixes"`
	SamsungLimit    bool      `json:"samsung_limit"`
	SamsungCharging bool      `json:"samsung_charging"`
	SamsungUnblocks int       `json:"samsung_unblocks"`
	HostsIPs        []string  `json:"hosts_ips,omitempty"`
	Mode            string    `json:"mode"`
	CanFix          bool      `json:"can_fix"`
	AppsTracked     int       `json:"apps_tracked,omitempty"`
	AppWhitelistFix int       `json:"app_whitelist_fixes,omitempty"`
	AppBucketFix    int       `json:"app_bucket_fixes,omitempty"`
	AppUnstopFix    int       `json:"app_unstop_fixes,omitempty"`
	Region          string    `json:"region,omitempty"`
	IntervalS       int       `json:"interval_s,omitempty"` // 当前生效的周期
	Eco             bool      `json:"eco,omitempty"`        // true 表示正处于低功耗放大周期
	Adaptive        bool      `json:"adaptive,omitempty"`   // 自适应模式已开启
	Rescue          bool      `json:"rescue,omitempty"`     // 自适应模式下正处于保活状态
	RiskHours       []int     `json:"risk_hours,omitempty"` // 学习到的高失活小时（0-23）
	AdaptEvents     int       `json:"adapt_events,omitempty"` // 累计记录的失活次数
	AdaptNow        bool      `json:"adapt_risk_now,omitempty"` // 当前小时是否命中高风险时段
	Light           bool      `json:"light,omitempty"`      // 空闲轻巡检是否开着（只读连接状态）
}

type Keeper struct {
	cfg       Config
	sh        *Shell
	st        Status
	consecErr int
	drops     map[string][]time.Time
	logf      *os.File
	hist      *History
	cur       time.Duration // 当前生效的检查周期
	healthy   int           // 连续健康轮数，够 2 轮才放宽
	hotUntil  time.Time     // 刚修过东西的一段时间内保持常规周期
	learn     *Learn        // 失活时段统计，自适应模式用
	adaptive  bool          // 自适应模式是否开启（看数据目录里的 adaptive 文件）
	rescue    bool          // 自适应模式下是否处于保活状态
	adaptOK   int           // 保活后连续健康轮数
	lastRisk  bool          // 上一轮是否处于高风险时段，用来只打一次日志
	light     bool          // 空闲档是否只瞄一眼连接（数据目录里有 no-light 文件表示关掉）
	lastG     GcmState      // 本轮 dumpsys 结果，供历史采样复用，避免多跑一次
	lastSA    SamsungGms
	hasDump   bool
}

func (k *Keeper) log(format string, a ...any) {
	line := time.Now().In(k.sh.loc).Format("2006-01-02 15:04:05") + " " + fmt.Sprintf(format, a...) + "\n"
	if k.logf != nil {
		if fi, err := k.logf.Stat(); err == nil && fi.Size() > 2<<20 {
			k.logf.Close()
			os.Rename(k.cfg.Dir+"/events.log", k.cfg.Dir+"/events.log.1")
			k.logf, _ = os.OpenFile(k.cfg.Dir+"/events.log", os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0644)
		}
		k.logf.WriteString(line)
	}
	os.Stderr.WriteString(line)
}

func (k *Keeper) saveStatus() {
	k.st.Updated = time.Now()
	b, _ := json.MarshalIndent(k.st, "", "  ")
	tmp := k.cfg.Dir + "/status.json.tmp"
	if os.WriteFile(tmp, b, 0644) == nil {
		os.Rename(tmp, k.cfg.Dir+"/status.json")
	}
}

func (k *Keeper) observe(g GcmState) {
	k.st.Connected, k.st.Host, k.st.IP, k.st.Port = g.Connected, g.Host, g.IP, g.Port
	k.st.Network, k.st.VPN = g.InUse, g.VPN
	if t := g.lastServerData(); t.After(k.st.LastServerRx) {
		k.st.LastServerRx = t
	}
}

// waitFor 轮询 GcmService，直到 since 之后出现满足 pred 的事件或超时。
func (k *Keeper) waitFor(since time.Time, timeout time.Duration, pred func(string) bool) (Event, GcmState, bool) {
	deadline := time.Now().Add(timeout)
	var g GcmState
	for time.Now().Before(deadline) {
		time.Sleep(2 * time.Second)
		var err error
		if g, err = k.sh.dump(); err != nil {
			continue
		}
		if e, ok := g.findAfter(since, pred); ok {
			return e, g, true
		}
	}
	return Event{}, g, false
}

// cycle 是一次完整检查：近期有数据→跳过；否则发心跳，没有 Ack 就判定假在线并强制重连。
func (k *Keeper) cycle() {
	k.st.Checks++
	// 自适应空闲档：不修防火墙、不碰三星、不扫应用，只读一次连接状态。
	// 连接没了或者太久没有服务器数据，就转入保活，下一轮开始完整巡检。
	if k.adaptive && k.light && !k.rescue && !k.riskNow() {
		g, err := k.sh.dump()
		if err != nil {
			k.st.LastCheck = "error: " + err.Error()
			k.log("ERROR %v", err)
			return
		}
		k.observe(g)
		k.lastG, k.hasDump = g, true
		if !g.Connected {
			k.enterRescue("未连接")
			k.reconnect(g, "adapt-offline")
			return
		}
		age := time.Since(g.lastServerData())
		if age > k.cfg.AdaptiveStale {
			k.enterRescue(fmt.Sprintf("%d 分钟没有服务器数据", int(age.Minutes())))
			k.st.LastCheck = "suspect: 长时间没有数据，转入保活"
			return
		}
		k.st.LastCheck = fmt.Sprintf("idle: %ds 前收到过数据", int(age.Seconds()))
		return
	}
	if procRoot {
		if n, err := ensureFirewall(); err != nil {
			k.log("ERROR 放行规则写入失败：%v", err)
		} else if n > 0 {
			k.st.FirewallFixes += n
			k.log("补上三星防火墙放行规则 %d 条", n)
		}
	}
	k.fixSamsung()
	k.ensureApps()
	g, err := k.sh.dump()
	if err != nil {
		k.st.LastCheck = "error: " + err.Error()
		k.log("ERROR %v", err)
		return
	}
	k.observe(g)
	k.lastG, k.hasDump = g, true
	if !g.Connected {
		k.log("未连接（网络 %s），尝试重连", g.InUse)
		k.reconnect(g, "not-connected")
		return
	}
	fresh := k.cfg.FreshWindow
	if k.adaptive && k.riskNow() && fresh > 90*time.Second {
		fresh = 90 * time.Second // 高风险时段每轮都心跳一次，宁可多发一条
	}
	if age := time.Since(g.lastServerData()); age < fresh {
		k.st.LastCheck = fmt.Sprintf("alive: %ds 前收到过数据", int(age.Seconds()))
		return
	}
	t0 := time.Now().Add(-500 * time.Millisecond)
	if err := k.sh.broadcast(actHeartbeat); err != nil {
		k.log("ERROR %v", err)
		return
	}
	k.st.Heartbeats++
	if _, g2, ok := k.waitFor(t0, k.cfg.AckWait, func(m string) bool {
		return strings.HasPrefix(m, "Received Client HB Ack") || isServerData(m)
	}); ok {
		k.observe(g2)
		k.consecErr = 0
		k.st.LastCheck = "alive: 心跳已确认"
		return
	} else {
		k.observe(g2)
		if _, sent := g2.findAfter(t0, func(m string) bool { return strings.HasPrefix(m, "Sent Client HB") }); !sent {
			k.st.LastCheck = "skip: GMS 未执行心跳（限频）"
			k.log("心跳未被 GMS 执行（可能限频），本轮跳过")
			return
		}
	}
	k.st.Zombies++
	k.recordDrop(g.IP)
	k.log("假在线：%s/%s:%d 心跳 %ds 无 Ack，强制重连", g.Host, g.IP, g.Port, int(k.cfg.AckWait.Seconds()))
	k.reconnect(g, "zombie")
}

func (k *Keeper) reconnect(g GcmState, reason string) {
	t0 := time.Now().Add(-500 * time.Millisecond)
	killed := 0
	if g.Connected {
		killed = k.sh.killConn(g.IP, g.Port)
	}
	time.Sleep(300 * time.Millisecond)
	_ = k.sh.broadcast(actReconnect)
	k.st.Reconnects++
	e, g2, ok := k.waitFor(t0, k.cfg.ReconnectWait, func(m string) bool { return m == "Connected" })
	k.observe(g2)
	if ok {
		k.consecErr = 0
		k.st.LastCheck = "reconnected(" + reason + ")"
		k.log("重连成功（%s，销毁 %d 个 socket）用时 %.1fs → %s/%s:%d", reason, killed,
			e.T.Sub(t0).Seconds(), g2.Host, g2.IP, g2.Port)
		return
	}
	k.consecErr++
	k.st.ReconnectFail++
	k.st.LastCheck = fmt.Sprintf("reconnect-failed(%s) 连续 %d 次", reason, k.consecErr)
	k.log("重连失败（%s，销毁 %d 个 socket），连续失败 %d 次", reason, killed, k.consecErr)
	if k.consecErr >= k.cfg.FailSwitch {
		k.switchIP("连续重连失败", map[string]bool{g.IP: true})
	}
}

func (k *Keeper) recordDrop(ip string) {
	if ip == "" {
		return
	}
	cut := time.Now().Add(-time.Hour)
	var keep []time.Time
	for _, t := range k.drops[ip] {
		if t.After(cut) {
			keep = append(keep, t)
		}
	}
	keep = append(keep, time.Now())
	k.drops[ip] = keep
	if len(keep) >= k.cfg.DropSwitch {
		k.switchIP(fmt.Sprintf("%s 一小时内假在线 %d 次", ip, len(keep)), map[string]bool{ip: true})
		k.drops[ip] = nil
	}
}

func (k *Keeper) switchIP(why string, exclude map[string]bool) {
	if !k.cfg.AutoHosts {
		k.log("需要换 IP（%s），但自动 hosts 已关闭", why)
		return
	}
	if k.st.VPN {
		k.log("需要换 IP（%s），但当前走 VPN，不改 hosts", why)
		return
	}
	k.log("开始换 IP：%s", why)
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	cands := candidates(ctx)
	res := probeAll(cands, exclude)
	k.log("候选 %d 个，可用 %d 个", len(cands), len(res))
	if len(res) == 0 {
		return
	}
	var ips []string
	for i := 0; i < len(res) && i < 3; i++ {
		ips = append(ips, res[i].IP)
		k.log("  选用 %s %dms", res[i].IP, res[i].Latency.Milliseconds())
	}
	if err := applyHosts(k.cfg.Dir, ips); err != nil {
		k.log("ERROR 写 hosts 失败：%v", err)
		return
	}
	k.st.HostsIPs = ips
	k.consecErr = 0
	g, _ := k.sh.dump()
	k.reconnect(g, "hosts-switched")
}

// recordHistory 在每轮检查后采样一次，供 App 画 24 小时图表。
// 直接复用本轮 cycle 里已经 dump 的结果：以前这里会再跑一遍 dumpsys GcmService
// 和 samsungGms，每轮多两次 shell 调用，纯纯的额外功耗。
func (k *Keeper) recordHistory() {
	if k.hist == nil || !k.hasDump {
		return
	}
	sa := k.lastSA
	gmsOK := true
	if sa.Limit && sa.GmsUid > 0 {
		gmsOK = uidCanConnect(sa.GmsUid)
	}
	k.hist.record(k.lastG, sa, gmsOK)
}

// repairMark 累加所有「修过东西」的计数器，用来判断本轮是否干过活。
func (k *Keeper) repairMark() int {
	return k.st.FirewallFixes + k.st.SamsungUnblocks + k.st.AppWhitelistFix +
		k.st.AppBucketFix + k.st.AppUnstopFix + k.st.Reconnects + k.st.Zombies + k.st.ReconnectFail
}

// pickInterval 按当前状态决定下一次检查的间隔。
//
// 放开的条件只有一个：一直好好的。连接在线、三星没在拦、最近也没修过东西，
// 连续 ecoHealthyRuns 轮（默认 4 轮）之后才把巡检周期放宽到 2 倍；
// 一旦断线 / 被拦 / 修过东西 / 重连过，立刻回到基础周期，并保持 10 分钟热状态。
// 心跳、假在线判定、强制重连这些逻辑一点没动，只是健康时的巡检变稀，
// 也就是低功耗档最坏情况下发现问题的延迟从 5 分钟变成 10 分钟（港版），
// 出问题后马上回到 5 分钟。
func (k *Keeper) pickInterval() time.Duration {
	// 自适应档：空闲几乎不管（只瞄连接），失活后 60 秒一轮保活，
	// 学习到的高失活时段按 RiskInterval 走完整巡检（含心跳）。
	if k.adaptive {
		switch {
		case k.rescue:
			return k.cfg.RescueInterval
		case k.riskNow():
			return k.cfg.RiskInterval
		default:
			return k.cfg.Adaptive
		}
	}
	base, max := k.cfg.Interval, k.cfg.MaxInterval
	if max <= base {
		max = base
	}
	busy := !k.st.Connected || k.st.SamsungLimit || time.Now().Before(k.hotUntil)
	if busy {
		k.healthy = 0
		return base
	}
	k.healthy++
	if k.healthy < ecoHealthyRuns {
		return base
	}
	return max
}

// retune 把 pickInterval 的结果真正套到唤醒定时器上。
func (k *Keeper) retune(wt *WakeTimer) {
	next := k.pickInterval()
	if next == k.cur {
		return
	}
	k.cur = next
	k.st.IntervalS = int(next.Seconds())
	k.st.Eco = next > k.cfg.Interval
	if err := wt.Set(next); err != nil {
		k.log("ERROR 调整检查周期失败：%v", err)
		return
	}
	switch {
	case k.adaptive && k.rescue:
		k.log("自适应：已转入保活，%s 一轮完整巡检（防火墙/三星/白名单/心跳全开）", next)
	case k.adaptive && k.riskNow():
		k.log("自适应：命中高失活时段（%d 点），%s 一轮并每轮发心跳", k.now().Hour(), next)
	case k.adaptive:
		k.log("自适应空闲：%s 一轮，只瞄一眼连接状态", next)
	case k.st.Eco:
		k.log("低功耗：连接健康且空闲，检查周期放宽到 %s（假在线判定不变）", next)
	default:
		k.log("回到常规周期 %s", next)
	}
}

// now 取本地时间：守护跑在 Android 上，进程默认时区常常是 UTC，
// 学习出来的「几点容易失活」必须按用户看到的本地钟点算。
func (k *Keeper) now() time.Time {
	t := time.Now()
	if k.sh != nil && k.sh.loc != nil {
		t = t.In(k.sh.loc)
	}
	return t
}

// riskNow 判断当前小时是不是学习到的高失活时段。
func (k *Keeper) riskNow() bool {
	if k.learn == nil {
		return false
	}
	ok, _ := k.learn.risky(k.now().Hour())
	return ok
}

// enterRescue 从空闲档转入保活：记一次失活（按小时累计），并立即改周期。
func (k *Keeper) enterRescue(reason string) {
	if k.rescue {
		return
	}
	k.rescue = true
	k.adaptOK = 0
	hour, n := 0, 0
	if k.learn != nil {
		hour, n = k.learn.add(k.now(), reason)
	}
	k.log("自适应：发现失活（%s），%d 点累计 %d 次 → 转入保活", reason, hour, n)
	k.st.Rescue = true
	if k.learn != nil {
		k.st.AdaptEvents = k.learn.total()
		k.st.RiskHours = k.learn.riskHours()
	}
}

// leaveRescue 保活结束，回到空闲档。
func (k *Keeper) leaveRescue() {
	if !k.rescue {
		return
	}
	k.rescue = false
	k.adaptOK = 0
	k.st.Rescue = false
	k.log("自适应：连续 %d 轮健康，回到空闲档（%s 一轮）", 2, k.cfg.Adaptive)
}

// syncAdaptive 每轮看一次数据目录里的 adaptive / no-light 文件，App 开/关不用重启守护。
func (k *Keeper) syncAdaptive() {
	k.syncLight()
	_, err := os.Stat(k.cfg.Dir + "/adaptive")
	on := err == nil
	if on == k.adaptive {
		return
	}
	k.adaptive = on
	k.st.Adaptive = on
	if !on {
		k.rescue = false
		k.st.Rescue = false
		k.st.AdaptNow = false
		k.log("自适应：已关闭，回到常规/低功耗逻辑")
		return
	}
	if k.learn != nil {
		k.st.AdaptEvents = k.learn.total()
		k.st.RiskHours = k.learn.riskHours()
	}
	k.log("自适应：已开启（空闲 %s 一轮，失活后 %s 一轮保活）", k.cfg.Adaptive, k.cfg.RescueInterval)
}

// syncLight 读 no-light 文件：没有文件 = 空闲档只瞄一眼连接（省），
// 有文件 = 空闲档也走完整巡检（稳，但每轮都要 dumpsys + 心跳）。
func (k *Keeper) syncLight() {
	_, err := os.Stat(k.cfg.Dir + "/no-light")
	on := err != nil
	k.st.Light = on
	if on == k.light {
		return
	}
	k.light = on
	k.st.Light = on
	if on {
		k.log("自适应：空闲轻巡检已打开（只读连接状态，不修不改）")
	} else {
		k.log("自适应：空闲轻巡检已关闭（空闲也走完整巡检）")
	}
}

func lockSingle(dir string) (*os.File, error) {
	f, err := os.OpenFile(dir+"/lock", os.O_CREATE|os.O_RDWR, 0644)
	if err != nil {
		return nil, err
	}
	if err := unix.Flock(int(f.Fd()), unix.LOCK_EX|unix.LOCK_NB); err != nil {
		f.Close()
		return nil, fmt.Errorf("已有实例在运行")
	}
	f.Truncate(0)
	fmt.Fprintf(f, "%d\n", os.Getpid())
	return f, nil
}

func daemon(cfg Config) error {
	region := applyRegion(&cfg)
	// 测试用：FCM_KEEPER_INTERVAL=30 把周期压到 30 秒（低功耗上限仍是 2 倍），方便验证自适应逻辑
	if v := os.Getenv("FCM_KEEPER_INTERVAL"); v != "" {
		if n, err := strconv.Atoi(v); err == nil && n > 0 {
			cfg.Interval = time.Duration(n) * time.Second
			cfg.MaxInterval = cfg.Interval * 2
		}
	}
	// 测试用：把自适应的三档周期也压短，方便在真机上几十秒验证一轮
	for env, dst := range map[string]*time.Duration{
		"FCM_KEEPER_ADAPTIVE": &cfg.Adaptive,
		"FCM_KEEPER_RISK":     &cfg.RiskInterval,
		"FCM_KEEPER_RESCUE":   &cfg.RescueInterval,
	} {
		if v := os.Getenv(env); v != "" {
			if n, err := strconv.Atoi(v); err == nil && n > 0 {
				*dst = time.Duration(n) * time.Second
			}
		}
	}
	if err := os.MkdirAll(cfg.Dir, 0755); err != nil {
		return err
	}
	lock, err := lockSingle(cfg.Dir)
	if err != nil {
		return err
	}
	defer lock.Close()
	k := &Keeper{cfg: cfg, sh: &Shell{loc: localZone()}, drops: map[string][]time.Time{}}
	k.logf, _ = os.OpenFile(cfg.Dir+"/events.log", os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0644)
	k.st.Version = version
	k.st.Mode = modeName()
	k.st.CanFix = procRoot
	k.st.Region = region
	k.st.IntervalS = int(cfg.Interval.Seconds())
	k.hist = openHistory(cfg.Dir)
	k.learn = openLearn(cfg.Dir)
	k.light = true // 默认轻巡检：没有 no-light 文件就是开
	k.syncAdaptive()
	if b, err := os.ReadFile(cfg.Dir + "/hosts"); err == nil && mountedByUs(cfg.Dir+"/hosts") {
		for _, l := range strings.Split(string(b), "\n") {
			if f := strings.Fields(l); len(f) == 2 && f[1] == "mtalk.google.com" {
				k.st.HostsIPs = []string{f[0]}
			}
		}
	}
	k.cur = k.pickInterval()
	k.st.IntervalS = int(k.cur.Seconds())
	wt, err := newWakeTimer(k.cur)
	if err != nil {
		return err
	}
	k.st.Wakeable = wt.Wakeable
	k.log("启动 v%s pid=%d 模式=%s 区域=%s 周期=%s 自适应=%v 轻巡检=%v 唤醒定时器=%v",
		version, os.Getpid(), k.st.Mode, region, k.cur, k.adaptive, k.light, wt.Wakeable)
	if k.adaptive && len(k.st.RiskHours) > 0 {
		k.log("自适应：已学习到高失活时段 %v（共记录 %d 次），到点提前保活", k.st.RiskHours, k.st.AdaptEvents)
	}
	lastZone := time.Now()
	for {
		switch {
		case k.adaptive && !k.rescue:
			acquireWakeLock(20 * time.Second) // 空闲档只够读一次 dumpsys
		case k.st.Eco:
			acquireWakeLock(30 * time.Second) // 低功耗档只持有必要时间，异常时会自动延长判定窗口
		default:
			acquireWakeLock(90 * time.Second)
		}
		if time.Since(lastZone) > time.Hour {
			k.sh.loc, lastZone = localZone(), time.Now()
		}
		k.syncAdaptive()
		if _, err := os.Stat(cfg.Dir + "/disable"); err == nil {
			k.st.LastCheck = "disabled"
		} else {
			mark := k.repairMark()
			k.cycle()
			k.recordHistory()
			if k.repairMark() != mark {
				k.hotUntil = time.Now().Add(10 * time.Minute)
			}
			if k.adaptive {
				// 保活什么时候算结束：连续 2 轮「连着 + 有数据」就回空闲档
				if k.rescue && k.st.Connected && strings.HasPrefix(k.st.LastCheck, "alive") {
					k.adaptOK++
					if k.adaptOK >= 2 {
						k.leaveRescue()
					}
				} else if k.rescue && !k.st.Connected {
					k.adaptOK = 0
				}
				ok, n := k.learn.risky(time.Now().Hour())
				k.st.AdaptNow = ok
				if ok != k.lastRisk {
					k.lastRisk = ok
					if ok {
						k.log("自适应：学习到 %d 点是高失活时段（%d 次），提前保活 + 每轮心跳", time.Now().Hour(), n)
					}
				}
				k.st.AdaptEvents = k.learn.total()
				k.st.RiskHours = k.learn.riskHours()
			}
			k.retune(wt)
		}
		k.saveStatus()
		releaseWakeLock()
		if _, err := wt.Wait(); err != nil {
			return err
		}
	}
}

// modeName 返回当前运行模式，写进状态供 App 显示。
func modeName() string {
	if procRoot {
		return "root"
	}
	return "shell"
}

func main() {
	cfg := defaultConfig()
	// 允许 `-dir=/data/local/tmp/fcm-keeper` 或环境变量，Shizuku（shell 用户）模式用它换数据目录
	if d := os.Getenv("FCM_KEEPER_DIR"); d != "" {
		cfg.Dir = d
	}
	for _, a := range os.Args {
		if strings.HasPrefix(a, "-dir=") {
			cfg.Dir = strings.TrimPrefix(a, "-dir=")
		}
		if strings.HasPrefix(a, "--dir=") {
			cfg.Dir = strings.TrimPrefix(a, "--dir=")
		}
	}
	cmd := "daemon"
	for _, a := range os.Args[1:] {
		if strings.HasPrefix(a, "-dir=") || strings.HasPrefix(a, "--dir=") {
			continue
		}
		cmd = a
		break
	}
	var err error
	switch cmd {
	case "daemon":
		err = daemon(cfg)
	case "once":
		k := &Keeper{cfg: cfg, sh: &Shell{loc: localZone()}, drops: map[string][]time.Time{}}
		region := applyRegion(&cfg)
		k.st.Version, k.st.Mode, k.st.CanFix = version, modeName(), procRoot
		k.st.Region, k.st.IntervalS = region, int(cfg.Interval.Seconds())
		k.hist = openHistory(cfg.Dir)
		k.cycle()
		b, _ := json.MarshalIndent(k.st, "", "  ")
		fmt.Println(string(b))
	case "status":
		b, e := os.ReadFile(cfg.Dir + "/status.json")
		err = e
		fmt.Println(string(b))
	case "probe":
		ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
		defer cancel()
		c := candidates(ctx)
		fmt.Printf("候选 %d 个\n", len(c))
		for _, r := range probeAll(c, nil) {
			fmt.Printf("%-16s %4dms\n", r.IP, r.Latency.Milliseconds())
		}
	case "samsung":
		k := &Keeper{cfg: cfg, sh: &Shell{loc: localZone()}, drops: map[string][]time.Time{}}
		sa, e := k.sh.samsungGms()
		err = e
		fmt.Printf("present=%v limit=%v charging=%v gms_uid=%d uids=%v gms_can_connect=%v\n",
			sa.Present, sa.Limit, sa.Charging, sa.GmsUid, sa.Uids, sa.GmsUid > 0 && uidCanConnect(sa.GmsUid))
		if len(os.Args) > 2 && os.Args[2] == "fix" {
			fmt.Println("fixed:", k.fixSamsung())
		}
	case "snapshot":
		b, _ := json.Marshal(snapshot(cfg))
		fmt.Println(string(b))
	case "fw-ensure":
		n, e := ensureFirewall()
		err = e
		fmt.Printf("补上 %d 条\n", n)
	case "fw-clear":
		fmt.Printf("删除 %d 条\n", clearFirewall())
	case "hosts-clear":
		err = applyHosts(cfg.Dir, nil)
	case "version":
		fmt.Println(version)
	default:
		err = fmt.Errorf("用法: fcm-keeper [daemon|once|status|snapshot|probe|samsung [fix]|fw-ensure|fw-clear|hosts-clear|version]")
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "fcm-keeper:", err)
		os.Exit(1)
	}
}
