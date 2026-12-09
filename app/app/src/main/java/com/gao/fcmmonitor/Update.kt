package com.gao.fcmmonitor

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 手动检查更新。
 *
 * 原则：
 * - 只有用户点「检查更新」时才联网，不做后台轮询、不强制、不打扰；
 * - 连不上 GitHub（超时 / DNS 失败 / 被墙）就直接返回 [Res.Unreachable]，界面只提示一句就结束，不当错误弹窗；
 * - 查到新版本不自己下载：把发布页（或 release 里的 apk 直链）交给系统默认浏览器，装不装、什么时候装由用户决定。
 */
object Update {

    /** 正式仓库的发布接口；测试时可以往 prefs 里塞 [KEY_URL] 指向别处 */
    const val DEFAULT_URL = "https://api.github.com/repos/wszz0304/fcm-keeper/releases/latest"
    const val KEY_URL = "update_url"

    private const val CONNECT_TIMEOUT = 5000
    private const val READ_TIMEOUT = 6000

    sealed class Res {
        /** 有新版本：[tag] 形如 v0.9.2，[url] 给浏览器 */
        data class New(val tag: String, val url: String, val notes: String) : Res()

        /** 已是最新（或本地版本更高，比如自己编译的） */
        data class Latest(val tag: String) : Res()

        /** 连不上 GitHub：超时、DNS 失败、证书/连接被中断 */
        object Unreachable : Res()

        /** 能连上，但仓库还没发版本 / 返回码不对 */
        data class Failed(val msg: String) : Res()
    }

    fun currentVersion(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

    fun endpoint(ctx: Context): String = ctx
        .getSharedPreferences(MonitorService.PREFS, Context.MODE_PRIVATE)
        .getString(KEY_URL, DEFAULT_URL)
        ?.takeIf { it.startsWith("http") } ?: DEFAULT_URL

    suspend fun check(ctx: Context): Res = withContext(Dispatchers.IO) {
        // 连不上（超时 / DNS / 连接被掐）一律当作「这次不检查」，不弹错误
        val probe = runCatching { fetch(endpoint(ctx)) }
        val body = probe.getOrNull()
        if (body == null) {
            val why = probe.exceptionOrNull()
            android.util.Log.i("Keeper", "检查更新：${endpoint(ctx)} 取不到数据（$why），这次跳过")
            return@withContext if (why is RateLimit) Res.Failed("GitHub 接口限流了，过一会儿再试")
            else Res.Unreachable
        }

        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return@withContext Res.Unreachable
        // 正常接口一定有 tag_name；没有说明仓库还没发版本
        val tag = json.optString("tag_name").ifEmpty { null }
            ?: return@withContext Res.Failed("仓库还没有发布版本")
        val page = json.optString("html_url").ifEmpty { "https://github.com/wszz0304/fcm-keeper/releases" }
        val apk = runCatching {
            val arr = json.optJSONArray("assets") ?: return@runCatching null
            (0 until arr.length())
                .map { arr.getJSONObject(it).optString("browser_download_url") }
                .firstOrNull { it.endsWith(".apk", true) }
        }.getOrNull()
        val notes = json.optString("body").orEmpty().trim().let {
            if (it.length > 600) it.take(600) + "…" else it
        }

        val mine = currentVersion(ctx)
        val res = if (isNewer(tag, mine)) Res.New(tag, apk ?: page, notes) else Res.Latest(tag)
        android.util.Log.i("Keeper", "检查更新：远端 $tag，本地 $mine → " +
            if (res is Res.New) "有新版本 ${res.url}" else "已是最新")
        res
    }

    /** v0.9.2 / 0.9.2 / 0.10.0-beta 都能比较，只看前三段数字 */
    fun isNewer(remote: String, mine: String): Boolean {
        val a = nums(remote)
        val b = nums(mine)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun nums(v: String): List<Int> =
        Regex("\\d+").findAll(v).map { it.value.toIntOrNull() ?: 0 }.take(3).toList()

    /** 交给默认浏览器；系统会自己弹「用哪个应用打开」或直接用 Chrome */
    fun open(ctx: Context, url: String) {
        runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private class NetDown : Exception()

    /** 403 / 429：GitHub 按 IP 限流，不是网络不通，给一句实话 */
    private class RateLimit : Exception()

    private fun fetch(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "fcm-monitor-update-check")
        }
        try {
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                throw NetDown()
            }
            if (code == 404) return "{}" // 仓库还没有发布：走 Failed 分支，不算网络问题
            if (code == 403 || code == 429) throw RateLimit()
            if (code !in 200..299) throw NetDown()
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}