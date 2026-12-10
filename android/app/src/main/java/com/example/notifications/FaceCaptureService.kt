package com.example.notifications

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import org.json.JSONObject

/** Получает один кадр с явного разрешения пользователя, отправляет его и сразу освобождает память. */
class FaceCaptureService : Service() {
  private val executor = Executors.newSingleThreadExecutor()
  private var projection: MediaProjection? = null
  private var display: VirtualDisplay? = null
  private var reader: ImageReader? = null
  @Volatile private var captureEnabled = false
  @Volatile private var consumed = false

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    createChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    startForeground(
      NOTIFICATION_ID,
      NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.ic_menu_camera)
        .setContentTitle("SENIM проверяет видеозвонок")
        .setContentText("Перейдите в WhatsApp. Один кадр будет проверен через 8 секунд")
        .setOngoing(true)
        .build(),
    )
    if (intent == null) return stopNow()
    val resultData =
      if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
      } else {
        @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RESULT_DATA)
      } ?: return stopNow()
    val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
    val baseUrl = intent.getStringExtra(EXTRA_BASE_URL).orEmpty().trimEnd('/')
    val apiToken = intent.getStringExtra(EXTRA_API_TOKEN).orEmpty()
    val userId = intent.getStringExtra(EXTRA_USER_ID).orEmpty()
    if (resultCode != Activity.RESULT_OK || baseUrl.isBlank() || userId.isBlank()) return stopNow()

    val manager = getSystemService(MediaProjectionManager::class.java)
    projection = manager.getMediaProjection(resultCode, resultData)
    projection?.registerCallback(object : MediaProjection.Callback() {
      override fun onStop() = releaseCapture()
    }, Handler(Looper.getMainLooper()))

    val (screenWidth, screenHeight) =
      if (Build.VERSION.SDK_INT >= 30) {
        val bounds = getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        bounds.width() to bounds.height()
      } else {
        @Suppress("DEPRECATION")
        resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels
      }
    val width = screenWidth.coerceAtMost(1080)
    val height = (screenHeight * (width.toFloat() / screenWidth)).toInt()
    val density = resources.displayMetrics.densityDpi
    reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
    reader?.setOnImageAvailableListener({ imageReader ->
      if (!captureEnabled || consumed) {
        imageReader.acquireLatestImage()?.close()
        return@setOnImageAvailableListener
      }
      consumed = true
      val image = imageReader.acquireLatestImage() ?: return@setOnImageAvailableListener
      try {
        val plane = image.planes[0]
        val rowPadding = plane.rowStride - plane.pixelStride * width
        val paddedWidth = width + rowPadding / plane.pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        val bitmap = Bitmap.createBitmap(padded, 0, 0, width, height)
        padded.recycle()
        executor.execute {
          val bytes = ByteArrayOutputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 82, stream)
            stream.toByteArray()
          }
          bitmap.recycle()
          sendFrame(baseUrl, apiToken, userId, bytes)
          releaseCapture()
          stopSelf()
        }
      } finally {
        image.close()
      }
    }, Handler(Looper.getMainLooper()))
    display = projection?.createVirtualDisplay(
      "senim-demo-face-check", width, height, density,
      DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
      reader?.surface, null, null,
    )
    Handler(Looper.getMainLooper()).postDelayed({ captureEnabled = true }, 8_000)
    Handler(Looper.getMainLooper()).postDelayed({ if (!consumed) stopNow() }, 18_000)
    return START_NOT_STICKY
  }

  private fun sendFrame(baseUrl: String, apiToken: String, userId: String, jpeg: ByteArray) {
    val body = JSONObject()
      .put("user_id", userId)
      .put("image_base64", Base64.encodeToString(jpeg, Base64.NO_WRAP))
      .put("mime_type", "image/jpeg")
      .put("consent", true)
      .toString()
    val connection = (URL("$baseUrl/faces/check-demo").openConnection() as HttpURLConnection)
    try {
      connection.requestMethod = "POST"
      connection.connectTimeout = 8_000
      connection.readTimeout = 35_000
      connection.doOutput = true
      connection.setRequestProperty("Content-Type", "application/json")
      if (apiToken.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer $apiToken")
      connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
      val matched = connection.responseCode in 200..299 &&
        runCatching { JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).optBoolean("matched") }.getOrDefault(false)
      showResult(if (matched) "Найдено возможное совпадение; доверенному лицу отправлена тревога" else "Совпадение не найдено")
    } catch (_: Exception) {
      showResult("Не удалось выполнить учебную проверку")
    } finally {
      connection.disconnect()
    }
  }

  private fun showResult(message: String) {
    getSystemService(NotificationManager::class.java).notify(
      RESULT_NOTIFICATION_ID,
      NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("Результат проверки SENIM")
        .setContentText(message)
        .setAutoCancel(true)
        .build(),
    )
  }

  private fun releaseCapture() {
    display?.release(); display = null
    reader?.close(); reader = null
    val activeProjection = projection
    projection = null
    activeProjection?.stop()
  }

  private fun stopNow(): Int {
    releaseCapture()
    stopSelf()
    return START_NOT_STICKY
  }

  private fun createChannel() {
    if (Build.VERSION.SDK_INT >= 26) {
      getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(CHANNEL_ID, "Проверка видеозвонка", NotificationManager.IMPORTANCE_DEFAULT)
      )
    }
  }

  override fun onDestroy() {
    releaseCapture()
    executor.shutdownNow()
    super.onDestroy()
  }

  companion object {
    const val EXTRA_RESULT_CODE = "result_code"
    const val EXTRA_RESULT_DATA = "result_data"
    const val EXTRA_BASE_URL = "base_url"
    const val EXTRA_API_TOKEN = "api_token"
    const val EXTRA_USER_ID = "user_id"
    private const val CHANNEL_ID = "senim_face_check"
    private const val NOTIFICATION_ID = 4101
    private const val RESULT_NOTIFICATION_ID = 4102
  }
}
