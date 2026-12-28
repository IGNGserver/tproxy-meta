package io.github.igngserver.tproxymeta.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

data class ExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val isSuccess: Boolean get() = exitCode == 0
}

object RootShell {
    const val CTL_PATH = "/data/adb/modules/tproxy_meta/ctl.sh"

    fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\"'\"'") + "'"

    suspend fun checkRoot(): Boolean = withContext(Dispatchers.IO) {
        try {
            val res = exec("id -u", timeoutMs = 5_000)
            res.isSuccess && res.stdout.trim() == "0"
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun ctl(vararg args: String, stdin: String? = null, timeoutMs: Long = 25_000): ExecResult {
        val cmd = buildString {
            append("sh ")
            append(CTL_PATH)
            for (a in args) {
                append(' ')
                append(shellQuote(a))
            }
        }
        return exec(cmd, stdin = stdin, timeoutMs = timeoutMs)
    }

    suspend fun exec(cmd: String, stdin: String? = null, timeoutMs: Long = 20_000): ExecResult =
        withContext(Dispatchers.IO) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            fun remaining() = (deadline - System.nanoTime()).coerceAtLeast(0)
            var process: Process? = null
            try {
                val proc = ProcessBuilder("su", "-c", cmd).start()
                process = proc
                val out = ByteArrayOutputStream()
                val err = ByteArrayOutputStream()
                val ioFailed = AtomicBoolean()
                fun pump(block: () -> Unit) = thread(isDaemon = true) {
                    try {
                        block()
                    } catch (_: java.io.IOException) {
                        ioFailed.set(true)
                    }
                }
                val streams = listOf(
                    pump { proc.inputStream.use { it.copyTo(out) } },
                    pump { proc.errorStream.use { it.copyTo(err) } },
                    pump { proc.outputStream.use { if (stdin != null) it.write(stdin.toByteArray()) } }
                )
                if (!proc.waitFor(remaining(), TimeUnit.NANOSECONDS)) {
                    proc.destroyForcibly()
                    return@withContext ExecResult(-1, "", "Root 命令超时，请刷新运行状态")
                }
                for (stream in streams) {
                    TimeUnit.NANOSECONDS.timedJoin(stream, remaining())
                    if (stream.isAlive) return@withContext ExecResult(-1, "", "Root 数据传输超时")
                }
                if (proc.exitValue() == 0 && ioFailed.get()) {
                    return@withContext ExecResult(-1, "", "Root 数据传输不完整")
                }
                ExecResult(proc.exitValue(), out.toString("UTF-8"), err.toString("UTF-8"))
            } catch (e: Exception) {
                process?.destroyForcibly()
                ExecResult(-1, "", e.message ?: e.javaClass.simpleName)
            }
        }
}
