package com.gao.fcmmonitor

import android.content.Context
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 提权入口：优先 root，其次 Shizuku。
 *
 * root 走 su，命令在全局挂载命名空间执行（守护程序改 hosts 才能对所有 App 生效）；
 * Shizuku 走 shell 用户（uid 2000），能读 dumpsys、发广播，但没有 CAP_NET_ADMIN，
 * 改 iptables / 挂载 hosts / ss -K 都做不了，守护程序会按 shell 模式降级。
 */
object Priv {
    enum class Mode(val label: String) { ROOT("root"), SHIZUKU("Shizuku"), NONE("未授权") }

    data class Out(val code: Int, val text: String)

    const val SHIZUKU_REQ = 4213

    // 应用进程的 PATH 里不一定有 su（KernelSU 的 su 在 /data/adb/ksu/bin），逐个探测
    private val suPaths = listOf(
        "/system/bin/su", "/data/adb/ksu/bin/su", "/debug_ramdisk/su", "/system/xbin/su", "su"
    )
    private fun suPath(): String = suPaths.firstOrNull { File(it).exists() } ?: "su"

    @Volatile private var rootOk: Boolean? = null
    @Volatile private var effRoot: Boolean? = null
    @Volatile private var ctx: Context? = null
    @Volatile var mode: Mode = Mode.NONE
        private set

    /** 绑一下 Application Context，用来读「提权方式」偏好；服务与界面启动时各调一次。 */
    fun attach(c: Context) {
        ctx = c.applicationContext
    }

    private fun prefs() = ctx?.getSharedPreferences(MonitorService.PREFS, Context.MODE_PRIVATE)

    /** 用户选定的提权方式：auto（默认，root 优先）/ root / shizuku。 */
    fun preferred(): String =
        prefs()?.getString(MonitorService.KEY_PRIV, MonitorService.PRIV_AUTO) ?: MonitorService.PRIV_AUTO

    fun setPreferred(v: String) {
        prefs()?.edit()?.putString(MonitorService.KEY_PRIV, v)?.apply()
        mode = Mode.NONE
    }

    /**
     * 每次打开界面时校正一次：选定的方式不可用时退回「自动」，
     * 免得用户看到「仅 Shizuku」却其实是 root 在干活。返回被退回的旧选项。
     */
    fun normalizeOnStart(): String? {
        val p = preferred()
        val bad = when (p) {
            MonitorService.PRIV_ROOT -> !hasRoot()
            MonitorService.PRIV_SHIZUKU -> !shizukuGranted()
            else -> false
        }
        if (!bad) return null
        setPreferred(MonitorService.PRIV_AUTO)
        return p
    }

    fun reset() {
        rootOk = null
        effRoot = null
        mode = Mode.NONE
    }

    /**
     * 命令实际是否以 root 身份跑。
     * Shizuku 以 root 启动时（服务端由 root 拉起）通道里就是 uid 0，
     * 这时数据目录、防火墙这些都能按 root 模式用，不能只看授权方式。
     */
    fun effectiveRoot(): Boolean {
        effRoot?.let { return it }
        val r = when (resolve()) {
            Mode.ROOT -> true
            Mode.SHIZUKU -> {
                val o = shizukuExec("id -u", 15)
                o.code == 0 && o.text.trim().lines().lastOrNull() == "0"
            }
            Mode.NONE -> false
        }
        effRoot = r
        return r
    }

    fun hasRoot(): Boolean {
        rootOk?.let { return it }
        val r = try {
            val p = ProcessBuilder(suPath(), "-c", "id -u").redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            val ok = p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0 && out.lines().lastOrNull() == "0"
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
            ok
        } catch (e: Exception) {
            false
        }
        rootOk = r
        return r
    }

    fun shizukuRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun shizukuGranted(): Boolean = shizukuRunning() && runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** 返回给界面看的反馈文案，成功提交返回空串。 */
    fun requestShizuku(): String {
        if (!shizukuRunning()) return "Shizuku 服务未运行"
        if (shizukuGranted()) return "已经授权过了"
        return runCatching {
            Shizuku.requestPermission(SHIZUKU_REQ); ""
        }.getOrElse { "申请失败：" + (it.message ?: it.javaClass.simpleName) }
    }

    /** 按用户选择解析实际可用的提权方式：默认自动（root 优先），选定的不可用时也退回自动。 */
    fun resolve(): Mode {
        val pref = preferred()
        mode = when (pref) {
            MonitorService.PRIV_ROOT -> when {
                hasRoot() -> Mode.ROOT
                shizukuGranted() -> Mode.SHIZUKU
                else -> Mode.NONE
            }
            MonitorService.PRIV_SHIZUKU -> when {
                shizukuGranted() -> Mode.SHIZUKU
                hasRoot() -> Mode.ROOT
                else -> Mode.NONE
            }
            else -> when {
                hasRoot() -> Mode.ROOT
                shizukuGranted() -> Mode.SHIZUKU
                else -> Mode.NONE
            }
        }
        return mode
    }

    fun exec(cmd: String, timeoutSec: Long = 40): Out = when (resolve()) {
        Mode.ROOT -> rootExec(cmd, timeoutSec)
        Mode.SHIZUKU -> shizukuExec(cmd, timeoutSec)
        Mode.NONE -> Out(-1, "未取得 root，也没有 Shizuku 授权")
    }

    private fun collect(p: Process, timeoutSec: Long): Out {
        val sb = StringBuilder()
        val t = Thread { runCatching { sb.append(p.inputStream.bufferedReader().readText()) } }.apply { start() }
        val err = Thread { runCatching { sb.append(p.errorStream.bufferedReader().readText()) } }.apply { start() }
        // Shizuku 的远程 Process 没实现带超时的 waitFor，只能自己轮询 exitValue
        val deadline = System.currentTimeMillis() + timeoutSec * 1000
        var code: Int? = null
        while (System.currentTimeMillis() < deadline) {
            try {
                code = p.exitValue(); break
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                // 本地进程抛 IllegalThreadStateException，Shizuku 远程进程抛 IllegalStateException
                Thread.sleep(40)
            }
        }
        if (code == null) {
            runCatching { p.destroyForcibly() }
            t.join(1500); err.join(1500)
            return Out(-2, "超时")
        }
        t.join(2000); err.join(2000)
        return Out(code, sb.toString().trim())
    }

    private fun rootExec(cmd: String, timeoutSec: Long): Out = try {
        // -M 让命令在全局挂载命名空间执行，守护进程改 hosts 才能对所有 App 生效
        collect(ProcessBuilder(suPath(), "-M", "-c", cmd).start(), timeoutSec)
    } catch (e: Exception) {
        Out(-1, e.message ?: "无法执行 su")
    }

    /**
     * Shizuku 13.x 把 newProcess 收成了私有静态方法（官方推荐写 UserService），
     * 这里直接反射调用，免去多一个 aidl 服务的样板代码。
     */
    private fun shizukuProcess(cmd: Array<String>): Process {
        val cls = Class.forName("rikka.shizuku.Shizuku")
        val m = cls.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        )
        m.isAccessible = true
        return m.invoke(null, cmd, null, null) as Process
    }

    /** 自检：走一次 Shizuku 通道，确认反射可用、shell 身份能跑命令。 */
    fun shizukuSelfCheck(): String {
        if (!shizukuGranted()) return "Shizuku 未授权"
        val o = shizukuExec("id -u", 15)
        val u = o.text.trim().lines().lastOrNull().orEmpty()
        if (o.code != 0 || u.isEmpty()) return "Shizuku 通道异常：${o.text.take(60)}"
        return if (u == "0") "Shizuku 通道正常（root 身份，全功能可用）"
        else "Shizuku 通道正常（shell 身份 uid $u，仅监控与重连）"
    }

    private fun shizukuExec(cmd: String, timeoutSec: Long): Out = try {
        collect(shizukuProcess(arrayOf("sh", "-c", cmd)), timeoutSec)
    } catch (e: Exception) {
        Out(-1, "Shizuku 执行失败：${e.cause?.message ?: e.message}")
    }
}
