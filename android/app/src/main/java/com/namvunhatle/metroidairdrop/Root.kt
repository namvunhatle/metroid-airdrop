package com.namvunhatle.metroidairdrop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** One-shot root commands through `su -c`. Every call has a hard timeout. */
object Root {
    data class Out(val code: Int, val text: String) {
        val ok get() = code == 0
    }

    const val NO_ROOT = -2
    const val TIMEOUT = -1

    fun runBlocking(cmd: String, timeoutMs: Long = 20_000, onLine: ((String) -> Unit)? = null): Out {
        val proc = try {
            ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        } catch (e: Exception) {
            return Out(NO_ROOT, "su unavailable: ${e.message}")
        }
        proc.outputStream.close()
        val sb = StringBuilder()
        val reader = Thread {
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(sb) { sb.appendLine(line) }
                    onLine?.invoke(line)
                }
            }
        }.also { it.isDaemon = true; it.start() }
        val done = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!done) {
            proc.destroyForcibly()
            reader.join(500)
            return Out(TIMEOUT, synchronized(sb) { sb.toString() } + "\n[timed out after ${timeoutMs / 1000}s]")
        }
        reader.join(1500)
        return Out(proc.exitValue(), synchronized(sb) { sb.toString() })
    }

    suspend fun run(cmd: String, timeoutMs: Long = 20_000, onLine: ((String) -> Unit)? = null): Out =
        withContext(Dispatchers.IO) { runBlocking(cmd, timeoutMs, onLine) }

    fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
