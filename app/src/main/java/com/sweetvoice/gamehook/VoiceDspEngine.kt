package com.sweetvoice.gamehook

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class VoiceDspEngine {

    companion object {
        private const val WSOLA_BUF = 16384
        private const val WSOLA_MASK = (WSOLA_BUF - 1).toLong()

        fun estimateBasePitchHz(pcm: ShortArray, sr: Int): Float {
            if (pcm.size < sr / 4) return 0f
            val minLag = (sr / 260).coerceAtLeast(30)
            val maxLag = (sr / 75).coerceAtMost(700)
            val win = (sr * 0.020f).toInt().coerceIn(200, 900)
            val hop = (sr * 0.025f).toInt().coerceAtLeast(256)
            val stride = if (sr >= 32000) 3 else 1
            val yMin = (minLag / stride).coerceAtLeast(2)
            val yMax = (maxLag / stride).coerceAtLeast(yMin + 4)
            val diff = FloatArray(yMax + 2)
            val cmnd = FloatArray(yMax + 2)
            val pitches = ArrayList<Float>()

            var pos = maxLag + win
            while (pos < pcm.size - 16) {
                var energy = 0f
                var k = 0
                while (k < win) {
                    val v = pcm[pos - k] / 32768f
                    energy += v * v
                    k += stride
                }
                if (energy / (win / stride + 1) > 0.0004f) {
                    var runSum = 0f
                    cmnd[0] = 1f
                    for (t in 1..yMax) {
                        val lag = t * stride
                        var sum = 0f
                        var j = 0
                        while (j < win) {
                            val d = (pcm[pos - j] - pcm[pos - j - lag]) / 32768f
                            sum += d * d
                            j += stride
                        }
                        diff[t] = sum
                        runSum += sum
                        cmnd[t] = if (runSum > 1e-9f) sum * t / runSum else 1f
                    }
                    var bestT = yMin
                    var minV = cmnd[yMin]
                    for (t in yMin..yMax) {
                        if (cmnd[t] < minV) { minV = cmnd[t]; bestT = t }
                    }
                    for (t in (yMin + 1) until yMax) {
                        if (cmnd[t] < 0.22f && cmnd[t] <= cmnd[t - 1] && cmnd[t] <= cmnd[t + 1]) {
                            bestT = t; minV = cmnd[t]; break
                        }
                    }
                    if (minV < 0.35f) {
                        val hz = sr.toFloat() / (bestT * stride)
                        if (hz in 75f..250f) pitches.add(hz)
                    }
                }
                pos += hop
            }
            if (pitches.size < 3) return 0f
            pitches.sort()
            return pitches[pitches.size / 2]
        }
    }

    // Thông số mặc định tinh chỉnh riêng cho giọng nam ~125-135Hz miền Nam
    @Volatile var pitchRatio: Float = 1.62f
    @Volatile var formantRatio: Float = 1.18f
    @Volatile var warmth: Float = 0.68f
    @Volatile var breathiness: Float = 0.22f
    @Volatile var silk: Float = 0.72f

    private var sampleRate = 44100
    private var channels = 1

    private var stftW = 512
    private var stftH = 128
    private var fftN = 1024
    private var nBins = 513
    private var lpcOrder = 26

    private var hannWin = FloatArray(512)
    private var inRing = FloatArray(512)
    private var peRing = FloatArray(512)
    private var ringIdx = 0
    private var outAcc = FloatArray(1024)
    private var outQueue = FloatArray(128)
    private var hopCnt = 0
    private var prevIn = 0f

    private var fftRe = FloatArray(1024)
    private var fftIm = FloatArray(1024)
    private var specRe = FloatArray(1024)
    private var specIm = FloatArray(1024)
    private var acBuf = FloatArray(40)
    private var lpcA = FloatArray(40)
    private var lpcTmp = FloatArray(40)
    private var logEnv = FloatArray(513)
    private var smoothGain = FloatArray(513) { 1f }
    private var noisePsd = FloatArray(513)
    private var noiseInit = false
    private var minFrameE = 1e9f

    private var bitRev = IntArray(1024)
    private var cosTab = FloatArray(512)
    private var sinTab = FloatArray(512)

    private val wRing = FloatArray(WSOLA_BUF)
    private var wWrite = 0L
    private var posA = 0.0
    private var posB = 0.0
    private var wPhase = 0.0
    private var grainLen = 960
    private var maxPeriod = 540
    private var compareLen = 200
    private var corrStride = 2

    private val hpFilter = BiquadFilter()
    private val chestScoop = BiquadFilter()
    private val femaleBody = BiquadFilter()
    private val femalePres = BiquadFilter()
    private val silkLp = BiquadFilter()
    private val breathBp = BiquadFilter()
    private val consonantHp = BiquadFilter()

    private var lastFilterHash = 0
    private var speechEnv = 0f
    private var gateGain = 1f
    private var compGain = 1f
    private var rngState = 0x6D2B79F5

    init { configure(44100, 1) }

    @Synchronized
    fun configure(sr: Int, ch: Int = 1) {
        val validSr = sr.coerceIn(8000, 96000)
        val validCh = ch.coerceIn(1, 2)
        if (validSr != sampleRate || hannWin.size != stftW) {
            sampleRate = validSr
            if (validSr >= 32000) {
                stftW = 512; stftH = 128; fftN = 1024; lpcOrder = 26
            } else {
                stftW = 256; stftH = 64; fftN = 512; lpcOrder = 16
            }
            nBins = fftN / 2 + 1
            hannWin = FloatArray(stftW) { i -> (0.5 * (1.0 - cos(2.0 * PI * i / stftW))).toFloat() }
            inRing = FloatArray(stftW)
            peRing = FloatArray(stftW)
            outAcc = FloatArray(fftN)
            outQueue = FloatArray(stftH)
            fftRe = FloatArray(fftN)
            fftIm = FloatArray(fftN)
            specRe = FloatArray(fftN)
            specIm = FloatArray(fftN)
            acBuf = FloatArray(lpcOrder + 2)
            lpcA = FloatArray(lpcOrder + 2)
            lpcTmp = FloatArray(lpcOrder + 2)
            logEnv = FloatArray(nBins)
            smoothGain = FloatArray(nBins) { 1f }
            noisePsd = FloatArray(nBins)
            noiseInit = false
            minFrameE = 1e9f
            initFftTables(fftN)

            grainLen = (validSr * 0.022f).toInt().coerceIn(320, 1100)
            maxPeriod = (validSr / 80).coerceIn(110, 620)
            compareLen = (validSr * 0.0048f).toInt().coerceIn(56, 230)
            corrStride = if (validSr >= 32000) 2 else 1
            ringIdx = 0; hopCnt = 0; prevIn = 0f
            lastFilterHash = 0
        }
        channels = validCh
        updateFiltersIfNeeded()
    }

    private fun initFftTables(n: Int) {
        bitRev = IntArray(n)
        var bits = 0
        while ((1 shl bits) < n) bits++
        for (i in 0 until n) {
            var r = 0
            var x = i
            for (b in 0 until bits) { r = (r shl 1) or (x and 1); x = x ushr 1 }
            bitRev[i] = r
        }
        cosTab = FloatArray(n / 2)
        sinTab = FloatArray(n / 2)
        for (i in 0 until n / 2) {
            val ang = 2.0 * PI * i / n
            cosTab[i] = cos(ang).toFloat()
            sinTab[i] = sin(ang).toFloat()
        }
    }

    private fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
        val n = fftN
        for (i in 0 until n) {
            val j = bitRev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len ushr 1
            val step = n / len
            var i = 0
            while (i < n) {
                var idx = 0
                for (j in 0 until half) {
                    val c = cosTab[idx]
                    val s = if (inverse) sinTab[idx] else -sinTab[idx]
                    val k = i + j
                    val l = k + half
                    val vr = re[l] * c - im[l] * s
                    val vi = re[l] * s + im[l] * c
                    re[l] = re[k] - vr; im[l] = im[k] - vi
                    re[k] += vr; im[k] += vi
                    idx += step
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            val invN = 1.0f / n
            for (i in 0 until n) { re[i] *= invN; im[i] *= invN }
        }
    }

    @Synchronized
    fun reset() {
        inRing.fill(0f); peRing.fill(0f); outAcc.fill(0f); outQueue.fill(0f)
        smoothGain.fill(1f); noisePsd.fill(0f); noiseInit = false; minFrameE = 1e9f
        ringIdx = 0; hopCnt = 0; prevIn = 0f
        wRing.fill(0f); wWrite = 0L; posA = 0.0; posB = 0.0; wPhase = 0.0
        speechEnv = 0f; gateGain = 1f; compGain = 1f
        hpFilter.reset(); chestScoop.reset(); femaleBody.reset()
        femalePres.reset(); silkLp.reset(); breathBp.reset(); consonantHp.reset()
        lastFilterHash = 0
        updateFiltersIfNeeded()
    }

    private fun updateFiltersIfNeeded() {
        val hash = sampleRate * 31 +
            (formantRatio * 100).toInt() * 59 +
            (warmth * 100).toInt() * 113 +
            (breathiness * 100).toInt() * 227 +
            (silk * 100).toInt() * 449
        if (hash == lastFilterHash) return
        lastFilterHash = hash

        val fs = sampleRate.toFloat()
        // Cắt sâu hơn vùng vang ngực nam 130-260Hz
        hpFilter.setHighPass(fs, 125f + warmth * 70f, 0.707f)
        chestScoop.setPeaking(fs, 225f, 0.95f, -(2.0f + warmth * 5.2f))
        femaleBody.setPeaking(fs, 540f, 0.85f, 1.0f + warmth * 1.4f)
        femalePres.setPeaking(fs, 2350f, 0.90f, 1.2f + (formantRatio - 1.0f) * 5.2f)
        val lpFreq = (7600f - silk * 2400f + breathiness * 450f).coerceIn(4500f, fs * 0.44f)
        silkLp.setLowPass(fs, lpFreq, 0.65f)
        breathBp.setBandPass(fs, 4300f.coerceAtMost(fs * 0.41f), 1.15f)
        consonantHp.setHighPass(fs, 4500f.coerceAtMost(fs * 0.42f), 0.707f)
    }

    @Synchronized
    fun processShorts(data: ShortArray, offset: Int, count: Int) {
        updateFiltersIfNeeded()
        val pRatio = pitchRatio.coerceIn(0.85f, 2.25f)
        val fRatio = formantRatio.coerceIn(0.95f, 1.45f)
        val wAmt = warmth.coerceIn(0f, 1f)
        val bAmt = breathiness.coerceIn(0f, 1f)
        val sAmt = silk.coerceIn(0f, 1f)

        if (abs(pRatio - 1.0f) < 0.015f && abs(fRatio - 1.0f) < 0.015f && wAmt < 0.02f && bAmt < 0.02f && sAmt < 0.02f) {
            return
        }

        val warpRatio = (fRatio / pRatio).coerceIn(0.50f, 1.35f)
        val doLpc = abs(warpRatio - 1.0f) >= 0.03f
        val doPitch = abs(pRatio - 1.0f) >= 0.015f

        if (channels == 2) {
            var i = 0
            while (i + 1 < count) {
                val mono = (data[offset + i].toFloat() + data[offset + i + 1].toFloat()) * (0.5f / 32768f)
                val out = processSample(mono, pRatio, warpRatio, doLpc, doPitch, bAmt, sAmt)
                val s = (out * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                data[offset + i] = s; data[offset + i + 1] = s
                i += 2
            }
        } else {
            for (i in 0 until count) {
                val idx = offset + i
                val out = processSample(data[idx].toFloat() / 32768f, pRatio, warpRatio, doLpc, doPitch, bAmt, sAmt)
                data[idx] = (out * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
    }

    @Synchronized
    fun processFloats(data: FloatArray, offset: Int, count: Int) {
        updateFiltersIfNeeded()
        val pRatio = pitchRatio.coerceIn(0.85f, 2.25f)
        val fRatio = formantRatio.coerceIn(0.95f, 1.45f)
        val warpRatio = (fRatio / pRatio).coerceIn(0.50f, 1.35f)
        val doLpc = abs(warpRatio - 1.0f) >= 0.03f
        val doPitch = abs(pRatio - 1.0f) >= 0.015f
        if (!doPitch && !doLpc && warmth < 0.02f && breathiness < 0.02f && silk < 0.02f) return
        for (i in 0 until count) {
            val idx = offset + i
            data[idx] = processSample(data[idx], pRatio, warpRatio, doLpc, doPitch, breathiness, silk).coerceIn(-1f, 1f)
        }
    }

    fun processPcm16Bytes(data: ByteArray, offset: Int, byteCount: Int) {
        val n = byteCount / 2; if (n <= 0) return
        val tmp = ShortArray(n)
        ByteBuffer.wrap(data, offset, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(tmp)
        processShorts(tmp, 0, n)
        ByteBuffer.wrap(data, offset, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(tmp)
    }

    fun processByteBuffer(buffer: ByteBuffer, byteCount: Int) {
        val n = byteCount / 2; if (n <= 0) return
        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val start = if (dup.position() >= byteCount) dup.position() - byteCount else 0
        val tmp = ShortArray(n)
        dup.position(start); for (i in 0 until n) tmp[i] = dup.short
        processShorts(tmp, 0, n)
        dup.position(start); for (i in 0 until n) dup.putShort(tmp[i])
    }

    private fun processSample(
        raw: Float,
        pRatio: Float,
        warpRatio: Float,
        doLpc: Boolean,
        doPitch: Boolean,
        bAmt: Float,
        sAmt: Float
    ): Float {
        val absRaw = abs(raw)
        speechEnv = if (absRaw > speechEnv) speechEnv * 0.90f + absRaw * 0.10f else speechEnv * 0.995f + absRaw * 0.005f
        val gThresh = 0.004f + sAmt * 0.008f
        val gTarget = if (speechEnv < gThresh) (speechEnv / gThresh).coerceIn(0.06f, 1f) else 1f
        gateGain = gateGain * 0.95f + gTarget * 0.05f
        val gated = raw * gateGain

        // Stage 1: Khử tiếng ồn quạt nền (Wiener STFT) + LPC Vocal Tract
        val stftOut = if (doLpc || doPitch) {
            val pe = gated - 0.95f * prevIn
            prevIn = gated
            inRing[ringIdx] = gated
            peRing[ringIdx] = pe
            ringIdx = (ringIdx + 1) % stftW
            val outSample = outQueue[hopCnt]
            hopCnt++
            if (hopCnt >= stftH) {
                hopCnt = 0
                processStftFrame(warpRatio, doLpc)
            }
            outSample
        } else {
            gated
        }

        // Phụ âm gió đã được làm sạch tiếng quạt
        val consonantAir = consonantHp.process(stftOut)

        // Stage 2: Pitch-Synchronous Cubic WSOLA
        wRing[(wWrite and WSOLA_MASK).toInt()] = stftOut
        wWrite++

        val pitched = if (doPitch && wWrite > maxPeriod + compareLen + 64) {
            val prevPh = wPhase
            wPhase += 1.0 / grainLen
            if (prevPh < 0.5 && wPhase >= 0.5) posB = findBestWsolaPos(posA, pRatio)
            if (wPhase >= 1.0) {
                wPhase -= 1.0
                posA = findBestWsolaPos(posB, pRatio)
            }
            posA += pRatio
            posB += pRatio

            val maxR = (wWrite - 3).toDouble()
            val minR = (wWrite - WSOLA_BUF + 4).toDouble()
            if (posA > maxR) posA = maxR else if (posA < minR) posA = minR
            if (posB > maxR) posB = maxR else if (posB < minR) posB = minR

            val wA = (0.5 * (1.0 - cos(2.0 * PI * wPhase))).toFloat()
            readCubic(posA) * wA + readCubic(posB) * (1.0f - wA)
        } else {
            posA = (wWrite - 32).toDouble(); posB = posA
            stftOut
        }

        // Stage 3: Female Vocal Studio Chain
        var y = hpFilter.process(pitched)
        y = chestScoop.process(y)
        y = femaleBody.process(y)
        y = femalePres.process(y)
        y = silkLp.process(y)

        y += consonantAir * 0.16f
        if (bAmt > 0.02f && speechEnv > 0.012f) {
            val noise = breathBp.process(nextWhiteNoise())
            val bLevel = bAmt * 0.09f * ((speechEnv - 0.012f) * 3.2f).coerceIn(0f, 1f)
            y += noise * bLevel
        }

        if (sAmt > 0.02f) {
            val thresh = 0.19f - sAmt * 0.07f
            val targetC = if (speechEnv > thresh) {
                (1.0f / (speechEnv / thresh).pow(0.45f * sAmt)) * (1.0f + sAmt * 0.18f)
            } else {
                1.0f + sAmt * 0.12f
            }
            compGain = compGain * 0.985f + targetC * 0.015f
            y *= compGain
        }

        return fastTanh((y * 1.12f).coerceIn(-2.8f, 2.8f)) * 0.96f
    }

    private fun processStftFrame(warpRatio: Float, doLpc: Boolean) {
        val w = stftW
        val n = fftN

        var frameE = 0f
        for (i in 0 until w) {
            val idx = (ringIdx + i) % w
            val hw = hannWin[i]
            val s = inRing[idx] * hw
            specRe[i] = s
            specIm[i] = 0f
            frameE += s * s
            fftRe[i] = peRing[idx] * hw
            fftIm[i] = 0f
        }
        frameE /= w
        for (i in w until n) {
            specRe[i] = 0f; specIm[i] = 0f; fftRe[i] = 0f; fftIm[i] = 0f
        }

        // 1. Tính bộ lọc khoang miệng LPC
        if (doLpc) {
            fft(fftRe, fftIm, false)
            for (i in 0 until n) {
                fftRe[i] = fftRe[i] * fftRe[i] + fftIm[i] * fftIm[i]
                fftIm[i] = 0f
            }
            fft(fftRe, fftIm, true)

            if (fftRe[0] > 1e-6f) {
                for (i in 0..lpcOrder) acBuf[i] = fftRe[i]
                acBuf[0] *= 1.002f
                val gainE = levinsonDurbin(acBuf, lpcOrder)

                for (i in 0..lpcOrder) { fftRe[i] = lpcA[i]; fftIm[i] = 0f }
                for (i in (lpcOrder + 1) until n) { fftRe[i] = 0f; fftIm[i] = 0f }
                fft(fftRe, fftIm, false)

                for (k in 0 until nBins) {
                    val magA = sqrt(fftRe[k] * fftRe[k] + fftIm[k] * fftIm[k]) + 1e-5f
                    logEnv[k] = ln(gainE / magA + 1e-6f)
                }

                val lowCut = max(2, (150f * n / sampleRate).toInt())
                val hiCut = (5600f * n / sampleRate).toInt().coerceAtMost(nBins - 1)
                for (k in 0 until nBins) {
                    val src = k / warpRatio
                    val i0 = src.toInt()
                    val frac = src - i0
                    val warped = when {
                        i0 + 1 < nBins -> logEnv[i0] * (1f - frac) + logEnv[i0 + 1] * frac
                        i0 < nBins -> logEnv[i0]
                        else -> logEnv[nBins - 1]
                    }
                    var diff = (warped - logEnv[k]).coerceIn(-2.8f, 2.0f)
                    if (k == 0) diff = 0f
                    else if (k < lowCut) diff *= k.toFloat() / lowCut
                    else if (k > hiCut) {
                        val fade = 1f - (k - hiCut).toFloat() / max(1, (nBins - hiCut) / 2)
                        diff *= fade.coerceIn(0f, 1f)
                    }
                    val g = exp(diff)
                    smoothGain[k] = smoothGain[k] * 0.35f + g * 0.65f
                }
            } else {
                for (k in 0 until nBins) smoothGain[k] = smoothGain[k] * 0.7f + 0.3f
            }
        } else {
            for (k in 0 until nBins) smoothGain[k] = 1f
        }

        // 2. FFT phổ gốc + Khử tiếng quạt/ồn nền Wiener thích ứng
        fft(specRe, specIm, false)

        if (!noiseInit) {
            for (k in 0 until nBins) noisePsd[k] = specRe[k] * specRe[k] + specIm[k] * specIm[k]
            minFrameE = frameE + 1e-9f
            noiseInit = true
        } else {
            if (frameE < minFrameE) minFrameE = minFrameE * 0.80f + frameE * 0.20f
            else minFrameE = minFrameE * 1.0015f + 1e-9f
        }
        val isQuiet = frameE < minFrameE * 2.5f

        for (k in 0 until nBins) {
            val psd = specRe[k] * specRe[k] + specIm[k] * specIm[k]
            if (isQuiet) noisePsd[k] = noisePsd[k] * 0.85f + psd * 0.15f
            else if (psd < noisePsd[k]) noisePsd[k] = noisePsd[k] * 0.90f + psd * 0.10f

            val wiener = ((psd - 2.0f * noisePsd[k]) / (psd + 1e-9f)).coerceIn(0.10f, 1.0f)
            val totalGain = smoothGain[k] * wiener
            specRe[k] *= totalGain
            specIm[k] *= totalGain
            if (k in 1 until (nBins - 1)) {
                val m = n - k
                specRe[m] *= totalGain
                specIm[m] *= totalGain
            }
        }

        fft(specRe, specIm, true)
        for (i in 0 until n) outAcc[i] += specRe[i] * 0.5f
        for (i in 0 until stftH) outQueue[i] = outAcc[i]
        System.arraycopy(outAcc, stftH, outAcc, 0, n - stftH)
        for (i in (n - stftH) until n) outAcc[i] = 0f
    }

    private fun levinsonDurbin(r: FloatArray, order: Int): Float {
        lpcA[0] = 1f
        for (i in 1..order) lpcA[i] = 0f
        var e = r[0] + 1e-9f
        for (i in 1..order) {
            var acc = r[i]
            for (j in 1 until i) acc += lpcA[j] * r[i - j]
            val k = (-acc / (e + 1e-12f)).coerceIn(-0.97f, 0.97f)
            for (j in 1 until i) lpcTmp[j] = lpcA[j] + k * lpcA[i - j]
            for (j in 1 until i) lpcA[j] = lpcTmp[j]
            lpcA[i] = k
            e *= (1f - k * k)
            if (e < 1e-8f) break
        }
        return sqrt(max(e, 1e-8f))
    }

    private fun findBestWsolaPos(otherPos: Double, ratio: Float): Double {
        val delta = (ratio - 1.0) * grainLen
        val maxPos = if (ratio >= 1.0f) wWrite.toDouble() - delta - 36.0 else wWrite.toDouble() - 36.0
        val minPos = maxPos - maxPeriod.toDouble()
        val safeMin = max(minPos, (wWrite - WSOLA_BUF + compareLen + 64).toDouble())
        val safeMax = max(maxPos, safeMin)

        val otherBase = floor(otherPos).toLong()
        val startC = floor(safeMin).toLong()
        val endC = floor(safeMax).toLong()

        var bestPos = endC.toDouble()
        var bestScore = Float.NEGATIVE_INFINITY
        var cand = startC
        while (cand <= endC) {
            var cross = 0f
            var energyB = 1e-6f
            var j = 0
            while (j < compareLen) {
                val a = wRing[((otherBase - j) and WSOLA_MASK).toInt()]
                val b = wRing[((cand - j) and WSOLA_MASK).toInt()]
                cross += a * b
                energyB += b * b
                j += corrStride
            }
            val score = cross / sqrt(energyB)
            if (score > bestScore) { bestScore = score; bestPos = cand.toDouble() }
            cand += corrStride
        }
        return (bestPos + (otherPos - floor(otherPos))).coerceIn(safeMin, safeMax)
    }

    private fun readCubic(pos: Double): Float {
        val i0 = floor(pos).toLong()
        val f = (pos - i0).toFloat()
        val sM1 = wRing[((i0 - 1) and WSOLA_MASK).toInt()]
        val s0 = wRing[(i0 and WSOLA_MASK).toInt()]
        val s1 = wRing[((i0 + 1) and WSOLA_MASK).toInt()]
        val s2 = wRing[((i0 + 2) and WSOLA_MASK).toInt()]
        val c1 = 0.5f * (s1 - sM1)
        val c2 = sM1 - 2.5f * s0 + 2.0f * s1 - 0.5f * s2
        val c3 = 0.5f * (s2 - sM1) + 1.5f * (s0 - s1)
        return ((c3 * f + c2) * f + c1) * f + s0
    }

    private fun nextWhiteNoise(): Float {
        var x = rngState
        x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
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
        val c = cos(w0); val a = sin(w0) / (2.0 * q); val a0 = 1.0 + a
        b0 = ((1.0 + c) * 0.5 / a0).toFloat(); b1 = (-(1.0 + c) / a0).toFloat(); b2 = ((1.0 + c) * 0.5 / a0).toFloat()
        a1 = (-2.0 * c / a0).toFloat(); a2 = ((1.0 - a) / a0).toFloat()
    }

    fun setLowPass(fs: Float, freq: Float, q: Float = 0.707f) {
        val w0 = 2.0 * PI * freq.coerceIn(200f, fs * 0.45f) / fs
        val c = cos(w0); val a = sin(w0) / (2.0 * q); val a0 = 1.0 + a
        b0 = ((1.0 - c) * 0.5 / a0).toFloat(); b1 = ((1.0 - c) / a0).toFloat(); b2 = ((1.0 - c) * 0.5 / a0).toFloat()
        a1 = (-2.0 * c / a0).toFloat(); a2 = ((1.0 - a) / a0).toFloat()
    }

    fun setBandPass(fs: Float, freq: Float, q: Float = 1.2f) {
        val w0 = 2.0 * PI * freq.coerceIn(200f, fs * 0.44f) / fs
        val c = cos(w0); val a = sin(w0) / (2.0 * q); val a0 = 1.0 + a
        b0 = (a / a0).toFloat(); b1 = 0f; b2 = (-a / a0).toFloat()
        a1 = (-2.0 * c / a0).toFloat(); a2 = ((1.0 - a) / a0).toFloat()
    }

    fun setPeaking(fs: Float, freq: Float, q: Float, gainDb: Float) {
        val g = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq.coerceIn(40f, fs * 0.44f) / fs
        val c = cos(w0); val a = sin(w0) / (2.0 * q); val a0 = 1.0 + a / g
        b0 = ((1.0 + a * g) / a0).toFloat(); b1 = ((-2.0 * c) / a0).toFloat(); b2 = ((1.0 - a * g) / a0).toFloat()
        a1 = ((-2.0 * c) / a0).toFloat(); a2 = ((1.0 - a / g) / a0).toFloat()
    }

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        if (y.isNaN() || y.isInfinite()) { reset(); return 0f }
        return y
    }
}
