package com.gao.fcmmonitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 常驻通知 + 自动启动：取得 root 后发现守护进程没运行就拉起它。保活本身由守护进程负责。 */
class MonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var installedThisRun = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Priv.attach(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "FCM 状态", NotificationManager.IMPORTANCE_LOW)
        )
        val first = build(Summary(Level.WARN, "FCM 监控", "正在读取状态…"))
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, first)
        }
        scope.launch { loop(nm) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun loop(nm: NotificationManager) {
        val pm = getSystemService(PowerManager::class.java)
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var lastGap = -1L
        while (scope.isActive) {
            // 省电策略：界面开着时 1 分钟刷一次（有人盯着看）；关掉界面后 3 分钟一次，
            // 真正保活由守护进程负责，少跑一次 snapshot 就少一次 su + dumpsys。
            val eco = prefs.getBoolean(KEY_ECO, true)
            val gap = if (eco && !MainActivity.visible) 180_000L else 60_000L
            if (gap != lastGap) {
                lastGap = gap
                android.util.Log.i("Keeper", "轮询间隔 ${gap / 1000}s（界面${if (MainActivity.visible) "在前台" else "已关闭"}，省电${if (eco) "开" else "关"}）")
            }
            // 熄屏时不查询：通知没人看，也避免无谓耗电
            if (pm.isInteractive) {
                var (snap, err) = Keeper.snapshot()
                val auto = prefs.getBoolean(KEY_AUTOSTART, true)
                val stoppedByUser = prefs.getBoolean(KEY_USER_STOPPED, false)
                // 首次拿到 root 时无条件走一次安装：内置版本与运行版本不同会自动替换（App 升级即守护程序升级）
                val needInstall = !installedThisRun || snap?.optBoolean("daemon_running") != true
                // root 或 Shizuku 任一可用就自动拉起（root 优先）
                if (auto && !stoppedByUser && needInstall && Priv.resolve() != Priv.Mode.NONE) {
                    installedThisRun = true
                    Keeper.start(this@MonitorService)
                    delay(3000)
                    Keeper.snapshot().let { snap = it.first; err = it.second }
                }
                nm.notify(NOTIF_ID, build(summarize(snap, err)))
                Widget.push(this@MonitorService, parseState(snap, err))
            }
            delay(gap)
        }
    }

    private fun build(s: Summary): Notification {
        val color = when (s.level) {
            Level.OK -> 0xFF2E7D32.toInt()
            Level.WARN -> 0xFFF9A825.toInt()
            Level.BAD -> 0xFFC62828.toInt()
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_fcm)
            .setColor(color)
            .setContentTitle(s.title)
            .setContentText(s.detail)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        const val CHANNEL = "fcm_status"
        const val NOTIF_ID = 1
        const val PREFS = "fcm_monitor"
        const val KEY_AUTOSTART = "autostart"
        // 后台省电：App 不在前台时把轮询间隔放宽到 3 分钟
        const val KEY_ECO = "eco_poll"
        const val KEY_USER_STOPPED = "user_stopped"
        // 外观：默认跟随系统，可按 App 单独强制浅色 / 深色
        const val KEY_THEME = "theme"
        // 提权方式：auto 默认（root 优先），可手动指定 root / Shizuku
        const val KEY_PRIV = "priv_mode"
        const val KEY_APPS_KEEP = "apps_keep"
        const val KEY_SHOW_BUILD = "show_build"
        const val KEY_WELCOME = "welcome_shown"
        const val PRIV_AUTO = "auto"
        const val PRIV_ROOT = "root"
        const val PRIV_SHIZUKU = "shizuku"
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"

        fun ensureRunning(ctx: Context) {
            runCatching { ctx.startForegroundService(Intent(ctx, MonitorService::class.java)) }
        }
    }
}
