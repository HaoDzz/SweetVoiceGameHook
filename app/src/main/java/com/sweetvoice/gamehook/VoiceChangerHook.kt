package com.sweetvoice.gamehook

import android.media.AudioRecord
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor

class VoiceChangerHook : IXposedHookLoadPackage {

    companion object {
        private const val MODULE_PACKAGE = "com.sweetvoice.gamehook"
        private const val SKIP_KEY = "sv_skip_reentrant"
    }

    private val pitchShifter = RealtimePitchShifter()
    private val inHookGuard = ThreadLocal<Boolean>()

    @Volatile private var prefs: XSharedPreferences? = null
    @Volatile private var lastSyncTime = 0L
    @Volatile private var isEnabled = true

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == "android" || lpparam.packageName == MODULE_PACKAGE) return

        prefs = XSharedPreferences(MODULE_PACKAGE, MainActivity.PREFS_NAME).apply {
            makeWorldReadable()
        }
        syncConfig(force = true)

        val shortHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 0) return@createGuardedHook
            val data = param.args[0] as ShortArray
            val offset = param.args[1] as Int
            pitchShifter.processShorts(data, offset, read)
        }

        val byteHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 1) return@createGuardedHook
            val data = param.args[0] as ByteArray
            val offset = param.args[1] as Int
            pitchShifter.processPcm16Bytes(data, offset, read)
        }

        val bufferHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 1) return@createGuardedHook
            val buffer = param.args[0] as ByteBuffer
            pitchShifter.processByteBuffer(buffer, read)
        }

        val floatHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 0) return@createGuardedHook
            val data = param.args[0] as FloatArray
            val offset = param.args[1] as Int
            pitchShifter.processFloats(data, offset, read)
        }

        hookSafe(shortHook, ShortArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        hookSafe(shortHook, ShortArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        hookSafe(byteHook, ByteArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        hookSafe(byteHook, ByteArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        hookSafe(bufferHook, ByteBuffer::class.java, Int::class.javaPrimitiveType!!)
        hookSafe(bufferHook, ByteBuffer::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        hookSafe(floatHook, FloatArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
    }

    private fun hookSafe(callback: XC_MethodHook, vararg paramTypes: Class<*>) {
        try {
            XposedHelpers.findAndHookMethod(AudioRecord::class.java, "read", *paramTypes, callback)
        } catch (t: Throwable) {
            XposedBridge.log("SweetVoice: Bỏ qua overload không tồn tại (${t.message})")
        }
    }

    private fun createGuardedHook(processor: (XC_MethodHook.MethodHookParam) -> Unit): XC_MethodHook {
        return object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (inHookGuard.get() == true) {
                    param.setObjectExtra(SKIP_KEY, true)
                } else {
                    inHookGuard.set(true)
                    param.setObjectExtra(SKIP_KEY, false)
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.getObjectExtra(SKIP_KEY) == true) return
                try {
                    syncConfig(force = false)
                    if (isEnabled) {
                        processor(param)
                    }
                } finally {
                    inHookGuard.set(false)
                }
            }
        }
    }

    private fun syncConfig(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSyncTime < 500L) return
        lastSyncTime = now

        val p = prefs ?: return
        p.reload()
        isEnabled = p.getBoolean(MainActivity.KEY_ENABLED, true)
        pitchShifter.pitchRatio = p.getFloat(MainActivity.KEY_PITCH, 1.38f)
        pitchShifter.highPassStrength = p.getFloat(MainActivity.KEY_HIGHPASS, 0.65f)
        pitchShifter.brightnessGain = p.getFloat(MainActivity.KEY_BRIGHTNESS, 0.45f)
    }
}

class RealtimePitchShifter(
    @Volatile var pitchRatio: Float = 1.38f,
    @Volatile var highPassStrength: Float = 0.65f,
    @Volatile var brightnessGain: Float = 0.45f,
    private val windowSize: Int = 1024
) {
    private val bufSize = windowSize * 4
    private val ringBuffer = FloatArray(bufSize)
    private var writeIdx = 0
    private var phase = 0.0f

    private var prevIn = 0f
    private var prevHpOut = 0f
    private var prevBrightIn = 0f

    @Synchronized
    fun processShorts(data: ShortArray, offset: Int, count: Int) {
        val ratio = pitchRatio
        val hpStr = highPassStrength
        val bright = brightnessGain * 0.4f
        val doPitch = abs(ratio - 1.0f) >= 0.01f
        val step = (ratio - 1.0f) / windowSize
        val hpAlpha = 0.85f + (hpStr * 0.12f)

        for (i in 0 until count) {
            val idx = offset + i
            val sample = processSingleSample(data[idx].toFloat(), doPitch, step, hpStr, hpAlpha, bright)
            data[idx] = sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    @Synchronized
    fun processFloats(data: FloatArray, offset: Int, count: Int) {
        val ratio = pitchRatio
        val hpStr = highPassStrength
        val bright = brightnessGain * 0.4f
        val doPitch = abs(ratio - 1.0f) >= 0.01f
        val step = (ratio - 1.0f) / windowSize
        val hpAlpha = 0.85f + (hpStr * 0.12f)

        for (i in 0 until count) {
            val idx = offset + i
            val scaled = data[idx] * 32767f
            val processed = processSingleSample(scaled, doPitch, step, hpStr, hpAlpha, bright)
            data[idx] = (processed / 32767f).coerceIn(-1.0f, 1.0f)
        }
    }

    private fun processSingleSample(
        raw: Float,
        doPitch: Boolean,
        step: Float,
        hpStr: Float,
        hpAlpha: Float,
        bright: Float
    ): Float {
        val filtered = if (hpStr > 0.01f) {
            val hp = hpAlpha * (prevHpOut + raw - prevIn)
            prevIn = raw
            prevHpOut = hp
            raw * (1f - hpStr) + hp * hpStr
        } else {
            prevIn = raw
            prevHpOut = raw
            raw
        }

        ringBuffer[writeIdx] = filtered
        val pitched = if (doPitch) {
            val p1 = phase
            var p2 = phase + 0.5f
            if (p2 >= 1.0f) p2 -= 1.0f

            val gain1 = 1.0f - abs(2.0f * p1 - 1.0f)
            val gain2 = 1.0f - abs(2.0f * p2 - 1.0f)

            readInterpolated(p1 * windowSize) * gain1 +
                readInterpolated(p2 * windowSize) * gain2
        } else {
            filtered
        }

        writeIdx = (writeIdx + 1) % bufSize
        if (doPitch) {
            phase -= step
            while (phase < 0.0f) phase += 1.0f
            while (phase >= 1.0f) phase -= 1.0f
        }

        val diff = pitched - prevBrightIn
        prevBrightIn = pitched
        return pitched + diff * bright
    }

    fun processPcm16Bytes(data: ByteArray, offset: Int, byteCount: Int) {
        val sampleCount = byteCount / 2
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
        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val startPos = if (dup.position() >= byteCount) dup.position() - byteCount else 0
        val sampleCount = byteCount / 2
        val temp = ShortArray(sampleCount)

        dup.position(startPos)
        for (i in 0 until sampleCount) {
            temp[i] = dup.short
        }

        processShorts(temp, 0, sampleCount)

        dup.position(startPos)
        for (i in 0 until sampleCount) {
            dup.putShort(temp[i])
        }
    }

    private fun readInterpolated(delay: Float): Float {
        var readPos = writeIdx - delay
        while (readPos < 0f) readPos += bufSize
        while (readPos >= bufSize) readPos -= bufSize

        val i0 = floor(readPos).toInt() % bufSize
        val i1 = (i0 + 1) % bufSize
        val frac = readPos - floor(readPos)
        return ringBuffer[i0] * (1.0f - frac) + ringBuffer[i1] * frac
    }
}
