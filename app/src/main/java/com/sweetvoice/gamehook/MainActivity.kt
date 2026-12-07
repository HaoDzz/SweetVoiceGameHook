package com.sweetvoice.gamehook

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "sweetvoice_prefs"
        const val KEY_ENABLED = "enabled"
        const val KEY_PITCH = "pitch_ratio"
        const val KEY_HIGHPASS = "highpass_strength"
        const val KEY_BRIGHTNESS = "brightness_gain"
    }

    private lateinit var prefs: SharedPreferences

    private lateinit var tvStatus: TextView
    private lateinit var switchEnable: SwitchCompat
    private lateinit var tvPitchLabel: TextView
    private lateinit var tvHpLabel: TextView
    private lateinit var tvBrightLabel: TextView
    private lateinit var seekPitch: SeekBar
    private lateinit var seekHighPass: SeekBar
    private lateinit var seekBrightness: SeekBar

    @SuppressLint("WorldReadableFiles")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        switchEnable = findViewById(R.id.switchEnable)
        tvPitchLabel = findViewById(R.id.tvPitchLabel)
        tvHpLabel = findViewById(R.id.tvHpLabel)
        tvBrightLabel = findViewById(R.id.tvBrightLabel)
        seekPitch = findViewById(R.id.seekPitch)
        seekHighPass = findViewById(R.id.seekHighPass)
        seekBrightness = findViewById(R.id.seekBrightness)

        prefs = try {
            val worldPrefs = getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
            tvStatus.text = "LSPosed: Đã kích hoạt (Sẵn sàng chèn vào mic game)"
            tvStatus.setTextColor(Color.parseColor("#34D399"))
            worldPrefs
        } catch (e: SecurityException) {
            tvStatus.text = "LSPosed: Chưa bật module trong LSPosed Manager"
            tvStatus.setTextColor(Color.parseColor("#F87171"))
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        loadSavedSettings()
        setupListeners()
    }

    private fun loadSavedSettings() {
        val enabled = prefs.getBoolean(KEY_ENABLED, true)
        val pitch = prefs.getFloat(KEY_PITCH, 1.38f)
        val hp = prefs.getFloat(KEY_HIGHPASS, 0.65f)
        val bright = prefs.getFloat(KEY_BRIGHTNESS, 0.45f)

        switchEnable.isChecked = enabled
        seekPitch.progress = ((pitch - 1.0f) * 100f).toInt().coerceIn(0, 60)
        seekHighPass.progress = (hp * 100f).toInt().coerceIn(0, 100)
        seekBrightness.progress = (bright * 100f).toInt().coerceIn(0, 100)

        updateLabels()
    }

    private fun setupListeners() {
        switchEnable.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(KEY_ENABLED, isChecked).apply()
        }

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateLabels()
                saveSliders()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

        seekPitch.setOnSeekBarChangeListener(seekListener)
        seekHighPass.setOnSeekBarChangeListener(seekListener)
        seekBrightness.setOnSeekBarChangeListener(seekListener)

        findViewById<Button>(R.id.btnPresetSweet).setOnClickListener {
            applyPreset(pitchProgress = 38, hpProgress = 65, brightProgress = 45)
        }
        findViewById<Button>(R.id.btnPresetCute).setOnClickListener {
            applyPreset(pitchProgress = 48, hpProgress = 75, brightProgress = 55)
        }
        findViewById<Button>(R.id.btnPresetGentle).setOnClickListener {
            applyPreset(pitchProgress = 28, hpProgress = 50, brightProgress = 30)
        }
        findViewById<Button>(R.id.btnPresetOriginal).setOnClickListener {
            applyPreset(pitchProgress = 0, hpProgress = 0, brightProgress = 0)
        }
    }

    private fun applyPreset(pitchProgress: Int, hpProgress: Int, brightProgress: Int) {
        seekPitch.progress = pitchProgress
        seekHighPass.progress = hpProgress
        seekBrightness.progress = brightProgress
        updateLabels()
        saveSliders()
    }

    private fun updateLabels() {
        val pitch = 1.0f + seekPitch.progress / 100f
        tvPitchLabel.text = String.format(Locale.US, "Cao độ giọng (Pitch): %.2fx", pitch)
        tvHpLabel.text = "Lọc âm trầm nam (Độ thanh): ${seekHighPass.progress}%"
        tvBrightLabel.text = "Độ sáng / Ngọt giọng: ${seekBrightness.progress}%"
    }

    private fun saveSliders() {
        val pitch = 1.0f + seekPitch.progress / 100f
        val hp = seekHighPass.progress / 100f
        val bright = seekBrightness.progress / 100f

        prefs.edit()
            .putFloat(KEY_PITCH, pitch)
            .putFloat(KEY_HIGHPASS, hp)
            .putFloat(KEY_BRIGHTNESS, bright)
            .apply()
    }
}
