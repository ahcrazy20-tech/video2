package com.ahcrazy.video2.data.separation

import com.ahcrazy.video2.data.avoidSmeKernels
import com.ahcrazy.video2.data.HlsAudioJoin
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.ahcrazy.video2.data.KeepAlive
import com.ahcrazy.video2.core.model.SavedVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Optional on-device "music and effects" track for a dubbed video. A small ONNX vocal-separation model (UVR MDX-Net
 * Kim_Vocal_2, ~67 MB, downloaded on demand and checked by SHA-256) estimates the voices of the original audio;
 * original minus voices is the instrumental track the player keeps under the dub. Everything runs locally. If
 * anything fails (weak phone, no space, model error), the player keeps using smart ducking of the original sound.
 */

sealed interface SeparationState {
    data object Idle : SeparationState
    data class Downloading(val progress: Double) : SeparationState
    data class Decoding(val progress: Double) : SeparationState
    data class Separating(val progress: Double, val etaSeconds: Int?) : SeparationState
    data class Failed(val reason: SeparationFailure) : SeparationState
}

enum class SeparationFailure(val ar: String, val en: String) {
    WEAK_DEVICE("الموبايل رامه قليلة لفصل الموسيقى. هنكمل بخفض صوت الأصل.", "This phone has too little memory to separate music. Smart ducking stays on."),
    STORAGE("المساحة مش كفاية لفصل الموسيقى.", "Not enough free storage to separate the music."),
    NOT_A_FILE("الفيديو ده مش ملف واحد (بث مقسّم)، فمش ممكن نفصل موسيقاه.", "This video is a segmented stream; its music can't be separated."),
    TOO_LONG("الفيديو أطول من ٩٠ دقيقة.", "The video is longer than 90 minutes."),
    DOWNLOAD("تنزيل موديل الفصل فشل. راجع النت وحاول تاني.", "Downloading the separation model failed. Check the connection and retry."),
    AUDIO("مقدرناش نقرا صوت الفيديو.", "The video's audio could not be read."),
    MODEL("موديل الفصل ما اشتغلش على الجهاز ده. هنكمل بخفض صوت الأصل.", "The separation model could not run on this device. Smart ducking stays on."),
}

private class SeparationException(val failure: SeparationFailure, cause: Throwable? = null) : Exception(failure.en, cause)

internal object SeparationModel {
    const val FILE_NAME = "Kim_Vocal_2.onnx"
    const val URL = "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/Kim_Vocal_2.onnx"
    const val SIZE = 66_759_214L
    const val SHA256 = "ce74ef3b6a6024ce44211a07be9cf8bc6d87728cc852a68ab34eb8e58cde9c8b"
    const val MIN_RAM_BYTES = 6L * 1024 * 1024 * 1024
    const val MAX_SECONDS = 90 * 60

    fun file(ctx: Context) = File(File(ctx.filesDir, "models/separation").apply { mkdirs() }, FILE_NAME)
}

class MusicSeparator(private val ctx: Context, private val musicDir: File) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = mutableMapOf<String, Job>()
    private val _states = MutableStateFlow<Map<String, SeparationState>>(emptyMap())
    val states: StateFlow<Map<String, SeparationState>> = _states.asStateFlow()

    fun musicFile(videoId: String): File = musicFileFor(musicDir, videoId)
    fun isReady(videoId: String) = musicFile(videoId).let { it.isFile && it.length() > 44 }

    private fun set(id: String, state: SeparationState) { _states.value = _states.value + (id to state) }

    @Synchronized fun start(video: SavedVideo) {
        if (jobs[video.id]?.isActive == true || isReady(video.id)) return
        val key = "music:${video.id}"
        KeepAlive.acquire(ctx, key, "جارٍ فصل الموسيقى عن الصوت في الخلفية")
        set(video.id, SeparationState.Downloading(0.0))
        jobs[video.id] = scope.launch {
            try {
                run(video)
                _states.value = _states.value - video.id
            } catch (e: CancellationException) {
                _states.value = _states.value - video.id
                throw e
            } catch (e: SeparationException) {
                set(video.id, SeparationState.Failed(e.failure))
            } catch (e: Throwable) {
                set(video.id, SeparationState.Failed(SeparationFailure.MODEL))
            } finally {
                KeepAlive.release(ctx, key)
            }
        }
    }

    @Synchronized fun cancel(videoId: String) { jobs[videoId]?.cancel() }

    @Synchronized fun clearFailure(videoId: String) {
        if (_states.value[videoId] is SeparationState.Failed) _states.value = _states.value - videoId
    }

    private suspend fun run(video: SavedVideo) = withContext(Dispatchers.IO) {
        val memory = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        if (memory.totalMem < SeparationModel.MIN_RAM_BYTES) throw SeparationException(SeparationFailure.WEAK_DEVICE)
        val saved = File(video.localPath)
        if (!saved.isFile) throw SeparationException(SeparationFailure.NOT_A_FILE)
        val input = if (!HlsAudioJoin.isPlaylist(saved)) saved else
            try { HlsAudioJoin.resolve(saved, File(ctx.cacheDir, "dub-hls/${video.id}")) { } }
            catch (e: Exception) { throw SeparationException(SeparationFailure.NOT_A_FILE) }
        val model = ensureModel { set(video.id, SeparationState.Downloading(it)) }
        val work = File(ctx.cacheDir, "separation/${video.id}").apply { deleteRecursively(); mkdirs() }
        val mix = File(work, "mix.pcm")
        val out = musicFile(video.id)
        val part = File(out.parentFile, out.name + ".part")
        try {
            val frames = decodeStereo(input, mix) { set(video.id, SeparationState.Decoding(it)) }
            if (frames > SeparationModel.MAX_SECONDS.toLong() * Mdx.SAMPLE_RATE) throw SeparationException(SeparationFailure.TOO_LONG)
            if (work.usableSpace + mix.length() < frames * 4 * 2) throw SeparationException(SeparationFailure.STORAGE)
            separate(model, mix, frames, part) { p, eta -> set(video.id, SeparationState.Separating(p, eta)) }
            if (!part.renameTo(out)) throw SeparationException(SeparationFailure.STORAGE)
        } finally {
            part.delete()
            work.deleteRecursively()
        }
        Unit
    }

    /** The model file, downloaded and verified on first use. */
    private suspend fun ensureModel(progress: (Double) -> Unit): File {
        val target = SeparationModel.file(ctx)
        if (target.isFile && target.length() == SeparationModel.SIZE) return target
        target.delete()
        if (target.parentFile!!.usableSpace < SeparationModel.SIZE * 2) throw SeparationException(SeparationFailure.STORAGE)
        val part = File(target.parentFile, target.name + ".part").apply { delete() }
        try {
            val request = Request.Builder().url(SeparationModel.URL).build()
            http.newCall(request).execute().use { res ->
                val body = res.body
                if (!res.isSuccessful || body == null) throw SeparationException(SeparationFailure.DOWNLOAD)
                val digest = MessageDigest.getInstance("SHA-256")
                var done = 0L
                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n); digest.update(buffer, 0, n)
                            done += n
                            progress((done.toDouble() / SeparationModel.SIZE).coerceIn(0.0, 1.0))
                        }
                    }
                }
                val hex = digest.digest().joinToString("") { "%02x".format(it) }
                if (done != SeparationModel.SIZE || hex != SeparationModel.SHA256) throw SeparationException(SeparationFailure.DOWNLOAD)
            }
            if (!part.renameTo(target)) throw SeparationException(SeparationFailure.STORAGE)
            return target
        } catch (e: java.io.IOException) {
            throw SeparationException(SeparationFailure.DOWNLOAD, e)
        } finally { part.delete() }
    }

    /** Decodes the first audio track to 44.1 kHz stereo 16-bit PCM (interleaved, little endian); returns the frame count. */
    private suspend fun decodeStereo(input: File, output: File, progress: (Double) -> Unit): Long {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(input.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw SeparationException(SeparationFailure.AUDIO)
            val format = extractor.getTrackFormat(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            if (durationUs > SeparationModel.MAX_SECONDS * 1_000_000L) throw SeparationException(SeparationFailure.TOO_LONG)
            extractor.selectTrack(track)
            val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
            var frames = 0L
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val resampler = StereoResampler(Mdx.SAMPLE_RATE)
                BufferedOutputStream(FileOutputStream(output), 1 shl 20).use { stream ->
                    val info = MediaCodec.BufferInfo()
                    var inputDone = false
                    var outputDone = false
                    var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    var float = false
                    var idleSince = System.nanoTime()
                    val pair = ByteArray(4)
                    fun emit(l: Float, r: Float) {
                        val a = (l.coerceIn(-1f, 1f) * 32767f).roundToInt(); val b = (r.coerceIn(-1f, 1f) * 32767f).roundToInt()
                        pair[0] = a.toByte(); pair[1] = (a shr 8).toByte(); pair[2] = b.toByte(); pair[3] = (b shr 8).toByte()
                        stream.write(pair); frames++
                    }
                    while (!outputDone) {
                        coroutineContext.ensureActive()
                        if (!inputDone) {
                            val i = codec.dequeueInputBuffer(5_000)
                            if (i >= 0) {
                                val buf = checkNotNull(codec.getInputBuffer(i)).apply { clear() }
                                val n = extractor.readSampleData(buf, 0)
                                if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                                else { codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                                idleSince = System.nanoTime()
                            }
                        }
                        val o = codec.dequeueOutputBuffer(info, 10_000)
                        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val f = codec.outputFormat
                            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            resampler.setInputRate(rate)
                        } else if (o >= 0) {
                            try {
                                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                    val buf = checkNotNull(codec.getOutputBuffer(o)).order(ByteOrder.LITTLE_ENDIAN)
                                    buf.position(info.offset); buf.limit(info.offset + info.size)
                                    val ch = max(1, channels)
                                    val frame = FloatArray(ch)
                                    while (buf.remaining() >= (if (float) 4 else 2) * ch) {
                                        for (c in 0 until ch) frame[c] = if (float) buf.getFloat() else buf.getShort() / 32768f
                                        val (l, r) = downmix(frame)
                                        resampler.push(l, r, ::emit)
                                    }
                                    if (durationUs > 0) progress((info.presentationTimeUs.toDouble() / durationUs).coerceIn(0.0, 1.0))
                                }
                                outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            } finally { codec.releaseOutputBuffer(o, false) }
                            idleSince = System.nanoTime()
                        } else if (System.nanoTime() - idleSince > 20_000_000_000L) throw SeparationException(SeparationFailure.AUDIO)
                    }
                }
            } finally { runCatching { codec.stop() }; codec.release() }
            if (frames == 0L) throw SeparationException(SeparationFailure.AUDIO)
            return frames
        } catch (e: SeparationException) { throw e }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw SeparationException(SeparationFailure.AUDIO, e) }
        finally { extractor.release() }
    }

    private fun downmix(s: FloatArray): Pair<Float, Float> = when {
        s.size == 1 -> s[0] to s[0]
        s.size == 6 -> { // 5.1: L R C LFE Ls Rs
            val c = s[2] * 0.707f
            (s[0] + c + s[4] * 0.707f) * 0.6f to (s[1] + c + s[5] * 0.707f) * 0.6f
        }
        else -> s[0] to s[1]
    }

    /**
     * Runs the model over the decoded mix window by window and writes (mix - voices) as a 16-bit stereo WAV. Each window
     * is [Mdx.CHUNK] samples with [Mdx.TRIM] samples of context on both sides, and keeps its middle [Mdx.GEN] samples.
     */
    private suspend fun separate(model: File, mix: File, frames: Long, out: File, progress: (Double, Int?) -> Unit) {
        val env = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            avoidSmeKernels()
        }
        val session = try { env.createSession(model.absolutePath, options) } catch (e: Throwable) { throw SeparationException(SeparationFailure.MODEL, e) }
        try {
            val stft = MdxStft()
            val input = FloatArray(Mdx.TENSOR_SIZE)
            val output = FloatArray(Mdx.TENSOR_SIZE)
            val left = FloatArray(Mdx.CHUNK); val right = FloatArray(Mdx.CHUNK)
            val vl = FloatArray(Mdx.CHUNK); val vr = FloatArray(Mdx.CHUNK)
            val shape = longArrayOf(1, 4, Mdx.DIM_F.toLong(), Mdx.DIM_T.toLong())
            val windows = ((frames + Mdx.GEN - 1) / Mdx.GEN).toInt()
            val started = System.nanoTime()
            RandomAccessFile(mix, "r").use { source ->
                RandomAccessFile(out, "rw").use { sink ->
                    sink.setLength(0)
                    sink.write(ByteArray(WAV_HEADER))
                    val bytes = ByteArray(Mdx.CHUNK * 4)
                    val pcm = ByteArray(Mdx.GEN * 4)
                    for (w in 0 until windows) {
                        coroutineContext.ensureActive()
                        val first = w.toLong() * Mdx.GEN - Mdx.TRIM
                        readWindow(source, frames, first, bytes, left, right)
                        stft.forward(left, right, input)
                        try {
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
                                session.run(mapOf("input" to tensor)).use { result ->
                                    (result[0] as OnnxTensor).floatBuffer.get(output)
                                }
                            }
                        } catch (e: Throwable) { throw SeparationException(SeparationFailure.MODEL, e) }
                        stft.inverse(output, vl, vr)
                        val count = min(Mdx.GEN.toLong(), frames - w.toLong() * Mdx.GEN).toInt()
                        for (j in 0 until count) {
                            val l = (left[Mdx.TRIM + j] - vl[Mdx.TRIM + j]).coerceIn(-1f, 1f)
                            val r = (right[Mdx.TRIM + j] - vr[Mdx.TRIM + j]).coerceIn(-1f, 1f)
                            val a = (l * 32767f).roundToInt(); val b = (r * 32767f).roundToInt()
                            pcm[4 * j] = a.toByte(); pcm[4 * j + 1] = (a shr 8).toByte(); pcm[4 * j + 2] = b.toByte(); pcm[4 * j + 3] = (b shr 8).toByte()
                        }
                        sink.write(pcm, 0, count * 4)
                        val done = w + 1
                        val elapsed = (System.nanoTime() - started) / 1e9
                        progress(done.toDouble() / windows, if (done >= 2) (elapsed / done * (windows - done)).toInt() else null)
                    }
                    writeWavHeader(sink, frames)
                }
            }
        } finally { session.close(); options.close() }
    }

    /** Reads [Mdx.CHUNK] stereo frames starting at [first] (may be negative or past the end: those are silence). */
    private fun readWindow(file: RandomAccessFile, frames: Long, first: Long, bytes: ByteArray, left: FloatArray, right: FloatArray) {
        left.fill(0f); right.fill(0f)
        val from = max(first, 0L)
        val to = min(first + Mdx.CHUNK, frames)
        if (to <= from) return
        file.seek(from * 4)
        val count = (to - from).toInt()
        file.readFully(bytes, 0, count * 4)
        val offset = (from - first).toInt()
        for (i in 0 until count) {
            left[offset + i] = ((bytes[4 * i + 1].toInt() shl 8) or (bytes[4 * i].toInt() and 0xff)).toShort() / 32768f
            right[offset + i] = ((bytes[4 * i + 3].toInt() shl 8) or (bytes[4 * i + 2].toInt() and 0xff)).toShort() / 32768f
        }
    }

    private fun writeWavHeader(file: RandomAccessFile, frames: Long) {
        val data = frames * 4
        val header = ByteBuffer.allocate(WAV_HEADER).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt((36 + data).toInt()).put("WAVE".toByteArray()).put("fmt ".toByteArray())
            .putInt(16).putShort(1).putShort(2).putInt(Mdx.SAMPLE_RATE).putInt(Mdx.SAMPLE_RATE * 4).putShort(4).putShort(16)
            .put("data".toByteArray()).putInt(data.toInt())
        file.seek(0); file.write(header.array())
    }

    private companion object {
        const val WAV_HEADER = 44
        val http by lazy { OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }
    }
}

/** Where the instrumental track of a video lives (next to its dubs, removed with the video). */
fun musicFileFor(dir: File, videoId: String) = File(dir, "$videoId.music.wav")

/** Streaming linear resampler for stereo frames to a fixed output rate. */
internal class StereoResampler(private val outRate: Int) {
    private var inRate = outRate
    private var pos = 0.0           // position of the next output sample, in input samples relative to [prevL]
    private var prevL = 0f; private var prevR = 0f
    private var primed = false

    fun setInputRate(rate: Int) { inRate = rate }

    fun push(l: Float, r: Float, emit: (Float, Float) -> Unit) {
        if (inRate == outRate) { emit(l, r); return }
        if (!primed) { prevL = l; prevR = r; primed = true; return }
        val step = inRate.toDouble() / outRate
        while (pos < 1.0) {
            val f = pos.toFloat()
            emit(prevL + (l - prevL) * f, prevR + (r - prevR) * f)
            pos += step
        }
        pos -= 1.0
        prevL = l; prevR = r
    }
}
