package com.gao.fcmmonitor

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 与手机上的 fcm-keeper 守护程序交互；所有调用都会阻塞，必须在后台线程执行。
 *
 * 提权方式由 [Priv] 决定：优先 root，其次 Shizuku。两种模式的数据目录不同——
 * root 用 /data/adb/fcm-keeper（持久、不进 GC），Shizuku 用 shell 可写的 /data/local/tmp/fcm-keeper。
 */
object Keeper {
    private const val DIR_ROOT = "/data/adb/fcm-keeper"
    private const val DIR_SHELL = "/data/local/tmp/fcm-keeper"

    data class Result(val code: Int, val out: String)

    fun mode(): Priv.Mode = Priv.resolve()

    /** 目录按实际身份选：Shizuku 也可能给到 root，这时照样用 /data/adb。 */
    fun dataDir(): String = if (Priv.effectiveRoot()) DIR_ROOT else DIR_SHELL

    private fun bin() = dataDir() + "/fcm-keeper-run"

    /** 用环境变量把数据目录传给二进制，免得每个子命令都拼参数 */
    private fun call(sub: String, timeout: Long = 40): Result = Priv.exec(
        "FCM_KEEPER_DIR=${dataDir()} ${bin()} $sub", timeout
    ).let { Result(it.code, it.text) }

    fun hasRoot(): Boolean = Priv.hasRoot()

    /** 返回监控快照；没有提权或守护程序未安装时返回 null 和原因。 */
    fun snapshot(): Pair<JSONObject?, String> {
        if (mode() == Priv.Mode.NONE) return null to "未取得 root，也没有 Shizuku 授权"
        val r = call("snapshot")
        if (r.code != 0) return null to r.out.ifEmpty { "退出码 ${r.code}" }
        val line = r.out.lines().lastOrNull { it.startsWith("{") } ?: return null to "输出不是 JSON"
        return try { JSONObject(line) to "" } catch (e: Exception) { null to "JSON 解析失败" }
    }

    private val ASSETS = listOf("fcm-keeper", "start.sh", "stop.sh")

    /** 自适应保活（港版）与它的空闲轻巡检开关，值存在 App 的 prefs 里 */
    const val KEY_ADAPT = "adaptive"
    const val KEY_ADAPT_LIGHT = "adapt_light"

    /**
     * 把 APK 内置的守护程序释放到数据目录并启动。
     * root 模式放私有目录（root 能读）；Shizuku 是 shell 用户，只能读外部私有目录，
     * 由 shell 自己 cp 到 /data/local/tmp。运行版本与内置版本不同时先停再换。
     */
    fun start(ctx: Context): Result {
        val useShizuku = !Priv.effectiveRoot()
        val stage = (if (useShizuku) ctx.getExternalFilesDir("bin") else File(ctx.filesDir, "bin"))
            ?: File(ctx.filesDir, "bin")
        try {
            stage.mkdirs()
            for (name in ASSETS) {
                ctx.assets.open(name).use { input ->
                    File(stage, name).outputStream().use { input.copyTo(it) }
                }
            }
        } catch (e: Exception) {
            return Result(-1, "释放内置守护程序失败：${e.message}")
        }
        val src = stage.absolutePath
        val d = dataDir()
        val script = """
            set -e
            D=$d
            SRC=$src
            mkdir -p ${'$'}D
            cp ${'$'}SRC/start.sh ${'$'}SRC/stop.sh ${'$'}D/ && chmod 755 ${'$'}D/start.sh ${'$'}D/stop.sh
            if ! cmp -s ${'$'}SRC/fcm-keeper ${'$'}D/fcm-keeper-run; then
              sh ${'$'}D/stop.sh ${'$'}D >/dev/null 2>&1 || true
              cp ${'$'}SRC/fcm-keeper ${'$'}D/fcm-keeper-run.new && chmod 755 ${'$'}D/fcm-keeper-run.new \
                && mv -f ${'$'}D/fcm-keeper-run.new ${'$'}D/fcm-keeper-run
              echo "已更新守护程序 ${'$'}(${'$'}D/fcm-keeper-run version)"
            fi
            sh ${'$'}D/start.sh ${'$'}D
        """.trimIndent()
        val res = Priv.exec(script, 60).let { Result(it.code, it.text) }
        if (res.code == 0) {
            // 守护进程起来了，把 App 里的两个开关落到数据目录（自适应 / 轻巡检）
            val sp = ctx.getSharedPreferences(MonitorService.PREFS, Context.MODE_PRIVATE)
            if (sp.getBoolean(KEY_ADAPT, false)) setAdaptive(true)
            if (!sp.getBoolean(KEY_ADAPT_LIGHT, true)) setLight(false) else setLight(true)
        }
        return res
    }

    /**
     * 自适应模式：数据目录里放一个 adaptive 文件即开启，守护每轮 stat 一次，不用重启。
     * 关掉就是删文件，守护立刻回到常规 / 低功耗逻辑。
     */
    fun setAdaptive(on: Boolean): Result {
        val d = dataDir()
        val cmd = if (on) "mkdir -p $d && : > $d/adaptive" else "rm -f $d/adaptive"
        return Priv.exec(cmd).let { Result(it.code, it.text) }
    }

    /** 空闲轻巡检：默认开（没有 no-light 文件）；关掉时放 no-light 文件，空闲也走完整巡检 */
    fun setLight(on: Boolean): Result {
        val d = dataDir()
        val cmd = if (on) "rm -f $d/no-light" else "mkdir -p $d && : > $d/no-light"
        return Priv.exec(cmd).let { Result(it.code, it.text) }
    }

    fun stop(): Result = Priv.exec("sh ${dataDir()}/stop.sh ${dataDir()}")
        .let { Result(it.code, it.text) }

    fun checkNow(): Result = Priv.exec(
        "FCM_KEEPER_DIR=${dataDir()} ${bin()} samsung fix; " +
            "FCM_KEEPER_DIR=${dataDir()} ${bin()} fw-ensure", 60
    ).let { Result(it.code, it.text) }

    /**
     * 把要长期维持的 FCM 应用清单写给守护程序（fcm-apps.txt），并打上 keep 标记。
     * 守护程序每轮按它把被系统改回去的白名单 / standby 分组再改回来。
     */
    fun syncApps(pkgs: List<String>): Boolean {
        if (pkgs.isEmpty()) return false
        val d = dataDir()
        val sb = StringBuilder("mkdir -p $d; : > $d/fcm-apps.txt\n")
        for (p in pkgs) sb.append("echo ").append(p).append(" >> ").append(d).append("/fcm-apps.txt\n")
        sb.append("touch $d/fcm-apps.keep")
        return Priv.exec(sb.toString(), 30).code == 0
    }

    /** 关掉自动维持：删掉 keep 标记，清单留着下次开回来用。 */
    fun clearApps(): Boolean =
        Priv.exec("rm -f ${dataDir()}/fcm-apps.keep", 20).code == 0

    fun log(lines: Int = 200): String = Priv.exec("tail -n $lines ${dataDir()}/events.log")
        .text
}
