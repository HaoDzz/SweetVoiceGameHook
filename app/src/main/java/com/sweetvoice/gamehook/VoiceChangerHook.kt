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

        prefs = XSharedPreferences(MODULE_PACKAGE, MainActivity.PREFS_NAME).apply {
            makeWorldReadable()
        }
        syncConfig(force = true)

        val shortHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 0) return@createGuardedHook
            val data = param.args[0] as ShortArray
            val offset = param.args[1] as Int
            dspEngine.processShorts(data, offset, read)
        }

        val byteHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 1) return@createGuardedHook
            val data = param.args[0] as ByteArray
            val offset = param.args[1] as Int
            dspEngine.processPcm16Bytes(data, offset, read)
        }

        val bufferHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 1) return@createGuardedHook
            val buffer = param.args[0] as ByteBuffer
            dspEngine.processByteBuffer(buffer, read)
        }

        val floatHook = createGuardedHook { param ->
            val read = param.result as? Int ?: return@createGuardedHook
            if (read <= 0) return@createGuardedHook
            val data = param.args[0] as FloatArray
            val offset = param.args[1] as Int
            dspEngine.processFloats(data, offset, read)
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
                        val rec = param.thisObject as? AudioRecord
                        if (rec != null) {
                            dspEngine.configure(rec.sampleRate, rec.channelCount)
                        }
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
        dspEngine.pitchRatio = p.getFloat(MainActivity.KEY_PITCH, 1.24f)
        dspEngine.clarity = p.getFloat(MainActivity.KEY_CLARITY, 0.45f)
        dspEngine.sweetness = p.getFloat(MainActivity.KEY_SWEET, 0.50f)
        dspEngine.smoothness = p.getFloat(MainActivity.KEY_SMOOTH, 0.65f)
    }
}
