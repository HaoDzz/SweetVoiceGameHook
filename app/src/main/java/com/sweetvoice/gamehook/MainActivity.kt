package com.sweetvoice.gamehook

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "sweetvoice_prefs"
        const val KEY_ENABLED = "enabled"
        const val KEY_PITCH = "v4_pitch"
        const val KEY_FORMANT = "v4_formant"
        const val KEY_WARMTH = "v4_warmth"
        const val KEY_BREATH = "v4_breath"
        const val KEY_SILK = "v4_silk"
        const val KEY_PRESET = "v4_preset"
        private const val REQ_AUDIO_PERM = 1001
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var layoutStatusPill: LinearLayout
    private lateinit var viewStatusDot: View
    private lateinit var tvStatus: TextView
    private lateinit var tvPowerSub: TextView
    private lateinit var switchEnable: SwitchCompat
    private lateinit var visualizerView: VoiceVisualizerView
    private lateinit var tvBaseHz: TextView
    private lateinit var tvTargetHz: TextView
    private lateinit var btnAutoCalibrate: AppCompatButton
    private lateinit var btnLiveMonitor: AppCompatButton
    private lateinit var btnRecordTest: AppCompatButton
    private lateinit var btnPlayFemale: AppCompatButton
    private lateinit var btnPlayRaw: AppCompatButton
    private lateinit var tvTestHint: TextView

    private lateinit var cardPresetV1: LinearLayout
    private lateinit var cardPresetV2: LinearLayout
    private lateinit var cardPresetV3: LinearLayout
    private lateinit var cardPresetRaw: LinearLayout
    private lateinit var tvPresetV1Title: TextView
    private lateinit var tvPresetV2Title: TextView
    private lateinit var tvPresetV3Title: TextView
    private lateinit var tvPresetRawTitle: TextView

    private lateinit var tvPitchVal: TextView
    private lateinit var tvFormantVal: TextView
    private lateinit var tvWarmthVal: TextView
    private lateinit var tvBreathVal: TextView
    private lateinit var tvSilkVal: TextView
    private lateinit var seekPitch: SeekBar
    private lateinit var seekFormant: SeekBar
    private lateinit var seekWarmth: SeekBar
    private lateinit var seekBreath: SeekBar
    private lateinit var seekSilk: SeekBar

    @Volatile private var isRecording = false
    @Volatile private var isPlaying = false
    @Volatile private var isLiveMonitoring = false
    private var pendingAction = 0 // 1=record, 2=live
    private var recordedPcm: ShortArray? = null
    private var detectedBaseHz = 0f
    private var currentPresetId = 1
    private val previewEngine = VoiceDspEngine()

    @SuppressLint("WorldReadableFiles")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()

        prefs = try {
            val worldPrefs = getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
            layoutStatusPill.setBackgroundResource(R.drawable.bg_pill_status_on)
            viewStatusDot.setBackgroundResource(R.drawable.bg_dot_on)
            tvStatus.text = "LSPosed ON"
            tvStatus.setTextColor(Color.parseColor("#34D399"))
            worldPrefs
        } catch (e: SecurityException) {
            layoutStatusPill.setBackgroundResource(R.drawable.bg_pill_status_off)
            viewStatusDot.setBackgroundResource(R.drawable.bg_dot_off)
            tvStatus.text = "LSPosed OFF"
            tvStatus.setTextColor(Color.parseColor("#FB7185"))
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        loadSavedSettings()
        setupListeners()
    }

    private fun bindViews() {
        layoutStatusPill = findViewById(R.id.layoutStatusPill)
        viewStatusDot = findViewById(R.id.viewStatusDot)
        tvStatus = findViewById(R.id.tvStatus)
        tvPowerSub = findViewById(R.id.tvPowerSub)
        switchEnable = findViewById(R.id.switchEnable)
        visualizerView = findViewById(R.id.visualizerView)
        tvBaseHz = findViewById(R.id.tvBaseHz)
        tvTargetHz = findViewById(R.id.tvTargetHz)
        btnAutoCalibrate = findViewById(R.id.btnAutoCalibrate)
        btnLiveMonitor = findViewById(R.id.btnLiveMonitor)
        btnRecordTest = findViewById(R.id.btnRecordTest)
        btnPlayFemale = findViewById(R.id.btnPlayFemale)
        btnPlayRaw = findViewById(R.id.btnPlayRaw)
        tvTestHint = findViewById(R.id.tvTestHint)

        cardPresetV1 = findViewById(R.id.cardPresetV1)
        cardPresetV2 = findViewById(R.id.cardPresetV2)
        cardPresetV3 = findViewById(R.id.cardPresetV3)
        cardPresetRaw = findViewById(R.id.cardPresetRaw)
        tvPresetV1Title = findViewById(R.id.tvPresetV1Title)
        tvPresetV2Title = findViewById(R.id.tvPresetV2Title)
        tvPresetV3Title = findViewById(R.id.tvPresetV3Title)
        tvPresetRawTitle = findViewById(R.id.tvPresetRawTitle)

        tvPitchVal = findViewById(R.id.tvPitchVal)
        tvFormantVal = findViewById(R.id.tvFormantVal)
        tvWarmthVal = findViewById(R.id.tvWarmthVal)
        tvBreathVal = findViewById(R.id.tvBreathVal)
        tvSilkVal = findViewById(R.id.tvSilkVal)
        seekPitch = findViewById(R.id.seekPitch)
        seekFormant = findViewById(R.id.seekFormant)
        seekWarmth = findViewById(R.id.seekWarmth)
        seekBreath = findViewById(R.id.seekBreath)
        seekSilk = findViewById(R.id.seekSilk)
    }

    private fun loadSavedSettings() {
        val en = prefs.getBoolean(KEY_ENABLED, true)
        switchEnable.isChecked = en
        updatePowerText(en)
        seekPitch.progress = ((prefs.getFloat(KEY_PITCH, 1.62f) - 1.0f) * 100f).toInt().coerceIn(0, 120)
        seekFormant.progress = ((prefs.getFloat(KEY_FORMANT, 1.18f) - 1.0f) * 100f).toInt().coerceIn(0, 40)
        seekWarmth.progress = (prefs.getFloat(KEY_WARMTH, 0.68f) * 100f).toInt().coerceIn(0, 100)
        seekBreath.progress = (prefs.getFloat(KEY_BREATH, 0.22f) * 100f).toInt().coerceIn(0, 100)
        seekSilk.progress = (prefs.getFloat(KEY_SILK, 0.72f) * 100f).toInt().coerceIn(0, 100)
        currentPresetId = prefs.getInt(KEY_PRESET, 1)
        updateLabels()
        highlightPreset(currentPresetId)
    }

    private fun updatePowerText(en: Boolean) {
        tvPowerSub.text = if (en) "Đang bật • Tự đổi ngay khi mở mic trong trận" else "Đang tắt • Game sẽ thu giọng thật của bạn"
    }

    private fun setupListeners() {
        switchEnable.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(KEY_ENABLED, isChecked).apply()
            updatePowerText(isChecked)
        }

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateLabels()
                if (fromUser) {
                    currentPresetId = 0
                    highlightPreset(0)
                    saveSliders(0)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

        seekPitch.setOnSeekBarChangeListener(seekListener)
        seekFormant.setOnSeekBarChangeListener(seekListener)
        seekWarmth.setOnSeekBarChangeListener(seekListener)
        seekBreath.setOnSeekBarChangeListener(seekListener)
        seekSilk.setOnSeekBarChangeListener(seekListener)

        cardPresetV1.setOnClickListener { applyPreset(1, 62, 18, 68, 22, 72) }
        cardPresetV2.setOnClickListener { applyPreset(2, 68, 17, 48, 65, 78) }
        cardPresetV3.setOnClickListener { applyPreset(3, 88, 24, 62, 45, 65) }
        cardPresetRaw.setOnClickListener { applyPreset(4, 0, 0, 0, 0, 0) }

        btnAutoCalibrate.setOnClickListener { autoCalibrateToUser() }

        btnRecordTest.setOnClickListener {
            if (isRecording) {
                isRecording = false
            } else {
                isLiveMonitoring = false
                isPlaying = false
                requestAudioThen(1)
            }
        }

        btnLiveMonitor.setOnClickListener {
            if (isLiveMonitoring) {
                isLiveMonitoring = false
            } else {
                isRecording = false
                isPlaying = false
                requestAudioThen(2)
            }
        }

        btnPlayFemale.setOnClickListener {
            if (isPlaying) isPlaying = false else playSample(applyEffect = true)
        }

        btnPlayRaw.setOnClickListener {
            if (isPlaying) isPlaying = false else playSample(applyEffect = false)
        }
    }

    private fun applyPreset(id: Int, pitch: Int, formant: Int, warmth: Int, breath: Int, silk: Int) {
        currentPresetId = id
        seekPitch.progress = pitch
        seekFormant.progress = formant
        seekWarmth.progress = warmth
        seekBreath.progress = breath
        seekSilk.progress = silk
        updateLabels()
        highlightPreset(id)
        saveSliders(id)
    }

    private fun autoCalibrateToUser() {
        if (detectedBaseHz < 70f) return
        val targetHz = when (currentPresetId) {
            2 -> 222f
            3 -> 248f
            else -> 232f
        }
        val idealRatio = (targetHz / detectedBaseHz).coerceIn(1.30f, 2.18f)
        val idealFormant = when {
            detectedBaseHz < 112f -> 1.24f
            detectedBaseHz < 130f -> 1.18f
            else -> 1.17f
        }
        seekPitch.progress = ((idealRatio - 1.0f) * 100f).roundToInt().coerceIn(0, 120)
        seekFormant.progress = ((idealFormant - 1.0f) * 100f).roundToInt().coerceIn(0, 40)
        updateLabels()
        saveSliders(currentPresetId)
        tvTestHint.text = "Đã căn chuẩn theo giọng gốc ${detectedBaseHz.roundToInt()} Hz của bạn! Đang phát lại..."
        playSample(applyEffect = true)
    }

    private fun highlightPreset(activeId: Int) {
        val list = listOf(
            Triple(1, cardPresetV1, tvPresetV1Title),
            Triple(2, cardPresetV2, tvPresetV2Title),
            Triple(3, cardPresetV3, tvPresetV3Title),
            Triple(4, cardPresetRaw, tvPresetRawTitle)
        )
        for ((id, card, title) in list) {
            if (id == activeId) {
                card.setBackgroundResource(R.drawable.bg_preset_active)
                title.setTextColor(Color.WHITE)
            } else {
                card.setBackgroundResource(R.drawable.bg_preset_idle)
                title.setTextColor(Color.parseColor("#D8D2F5"))
            }
        }
    }

    private fun updateLabels() {
        val p = 1.0f + seekPitch.progress / 100f
        val f = 1.0f + seekFormant.progress / 100f
        tvPitchVal.text = String.format(Locale.US, "%.2fx", p)
        tvFormantVal.text = String.format(Locale.US, "%.2fx", f)
        tvWarmthVal.text = "${seekWarmth.progress}%"
        tvBreathVal.text = "${seekBreath.progress}%"
        tvSilkVal.text = "${seekSilk.progress}%"

        val base = if (detectedBaseHz > 70f) detectedBaseHz else 130f
        val estOut = (base * p).roundToInt()
        val tag = when {
            estOut < 195 -> "Hơi trầm"
            estOut <= 260 -> "Chuẩn nữ tự nhiên"
            else -> "Hơi cao/dễ thương"
        }
        tvTargetHz.text = "Sau đổi: ~$estOut Hz ($tag)"
    }

    private fun saveSliders(presetId: Int) {
        prefs.edit()
            .putFloat(KEY_PITCH, 1.0f + seekPitch.progress / 100f)
            .putFloat(KEY_FORMANT, 1.0f + seekFormant.progress / 100f)
            .putFloat(KEY_WARMTH, seekWarmth.progress / 100f)
            .putFloat(KEY_BREATH, seekBreath.progress / 100f)
            .putFloat(KEY_SILK, seekSilk.progress / 100f)
            .putInt(KEY_PRESET, presetId)
            .apply()
    }

    private fun requestAudioThen(action: Int) {
        pendingAction = action
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO_PERM)
            return
        }
        if (action == 1) startRecording() else startLiveMonitor()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_AUDIO_PERM && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (pendingAction == 1) startRecording() else if (pendingAction == 2) startLiveMonitor()
        } else {
            Toast.makeText(this, "Cần cấp quyền Micro để thử giọng", Toast.LENGTH_SHORT).show()
        }
    }

    private fun computeRms(buf: ShortArray, len: Int): Float {
        var sum = 0f
        for (i in 0 until len) { val v = buf[i] / 32768f; sum += v * v }
        return sqrt(sum / maxOf(1, len))
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        isRecording = true
        btnRecordTest.setBackgroundResource(R.drawable.bg_btn_recording)
        btnRecordTest.text = "Dừng thu"
        tvTestHint.text = "Đang thu âm... Hãy nói tự nhiên 3–5 giây rồi bấm Dừng thu."

        Thread {
            val sr = 44100
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 2, 4096))
            } catch (_: Exception) { null }

            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                isRecording = false
                runOnUiThread {
                    btnRecordTest.setBackgroundResource(R.drawable.bg_btn_primary)
                    btnRecordTest.text = "Thu mẫu"
                    tvTestHint.text = "Không mở được Micro."
                }
                return@Thread
            }

            val maxSamples = sr * 8
            val fullBuf = ShortArray(maxSamples)
            var total = 0
            val chunk = ShortArray(1024)
            try {
                rec.startRecording()
                while (isRecording && total < maxSamples) {
                    val r = rec.read(chunk, 0, minOf(chunk.size, maxSamples - total))
                    if (r > 0) {
                        System.arraycopy(chunk, 0, fullBuf, total, r)
                        total += r
                        visualizerView.updateAmplitude(computeRms(chunk, r))
                    }
                }
                rec.stop()
            } catch (_: Exception) {
            } finally {
                rec.release()
                isRecording = false
                visualizerView.resetIdle()
            }

            if (total > sr / 3) {
                val clip = fullBuf.copyOf(total)
                recordedPcm = clip
                val baseHz = VoiceDspEngine.estimateBasePitchHz(clip, sr)
                detectedBaseHz = baseHz
                runOnUiThread {
                    btnRecordTest.setBackgroundResource(R.drawable.bg_btn_primary)
                    btnRecordTest.text = "Thu lại"
                    btnPlayFemale.isEnabled = true; btnPlayFemale.alpha = 1f
                    btnPlayRaw.isEnabled = true; btnPlayRaw.alpha = 1f
                    if (baseHz > 70f) {
                        tvBaseHz.text = "Giọng gốc đo được: ${baseHz.roundToInt()} Hz"
                        btnAutoCalibrate.isEnabled = true; btnAutoCalibrate.alpha = 1f
                    } else {
                        tvBaseHz.text = "Giọng gốc: Nói rõ hơn để đo Hz chính xác"
                    }
                    updateLabels()
                    tvTestHint.text = "Đã thu xong! Bấm Căn tự động hoặc nghe so sánh Giọng nữ / Giọng gốc."
                    playSample(applyEffect = true)
                }
            } else {
                runOnUiThread {
                    btnRecordTest.setBackgroundResource(R.drawable.bg_btn_primary)
                    btnRecordTest.text = "Thu mẫu"
                    tvTestHint.text = "Đoạn thu quá ngắn, hãy nói khoảng 3 giây."
                }
            }
        }.start()
    }

    private fun playSample(applyEffect: Boolean) {
        val raw = recordedPcm ?: return
        isPlaying = true
        val targetBtn = if (applyEffect) btnPlayFemale else btnPlayRaw
        val origLabel = if (applyEffect) "Nghe nữ" else "Nghe gốc"
        targetBtn.text = "Đang phát..."

        val p = 1.0f + seekPitch.progress / 100f
        val f = 1.0f + seekFormant.progress / 100f
        val w = seekWarmth.progress / 100f
        val b = seekBreath.progress / 100f
        val s = seekSilk.progress / 100f
        val sr = 44100

        Thread {
            val outData = raw.copyOf()
            if (applyEffect) {
                previewEngine.configure(sr, 1)
                previewEngine.pitchRatio = p
                previewEngine.formantRatio = f
                previewEngine.warmth = w
                previewEngine.breathiness = b
                previewEngine.silk = s
                previewEngine.reset()
                previewEngine.processShorts(outData, 0, outData.size)
            }

            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(minBuf * 2, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            val visChunk = ShortArray(1024)
            try {
                track.play()
                var off = 0
                while (isPlaying && off < outData.size) {
                    val len = minOf(1024, outData.size - off)
                    track.write(outData, off, len)
                    System.arraycopy(outData, off, visChunk, 0, len)
                    visualizerView.updateAmplitude(computeRms(visChunk, len))
                    off += len
                }
                track.stop()
            } catch (_: Exception) {
            } finally {
                track.release()
                isPlaying = false
                visualizerView.resetIdle()
                runOnUiThread { targetBtn.text = origLabel }
            }
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun startLiveMonitor() {
        isLiveMonitoring = true
        btnLiveMonitor.setBackgroundResource(R.drawable.bg_btn_recording)
        btnLiveMonitor.text = "Tắt Live"
        tvTestHint.text = "Đang bật Nghe Live (hãy đeo tai nghe để không bị hú) — kéo thanh trượt để nghe đổi trực tiếp!"

        Thread {
            val sr = 44100
            val minIn = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val minOut = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minIn, 2048))
            } catch (_: Exception) { null }
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(minOut, 2048))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            val liveEngine = VoiceDspEngine()
            liveEngine.configure(sr, 1)
            val buf = ShortArray(512)
            try {
                if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                    rec.startRecording()
                    track.play()
                    while (isLiveMonitoring) {
                        val r = rec.read(buf, 0, buf.size)
                        if (r > 0) {
                            liveEngine.pitchRatio = 1.0f + seekPitch.progress / 100f
                            liveEngine.formantRatio = 1.0f + seekFormant.progress / 100f
                            liveEngine.warmth = seekWarmth.progress / 100f
                            liveEngine.breathiness = seekBreath.progress / 100f
                            liveEngine.silk = seekSilk.progress / 100f
                            if (switchEnable.isChecked) liveEngine.processShorts(buf, 0, r)
                            track.write(buf, 0, r)
                            visualizerView.updateAmplitude(computeRms(buf, r))
                        }
                    }
                    rec.stop()
                    track.stop()
                }
            } catch (_: Exception) {
            } finally {
                rec?.release()
                track.release()
                isLiveMonitoring = false
                visualizerView.resetIdle()
                runOnUiThread {
                    btnLiveMonitor.setBackgroundResource(R.drawable.bg_btn_secondary)
                    btnLiveMonitor.text = "Nghe Live (Tai nghe)"
                    tvTestHint.text = "Đã tắt Nghe Live. Bạn có thể vào game ngay!"
                }
            }
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRecording = false; isPlaying = false; isLiveMonitoring = false
    }
}
