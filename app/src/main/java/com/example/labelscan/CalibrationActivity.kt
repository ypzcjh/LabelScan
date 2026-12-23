package com.example.labelscan

import android.os.Bundle
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * 校准活动：在最近一次矫正铭牌图上拖动/拉伸两个红框，比例自动持久化到 SharedPreferences
 * 以便下次拍照直接复用。
 */
class CalibrationActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_calibration)
        val btnSave = findViewById<Button>(R.id.btn_save)
        btnSave.setOnClickListener {
            Toast.makeText(this, getString(R.string.msg_calibrate_saved), Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
