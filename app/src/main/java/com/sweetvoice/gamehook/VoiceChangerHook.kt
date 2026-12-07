package com.sweetvoice.gamehook

import android.media.AudioRecord
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.nio.ByteBuffer

class VoiceChangerHook : IXposedHookLoadPackage {

    companion object {
        private const val MODULE_PACKAGE = "com.sweetvoice.gamehook"
        private const val SKIP_KEY = "sv_skip_reentrant"
    }

    private val dspEngine = VoiceDspEngine()
    private val inHookGuard = ThreadLocal<Boolean>()

    @Volatile private var prefs: XSharedPreferences? = null
    @Volatile private var lastSyncTime = 0L
    @Volatile private var isEnabled = true

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == "android" || lpparam.packageName == MODULE_PACKAGE) return

        prefs = XSharedPreferences(MODULE_PACKAGE, MainActivity.PREFS_NAME).apply { makeWorldReadable() }
        syncConfig(force = true)

        val shortHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 0) return@createGuardedHook
            dspEngine.processShorts(param.args[0] as ShortArray, param.args[1] as Int, read)
        }
        val byteHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 1) return@createGuardedHook
            dspEngine.processPcm16Bytes(param.args[0] as ByteArray, param.args[1] as Int, read)
        }
        val bufferHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 1) return@createGuardedHook
            dspEngine.processByteBuffer(param.args[0] as ByteBuffer, read)
        }
        val floatHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 0) return@createGuardedHook
            dspEngine.processFloats(param.args[0] as FloatArray, param.args[1] as Int, read)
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
            XposedBridge.log("SweetVoice: Skip overload (${t.message})")
        }
    }

    private fun createGuardedHook(processor: (XC_MethodHook.MethodHookParam) -> Unit): XC_MethodHook {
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
                        if (rec != null) dspEngine.configure(rec.sampleRate, rec.channelCount)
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
        if (!force && now - lastSyncTime < 400L) return
        lastSyncTime = now
        val p = prefs ?: return
        p.reload()
        isEnabled = p.getBoolean(MainActivity.KEY_ENABLED, true)
        dspEngine.pitchRatio = p.getFloat(MainActivity.KEY_PITCH, 1.62f)
        dspEngine.formantRatio = p.getFloat(MainActivity.KEY_FORMANT, 1.18f)
        dspEngine.warmth = p.getFloat(MainActivity.KEY_WARMTH, 0.68f)
        dspEngine.breathiness = p.getFloat(MainActivity.KEY_BREATH, 0.22f)
        dspEngine.silk = p.getFloat(MainActivity.KEY_SILK, 0.72f)
    }
}
