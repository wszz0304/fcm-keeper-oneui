package com.gao.fcmmonitor

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable

/**
 * 电池 / 后台 / 通知的快捷设置，外加"哪些应用支持 FCM"的扫描。
 *
 * 写操作和读状态都要 root 或 Shizuku，统一走 [Priv.exec]：
 * 读别人的 AppOps、Doze 白名单、standby 分组，普通应用权限看不到，必须借 dumpsys / am / cmd。
 * 所有方法都会阻塞，必须在后台线程调用（[scan] 除外，它只查 PackageManager）。
 */
object Hygiene {
    const val FCMFIX_PKG = "com.kooritea.fcmfix"

    /** 声明了 FCM 接收器的应用。system 用来把系统应用排到后面并标注。 */
    data class App(val pkg: String, val label: String, val icon: Drawable?, val system: Boolean)

    /**
     * 单个应用的当前状态。
     * bucket 是 standby 分组：5 豁免 / 10 活跃 / 20 常用 / 30 频繁 / 40 罕见 / 45 受限 / 50 从不。
     * notif 取值 allow / ignore / default。
     */
    data class State(val whitelisted: Boolean, val bucket: Int, val notif: String)

    // GMS 自己是投递通道，不当作待优化应用；本应用也在调用处排除
    private val SKIP = setOf(
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.gms.location.history",
        "com.google.android.ext.services"
    )

    private val FCM_ACTIONS = listOf(
        "com.google.android.c2dm.intent.RECEIVE",
        "com.google.firebase.MESSAGING_EVENT"
    )

    /** 扫出支持 FCM 的应用：查声明了 c2dm / firebase 接收器的包，按"用户应用优先 + 名称"排序。 */
    fun scan(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val seen = LinkedHashMap<String, App>()
        for (action in FCM_ACTIONS) {
            val list = try {
                pm.queryBroadcastReceivers(Intent(action), 0)
            } catch (e: Exception) {
                emptyList()
            }
            for (r in list) {
                val ai = r.activityInfo?.applicationInfo ?: continue
                val pkg = ai.packageName
                if (pkg == ctx.packageName || pkg in SKIP || seen.containsKey(pkg)) continue
                seen[pkg] = App(
                    pkg = pkg,
                    label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(pkg),
                    icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull(),
                    system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                )
            }
        }
        return seen.values.sortedWith(compareBy({ it.system }, { it.label.lowercase() }))
    }

    /**
     * 一次提权读完所有应用的状态：Doze 白名单一次 dumpsys 拿到全集，
     * 每个应用两条命令（standby 分组 + 通知 AppOps）拼进同一个 shell 会话，省掉反复起 su 的开销。
     */
    fun states(pkgs: List<String>): Map<String, State> {
        if (pkgs.isEmpty()) return emptyMap()
        val sb = StringBuilder()
        sb.append("dumpsys deviceidle whitelist\n")
        sb.append("echo @@B\n")
        for (p in pkgs) {
            sb.append("printf '%s|' ").append(p).append("; ")
            sb.append("am get-standby-bucket ").append(p).append(" 2>/dev/null | tr -d '\\r\\n'; printf '|'; ")
            sb.append("cmd appops get ").append(p).append(" POST_NOTIFICATION 2>/dev/null | tr '\\n' ' '; echo\n")
        }
        val out = Priv.exec(sb.toString(), 60).text
        if (out.isBlank()) return pkgs.associateWith { State(false, -1, "default") }

        val wl = HashSet<String>()
        for (line in out.substringBefore("@@B").lines()) {
            val f = line.split(',')
            if (f.size >= 2) wl.add(f[1].trim())
        }
        val map = LinkedHashMap<String, State>()
        for (line in out.substringAfter("@@B", "").lines()) {
            val f = line.split('|', limit = 3)
            if (f.size < 3) continue
            val pkg = f[0].trim()
            if (pkg.isEmpty()) continue
            val n = f[2].lowercase()
            map[pkg] = State(
                whitelisted = pkg in wl,
                bucket = f[1].trim().toIntOrNull() ?: -1,
                notif = when {
                    n.contains("ignore") -> "ignore"
                    n.contains("allow") -> "allow"
                    else -> "default"
                }
            )
        }
        for (p in pkgs) if (!map.containsKey(p)) map[p] = State(p in wl, -1, "default")
        return map
    }

    /** 加 Doze 白名单 + 设为活跃分组 + 允许后台；whitelist=false 时只做后两项。 */
    fun optimize(pkgs: List<String>, whitelist: Boolean = true): Boolean {
        if (pkgs.isEmpty()) return true
        val sb = StringBuilder()
        for (p in pkgs) {
            if (whitelist) sb.append("dumpsys deviceidle whitelist +").append(p).append(" >/dev/null 2>&1; ")
            sb.append("am set-standby-bucket ").append(p).append(" active >/dev/null 2>&1; ")
            sb.append("cmd appops set ").append(p).append(" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; ")
        }
        return Priv.exec(sb.toString(), 90).code == 0
    }

    /** 反向操作：移出 Doze 白名单，并把后台 AppOps 恢复系统默认。 */
    fun relax(pkg: String): Boolean = Priv.exec(
        "dumpsys deviceidle whitelist -$pkg >/dev/null 2>&1; " +
            "cmd appops set $pkg RUN_ANY_IN_BACKGROUND default >/dev/null 2>&1; true", 30
    ).code == 0

    /** 强行停止（等于设置里的「强行停止」）：会置 stopped=true，重启后广播才恢复投递。 */
    fun forceStop(pkg: String): Boolean = Priv.exec("am force-stop $pkg", 20).code == 0

    /** 从 launcher 入口启动一次，顺便清掉 stopped 标志。 */
    fun launch(pkg: String): Boolean = Priv.exec(
        "monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1", 20
    ).code == 0

    fun unwhitelist(pkg: String): Boolean =
        Priv.exec("dumpsys deviceidle whitelist -$pkg", 20).code == 0

    fun bucketLabel(b: Int): String = when (b) {
        5 -> "豁免"
        10 -> "活跃"
        20 -> "常用"
        30 -> "频繁"
        40 -> "罕见"
        45 -> "受限"
        50 -> "从不"
        else -> "未知"
    }

    /** fcmfix 是 LSPosed 模块，只能检测装没装，启用与否和 scope 在 LSPosed 里管。 */
    fun fcmfixInstalled(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(FCMFIX_PKG, 0)
        true
    }.getOrDefault(false)
}