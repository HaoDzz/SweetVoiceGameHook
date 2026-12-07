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
        const val KEY_PITCH = "pitch_ratio"
        const val KEY_CLARITY = "highpass_strength"
        const val KEY_SWEET = "brightness_gain"
        const val KEY_SMOOTH = "smoothness"
        const val KEY_PRESET = "preset_id"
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

    private lateinit var btnPresetNatural: AppCompatButton
    private lateinit var btnPresetSweet: AppCompatButton
    private lateinit var btnPresetCute: AppCompatButton
    private lateinit var btnPresetOriginal: AppCompatButton

    private lateinit var tvPitchVal: TextView
    private lateinit var tvClarityVal: TextView
    private lateinit var tvSweetVal: TextView
    private lateinit var tvSmoothVal: TextView

    private lateinit var seekPitch: SeekBar
    private lateinit var seekClarity: SeekBar
    private lateinit var seekSweet: SeekBar
    private lateinit var seekSmooth: SeekBar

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

        btnPresetNatural = findViewById(R.id.btnPresetNatural)
        btnPresetSweet = findViewById(R.id.btnPresetSweet)
        btnPresetCute = findViewById(R.id.btnPresetCute)
        btnPresetOriginal = findViewById(R.id.btnPresetOriginal)

        tvPitchVal = findViewById(R.id.tvPitchVal)
        tvClarityVal = findViewById(R.id.tvClarityVal)
        tvSweetVal = findViewById(R.id.tvSweetVal)
        tvSmoothVal = findViewById(R.id.tvSmoothVal)

        seekPitch = findViewById(R.id.seekPitch)
        seekClarity = findViewById(R.id.seekClarity)
        seekSweet = findViewById(R.id.seekSweet)
        seekSmooth = findViewById(R.id.seekSmooth)
    }

    private fun loadSavedSettings() {
        val enabled = prefs.getBoolean(KEY_ENABLED, true)
        val pitch = prefs.getFloat(KEY_PITCH, 1.24f)
        val clarity = prefs.getFloat(KEY_CLARITY, 0.45f)
        val sweet = prefs.getFloat(KEY_SWEET, 0.50f)
        val smooth = prefs.getFloat(KEY_SMOOTH, 0.65f)
        val presetId = prefs.getInt(KEY_PRESET, 1)

        switchEnable.isChecked = enabled
        seekPitch.progress = ((pitch - 1.0f) * 100f).toInt().coerceIn(0, 50)
        seekClarity.progress = (clarity * 100f).toInt().coerceIn(0, 100)
        seekSweet.progress = (sweet * 100f).toInt().coerceIn(0, 100)
        seekSmooth.progress = (smooth * 100f).toInt().coerceIn(0, 100)

        updateLabels()
        highlightPreset(presetId)
    }

    private fun setupListeners() {
        switchEnable.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(KEY_ENABLED, isChecked).apply()
        }

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateLabels()
                if (fromUser) {
                    highlightPreset(0)
                    saveSliders(0)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

        seekPitch.setOnSeekBarChangeListener(seekListener)
        seekClarity.setOnSeekBarChangeListener(seekListener)
        seekSweet.setOnSeekBarChangeListener(seekListener)
        seekSmooth.setOnSeekBarChangeListener(seekListener)

        btnPresetNatural.setOnClickListener { applyPreset(1, 24, 45, 50, 65) }
        btnPresetSweet.setOnClickListener { applyPreset(2, 30, 55, 60, 70) }
        btnPresetCute.setOnClickListener { applyPreset(3, 36, 62, 65, 75) }
        btnPresetOriginal.setOnClickListener { applyPreset(4, 0, 0, 0, 0) }

        btnRecordTest.setOnClickListener {
            if (isRecording) {
                isRecording = false
            } else {
                startRecordWithPermission()
            }
        }

        btnPlayTest.setOnClickListener {
            if (isPlaying) {
                isPlaying = false
            } else {
                playProcessedSample()
            }
        }
    }

    private fun applyPreset(id: Int, pitch: Int, clarity: Int, sweet: Int, smooth: Int) {
        seekPitch.progress = pitch
        seekClarity.progress = clarity
        seekSweet.progress = sweet
        seekSmooth.progress = smooth
        updateLabels()
        highlightPreset(id)
        saveSliders(id)
    }

    private fun highlightPreset(activeId: Int) {
        val map = listOf(
            1 to btnPresetNatural,
            2 to btnPresetSweet,
            3 to btnPresetCute,
            4 to btnPresetOriginal
        )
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
        val pitch = 1.0f + seekPitch.progress / 100f
        tvPitchVal.text = String.format(Locale.US, "%.2fx", pitch)
        tvClarityVal.text = "${seekClarity.progress}%"
        tvSweetVal.text = "${seekSweet.progress}%"
        tvSmoothVal.text = "${seekSmooth.progress}%"
    }

    private fun saveSliders(presetId: Int) {
        val pitch = 1.0f + seekPitch.progress / 100f
        val clarity = seekClarity.progress / 100f
        val sweet = seekSweet.progress / 100f
        val smooth = seekSmooth.progress / 100f

        prefs.edit()
            .putFloat(KEY_PITCH, pitch)
            .putFloat(KEY_CLARITY, clarity)
            .putFloat(KEY_SWEET, sweet)
            .putFloat(KEY_SMOOTH, smooth)
            .putInt(KEY_PRESET, presetId)
            .apply()
    }

    private fun startRecordWithPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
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
        tvTestHint.text = "Đang thu âm... Hãy nói tự nhiên 3–5 giây rồi bấm Dừng thu."

        Thread {
            val sr = 44100
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sr,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf * 2, 4096)
                )
            } catch (e: Exception) {
                null
            }

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                isRecording = false
                runOnUiThread {
                    btnRecordTest.setBackgroundResource(R.drawable.bg_btn_primary)
                    btnRecordTest.text = "Thu âm thử"
                    tvTestHint.text = "Không mở được Micro để thử giọng."
                }
                return@Thread
            }

            val maxSamples = sr * 8 // tối đa 8 giây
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
                    tvTestHint.text = "Đã thu xong! Đang phát giọng nữ đã đổi..."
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
        val clarity = seekClarity.progress / 100f
        val sweet = seekSweet.progress / 100f
        val smooth = seekSmooth.progress / 100f
        val enabled = switchEnable.isChecked

        Thread {
            val processed = raw.copyOf()
            if (enabled) {
                previewEngine.configure(recordedSampleRate, 1)
                previewEngine.pitchRatio = pitch
                previewEngine.clarity = clarity
                previewEngine.sweetness = sweet
                previewEngine.smoothness = smooth
                previewEngine.reset()
                previewEngine.processShorts(processed, 0, processed.size)
            }

            val minBuf = AudioTrack.getMinBufferSize(
                recordedSampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(recordedSampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 2, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            try {
                track.play()
                var offset = 0
                val step = 1024
                while (isPlaying && offset < processed.size) {
                    val len = minOf(step, processed.size - offset)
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
                    tvTestHint.text = "Kéo thanh trượt rồi bấm Nghe lại để so sánh mà không cần thu lại."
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
