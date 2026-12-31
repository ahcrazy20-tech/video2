package com.ahcrazy.video2.data.dubbing

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.data.DiagLog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Speaks one prepared line with the offline voices. */
internal interface SupertonicVoice : AutoCloseable {
    /** [slotSeconds] > 0: the room the line has; the voice then speaks at the pace that fits it (within natural limits). */
    fun speak(prepared: String, voice: String, output: File, check: () -> Unit = {}, slotSeconds: Double = 0.0)
}

/** The voice process died (a crash in the native model runtime) instead of answering. */
internal class SupertonicProcessDied : DubFailure(DubIssue.OFFLINE_CRASH)

/** How cautious the model runtime is run, escalated after every crash: 0 = default, 1 = basic graph optimisation, 2 = none and one thread. */
internal object SupertonicSafety {
    private const val PREFS = "offline-voices"
    fun level(context: Context): Int = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("safety", 0).coerceIn(0, 2)
    fun escalate(context: Context): Int {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = (p.getInt("safety", 0) + 1).coerceAtMost(2)
        p.edit().putInt("safety", next).apply()
        return next
    }
    fun reset(context: Context) { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("safety").apply() }
}

/**
 * The offline voice model runs in its own process (":tts"), so a native crash in the model runtime ends only that process:
 * the dub gets [SupertonicProcessDied] for the line, the app stays open and the next try uses a more cautious setting.
 */
internal class SupertonicService : Service() {
    private val thread = HandlerThread("supertonic").apply { start() }
    private var engine: SupertonicEngine? = null
    private var embedder: SpeakerEmbedder? = null
    private var level = -1
    private val egyptian = EgyptianSynthesisWorker(application = { applicationContext })
    private val egyptianJobs = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicBoolean>()

    private val handler = object : Handler(thread.looper) {
        override fun handleMessage(msg: Message) {
            val reply = msg.replyTo ?: return
            val data = msg.data
            val answer = Message.obtain(null, MSG_RESULT, msg.arg1, 0)
            try {
                when (msg.what) {
                    MSG_SPEAK -> {
                        egyptian.release()
                        val wanted = data.getInt("level")
                        if (engine == null || level != wanted) { engine?.close(); engine = SupertonicEngine(applicationContext, wanted); level = wanted }
                        engine!!.speak(data.getString("text")!!, data.getString("voice")!!, File(data.getString("out")!!), slotSeconds = data.getDouble("slot", 0.0))
                        answer.data = Bundle().apply { putBoolean("ok", true) }
                    }
                    MSG_EGYPTIAN_SPEAK -> {
                        val token = data.getString("token") ?: error("Missing synthesis token")
                        val cancelled = egyptianJobs[token] ?: error("Missing synthesis job")
                        try {
                            engine?.close(); engine = null; level = -1
                            embedder?.close(); embedder = null
                            val metrics = egyptian.speak(token, cancelled, data)
                            answer.data = Bundle().apply {
                                putBoolean("ok", true)
                                putLong("elapsedMs", metrics.elapsedMs); putLong("loadMs", metrics.loadMs)
                                putLong("pssKb", metrics.pssKb); putLong("bytes", metrics.bytes)
                            }
                        } finally { egyptianJobs.remove(token) }
                    }
                    MSG_EMBED -> {
                        egyptian.release()
                        val e = embedder ?: SpeakerEmbedder(applicationContext).also { embedder = it }
                        val vector = e.embed(data.getShortArray("pcm")!!)
                        answer.data = Bundle().apply { putBoolean("ok", true); if (vector != null) putFloatArray("vector", vector) }
                    }
                    else -> return
                }
            } catch (e: Throwable) {
                answer.data = Bundle().apply { putBoolean("ok", false); putString("error", "${e.javaClass.simpleName}: ${e.message}") }
            }
            try { reply.send(answer) } catch (_: Exception) { }
        }
    }
    // Cancellation reaches the service main looper even during blocking native synthesis.
    private val messenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val token = msg.data.getString("token")
            if (msg.what == MSG_EGYPTIAN_CANCEL) {
                token?.let { egyptianJobs[it]?.set(true); egyptian.cancel(it) }
                return
            }
            if (msg.what == MSG_EGYPTIAN_SPEAK && token != null)
                egyptianJobs[token] = java.util.concurrent.atomic.AtomicBoolean(false)
            handler.sendMessage(Message.obtain(msg))
        }
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        egyptianJobs.forEach { (token, flag) -> flag.set(true); egyptian.cancel(token) }
        // Closing ONNX can wait for a native inference. Never hold the voice service main thread there.
        handler.post {
            runCatching { egyptian.release() }
            runCatching { engine?.close() }
            runCatching { embedder?.close() }
            thread.quitSafely()
        }
        super.onDestroy()
    }

    companion object {
        const val MSG_SPEAK = 1
        const val MSG_RESULT = 2
        const val MSG_EMBED = 3
        const val MSG_EGYPTIAN_SPEAK = 4
        const val MSG_EGYPTIAN_CANCEL = 5
    }
}

/** Set when the voice process died during this app run, so a later step can say why something it needed is missing. */
internal object VoiceProcessHealth { @Volatile var crashed = false }

/** The app side of [SupertonicService]: blocking calls (use from a background dispatcher), one at a time. */
internal open class OnnxRemote(context: Context) : AutoCloseable {
    protected val app: Context = context.applicationContext
    private val ids = AtomicInteger()
    @Volatile private var service: Messenger? = null
    @Volatile private var died = false
    @Volatile private var pending: Pair<Int, CountDownLatch>? = null
    @Volatile private var result: Bundle? = null
    private var bound = false

    private val replies = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what != SupertonicService.MSG_RESULT) return
            val waiting = pending ?: return
            if (waiting.first != msg.arg1) return
            result = msg.data
            waiting.second.countDown()
        }
    })

    private val connection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) { service = Messenger(binder); connected.countDown() }
        override fun onServiceDisconnected(name: ComponentName?) {
            // Called when the voice process dies (a native crash), not only when it is stopped on purpose.
            died = true; service = null
            pending?.second?.countDown()
        }
    }
    private val connected = CountDownLatch(1)

    private fun connect() {
        if (service != null) return
        if (!bound) {
            bound = app.bindService(Intent(app, SupertonicService::class.java), connection, Context.BIND_AUTO_CREATE)
            if (!bound) throw IllegalStateException("can't start the voice process")
        }
        if (!connected.await(20, TimeUnit.SECONDS)) throw IllegalStateException("the voice process did not start")
    }

    /** Sends one request and waits for its answer. Throws [SupertonicProcessDied] when the process dies meanwhile. */
    @Synchronized protected fun request(what: Int, data: Bundle, check: () -> Unit): Bundle {
        if (died) throw SupertonicProcessDied()
        connect()
        val id = ids.incrementAndGet()
        val latch = CountDownLatch(1)
        result = null
        pending = id to latch
        val message = Message.obtain(null, what, id, 0).apply { replyTo = replies; this.data = data }
        // A living but wedged voice process is not a disconnect. Bound the wait as well as polling cancellation.
        val timeoutMs = when (what) {
            SupertonicService.MSG_EGYPTIAN_SPEAK -> 240_000L
            SupertonicService.MSG_SPEAK -> 120_000L
            else -> 60_000L
        }
        fun cancelEgyptian() {
            if (what != SupertonicService.MSG_EGYPTIAN_SPEAK) return
            val token = data.getString("token")
            runCatching {
                service?.send(Message.obtain(null, SupertonicService.MSG_EGYPTIAN_CANCEL).apply {
                    this.data = Bundle().apply { putString("token", token) }
                })
            }
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        try {
            (service ?: throw SupertonicProcessDied()).send(message)
            while (!latch.await(250, TimeUnit.MILLISECONDS)) {
                check()
                if (System.nanoTime() - deadline >= 0) {
                    cancelEgyptian()
                    died = true // this connection is no longer usable: a late reply must not satisfy a later request
                    if (what == SupertonicService.MSG_SPEAK) {
                        val next = SupertonicSafety.escalate(app)
                        DiagLog.log("dub", "local voice process did not reply in ${timeoutMs / 1000}s; next try uses safety level $next")
                    } else DiagLog.log("dub", "local voice/speaker request did not reply in ${timeoutMs / 1000}s")
                    throw DubFailure(DubIssue.SYNTHESIS)
                }
            }
        } catch (e: java.util.concurrent.CancellationException) {
            cancelEgyptian(); throw e
        } catch (e: android.os.RemoteException) {
            died = true
        } finally { pending = null }
        val answer = result
        if (died || answer == null) {
            VoiceProcessHealth.crashed = true
            val next = SupertonicSafety.escalate(app)
            DiagLog.log("dub", "voice process died (native crash); next try uses safety level $next")
            throw SupertonicProcessDied()
        }
        if (!answer.getBoolean("ok")) throw IllegalStateException(answer.getString("error") ?: "voice process error")
        return answer
    }

    override fun close() {
        if (bound) runCatching { app.unbindService(connection) }
        bound = false
    }
}

internal class SupertonicRemote(context: Context) : OnnxRemote(context), SupertonicVoice {
    private val level = SupertonicSafety.level(app)

    override fun speak(prepared: String, voice: String, output: File, check: () -> Unit, slotSeconds: Double) {
        request(SupertonicService.MSG_SPEAK, Bundle().apply {
            putString("text", prepared); putString("voice", voice); putString("out", output.absolutePath); putInt("level", level); putDouble("slot", slotSeconds)
        }, check)
    }
}

/** The speaker model, run in the voice process. */
internal class SupertonicRemoteEmbedder(context: Context) : OnnxRemote(context) {
    fun embed(pcm: ShortArray, check: () -> Unit = {}): FloatArray? = request(SupertonicService.MSG_EMBED, Bundle().apply { putShortArray("pcm", pcm) }, check)
        .getFloatArray("vector")
}
