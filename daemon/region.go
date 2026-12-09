package main

import (
	"os/exec"
	"strings"
	"time"
)

// prop 读系统属性；读不到返回空串，调用方按非港版处理。
func prop(name string) string {
	out, err := exec.Command("/system/bin/getprop", name).Output()
	if err != nil {
		return ""
	}
	return strings.TrimSpace(string(out))
}

// hkRegion 判断是不是港版固件：CSC 销售码 TGY，或国家码 HK / Hong Kong。
// 港版 FCM 空闲心跳间隔比国行长，检测窗口太短会把正常空闲误判成假在线。
func hkRegion() bool {
	code := strings.ToUpper(prop("ro.csc.sales_code"))
	country := strings.ToUpper(prop("ro.csc.country_code"))
	iso := strings.ToUpper(prop("ro.csc.countryiso_code"))
	return code == "TGY" || iso == "HK" || strings.Contains(country, "HONG KONG") || country == "HK"
}

// applyRegion 按区域放宽检测节奏：港版周期 5 分钟、存活窗口 3 分钟、等 Ack 25 秒。
func applyRegion(cfg *Config) string {
	if !hkRegion() {
		return "CN"
	}
	cfg.Interval = 5 * time.Minute
	cfg.MaxInterval = 10 * time.Minute
	// 自适应档：港版空闲心跳本来就长，空闲可以放得更宽；高风险时段仍用 5 分钟走完整巡检
	cfg.Adaptive = 15 * time.Minute
	cfg.AdaptiveStale = 45 * time.Minute
	cfg.RiskInterval = 5 * time.Minute
	cfg.FreshWindow = 3 * time.Minute
	cfg.AckWait = 25 * time.Second
	cfg.ReconnectWait = 30 * time.Second
	return "HK"
}
