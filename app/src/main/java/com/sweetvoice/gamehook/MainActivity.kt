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
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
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
        const val KEY_AI_ENABLED = "v5_ai_enabled"
        const val KEY_AI_URL = "v5_ai_url"
        const val KEY_AI_PROFILE = "v5_ai_profile"
        const val KEY_AI_SEMITONES = "v5_ai_semitones"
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
    private lateinit var switchAiMode: SwitchCompat
    private lateinit var etServerUrl: EditText
    private lateinit var btnTestPing: AppCompatButton
    private lateinit var tvPingStatus: TextView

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
    private var pendingAction = 0
    private var recordedPcm: ShortArray? = null
    private var detectedBaseHz = 0f
    private var currentPresetId = 1
    private var currentAiProfile = "v4"
    private var currentAiSemitones = 9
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
        switchAiMode = findViewById(R.id.switchAiMode)
        etServerUrl = findViewById(R.id.etServerUrl)
        btnTestPing = findViewById(R.id.btnTestPing)
        tvPingStatus = findViewById(R.id.tvPingStatus)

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

        val aiEn = prefs.getBoolean(KEY_AI_ENABLED, false)
        switchAiMode.isChecked = aiEn
        etServerUrl.setText(prefs.getString(KEY_AI_URL, "") ?: "")
        currentAiProfile = prefs.getString(KEY_AI_PROFILE, "v4") ?: "v4"
        currentAiSemitones = prefs.getInt(KEY_AI_SEMITONES, 9)
        updateAiStatusHint(aiEn)

        seekPitch.progress = ((prefs.getFloat(KEY_PITCH, 1.72f) - 1.0f) * 100f).toInt().coerceIn(0, 120)
        seekFormant.progress = ((prefs.getFloat(KEY_FORMANT, 1.19f) - 1.0f) * 100f).toInt().coerceIn(0, 40)
        seekWarmth.progress = (prefs.getFloat(KEY_WARMTH, 0.66f) * 100f).toInt().coerceIn(0, 100)
        seekBreath.progress = (prefs.getFloat(KEY_BREATH, 0.28f) * 100f).toInt().coerceIn(0, 100)
        seekSilk.progress = (prefs.getFloat(KEY_SILK, 0.72f) * 100f).toInt().coerceIn(0, 100)
        currentPresetId = prefs.getInt(KEY_PRESET, 1)
        updateLabels()
        highlightPreset(currentPresetId)
    }

    private fun updatePowerText(en: Boolean) {
        tvPowerSub.text = if (en) "Đang bật • Tự đổi ngay khi mở mic" else "Đang tắt • Game thu giọng thật"
    }

    private fun updateAiStatusHint(aiEn: Boolean) {
        if (aiEn) {
            tvPingStatus.text = "Đang bật AI Server • Bấm Test Ping để kiểm tra"
            tvPingStatus.setTextColor(Color.parseColor("#34D399"))
        } else {
            tvPingStatus.text = "Chưa bật AI • Đang chạy bộ xử lý cục bộ"
            tvPingStatus.setTextColor(Color.parseColor("#A49EC7"))
        }
    }

    private fun setupListeners() {
        switchEnable.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(KEY_ENABLED, isChecked).apply()
            updatePowerText(isChecked)
        }

        switchAiMode.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit()
                .putBoolean(KEY_AI_ENABLED, isChecked)
                .putString(KEY_AI_URL, etServerUrl.text.toString().trim())
                .apply()
            updateAiStatusHint(isChecked)
        }

        etServerUrl.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                prefs.edit().putString(KEY_AI_URL, s?.toString()?.trim() ?: "").apply()
            }
        })

        btnTestPing.setOnClickListener {
            val url = etServerUrl.text.toString().trim()
            prefs.edit().putString(KEY_AI_URL, url).apply()
            tvPingStatus.text = "Đang kiểm tra kết nối Server AI..."
            tvPingStatus.setTextColor(Color.parseColor("#FBBF24"))
            Thread {
                val (ok, msg) = AiBridgeClient.pingServer(url)
                runOnUiThread {
                    tvPingStatus.text = msg
                    tvPingStatus.setTextColor(Color.parseColor(if (ok) "#34D399" else "#FB7185"))
                }
            }.start()
        }

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateLabels()
                if (fromUser) { currentPresetId = 0; highlightPreset(0); saveSliders(0) }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

        seekPitch.setOnSeekBarChangeListener(seekListener)
        seekFormant.setOnSeekBarChangeListener(seekListener)
        seekWarmth.setOnSeekBarChangeListener(seekListener)
        seekBreath.setOnSeekBarChangeListener(seekListener)
        seekSilk.setOnSeekBarChangeListener(seekListener)

        // 3 giọng mục tiêu khớp đúng Giọng 4, Giọng 2, Giọng 3
        cardPresetV1.setOnClickListener { applyPreset(1, "v4", 9, 72, 19, 66, 28, 72) }
        cardPresetV2.setOnClickListener { applyPreset(2, "v2", 8, 58, 15, 62, 58, 82) }
        cardPresetV3.setOnClickListener { applyPreset(3, "v3", 11, 92, 24, 74, 42, 68) }
        cardPresetRaw.setOnClickListener { applyPreset(4, "raw", 0, 0, 0, 0, 0, 0) }

        btnAutoCalibrate.setOnClickListener { autoCalibrateToUser() }
        btnRecordTest.setOnClickListener {
            if (isRecording) isRecording = false else { isLiveMonitoring = false; isPlaying = false; requestAudioThen(1) }
        }
        btnLiveMonitor.setOnClickListener {
            if (isLiveMonitoring) isLiveMonitoring = false else { isRecording = false; isPlaying = false; requestAudioThen(2) }
        }
        btnPlayFemale.setOnClickListener {
            if (isPlaying) isPlaying = false else playSample(applyEffect = true)
        }
        btnPlayRaw.setOnClickListener {
            if (isPlaying) isPlaying = false else playSample(applyEffect = false)
        }
    }

    private fun applyPreset(
        id: Int, aiProf: String, semi: Int,
        pitch: Int, formant: Int, warmth: Int, breath: Int, silk: Int
    ) {
        currentPresetId = id
        currentAiProfile = aiProf
        currentAiSemitones = semi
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
        val targetHz = when (currentPresetId) { 2 -> 215f; 3 -> 260f; else -> 230f }
        val ratio = (targetHz / detectedBaseHz).coerceIn(1.30f, 2.18f)
        val fm = when { detectedBaseHz < 115f -> 1.22f; detectedBaseHz < 132f -> 1.19f; else -> 1.16f }
        seekPitch.progress = ((ratio - 1.0f) * 100f).roundToInt().coerceIn(0, 120)
        seekFormant.progress = ((fm - 1.0f) * 100f).roundToInt().coerceIn(0, 40)
        updateLabels()
        saveSliders(currentPresetId)
        tvTestHint.text = "Đã căn chuẩn theo giọng gốc ${detectedBaseHz.roundToInt()} Hz! Đang phát lại..."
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
            card.setBackgroundResource(if (id == activeId) R.drawable.bg_preset_active else R.drawable.bg_preset_idle)
            title.setTextColor(if (id == activeId) Color.WHITE else Color.parseColor("#D8D2F5"))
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
        tvTargetHz.text = "Sau đổi: ~$estOut Hz • AI: ${currentAiProfile.uppercase(Locale.US)} (+$currentAiSemitones)"
    }

    private fun saveSliders(presetId: Int) {
        prefs.edit()
            .putString(KEY_AI_PROFILE, currentAiProfile)
            .putInt(KEY_AI_SEMITONES, currentAiSemitones)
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
            Toast.makeText(this, "Cần quyền Micro để thử giọng", Toast.LENGTH_SHORT).show()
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
        tvTestHint.text = "Đang thu... Hãy nói 3–5 giây rồi bấm Dừng thu."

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
                    }
                    updateLabels()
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
        val useAi = applyEffect && switchAiMode.isChecked && etServerUrl.text.toString().trim().isNotEmpty() && currentAiProfile != "raw"
        targetBtn.text = if (useAi) "Đang gửi AI..." else "Đang phát..."

        val url = etServerUrl.text.toString().trim()
        val prof = currentAiProfile
        val semi = currentAiSemitones
        val p = 1.0f + seekPitch.progress / 100f
        val f = 1.0f + seekFormant.progress / 100f
        val w = seekWarmth.progress / 100f
        val b = seekBreath.progress / 100f
        val s = seekSilk.progress / 100f
        val sr = 44100

        Thread {
            var outData: ShortArray? = null
            if (useAi) {
                outData = AiBridgeClient.convertClipBlocking(raw, sr, url, prof, semi)
                if (outData == null) {
                    runOnUiThread {
                        tvTestHint.text = "Server AI không phản hồi — tự chuyển sang phát cục bộ."
                    }
                } else {
                    runOnUiThread {
                        targetBtn.text = "Đang phát AI..."
                        tvTestHint.text = "Đang phát giọng nữ từ Server AI (${prof.uppercase(Locale.US)})!"
                    }
                }
            }
            if (outData == null) {
                outData = raw.copyOf()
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
        tvTestHint.text = "Đang bật Nghe Live (đeo tai nghe để tránh hú)!"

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

            val liveDsp = VoiceDspEngine().apply { configure(sr, 1) }
            val liveAi = AiBridgeClient()
            val buf = ShortArray(512)
            try {
                if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                    rec.startRecording()
                    track.play()
                    while (isLiveMonitoring) {
                        val r = rec.read(buf, 0, buf.size)
                        if (r > 0) {
                            if (switchEnable.isChecked && currentAiProfile != "raw") {
                                val useAi = switchAiMode.isChecked && etServerUrl.text.toString().trim().isNotEmpty()
                                var handled = false
                                if (useAi) {
                                    liveAi.serverUrl = etServerUrl.text.toString().trim()
                                    liveAi.profileId = currentAiProfile
                                    liveAi.semitones = currentAiSemitones
                                    handled = liveAi.processShorts(buf, 0, r, sr, 1)
                                }
                                if (!handled) {
                                    liveDsp.pitchRatio = 1.0f + seekPitch.progress / 100f
                                    liveDsp.formantRatio = 1.0f + seekFormant.progress / 100f
                                    liveDsp.warmth = seekWarmth.progress / 100f
                                    liveDsp.breathiness = seekBreath.progress / 100f
                                    liveDsp.silk = seekSilk.progress / 100f
                                    liveDsp.processShorts(buf, 0, r)
                                }
                            }
                            track.write(buf, 0, r)
                            visualizerView.updateAmplitude(computeRms(buf, r))
                        }
                    }
                    rec.stop()
                    track.stop()
                }
            } catch (_: Exception) {
            } finally {
                rec?.release(); track.release(); isLiveMonitoring = false; visualizerView.resetIdle()
                runOnUiThread {
                    btnLiveMonitor.setBackgroundResource(R.drawable.bg_btn_secondary)
                    btnLiveMonitor.text = "Nghe Live"
                }
            }
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRecording = false; isPlaying = false; isLiveMonitoring = false
    }
}
