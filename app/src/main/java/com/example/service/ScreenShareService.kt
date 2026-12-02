package com.example.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

data class CapturedPhoneFrame(
    val imageB64: String,
    val width: Int,
    val height: Int,
    val ts: Long,
)

class ScreenShareService : Service() {
    companion object {
        const val CHANNEL_SCREEN_SHARE = "connecto_screen_share"
        const val NOTIF_ID_SCREEN_SHARE = 1002
        const val ACTION_START = "com.example.action.START_PHONE_SCREEN_SHARE"
        const val ACTION_PAUSE = "com.example.action.PAUSE_PHONE_SCREEN_SHARE"
        const val ACTION_RESUME = "com.example.action.RESUME_PHONE_SCREEN_SHARE"
        const val ACTION_STOP = "com.example.action.STOP_PHONE_SCREEN_SHARE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private val _isSharing = MutableStateFlow(false)
        val isSharing: StateFlow<Boolean> = _isSharing.asStateFlow()

        private val _isPaused = MutableStateFlow(false)
        val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

        private val _framesSent = MutableStateFlow(0L)
        val framesSent: StateFlow<Long> = _framesSent.asStateFlow()

        private val _resolutionLabel = MutableStateFlow("")
        val resolutionLabel: StateFlow<String> = _resolutionLabel.asStateFlow()

        private val _frames = MutableSharedFlow<CapturedPhoneFrame>(extraBufferCapacity = 2)
        val frames: SharedFlow<CapturedPhoneFrame> = _frames.asSharedFlow()

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenShareService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun setPaused(context: Context, paused: Boolean) {
            val intent = Intent(context, ScreenShareService::class.java).apply {
                action = if (paused) ACTION_PAUSE else ACTION_RESUME
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenShareService::class.java))
        }
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var lastFrameAtMs: Long = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopCaptureAndSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCaptureAndSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                _isPaused.value = true
                updateNotification("Phone screen sharing paused")
                return START_STICKY
            }
            ACTION_RESUME -> {
                _isPaused.value = false
                updateNotification("Sharing phone screen to Windows PC")
                return START_STICKY
            }
            ACTION_START -> {
                val notif = buildNotification("Starting Android screen sharing...")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIF_ID_SCREEN_SHARE,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                    )
                } else {
                    startForeground(NOTIF_ID_SCREEN_SHARE, notif)
                }

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultCode != Activity.RESULT_OK || data == null) {
                    stopCaptureAndSelf()
                    return START_NOT_STICKY
                }
                startProjection(resultCode, data)
            }
        }
        return START_NOT_STICKY
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        releaseCaptureResources()
        val mgr = getSystemService(MediaProjectionManager::class.java)
        val projection = mgr.getMediaProjection(resultCode, data)
        if (projection == null) {
            stopCaptureAndSelf()
            return
        }

        val metrics = resources.displayMetrics
        val srcWidth = metrics.widthPixels.coerceAtLeast(360)
        val srcHeight = metrics.heightPixels.coerceAtLeast(640)
        val scale = if (srcWidth > 720) 720f / srcWidth.toFloat() else 1f
        val targetWidth = (srcWidth * scale).roundToInt().coerceAtLeast(320)
        val targetHeight = (srcHeight * scale).roundToInt().coerceAtLeast(480)
        val densityDpi = metrics.densityDpi.coerceAtLeast(160)

        val thread = HandlerThread("connecto_screen_capture").apply { start() }
        val handler = Handler(thread.looper)
        captureThread = thread
        captureHandler = handler

        val reader = ImageReader.newInstance(targetWidth, targetHeight, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ ir ->
            val image = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                if (_isPaused.value) return@setOnImageAvailableListener
                val now = System.currentTimeMillis()
                if (now - lastFrameAtMs < 150L) return@setOnImageAvailableListener
                lastFrameAtMs = now

                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = (rowStride - pixelStride * image.width).coerceAtLeast(0)
                val paddedWidth = image.width + rowPadding / pixelStride
                val fullBitmap = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
                fullBitmap.copyPixelsFromBuffer(buffer)
                val cropped = if (paddedWidth != image.width) {
                    Bitmap.createBitmap(fullBitmap, 0, 0, image.width, image.height).also {
                        fullBitmap.recycle()
                    }
                } else {
                    fullBitmap
                }
                val out = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.JPEG, 58, out)
                val w = cropped.width
                val h = cropped.height
                cropped.recycle()

                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                _framesSent.value += 1L
                _frames.tryEmit(CapturedPhoneFrame(imageB64 = b64, width = w, height = h, ts = now))
            } catch (_: Throwable) {
                // Drop transient frame errors silently
            } finally {
                image.close()
            }
        }, handler)

        mediaProjection = projection
        imageReader = reader
        projection.registerCallback(projectionCallback, handler)
        virtualDisplay = projection.createVirtualDisplay(
            "CONNECTO_PhoneShare",
            targetWidth,
            targetHeight,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler,
        )

        _isSharing.value = true
        _isPaused.value = false
        _framesSent.value = 0L
        _resolutionLabel.value = "${targetWidth}x${targetHeight}"
        updateNotification("Sharing phone screen to Windows PC (${targetWidth}x${targetHeight})")
    }

    private fun stopCaptureAndSelf() {
        releaseCaptureResources()
        _isSharing.value = false
        _isPaused.value = false
        _resolutionLabel.value = ""
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseCaptureResources() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
    }

    private fun updateNotification(text: String) {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.notify(NOTIF_ID_SCREEN_SHARE, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, ScreenShareService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_SCREEN_SHARE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("CONNECTO Screen Sharing Active")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop Sharing", stopIntent)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_SCREEN_SHARE,
                    "Phone Screen Sharing",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = "Active Android screen mirroring to Windows PC" },
            )
        }
    }

    override fun onDestroy() {
        releaseCaptureResources()
        _isSharing.value = false
        _isPaused.value = false
        super.onDestroy()
    }
}
