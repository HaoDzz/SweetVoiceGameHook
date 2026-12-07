package com.sweetvoice.gamehook

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class AiBridgeClient {

    companion object {
        const val AI_SR = 16000
        private const val CHUNK_SAMPLES = 6400 // 400ms @ 16kHz (~12.8 KB)
        private const val XFADE_SAMPLES = 160  // 10ms crossfade
        private const val OUT_RING_SIZE = 32768
        private const val OUT_MASK = OUT_RING_SIZE - 1

        fun pingServer(rawUrl: String): Pair<Boolean, String> {
            val base = rawUrl.trim().trimEnd('/')
            if (base.isEmpty()) return false to "Chưa nhập link Server AI"
            return try {
                val t0 = System.currentTimeMillis()
                val conn = (URL("$base/ping").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 3500
                    readTimeout = 3500
                }
                val code = conn.responseCode
                val ms = System.currentTimeMillis() - t0
                conn.disconnect()
                if (code == 200) true to "Đã kết nối • ${ms}ms (Sẵn sàng)"
                else false to "Server phản hồi lỗi HTTP $code"
            } catch (e: Exception) {
                false to "Không kết nối được (${e.javaClass.simpleName})"
            }
        }

        fun convertClipBlocking(
            pcm: ShortArray,
            sr: Int,
            rawUrl: String,
            profile: String,
            semitones: Int
        ): ShortArray? {
            val base = rawUrl.trim().trimEnd('/')
            if (base.isEmpty()) return null
            val down = resampleSimple(pcm, sr, AI_SR)
            val resp = postPcm(base, down, profile, semitones, "clip_${System.currentTimeMillis()}", true, 25000)
                ?: return null
            return resampleSimple(resp, AI_SR, sr)
        }

        private fun resampleSimple(src: ShortArray, fromSr: Int, toSr: Int): ShortArray {
            if (fromSr == toSr || src.isEmpty()) return src.copyOf()
            val ratio = fromSr.toDouble() / toSr.toDouble()
            val outLen = maxOf(1, (src.size / ratio).toInt())
            val out = ShortArray(outLen)
            for (i in 0 until outLen) {
                val pos = i * ratio
                val i0 = pos.toInt().coerceIn(0, src.size - 1)
                val i1 = (i0 + 1).coerceIn(0, src.size - 1)
                val frac = (pos - i0).toFloat()
                out[i] = (src[i0] * (1f - frac) + src[i1] * frac).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            return out
        }

        private fun postPcm(
            baseUrl: String,
            samples: ShortArray,
            profile: String,
            semitones: Int,
            sessionId: String,
            resetCtx: Boolean,
            readTimeoutMs: Int
        ): ShortArray? {
            var conn: HttpURLConnection? = null
            return try {
                val bytes = ByteArray(samples.size * 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples)

                conn = (URL("$baseUrl/convert").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 2500
                    readTimeout = readTimeoutMs
                    setRequestProperty("Content-Type", "application/octet-stream")
                    setRequestProperty("X-Profile", profile)
                    setRequestProperty("X-Semitones", semitones.toString())
                    setRequestProperty("X-Session", sessionId)
                    setRequestProperty("X-Reset", if (resetCtx) "1" else "0")
                    setFixedLengthStreamingMode(bytes.size)
                }
                conn.outputStream.use { it.write(bytes) }
                if (conn.responseCode != 200) return null

                val baos = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buf = ByteArray(4096)
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        baos.write(buf, 0, r)
                    }
                }
                val rawOut = baos.toByteArray()
                val n = rawOut.size / 2
                if (n <= 0) return null
                val outShorts = ShortArray(n)
                ByteBuffer.wrap(rawOut, 0, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(outShorts)
                outShorts
            } catch (_: Exception) {
                null
            } finally {
                conn?.disconnect()
            }
        }
    }

    @Volatile var serverUrl: String = ""
    @Volatile var profileId: String = "v4"
    @Volatile var semitones: Int = 9

    private val sessionId = UUID.randomUUID().toString().substring(0, 8)
    private val sendQueue = ArrayBlockingQueue<Pair<ShortArray, Boolean>>(3)
    private val workerStarted = AtomicBoolean(false)

    @Volatile private var healthy = true
    @Volatile private var failCount = 0
    @Volatile private var lastFailAt = 0L

    private val inAcc = ShortArray(CHUNK_SAMPLES)
    private var inAccPos = 0
    private var inPhase = 0.0
    private var lastSample = 0f
    private var lpState = 0f
    private var silentChunks = 0
    private var needReset = true

    private val outLock = Any()
    private val outRing = ShortArray(OUT_RING_SIZE)
    private var outRead = 0L
    private var outWrite = 0L
    private var outPhase = 0.0
    private var prevTail = ShortArray(XFADE_SAMPLES)
    private var hasTail = false

    private fun ensureWorker() {
        if (workerStarted.compareAndSet(false, true)) {
            Thread({
                while (true) {
                    val item = try { sendQueue.take() } catch (_: InterruptedException) { break }
                    val url = serverUrl.trim().trimEnd('/')
                    if (url.isEmpty()) continue
                    val res = postPcm(url, item.first, profileId, semitones, sessionId, item.second, 3500)
                    if (res != null && res.isNotEmpty()) {
                        failCount = 0
                        healthy = true
                        pushOutputChunk(res)
                    } else {
                        failCount++
                        if (failCount >= 2) {
                            healthy = false
                            lastFailAt = System.currentTimeMillis()
                        }
                    }
                }
            }, "SweetVoice-AI-Bridge").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun isAvailable(): Boolean {
        val url = serverUrl.trim()
        if (url.isEmpty()) return false
        if (!healthy && System.currentTimeMillis() - lastFailAt > 6000L) {
            healthy = true
            failCount = 0
        }
        return healthy
    }

    fun processShorts(data: ShortArray, offset: Int, count: Int, sampleRate: Int, channels: Int): Boolean {
        if (!isAvailable()) return false
        ensureWorker()

        val monoCount = if (channels == 2) count / 2 else count
        if (monoCount <= 0) return true

        // 1. Nén mẫu mic về 16kHz mono để gửi lên GPU Server
        val stepIn = sampleRate.toDouble() / AI_SR.toDouble()
        val lpAlpha = if (sampleRate > 20000) 0.55f else 1.0f

        var i = 0
        while (i < monoCount) {
            val s = if (channels == 2) {
                (data[offset + i * 2].toFloat() + data[offset + i * 2 + 1].toFloat()) * 0.5f
            } else {
                data[offset + i].toFloat()
            }
            lpState += lpAlpha * (s - lpState)
            inPhase += 1.0
            while (inPhase >= stepIn) {
                inPhase -= stepIn
                val frac = (1.0 - inPhase / stepIn).toFloat().coerceIn(0f, 1f)
                val val16 = (lastSample * (1f - frac) + lpState * frac).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                inAcc[inAccPos++] = val16
                if (inAccPos >= CHUNK_SAMPLES) {
                    dispatchChunk()
                    inAccPos = 0
                }
            }
            lastSample = lpState
            i++
        }

        // 2. Lấy giọng nữ AI từ hàng đợi trả thẳng vào mic game (không block)
        val stepOut = AI_SR.toDouble() / sampleRate.toDouble()
        synchronized(outLock) {
            val avail = (outWrite - outRead).toInt()
            if (avail > CHUNK_SAMPLES * 3) {
                outRead = outWrite - CHUNK_SAMPLES
            }
            for (m in 0 until monoCount) {
                val sampleOut: Short = if (outWrite - outRead >= 2) {
                    val i0 = (outRead and OUT_MASK.toLong()).toInt()
                    val i1 = ((outRead + 1) and OUT_MASK.toLong()).toInt()
                    val f = outPhase.toFloat()
                    val v = (outRing[i0] * (1f - f) + outRing[i1] * f).toInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    outPhase += stepOut
                    while (outPhase >= 1.0) {
                        outPhase -= 1.0
                        if (outRead < outWrite) outRead++
                    }
                    v
                } else {
                    0 // Chờ khung AI đầu tiên, không làm lọt giọng gốc
                }
                if (channels == 2) {
                    data[offset + m * 2] = sampleOut
                    data[offset + m * 2 + 1] = sampleOut
                } else {
                    data[offset + m] = sampleOut
                }
            }
        }
        return healthy
    }

    private fun dispatchChunk() {
        var sumSq = 0.0
        for (k in 0 until CHUNK_SAMPLES) {
            val v = inAcc[k] / 32768.0
            sumSq += v * v
        }
        val rms = sqrt(sumSq / CHUNK_SAMPLES)
        if (rms < 0.0045) {
            silentChunks++
            if (silentChunks >= 2) {
                pushOutputChunk(ShortArray(CHUNK_SAMPLES))
                needReset = true
                return
            }
        } else {
            silentChunks = 0
        }
        val copy = inAcc.copyOf()
        val resetFlag = needReset
        needReset = false
        if (!sendQueue.offer(copy to resetFlag)) {
            sendQueue.poll()
            sendQueue.offer(copy to resetFlag)
        }
    }

    private fun pushOutputChunk(chunk: ShortArray) {
        val len = chunk.size
        if (hasTail && len >= XFADE_SAMPLES) {
            for (k in 0 until XFADE_SAMPLES) {
                val w = k.toFloat() / XFADE_SAMPLES
                chunk[k] = (prevTail[k] * (1f - w) + chunk[k] * w).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        if (len >= XFADE_SAMPLES) {
            System.arraycopy(chunk, len - XFADE_SAMPLES, prevTail, 0, XFADE_SAMPLES)
            hasTail = true
        }
        synchronized(outLock) {
            for (k in 0 until len) {
                outRing[(outWrite and OUT_MASK.toLong()).toInt()] = chunk[k]
                outWrite++
            }
            if (outWrite - outRead > OUT_RING_SIZE - 512) {
                outRead = outWrite - CHUNK_SAMPLES
            }
        }
    }
}
