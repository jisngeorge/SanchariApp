package com.sanchari.bus.ui.activity

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.sanchari.bus.R
import com.sanchari.bus.databinding.ActivitySeatBookingFileGuideBinding

class SeatBookingFileGuideActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivitySeatBookingFileGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.copyGuide.setOnClickListener {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(
                ClipData.newPlainText(getString(R.string.seat_file_guide_title), binding.fileGuide.text)
            )
            Toast.makeText(this, R.string.seat_file_guide_copied, Toast.LENGTH_SHORT).show()
        }
    }
}
