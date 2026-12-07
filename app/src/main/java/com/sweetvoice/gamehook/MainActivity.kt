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

class MainActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "sweetvoice_prefs"
        const val KEY_ENABLED = "enabled"
        const val KEY_PITCH = "v3_pitch"
        const val KEY_FORMANT = "v3_formant"
        const val KEY_BREATH = "v3_breath"
        const val KEY_SOFT = "v3_soft"
        const val KEY_PRESET = "v3_preset"
        private const val REQ_AUDIO_PERM = 1001
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var layoutStatusPill: LinearLayout
    private lateinit var viewStatusDot: View
    private lateinit var tvStatus: TextView
    private lateinit var switchEnable: SwitchCompat
    private lateinit var btnRecordTest: AppCompatButton
    private lateinit var btnPlayTest: AppCompatButton
    private lateinit var tvTestHint: TextView
    private lateinit var btnPresetV1: AppCompatButton
    private lateinit var btnPresetV2: AppCompatButton
    private lateinit var btnPresetV3: AppCompatButton
    private lateinit var btnPresetOriginal: AppCompatButton
    private lateinit var tvPitchVal: TextView
    private lateinit var tvFormantVal: TextView
    private lateinit var tvBreathVal: TextView
    private lateinit var tvSoftVal: TextView
    private lateinit var seekPitch: SeekBar
    private lateinit var seekFormant: SeekBar
    private lateinit var seekBreath: SeekBar
    private lateinit var seekSoft: SeekBar

    @Volatile private var isRecording = false
    @Volatile private var isPlaying = false
    private var recordedPcm: ShortArray? = null
    private var recordedSampleRate = 44100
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
            tvStatus.text = "LSPosed đã kích hoạt • Sẵn sàng vào game"
            tvStatus.setTextColor(Color.parseColor("#34D399"))
            worldPrefs
        } catch (e: SecurityException) {
            layoutStatusPill.setBackgroundResource(R.drawable.bg_pill_status_off)
            viewStatusDot.setBackgroundResource(R.drawable.bg_dot_off)
            tvStatus.text = "Chưa bật module trong LSPosed Manager"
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
        switchEnable = findViewById(R.id.switchEnable)
        btnRecordTest = findViewById(R.id.btnRecordTest)
        btnPlayTest = findViewById(R.id.btnPlayTest)
        tvTestHint = findViewById(R.id.tvTestHint)
        btnPresetV1 = findViewById(R.id.btnPresetV1)
        btnPresetV2 = findViewById(R.id.btnPresetV2)
        btnPresetV3 = findViewById(R.id.btnPresetV3)
        btnPresetOriginal = findViewById(R.id.btnPresetOriginal)
        tvPitchVal = findViewById(R.id.tvPitchVal)
        tvFormantVal = findViewById(R.id.tvFormantVal)
        tvBreathVal = findViewById(R.id.tvBreathVal)
        tvSoftVal = findViewById(R.id.tvSoftVal)
        seekPitch = findViewById(R.id.seekPitch)
        seekFormant = findViewById(R.id.seekFormant)
        seekBreath = findViewById(R.id.seekBreath)
        seekSoft = findViewById(R.id.seekSoft)
    }

    private fun loadSavedSettings() {
        switchEnable.isChecked = prefs.getBoolean(KEY_ENABLED, true)
        seekPitch.progress = ((prefs.getFloat(KEY_PITCH, 1.68f) - 1.0f) * 100f).toInt().coerceIn(0, 110)
        seekFormant.progress = ((prefs.getFloat(KEY_FORMANT, 1.19f) - 1.0f) * 100f).toInt().coerceIn(0, 45)
        seekBreath.progress = (prefs.getFloat(KEY_BREATH, 0.32f) * 100f).toInt().coerceIn(0, 100)
        seekSoft.progress = (prefs.getFloat(KEY_SOFT, 0.55f) * 100f).toInt().coerceIn(0, 100)
        updateLabels()
        highlightPreset(prefs.getInt(KEY_PRESET, 1))
    }

    private fun setupListeners() {
        switchEnable.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(KEY_ENABLED, isChecked).apply()
        }

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateLabels()
                if (fromUser) { highlightPreset(0); saveSliders(0) }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

        seekPitch.setOnSeekBarChangeListener(seekListener)
        seekFormant.setOnSeekBarChangeListener(seekListener)
        seekBreath.setOnSeekBarChangeListener(seekListener)
        seekSoft.setOnSeekBarChangeListener(seekListener)

        // 3 Preset cân chỉnh theo đúng âm sắc 3 video mẫu
        btnPresetV1.setOnClickListener { applyPreset(1, 68, 19, 32, 55) }
        btnPresetV2.setOnClickListener { applyPreset(2, 60, 16, 68, 78) }
        btnPresetV3.setOnClickListener { applyPreset(3, 80, 23, 48, 65) }
        btnPresetOriginal.setOnClickListener { applyPreset(4, 0, 0, 0, 0) }

        btnRecordTest.setOnClickListener {
            if (isRecording) isRecording = false else startRecordWithPermission()
        }
        btnPlayTest.setOnClickListener {
            if (isPlaying) isPlaying = false else playProcessedSample()
        }
    }

    private fun applyPreset(id: Int, pitch: Int, formant: Int, breath: Int, soft: Int) {
        seekPitch.progress = pitch
        seekFormant.progress = formant
        seekBreath.progress = breath
        seekSoft.progress = soft
        updateLabels()
        highlightPreset(id)
        saveSliders(id)
    }

    private fun highlightPreset(activeId: Int) {
        val map = listOf(1 to btnPresetV1, 2 to btnPresetV2, 3 to btnPresetV3, 4 to btnPresetOriginal)
        for ((id, btn) in map) {
            if (id == activeId) {
                btn.setBackgroundResource(R.drawable.bg_preset_active)
                btn.setTextColor(Color.WHITE)
            } else {
                btn.setBackgroundResource(R.drawable.bg_preset_idle)
                btn.setTextColor(Color.parseColor("#CFCBE6"))
            }
        }
    }

    private fun updateLabels() {
        tvPitchVal.text = String.format(Locale.US, "%.2fx", 1.0f + seekPitch.progress / 100f)
        tvFormantVal.text = String.format(Locale.US, "%.2fx", 1.0f + seekFormant.progress / 100f)
        tvBreathVal.text = "${seekBreath.progress}%"
        tvSoftVal.text = "${seekSoft.progress}%"
    }

    private fun saveSliders(presetId: Int) {
        prefs.edit()
            .putFloat(KEY_PITCH, 1.0f + seekPitch.progress / 100f)
            .putFloat(KEY_FORMANT, 1.0f + seekFormant.progress / 100f)
            .putFloat(KEY_BREATH, seekBreath.progress / 100f)
            .putFloat(KEY_SOFT, seekSoft.progress / 100f)
            .putInt(KEY_PRESET, presetId)
            .apply()
    }

    private fun startRecordWithPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO_PERM)
            return
        }
        startRecording()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_AUDIO_PERM && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startRecording()
        } else {
            Toast.makeText(this, "Cần quyền Micro để thu âm thử giọng", Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        isPlaying = false
        isRecording = true
        btnRecordTest.setBackgroundResource(R.drawable.bg_btn_recording)
        btnRecordTest.text = "Dừng thu"
        tvTestHint.text = "Đang thu... Hãy nói nhẹ hơi 3–5 giây rồi bấm Dừng thu."

        Thread {
            val sr = 44100
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val recorder = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 2, 4096))
            } catch (e: Exception) { null }

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                isRecording = false
                runOnUiThread {
                    btnRecordTest.setBackgroundResource(R.drawable.bg_btn_primary)
                    btnRecordTest.text = "Thu âm thử"
                    tvTestHint.text = "Không mở được Micro để thử giọng."
                }
                return@Thread
            }

            val maxSamples = sr * 8
            val buffer = ShortArray(maxSamples)
            var totalRead = 0
            val chunk = ShortArray(1024)
            try {
                recorder.startRecording()
                while (isRecording && totalRead < maxSamples) {
                    val read = recorder.read(chunk, 0, minOf(chunk.size, maxSamples - totalRead))
                    if (read > 0) {
                        System.arraycopy(chunk, 0, buffer, totalRead, read)
                        totalRead += read
                    }
                }
                recorder.stop()
            } catch (_: Exception) {
            } finally {
                recorder.release()
                isRecording = false
            }

            if (totalRead > sr / 4) {
                recordedPcm = buffer.copyOf(totalRead)
                recordedSampleRate = sr
                runOnUiThread {
                    btnRecordTest.setBackgroundResource(R.drawable.bg_btn_primary)
                    btnRecordTest.text = "Thu lại câu khác"
                    btnPlayTest.isEnabled = true
                    btnPlayTest.alpha = 1.0f
                    tvTestHint.text = "Đã thu xong! Đang phát thử giọng nữ v3.0..."
                    playProcessedSample()
                }
            } else {
                runOnUiThread {
                    btnRecordTest.setBackgroundResource(R.drawable.bg_btn_primary)
                    btnRecordTest.text = "Thu âm thử"
                    tvTestHint.text = "Đoạn thu quá ngắn, hãy nói khoảng 3 giây nhé."
                }
            }
        }.start()
    }

    private fun playProcessedSample() {
        val raw = recordedPcm ?: return
        isPlaying = true
        btnPlayTest.text = "Đang phát..."

        val pitch = 1.0f + seekPitch.progress / 100f
        val formant = 1.0f + seekFormant.progress / 100f
        val breath = seekBreath.progress / 100f
        val soft = seekSoft.progress / 100f
        val enabled = switchEnable.isChecked

        Thread {
            val processed = raw.copyOf()
            if (enabled) {
                previewEngine.configure(recordedSampleRate, 1)
                previewEngine.pitchRatio = pitch
                previewEngine.formantRatio = formant
                previewEngine.breathiness = breath
                previewEngine.softness = soft
                previewEngine.reset()
                previewEngine.processShorts(processed, 0, processed.size)
            }

            val minBuf = AudioTrack.getMinBufferSize(recordedSampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(recordedSampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(minBuf * 2, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            try {
                track.play()
                var offset = 0
                while (isPlaying && offset < processed.size) {
                    val len = minOf(1024, processed.size - offset)
                    track.write(processed, offset, len)
                    offset += len
                }
                track.stop()
            } catch (_: Exception) {
            } finally {
                track.release()
                isPlaying = false
                runOnUiThread {
                    btnPlayTest.text = "Nghe lại"
                    tvTestHint.text = "Đổi Preset (V1/V2/V3) hoặc kéo thanh trượt rồi bấm Nghe lại để so sánh."
                }
            }
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRecording = false
        isPlaying = false
    }
}
