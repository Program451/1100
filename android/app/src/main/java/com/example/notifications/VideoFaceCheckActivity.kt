package com.example.notifications

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/** Явно запрашивает одноразовое разрешение Android на захват кадра видеозвонка. */
class VideoFaceCheckActivity : ComponentActivity() {

  private val projectionLauncher =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      if (result.resultCode != Activity.RESULT_OK || result.data == null) {
        Toast.makeText(this, "Проверка отменена", Toast.LENGTH_SHORT).show()
        return@registerForActivityResult
      }
      val serviceIntent =
        Intent(this, FaceCaptureService::class.java).apply {
          putExtra(FaceCaptureService.EXTRA_RESULT_CODE, result.resultCode)
          putExtra(FaceCaptureService.EXTRA_RESULT_DATA, result.data)
          putExtra(FaceCaptureService.EXTRA_BASE_URL, intent.getStringExtra(EXTRA_BASE_URL))
          putExtra(FaceCaptureService.EXTRA_API_TOKEN, intent.getStringExtra(EXTRA_API_TOKEN))
          putExtra(FaceCaptureService.EXTRA_USER_ID, intent.getStringExtra(EXTRA_USER_ID))
        }
      ContextCompat.startForegroundService(this, serviceIntent)
      Toast.makeText(this, "Откройте видеозвонок — кадр будет проверен через 8 секунд", Toast.LENGTH_LONG).show()
      packageManager.getLaunchIntentForPackage("com.whatsapp")?.let { whatsappIntent ->
        startActivity(whatsappIntent)
      }
      finish()
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    title = "Учебная проверка видеозвонка"
    val padding = (24 * resources.displayMetrics.density).toInt()
    val layout =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(padding, padding, padding, padding)
      }
    layout.addView(
      TextView(this).apply {
        text =
          "SENIM проверит один кадр экрана через 8 секунд после разрешения. " +
            "Кадр не сохраняется. Используется только добровольная учебная база участников проекта."
        textSize = 18f
      }
    )
    layout.addView(
      Button(this).apply {
        text = "Разрешить и открыть WhatsApp"
        setOnClickListener {
          val manager = getSystemService(MediaProjectionManager::class.java)
          projectionLauncher.launch(manager.createScreenCaptureIntent())
        }
      }
    )
    setContentView(layout)
  }

  companion object {
    const val EXTRA_BASE_URL = "base_url"
    const val EXTRA_API_TOKEN = "api_token"
    const val EXTRA_USER_ID = "user_id"
  }
}
