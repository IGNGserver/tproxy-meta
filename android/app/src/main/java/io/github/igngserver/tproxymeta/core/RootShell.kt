package io.github.igngserver.tproxymeta.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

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
            var process: Process? = null
            try {
                process = ProcessBuilder("su", "-c", cmd).start()
                val proc = process

                val outBuf = ByteArrayOutputStream()
                val errBuf = ByteArrayOutputStream()

                val outThread = Thread {
                    try {
                        proc.inputStream.copyTo(outBuf)
                    } catch (_: Throwable) {
                    }
                }
                val errThread = Thread {
                    try {
                        proc.errorStream.copyTo(errBuf)
                    } catch (_: Throwable) {
                    }
                }
                outThread.start()
                errThread.start()

                if (stdin != null) {
                    val inThread = Thread {
                        try {
                            proc.outputStream.use { os ->
                                os.write(stdin.toByteArray(Charsets.UTF_8))
                                os.flush()
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    inThread.start()
                    inThread.join(timeoutMs)
                } else {
                    try {
                        proc.outputStream.close()
                    } catch (_: Throwable) {
                    }
                }

                val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    return@withContext ExecResult(-1, "", "Command timed out")
                }

                outThread.join(3_000)
                errThread.join(3_000)

                ExecResult(
                    exitCode = proc.exitValue(),
                    stdout = outBuf.toString(Charsets.UTF_8.name()),
                    stderr = errBuf.toString(Charsets.UTF_8.name())
                )
            } catch (t: Throwable) {
                process?.destroyForcibly()
                ExecResult(-1, "", t.message ?: t.javaClass.simpleName)
            }
        }
}
