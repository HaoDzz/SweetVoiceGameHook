package com.sweetvoice.gamehook

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

class VoiceDspEngine {

    companion object {
        private const val BUF_SIZE = 16384
        private const val MASK_L = (BUF_SIZE - 1).toLong()
    }

    @Volatile var pitchRatio: Float = 1.68f
    @Volatile var formantRatio: Float = 1.19f
    @Volatile var breathiness: Float = 0.32f
    @Volatile var softness: Float = 0.55f

    private var sampleRate = 44100
    private var channels = 1

    private val inBuf = FloatArray(BUF_SIZE)
    private val lpBuf = FloatArray(BUF_SIZE)
    private val outBuf = FloatArray(BUF_SIZE)
    private val normBuf = FloatArray(BUF_SIZE)

    private val yinDiff = FloatArray(1024)
    private val yinCmnd = FloatArray(1024)

    private var writeCount = 0L
    private var nextGrainOut = 0.0
    private var lastYinCount = 0L
    private var period = 320.0
    private var voicing = 0.0f
    private var lpState = 0.0f
    private var lpAlpha = 0.06f

    private var minLag = 120
    private var maxLag = 580
    private var yinWin = 640
    private var yinStride = 3
    private var yinHop = 400
    private var latency = 1100

    private val hpFilter = BiquadFilter()
    private val chestDip = BiquadFilter()
    private val sweetPeak = BiquadFilter()
    private val silkLp = BiquadFilter()
    private val breathBp = BiquadFilter()

    private var lastFilterHash = 0
    private var speechEnv = 0f
    private var compGain = 1f
    private var rngState = 0x5A17C3D9

    init { configure(44100, 1) }

    @Synchronized
    fun configure(sr: Int, ch: Int = 1) {
        val validSr = sr.coerceIn(8000, 96000)
        val validCh = ch.coerceIn(1, 2)
        if (validSr != sampleRate) {
            sampleRate = validSr
            minLag = (validSr / 340).coerceAtLeast(24)
            maxLag = (validSr / 75).coerceAtMost(960)
            yinWin = (validSr * 0.015f).toInt().coerceIn(120, 720)
            yinStride = when {
                validSr >= 40000 -> 3
                validSr >= 22000 -> 2
                else -> 1
            }
            yinHop = (validSr * 0.009f).toInt().coerceAtLeast(80)
            latency = maxLag + (validSr * 0.014f).toInt()
            lpAlpha = (2.0 * PI * 480.0 / (2.0 * PI * 480.0 + validSr)).toFloat()
            period = validSr / 130.0
            lastFilterHash = 0
        }
        channels = validCh
        updateFiltersIfNeeded()
    }

    @Synchronized
    fun reset() {
        inBuf.fill(0f)
        lpBuf.fill(0f)
        outBuf.fill(0f)
        normBuf.fill(0f)
        writeCount = 0L
        nextGrainOut = latency.toDouble()
        lastYinCount = 0L
        period = sampleRate / 130.0
        voicing = 0f
        lpState = 0f
        speechEnv = 0f
        compGain = 1f
        hpFilter.reset(); chestDip.reset(); sweetPeak.reset(); silkLp.reset(); breathBp.reset()
        lastFilterHash = 0
        updateFiltersIfNeeded()
    }

    private fun updateFiltersIfNeeded() {
        val hash = sampleRate * 31 +
            (formantRatio * 100).toInt() * 73 +
            (breathiness * 100).toInt() * 149 +
            (softness * 100).toInt() * 293
        if (hash == lastFilterHash) return
        lastFilterHash = hash

        val fs = sampleRate.toFloat()
        val fAmt = ((formantRatio - 1.0f) / 0.35f).coerceIn(0f, 1.3f)
        hpFilter.setHighPass(fs, 115f + fAmt * 65f, 0.707f)
        chestDip.setPeaking(fs, 235f, 1.05f, -(1.5f + fAmt * 4.2f))
        sweetPeak.setPeaking(fs, 2250f + fAmt * 380f, 0.9f, 1.2f + softness * 2.4f)
        val lpCut = (7800f - softness * 2100f + breathiness * 600f).coerceIn(4800f, fs * 0.44f)
        silkLp.setLowPass(fs, lpCut, 0.65f)
        breathBp.setBandPass(fs, 4600f.coerceAtMost(fs * 0.42f), 1.2f)
    }

    @Synchronized
    fun processShorts(data: ShortArray, offset: Int, count: Int) {
        updateFiltersIfNeeded()
        val pRatio = pitchRatio.coerceIn(0.85f, 2.15f)
        val fRatio = formantRatio.coerceIn(0.90f, 1.45f)
        val breath = breathiness.coerceIn(0f, 1f)
        val soft = softness.coerceIn(0f, 1f)

        if (abs(pRatio - 1.0f) < 0.015f && abs(fRatio - 1.0f) < 0.015f && breath < 0.02f && soft < 0.02f) {
            return
        }

        if (channels == 2) {
            var i = 0
            while (i + 1 < count) {
                val mono = (data[offset + i].toFloat() + data[offset + i + 1].toFloat()) * (0.5f / 32768f)
                val out = processSample(mono, pRatio, fRatio, breath, soft)
                val s = (out * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                data[offset + i] = s
                data[offset + i + 1] = s
                i += 2
            }
        } else {
            for (i in 0 until count) {
                val idx = offset + i
                val out = processSample(data[idx].toFloat() / 32768f, pRatio, fRatio, breath, soft)
                data[idx] = (out * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
    }

    @Synchronized
    fun processFloats(data: FloatArray, offset: Int, count: Int) {
        updateFiltersIfNeeded()
        val pRatio = pitchRatio.coerceIn(0.85f, 2.15f)
        val fRatio = formantRatio.coerceIn(0.90f, 1.45f)
        val breath = breathiness.coerceIn(0f, 1f)
        val soft = softness.coerceIn(0f, 1f)
        if (abs(pRatio - 1.0f) < 0.015f && abs(fRatio - 1.0f) < 0.015f && breath < 0.02f && soft < 0.02f) return

        for (i in 0 until count) {
            val idx = offset + i
            data[idx] = processSample(data[idx], pRatio, fRatio, breath, soft).coerceIn(-1f, 1f)
        }
    }

    fun processPcm16Bytes(data: ByteArray, offset: Int, byteCount: Int) {
        val n = byteCount / 2
        if (n <= 0) return
        val tmp = ShortArray(n)
        ByteBuffer.wrap(data, offset, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(tmp)
        processShorts(tmp, 0, n)
        ByteBuffer.wrap(data, offset, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(tmp)
    }

    fun processByteBuffer(buffer: ByteBuffer, byteCount: Int) {
        val n = byteCount / 2
        if (n <= 0) return
        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val start = if (dup.position() >= byteCount) dup.position() - byteCount else 0
        val tmp = ShortArray(n)
        dup.position(start)
        for (i in 0 until n) tmp[i] = dup.short
        processShorts(tmp, 0, n)
        dup.position(start)
        for (i in 0 until n) dup.putShort(tmp[i])
    }

    private fun processSample(raw: Float, pRatio: Float, fRatio: Float, breath: Float, soft: Float): Float {
        // 1. Lọc cắt trầm nam nhẹ trước khi phân tích
        val pre = hpFilter.process(raw)
        val n = writeCount
        inBuf[(n and MASK_L).toInt()] = pre
        lpState += lpAlpha * (pre - lpState)
        lpBuf[(n and MASK_L).toInt()] = lpState
        writeCount++

        // 2. Đo chu kỳ giọng nói (F0) & độ hữu thanh bằng YIN mỗi ~9ms
        if (n >= latency + yinWin && (n - lastYinCount) >= yinHop) {
            lastYinCount = n
            analyzePitchYin(n)
        }

        // 3. Tổng hợp TD-PSOLA tách biệt Cao độ (pRatio) và Cổ họng (fRatio)
        if (n >= latency + maxLag) {
            if (nextGrainOut < n - maxLag) nextGrainOut = n.toDouble()
            while (n >= nextGrainOut) {
                synthesizeGrain(n - latency, nextGrainOut, pRatio, fRatio)
                val tSyn = if (voicing > 0.42f) {
                    (period / pRatio).coerceAtLeast(24.0)
                } else {
                    (sampleRate * 0.008).coerceAtLeast(48.0)
                }
                nextGrainOut += tSyn
            }
        }

        // 4. Đọc đầu ra đã tổng hợp chồng lấn
        val readIdx = n - (latency + maxLag)
        var y = if (readIdx >= 0) {
            val ri = (readIdx and MASK_L).toInt()
            val nv = normBuf[ri]
            val sample = if (nv > 0.04f) outBuf[ri] / nv else 0f
            outBuf[ri] = 0f
            normBuf[ri] = 0f
            sample
        } else {
            0f
        }

        // 5. Định hình âm sắc nữ ngọt & khử ồm cổ họng
        y = chestDip.process(y)
        y = sweetPeak.process(y)
        y = silkLp.process(y)

        // 6. Thêm hơi thở mềm (Breathiness kiểu Video 2 & 3) chỉ xuất hiện khi đang nói
        val absY = abs(y)
        speechEnv = if (absY > speechEnv) speechEnv * 0.92f + absY * 0.08f else speechEnv * 0.994f + absY * 0.006f
        if (breath > 0.02f && speechEnv > 0.008f) {
            val noise = breathBp.process(nextWhiteNoise())
            val breathAmp = breath * 0.14f * ((speechEnv - 0.008f) * 3.5f).coerceIn(0f, 1f) * (0.4f + 0.6f * voicing)
            y += noise * breathAmp
        }

        // 7. Nén giọng êm mượt (Soft-Knee Compressor) giúp giọng nhẹ, đều, sát mic như Video 2
        if (soft > 0.02f) {
            val thresh = 0.22f - soft * 0.10f
            val targetGain = if (speechEnv > thresh) {
                val excess = speechEnv / thresh
                (1.0f / excess.pow(0.45f * soft)) * (1.0f + soft * 0.22f)
            } else {
                1.0f + soft * 0.18f
            }
            compGain = compGain * 0.985f + targetGain * 0.015f
            y *= compGain
        }

        return fastTanh((y * 1.12f).coerceIn(-2.8f, 2.8f)) * 0.96f
    }

    private fun analyzePitchYin(now: Long) {
        // Kiểm tra năng lượng tránh nhận nhầm tiếng ồn nền thành giọng nói
        var energy = 0f
        var k = 0
        while (k < yinWin) {
            val s = lpBuf[((now - k) and MASK_L).toInt()]
            energy += s * s
            k += yinStride
        }
        val rms = energy / (yinWin / yinStride + 1)
        if (rms < 2e-5f) {
            voicing *= 0.6f
            return
        }

        val yMin = (minLag / yinStride).coerceAtLeast(2)
        val yMax = (maxLag / yinStride).coerceAtMost(yinDiff.size - 2)
        var runningSum = 0f
        yinCmnd[0] = 1f

        for (t in 1..yMax) {
            val lag = t * yinStride
            var sum = 0f
            var j = 0
            while (j < yinWin) {
                val a = lpBuf[((now - j) and MASK_L).toInt()]
                val b = lpBuf[((now - j - lag) and MASK_L).toInt()]
                val d = a - b
                sum += d * d
                j += yinStride
            }
            yinDiff[t] = sum
            runningSum += sum
            yinCmnd[t] = if (runningSum > 1e-9f) sum * t / runningSum else 1f
        }

        var bestT = yMin
        var minVal = yinCmnd[yMin]
        for (t in yMin..yMax) {
            if (yinCmnd[t] < minVal) {
                minVal = yinCmnd[t]
                bestT = t
            }
        }
        // Ưu tiên cực tiểu đầu tiên dưới ngưỡng 0.22 để không nhảy quãng tám
        for (t in (yMin + 1) until yMax) {
            if (yinCmnd[t] < 0.22f && yinCmnd[t] <= yinCmnd[t - 1] && yinCmnd[t] <= yinCmnd[t + 1]) {
                bestT = t
                minVal = yinCmnd[t]
                break
            }
        }

        val refinedT = if (bestT in (yMin + 1) until yMax) {
            val s0 = yinCmnd[bestT - 1]
            val s1 = yinCmnd[bestT]
            val s2 = yinCmnd[bestT + 1]
            val denom = s0 - 2f * s1 + s2
            if (abs(denom) > 1e-7f) bestT + 0.5 * (s0 - s2) / denom else bestT.toDouble()
        } else {
            bestT.toDouble()
        }

        val estPeriod = (refinedT * yinStride).coerceIn(minLag.toDouble(), maxLag.toDouble())
        val vNow = (1.0f - minVal).coerceIn(0f, 1f)
        voicing = voicing * 0.55f + vNow * 0.45f
        if (vNow > 0.45f) {
            period = if (abs(estPeriod - period) < period * 0.30) {
                period * 0.65 + estPeriod * 0.35
            } else {
                estPeriod
            }
        }
    }

    private fun synthesizeGrain(centerIn: Long, outCenterD: Double, pRatio: Float, fRatio: Float) {
        val peakPos: Long
        val beta: Double
        val wHalf: Int

        if (voicing > 0.42f) {
            // Khóa pha vào đỉnh xung thanh môn giúp giọng liền mạch, không bị rè AI
            val halfP = (period * 0.52).toInt().coerceIn(16, maxLag)
            var bestOff = 0
            var bestVal = Float.NEGATIVE_INFINITY
            var off = -halfP
            while (off <= halfP) {
                val v = lpBuf[((centerIn + off) and MASK_L).toInt()]
                if (v > bestVal) { bestVal = v; bestOff = off }
                off++
            }
            peakPos = centerIn + bestOff
            beta = fRatio.toDouble()
            // Khung cửa sổ khớp đúng 1 chu kỳ thanh môn sau khi co giãn Formant
            wHalf = (period / beta).roundToInt().coerceIn(24, maxLag)
        } else {
            // Phụ âm gió (s, x, th, ch) không nhân bản cao độ -> sạch hoàn toàn tiếng kim loại
            peakPos = centerIn
            beta = 1.0 + (fRatio - 1.0) * 0.35
            wHalf = (sampleRate * 0.008).toInt().coerceIn(32, 420)
        }

        val outCenter = outCenterD.roundToInt().toLong()
        val invW = PI / max(1, wHalf)
        for (k in -wHalf..wHalf) {
            val win = (0.5 * (1.0 + cos(k * invW))).toFloat()
            val s = readCubic(peakPos.toDouble() + k * beta)
            val oi = ((outCenter + k) and MASK_L).toInt()
            outBuf[oi] += s * win
            normBuf[oi] += win
        }
    }

    private fun readCubic(pos: Double): Float {
        val i0 = floor(pos).toLong()
        val f = (pos - i0).toFloat()
        val sM1 = inBuf[((i0 - 1) and MASK_L).toInt()]
        val s0 = inBuf[(i0 and MASK_L).toInt()]
        val s1 = inBuf[((i0 + 1) and MASK_L).toInt()]
        val s2 = inBuf[((i0 + 2) and MASK_L).toInt()]
        val c1 = 0.5f * (s1 - sM1)
        val c2 = sM1 - 2.5f * s0 + 2.0f * s1 - 0.5f * s2
        val c3 = 0.5f * (s2 - sM1) + 1.5f * (s0 - s1)
        return ((c3 * f + c2) * f + c1) * f + s0
    }

    private fun nextWhiteNoise(): Float {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rngState = x
        return (x and 0xFFFF) / 32768f - 1f
    }

    private fun fastTanh(x: Float): Float {
        val x2 = x * x
        return x * (27f + x2) / (27f + 9f * x2)
    }
}

class BiquadFilter {
    private var b0 = 1f; private var b1 = 0f; private var b2 = 0f
    private var a1 = 0f; private var a2 = 0f
    private var z1 = 0f; private var z2 = 0f

    fun reset() { z1 = 0f; z2 = 0f }

    fun setHighPass(fs: Float, freq: Float, q: Float = 0.707f) {
        val w0 = 2.0 * PI * freq.coerceIn(20f, fs * 0.44f) / fs
        val cosW = cos(w0); val alpha = sin(w0) / (2.0 * q); val a0 = 1.0 + alpha
        b0 = ((1.0 + cosW) * 0.5 / a0).toFloat(); b1 = (-(1.0 + cosW) / a0).toFloat(); b2 = ((1.0 + cosW) * 0.5 / a0).toFloat()
        a1 = (-2.0 * cosW / a0).toFloat(); a2 = ((1.0 - alpha) / a0).toFloat()
    }

    fun setLowPass(fs: Float, freq: Float, q: Float = 0.707f) {
        val w0 = 2.0 * PI * freq.coerceIn(200f, fs * 0.45f) / fs
        val cosW = cos(w0); val alpha = sin(w0) / (2.0 * q); val a0 = 1.0 + alpha
        b0 = ((1.0 - cosW) * 0.5 / a0).toFloat(); b1 = ((1.0 - cosW) / a0).toFloat(); b2 = ((1.0 - cosW) * 0.5 / a0).toFloat()
        a1 = (-2.0 * cosW / a0).toFloat(); a2 = ((1.0 - alpha) / a0).toFloat()
    }

    fun setBandPass(fs: Float, freq: Float, q: Float = 1.2f) {
        val w0 = 2.0 * PI * freq.coerceIn(200f, fs * 0.44f) / fs
        val cosW = cos(w0); val alpha = sin(w0) / (2.0 * q); val a0 = 1.0 + alpha
        b0 = (alpha / a0).toFloat(); b1 = 0f; b2 = (-alpha / a0).toFloat()
        a1 = (-2.0 * cosW / a0).toFloat(); a2 = ((1.0 - alpha) / a0).toFloat()
    }

    fun setPeaking(fs: Float, freq: Float, q: Float, gainDb: Float) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq.coerceIn(40f, fs * 0.44f) / fs
        val cosW = cos(w0); val alpha = sin(w0) / (2.0 * q); val a0 = 1.0 + alpha / a
        b0 = ((1.0 + alpha * a) / a0).toFloat(); b1 = ((-2.0 * cosW) / a0).toFloat(); b2 = ((1.0 - alpha * a) / a0).toFloat()
        a1 = ((-2.0 * cosW) / a0).toFloat(); a2 = ((1.0 - alpha / a) / a0).toFloat()
    }

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        if (y.isNaN() || y.isInfinite()) { reset(); return 0f }
        return y
    }
}
