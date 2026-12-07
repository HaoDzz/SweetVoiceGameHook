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

class VoiceChangerHook : IXposedHookLoadPackage {

    companion object {
        private const val MODULE_PACKAGE = "com.sweetvoice.gamehook"
        private const val SKIP_KEY = "sv_skip_reentrant"
    }

    private val dspEngine = VoiceDspEngine()
    private val aiBridge = AiBridgeClient()
    private val inHookGuard = ThreadLocal<Boolean>()

    @Volatile private var prefs: XSharedPreferences? = null
    @Volatile private var lastSyncTime = 0L
    @Volatile private var isEnabled = true
    @Volatile private var aiEnabled = false
    @Volatile private var aiProfile = "v4"

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == "android" || lpparam.packageName == MODULE_PACKAGE) return

        prefs = XSharedPreferences(MODULE_PACKAGE, MainActivity.PREFS_NAME).apply { makeWorldReadable() }
        syncConfig(force = true)

        val shortHook = createGuardedHook { param, sr, ch ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 0) return@createGuardedHook
            processUniformShorts(param.args[0] as ShortArray, param.args[1] as Int, read, sr, ch)
        }
        val byteHook = createGuardedHook { param, sr, ch ->
            val read = param.result as? Int ?: return@createGuardedHook
            val n = read / 2; if (n <= 0) return@createGuardedHook
            val data = param.args[0] as ByteArray
            val off = param.args[1] as Int
            val tmp = ShortArray(n)
            ByteBuffer.wrap(data, off, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(tmp)
            processUniformShorts(tmp, 0, n, sr, ch)
            ByteBuffer.wrap(data, off, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(tmp)
        }
        val bufferHook = createGuardedHook { param, sr, ch ->
            val read = param.result as? Int ?: return@createGuardedHook
            val n = read / 2; if (n <= 0) return@createGuardedHook
            val buf = (param.args[0] as ByteBuffer).duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val start = if (buf.position() >= read) buf.position() - read else 0
            val tmp = ShortArray(n)
            buf.position(start); for (i in 0 until n) tmp[i] = buf.short
            processUniformShorts(tmp, 0, n, sr, ch)
            buf.position(start); for (i in 0 until n) buf.putShort(tmp[i])
        }
        val floatHook = createGuardedHook { param, sr, ch ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 0) return@createGuardedHook
            val data = param.args[0] as FloatArray
            val off = param.args[1] as Int
            val tmp = ShortArray(read) { i -> (data[off + i] * 32767f).toInt().coerceIn(-32768, 32767).toShort() }
            processUniformShorts(tmp, 0, read, sr, ch)
            for (i in 0 until read) data[off + i] = tmp[i] / 32768f
        }

        hookSafe(shortHook, ShortArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        hookSafe(shortHook, ShortArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        hookSafe(byteHook, ByteArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        hookSafe(byteHook, ByteArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        hookSafe(bufferHook, ByteBuffer::class.java, Int::class.javaPrimitiveType!!)
        hookSafe(bufferHook, ByteBuffer::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        hookSafe(floatHook, FloatArray::class.java, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
    }

    private fun processUniformShorts(data: ShortArray, offset: Int, count: Int, sr: Int, ch: Int) {
        if (aiProfile == "raw") return
        if (aiEnabled && aiBridge.processShorts(data, offset, count, sr, ch)) {
            return
        }
        dspEngine.configure(sr, ch)
        dspEngine.processShorts(data, offset, count)
    }

    private fun hookSafe(callback: XC_MethodHook, vararg paramTypes: Class<*>) {
        try {
            XposedHelpers.findAndHookMethod(AudioRecord::class.java, "read", *paramTypes, callback)
        } catch (t: Throwable) {
            XposedBridge.log("SweetVoice: Skip overload (${t.message})")
        }
    }

    private fun createGuardedHook(processor: (XC_MethodHook.MethodHookParam, Int, Int) -> Unit): XC_MethodHook {
        return object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (inHookGuard.get() == true) param.setObjectExtra(SKIP_KEY, true)
                else { inHookGuard.set(true); param.setObjectExtra(SKIP_KEY, false) }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.getObjectExtra(SKIP_KEY) == true) return
                try {
                    syncConfig(force = false)
                    if (isEnabled) {
                        val rec = param.thisObject as? AudioRecord
                        val sr = rec?.sampleRate ?: 44100
                        val ch = rec?.channelCount ?: 1
                        processor(param, sr, ch)
                    }
                } finally {
                    inHookGuard.set(false)
                }
            }
        }
    }

    private fun syncConfig(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSyncTime < 400L) return
        lastSyncTime = now
        val p = prefs ?: return
        p.reload()
        isEnabled = p.getBoolean(MainActivity.KEY_ENABLED, true)
        aiEnabled = p.getBoolean(MainActivity.KEY_AI_ENABLED, false)
        aiProfile = p.getString(MainActivity.KEY_AI_PROFILE, "v4") ?: "v4"
        aiBridge.serverUrl = p.getString(MainActivity.KEY_AI_URL, "") ?: ""
        aiBridge.profileId = aiProfile
        aiBridge.semitones = p.getInt(MainActivity.KEY_AI_SEMITONES, 9)

        dspEngine.pitchRatio = p.getFloat(MainActivity.KEY_PITCH, 1.72f)
        dspEngine.formantRatio = p.getFloat(MainActivity.KEY_FORMANT, 1.19f)
        dspEngine.warmth = p.getFloat(MainActivity.KEY_WARMTH, 0.66f)
        dspEngine.breathiness = p.getFloat(MainActivity.KEY_BREATH, 0.28f)
        dspEngine.silk = p.getFloat(MainActivity.KEY_SILK, 0.72f)
    }
}
