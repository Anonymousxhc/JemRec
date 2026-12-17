package com.jemcik.jemrec.root

import android.content.Context
import androidx.core.content.edit
import com.jemcik.jemrec.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * The recorder run as root (`su`) instead of through Wireless debugging.
 *
 * Off by default. When on and su answers uid=0, [com.jemcik.jemrec.adb.AdbTransport]
 * sends its shell commands through `su -c` and reports connected, so setup,
 * the daemon launch, revive and the secure settings written over adb all work
 * without pairing or keeping a debugging connection on.
 *
 * su is asked off the main thread and the answer is kept in [active]: reading
 * a flag is all the connection checks pay for, and a `su` prompt the user has
 * not answered yet cannot stall them.
 */
internal
@android.annotation.SuppressLint("StaticFieldLeak") // holds only applicationContext
object RootMode {
    const val KEY = "root_recorder"
    private const val PROBE_EVERY_MS = 3_000L

    @Volatile private var app: Context? = null
    @Volatile private var active = false
    @Volatile private var lastProbe = 0L

    fun enabled(context: Context): Boolean =
        runCatching { Prefs.of(context).getBoolean(KEY, false) }.getOrDefault(false)

    fun enabled(): Boolean = app?.let(::enabled) ?: false

    fun setEnabled(context: Context, on: Boolean) {
        runCatching { Prefs.of(context).edit { putBoolean(KEY, on) } }
        app = context.applicationContext
        if (!on) active = false
    }

    /** Whether root mode is on and su last answered uid=0. */
    fun active(): Boolean = active

    fun init(context: Context) {
        app = context.applicationContext
        if (enabled(context)) Thread({ refresh(context, force = true) }, "jemrec-root-check").start()
    }

    /** Ask su whether it hands us root. Throttled unless [force]; off the main thread. */
    fun refresh(context: Context, force: Boolean = false) {
        app = context.applicationContext
        val now = System.currentTimeMillis()
        if (!force && now - lastProbe < PROBE_EVERY_MS) return
        lastProbe = now
        active = if (enabled(context)) canSu() else false
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        app?.let { refresh(it) }
    }

    /** Off the main thread. */
    fun canSu(): Boolean = runCatching {
        run("id", 5_000).lineSequence().any { line ->
            val s = line.trim()
            s.startsWith("uid=0(") || s == "uid=0"
        }
    }.getOrDefault(false)

    /** Run [command] as root, merged output, failing on a non-zero exit or timeout. */
    suspend fun exec(command: String, timeoutMs: Long = 15_000): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching { run(command, timeoutMs) }
        }

    /** PATH's su first; the fixed places Magisk, KernelSU and APatch put it
     *  after, for an app whose PATH does not carry it. */
    private val suPaths = listOf("su", "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/debug_ramdisk/su")

    private fun startSu(command: String): Process {
        var last: Throwable? = null
        for (path in suPaths) {
            if (path != "su" && !java.io.File(path).canExecute()) continue
            try {
                return ProcessBuilder(path, "-c", command).redirectErrorStream(true).start()
            } catch (e: java.io.IOException) {
                last = e
            }
        }
        throw last ?: error("no su binary found")
    }

    private fun run(command: String, timeoutMs: Long): String {
        val process = startSu(command)
        runCatching { process.outputStream.close() }
        val out = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(4096)
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        synchronized(out) { out.appendRange(buf, 0, n) }
                    }
                }
            }
        }
        reader.isDaemon = true
        reader.start()
        val exited = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!exited) {
            process.destroyForcibly()
            error("su timed out after $timeoutMs ms")
        }
        reader.join(1_000)
        val said = synchronized(out) { out.toString() }
        if (process.exitValue() != 0) {
            error(said.trim().ifBlank { "su exited ${process.exitValue()}" })
        }
        return said
    }
}
