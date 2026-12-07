package com.sweetvoice.gamehook

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Bộ xử lý giọng nữ tự nhiên thời gian thực:
 * - WSOLA Pitch Shifter (tự căn pha sóng âm bằng tương quan chéo + cửa sổ Hann + nội suy Cubic 4 điểm)
 * - Tự thích ứng theo đúng Sample Rate thực tế của game (16kHz / 24kHz / 44.1kHz / 48kHz)
 * - Chuỗi lọc Biquad Formant EQ (lọc trầm nam, cắt ồm cổ họng 240Hz, ngọt âm sắc nữ, lọc chói AI + làm ấm analog)
 */
class VoiceDspEngine {

    companion object {
        private const val BUF_SIZE = 16384
        private const val MASK = BUF_SIZE - 1
    }

    @Volatile var pitchRatio: Float = 1.24f
    @Volatile var clarity: Float = 0.45f
    @Volatile var sweetness: Float = 0.50f
    @Volatile var smoothness: Float = 0.65f

    private var sampleRate = 44100
    private var channels = 1

    private val ringBuf = FloatArray(BUF_SIZE)
    private var writeCount = 0L
    private var posA = 0.0
    private var posB = 0.0
    private var phase = 0.0

    private var grainLen = 1050
    private var maxPeriod = 550
    private var compareLen = 180
    private var corrStride = 2

    // Chuỗi lọc Biquad Studio
    private val hpFilter = BiquadFilter()
    private val chestDipFilter = BiquadFilter()
    private val formantBoostFilter = BiquadFilter()
    private val airSilkFilter = BiquadFilter()

    private var lastFilterHash = 0
    private var envLevel = 0f
    private var gateGain = 1f

    init {
        configure(44100, 1)
    }

    @Synchronized
    fun configure(sr: Int, ch: Int = 1) {
        val validSr = sr.coerceIn(8000, 96000)
        val validCh = ch.coerceIn(1, 2)
        if (validSr != sampleRate) {
            sampleRate = validSr
            grainLen = (validSr * 0.025f).toInt().coerceIn(320, 1400)
            maxPeriod = (validSr / 75).coerceIn(110, 680)
            compareLen = (validSr * 0.0045f).toInt().coerceIn(48, 220)
            corrStride = if (validSr >= 32000) 2 else 1
            lastFilterHash = 0
        }
        channels = validCh
        updateFiltersIfNeeded()
    }

    @Synchronized
    fun reset() {
        ringBuf.fill(0f)
        writeCount = 0L
        posA = 0.0
        posB = 0.0
        phase = 0.0
        envLevel = 0f
        gateGain = 1f
        hpFilter.reset()
        chestDipFilter.reset()
        formantBoostFilter.reset()
        airSilkFilter.reset()
        lastFilterHash = 0
        updateFiltersIfNeeded()
    }

    private fun updateFiltersIfNeeded() {
        val hash = sampleRate * 31 +
            (clarity * 100).toInt() * 97 +
            (sweetness * 100).toInt() * 193 +
            (smoothness * 100).toInt() * 389
        if (hash == lastFilterHash) return
        lastFilterHash = hash

        val fs = sampleRate.toFloat()

        // 1. Cắt âm trầm ồm của giọng nam (90Hz -> 195Hz)
        val hpFreq = 85f + clarity * 110f
        hpFilter.setHighPass(fs, hpFreq, 0.707f)

        // 2. Giảm nhẹ độ ồm cổ họng nam quanh 245Hz (-0.5dB -> -5.5dB)
        chestDipFilter.setPeaking(fs, 245f, 1.1f, -(clarity * 5.2f))

        // 3. Nâng âm sắc nữ ngọt & rõ chữ quanh 2150Hz (+0dB -> +4.5dB)
        val formantFreq = 1950f + sweetness * 550f
        formantBoostFilter.setPeaking(fs, formantFreq, 0.95f, sweetness * 4.5f)

        // 4. Lọc chói / khử nhiễu điện tử AI (Low-pass mềm 9500Hz -> 5600Hz)
        val maxLp = fs * 0.44f
        val lpFreq = (9500f - smoothness * 3900f).coerceAtMost(maxLp)
        airSilkFilter.setLowPass(fs, lpFreq, 0.65f)
    }

    @Synchronized
    fun processShorts(data: ShortArray, offset: Int, count: Int) {
        updateFiltersIfNeeded()
        val ratio = pitchRatio.coerceIn(0.75f, 1.55f)
        val doPitch = abs(ratio - 1.0f) >= 0.01f
        val smooth = smoothness

        if (channels == 2) {
            var i = 0
            while (i + 1 < count) {
                val mono = (data[offset + i].toFloat() + data[offset + i + 1].toFloat()) * (0.5f / 32768f)
                val out = processSample(mono, ratio, doPitch, smooth)
                val s = (out * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                data[offset + i] = s
                data[offset + i + 1] = s
                i += 2
            }
        } else {
            for (i in 0 until count) {
                val idx = offset + i
                val x = data[idx].toFloat() / 32768f
                val out = processSample(x, ratio, doPitch, smooth)
                data[idx] = (out * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
    }

    @Synchronized
    fun processFloats(data: FloatArray, offset: Int, count: Int) {
        updateFiltersIfNeeded()
        val ratio = pitchRatio.coerceIn(0.75f, 1.55f)
        val doPitch = abs(ratio - 1.0f) >= 0.01f
        val smooth = smoothness

        for (i in 0 until count) {
            val idx = offset + i
            data[idx] = processSample(data[idx], ratio, doPitch, smooth).coerceIn(-1f, 1f)
        }
    }

    fun processPcm16Bytes(data: ByteArray, offset: Int, byteCount: Int) {
        val sampleCount = byteCount / 2
        if (sampleCount <= 0) return
        val temp = ShortArray(sampleCount)
        ByteBuffer.wrap(data, offset, sampleCount * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
            .get(temp)

        processShorts(temp, 0, sampleCount)

        ByteBuffer.wrap(data, offset, sampleCount * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
            .put(temp)
    }

    fun processByteBuffer(buffer: ByteBuffer, byteCount: Int) {
        val sampleCount = byteCount / 2
        if (sampleCount <= 0) return
        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val startPos = if (dup.position() >= byteCount) dup.position() - byteCount else 0
        val temp = ShortArray(sampleCount)

        dup.position(startPos)
        for (i in 0 until sampleCount) temp[i] = dup.short

        processShorts(temp, 0, sampleCount)

        dup.position(startPos)
        for (i in 0 until sampleCount) dup.putShort(temp[i])
    }

    private fun processSample(raw: Float, ratio: Float, doPitch: Boolean, smooth: Float): Float {
        // 1. Noise Gate siêu mềm tránh biến tiếng ồn nền thành tiếng rè AI
        val absX = abs(raw)
        envLevel = if (absX > envLevel) envLevel * 0.90f + absX * 0.10f else envLevel * 0.996f + absX * 0.004f
        val gateThresh = 0.002f + smooth * 0.007f
        val targetGate = if (envLevel < gateThresh) (envLevel / gateThresh).coerceIn(0.15f, 1f) else 1f
        gateGain = gateGain * 0.97f + targetGate * 0.03f
        val cleanIn = raw * gateGain

        // 2. Lọc sơ bộ âm trầm trước khi nâng cao độ để tương quan sóng rõ nét hơn
        val pre = if (clarity > 0.02f) hpFilter.process(cleanIn) else cleanIn

        // Ghi vào Ring Buffer
        ringBuf[(writeCount and MASK.toLong()).toInt()] = pre
        writeCount++

        // 3. WSOLA Pitch Shifting (tự căn pha sóng âm bằng tương quan chéo)
        val pitched = if (doPitch && writeCount > maxPeriod + compareLen + 64) {
            val prevPhase = phase
            phase += 1.0 / grainLen

            if (prevPhase < 0.5 && phase >= 0.5) {
                // Grain B đang ở biên độ 0 -> nhảy posB tới điểm đồng pha với posA
                posB = findBestAlignedPos(posA, ratio)
            }
            if (phase >= 1.0) {
                phase -= 1.0
                // Grain A đang ở biên độ 0 -> nhảy posA tới điểm đồng pha với posB
                posA = findBestAlignedPos(posB, ratio)
            }

            posA += ratio
            posB += ratio

            val maxRead = (writeCount - 3).toDouble()
            val minRead = (writeCount - BUF_SIZE + 4).toDouble()
            if (posA > maxRead) posA = maxRead else if (posA < minRead) posA = minRead
            if (posB > maxRead) posB = maxRead else if (posB < minRead) posB = minRead

            // Cửa sổ Hann mượt mà (wA + wB = 1 luôn luôn)
            val wA = (0.5 * (1.0 - cos(2.0 * PI * phase))).toFloat()
            val wB = 1.0f - wA

            readCubic(posA) * wA + readCubic(posB) * wB
        } else {
            posA = (writeCount - 32).toDouble()
            posB = posA
            pre
        }

        // 4. Chuỗi lọc tạo âm sắc nữ tự nhiên & khử gắt AI
        var out = pitched
        if (clarity > 0.02f) {
            out = chestDipFilter.process(out)
        }
        if (sweetness > 0.02f) {
            out = formantBoostFilter.process(out)
        }
        if (smooth > 0.02f) {
            out = airSilkFilter.process(out)
        }

        // 5. Làm ấm nhẹ kiểu analog (Soft Saturation Limiter)
        val drive = 1.08f + sweetness * 0.14f
        val driven = (out * drive).coerceIn(-2.8f, 2.8f)
        return fastTanh(driven) * 0.96f
    }

    private fun findBestAlignedPos(otherPos: Double, ratio: Float): Double {
        val delta = (ratio - 1.0) * grainLen
        val maxPos = if (ratio >= 1.0f) {
            writeCount.toDouble() - delta - 40.0
        } else {
            writeCount.toDouble() - 40.0
        }
        val minPos = maxPos - maxPeriod.toDouble()

        val oldestAllowed = (writeCount - BUF_SIZE + compareLen + 64).toDouble()
        val safeMin = max(minPos, oldestAllowed)
        val safeMax = max(maxPos, safeMin)

        val otherBase = floor(otherPos).toLong()
        val startCand = floor(safeMin).toLong()
        val endCand = floor(safeMax).toLong()

        var bestPos = endCand.toDouble()
        var bestScore = Float.NEGATIVE_INFINITY

        var cand = startCand
        while (cand <= endCand) {
            var cross = 0f
            var energyCand = 1e-6f
            var j = 0
            while (j < compareLen) {
                val a = ringBuf[((otherBase - j) and MASK.toLong()).toInt()]
                val b = ringBuf[((cand - j) and MASK.toLong()).toInt()]
                cross += a * b
                energyCand += b * b
                j += corrStride
            }
            val score = cross / sqrt(energyCand)
            if (score > bestScore) {
                bestScore = score
                bestPos = cand.toDouble()
            }
            cand += corrStride
        }

        val frac = otherPos - floor(otherPos)
        return (bestPos + frac).coerceIn(safeMin, safeMax)
    }

    private fun readCubic(pos: Double): Float {
        val i0 = floor(pos).toLong()
        val f = (pos - i0).toFloat()
        val sM1 = ringBuf[((i0 - 1) and MASK.toLong()).toInt()]
        val s0 = ringBuf[(i0 and MASK.toLong()).toInt()]
        val s1 = ringBuf[((i0 + 1) and MASK.toLong()).toInt()]
        val s2 = ringBuf[((i0 + 2) and MASK.toLong()).toInt()]

        val c1 = 0.5f * (s1 - sM1)
        val c2 = sM1 - 2.5f * s0 + 2.0f * s1 - 0.5f * s2
        val c3 = 0.5f * (s2 - sM1) + 1.5f * (s0 - s1)
        return ((c3 * f + c2) * f + c1) * f + s0
    }

    private fun fastTanh(x: Float): Float {
        val x2 = x * x
        return x * (27f + x2) / (27f + 9f * x2)
    }
}

class BiquadFilter {
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private var z1 = 0f
    private var z2 = 0f

    fun reset() {
        z1 = 0f
        z2 = 0f
    }

    fun setHighPass(fs: Float, freq: Float, q: Float = 0.707f) {
        val f = freq.coerceIn(20f, fs * 0.44f)
        val w0 = 2.0 * PI * f / fs
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        b0 = ((1.0 + cosW) * 0.5 / a0).toFloat()
        b1 = (-(1.0 + cosW) / a0).toFloat()
        b2 = ((1.0 + cosW) * 0.5 / a0).toFloat()
        a1 = (-2.0 * cosW / a0).toFloat()
        a2 = ((1.0 - alpha) / a0).toFloat()
    }

    fun setLowPass(fs: Float, freq: Float, q: Float = 0.707f) {
        val f = freq.coerceIn(200f, fs * 0.45f)
        val w0 = 2.0 * PI * f / fs
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        b0 = ((1.0 - cosW) * 0.5 / a0).toFloat()
        b1 = ((1.0 - cosW) / a0).toFloat()
        b2 = ((1.0 - cosW) * 0.5 / a0).toFloat()
        a1 = (-2.0 * cosW / a0).toFloat()
        a2 = ((1.0 - alpha) / a0).toFloat()
    }

    fun setPeaking(fs: Float, freq: Float, q: Float, gainDb: Float) {
        val f = freq.coerceIn(40f, fs * 0.44f)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * f / fs
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        b0 = ((1.0 + alpha * a) / a0).toFloat()
        b1 = ((-2.0 * cosW) / a0).toFloat()
        b2 = ((1.0 - alpha * a) / a0).toFloat()
        a1 = ((-2.0 * cosW) / a0).toFloat()
        a2 = ((1.0 - alpha / a) / a0).toFloat()
    }

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        if (y.isNaN() || y.isInfinite()) {
            reset()
            return 0f
        }
        return y
    }
}
