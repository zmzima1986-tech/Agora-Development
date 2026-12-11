package com.newoether.agora.sandbox

import android.content.Context
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.channels.Channel

/** stdin frames reach only the requested live guest terminal. No input transcript is persisted. */
internal class ProjectPty(private val context: Context) {
    private class Session(val project: String) {
        val frames = Channel<String>(16)
        @Volatile var ready = false
    }
    private val sessions = ConcurrentHashMap<String, Session>()
    private val bridge by lazy { context.assets.open("project_pty.py").bufferedReader().use { it.readText() } }
    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    fun ready(project: String, job: String) = sessions[job]?.let { it.project == project && it.ready } == true

    private fun send(project: String, job: String, frame: String) {
        val session = sessions[job]
        check(session != null && session.project == project && session.ready) { "PTY is not accepting input" }
        check(session.frames.trySend(frame).isSuccess) { "Terminal input queue is full or closed" }
    }
    fun input(project: String, job: String, text: String) {
        val bytes = text.toByteArray()
        require(bytes.size in 1..4096)
        send(project, job, "D " + Base64.getEncoder().encodeToString(bytes))
    }
    fun resize(project: String, job: String, rows: Int, cols: Int) {
        require(rows in 2..500 && cols in 2..500)
        send(project, job, "W $rows $cols")
    }

    suspend fun execute(run: ProjectJobRun, build: (String) -> ProcessBuilder,
        started: (SandboxProcessIdentity?) -> Unit, output: (String) -> Unit): SandboxManager.SandboxResult {
        val command = "command -v python3 >/dev/null || { echo 'PTY requires Python 3 in guest Linux'; exit 127; }; " +
            "exec python3 -I -S -u -c ${quote(bridge)} ${quote(run.command)}"
        val session = Session(run.project)
        check(sessions.putIfAbsent(run.id, session) == null)
        var prefix = ""
        val marker = "AGORA_PTY_READY\n"
        val feed: suspend (OutputStream) -> Unit = { stream ->
            for (frame in session.frames) {
                stream.write((frame + "\n").toByteArray(Charsets.US_ASCII))
                stream.flush()
            }
        }
        try {
            return SandboxProcessRunner.execute(build(command), run.timeoutMs, started, { chunk ->
                if (session.ready) output(chunk) else {
                    val text = prefix + chunk
                    val at = text.indexOf(marker)
                    if (at >= 0) {
                        session.ready = true
                        prefix = ""
                        output(text.removeRange(at, at + marker.length))
                    } else {
                        val retained = (1 until marker.length).lastOrNull { text.endsWith(marker.take(it)) } ?: 0
                        prefix = text.takeLast(retained)
                        output(text.dropLast(retained))
                    }
                }
            }, feed)
        } finally {
            sessions.remove(run.id, session)
            session.frames.close()
            if (prefix.isNotEmpty()) output(prefix)
        }
    }
}
