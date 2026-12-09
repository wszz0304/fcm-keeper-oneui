package main

import (
	"fmt"
	"os"
	"strconv"
	"strings"
)

// App 写下要长期维持的 FCM 应用清单，守护程序每轮按它把被系统改回去的设置再改回来。
//
// 两份内容：
//   - fcm-apps.txt     一行一个包名，App 在「应用」页扫描/优化时写入
//   - fcm-apps.keep   标记文件，存在才自动维持（设置里关掉就删掉它）
//
// 每轮只查 Doze 白名单（一次 dumpsys 拿到全集，成本很低）；standby 分组每轮只抽查清单的 1/6，
// 因为每个包都要单独起一次 am，42 个包全查约 4 秒太浪费，摊到 6 轮里每轮约 0.7 秒，
// 且任何包最多 30 分钟就会被查一次，比「每 6 轮全查一次」响应更均匀。

const appsListFile = "/fcm-apps.txt"
const appsKeepFile = "/fcm-apps.keep"

// 三星会把长时间不用的应用降回 rare/restricted，这些值比 active(10) 差
const bucketActive = 10

func (k *Keeper) appList() []string {
	b, err := os.ReadFile(k.cfg.Dir + appsListFile)
	if err != nil {
		return nil
	}
	var out []string
	seen := map[string]bool{}
	for _, line := range strings.Split(string(b), "\n") {
		p := strings.TrimSpace(line)
		if p == "" || strings.HasPrefix(p, "#") || seen[p] {
			continue
		}
		seen[p] = true
		out = append(out, p)
	}
	return out
}

// ensureApps 把清单里的应用拉回白名单 / 活跃分组。返回本轮修好的个数。
func (k *Keeper) ensureApps() int {
	if _, err := os.Stat(k.cfg.Dir + appsKeepFile); err != nil {
		return 0 // 用户关了自动维持
	}
	apps := k.appList()
	k.st.AppsTracked = len(apps)
	if len(apps) == 0 {
		return 0
	}

	// ── Doze 白名单：一次 dumpsys 读全集 ──
	white := map[string]bool{}
	if out, err := run("/system/bin/dumpsys", "deviceidle", "whitelist"); err == nil {
		for _, line := range strings.Split(out, "\n") {
			// 格式：user,com.foo,10123
			f := strings.Split(strings.TrimSpace(line), ",")
			if len(f) >= 2 {
				white[f[1]] = true
			}
		}
	} else {
		k.log("ERROR 读 Doze 白名单失败：%v", err)
		return 0
	}

	fixed := 0
	var names []string
	for _, p := range apps {
		if white[p] {
			continue
		}
		if _, err := run("/system/bin/dumpsys", "deviceidle", "whitelist", "+"+p); err != nil {
			k.log("ERROR 加白名单失败 %s：%v", p, err)
			continue
		}
		fixed++
		names = append(names, p)
	}
	if fixed > 0 {
		k.st.AppWhitelistFix += fixed
		k.log("恢复 FCM 应用电池白名单 %d 个：%s", fixed, strings.Join(names, ", "))
	}

	// ── 每轮抽查 1/6（按轮次轮换）：stopped 标志 + standby 分组，单个包最多 6 轮被查一次 ──
	{
		slot := k.st.Checks % 6
		var reset, unstopped []string
		for i, p := range apps {
			if i%6 != slot {
				continue
			}

			// 被强行停止的应用 stopped=true，广播一律收不到。fcmfix 的做法是在 system_server
			// 里 hook，给这类广播补 FLAG_INCLUDE_STOPPED_PACKAGES；我们是 root，直接清掉标志即可，
			// 效果等价，还不用往系统进程里注入代码。
			if out, err := run("/system/bin/sh", "-c", "dumpsys package "+p+" | grep -m1 -o 'stopped=[a-z]*'"); err == nil &&
				strings.Contains(out, "stopped=true") {
				if _, err := run("/system/bin/cmd", "package", "unstop", p); err == nil {
					unstopped = append(unstopped, p)
				} else {
					k.log("ERROR 清 stopped 失败 %s：%v", p, err)
				}
			}
			out, err := run("/system/bin/am", "get-standby-bucket", p)
			if err != nil {
				continue
			}
			n, err := strconv.Atoi(strings.TrimSpace(out))
			if err != nil || n <= 0 || n <= bucketActive {
				continue
			}
			if _, err := run("/system/bin/am", "set-standby-bucket", p, "active"); err == nil {
				reset = append(reset, fmt.Sprintf("%s(%d)", p, n))
			}
		}
		if len(unstopped) > 0 {
			k.st.AppUnstopFix += len(unstopped)
			k.log("恢复被强停的 FCM 应用 %d 个：%s", len(unstopped), strings.Join(unstopped, ", "))
		}
		if len(reset) > 0 {
			k.st.AppBucketFix += len(reset)
			k.log("恢复 FCM 应用活跃分组 %d 个：%s", len(reset), strings.Join(reset, ", "))
		}
	}
	return fixed
}
