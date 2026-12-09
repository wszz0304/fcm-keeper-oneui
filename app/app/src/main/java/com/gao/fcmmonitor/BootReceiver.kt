package com.gao.fcmmonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            // 重启后清掉「用户手动停止」标记，等取得 root 后自动拉起守护进程
            context.getSharedPreferences(MonitorService.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(MonitorService.KEY_USER_STOPPED, false).apply()
            // 部分系统（Android 12+ 定制 ROM）不允许从广播里直接拉起前台服务，失败就交给
            // 下次打开 App 时启动，不能因此崩溃
            runCatching { MonitorService.ensureRunning(context) }
        }
    }
}
