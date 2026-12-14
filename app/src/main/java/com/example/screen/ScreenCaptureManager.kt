package com.example.screen

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import com.example.voice.RafelLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

/**
 * ScreenCaptureManager
 *
 * Manages official Android MediaProjection screen capture:
 * - Requires explicit user consent via MediaProjectionManager.createScreenCaptureIntent()
 * - Captures downsampled JPEG frames via OnImageAvailableListener + controlled polling
 * - Gracefully preserves and returns the latest rendered frame even when the screen is static
 *   and acquireLatestImage() returns null
 * - Synchronized ImageReader lifecycle cleanup
 */
class ScreenCaptureManager private constructor(private val context: Context) {

    private val mediaProjectionManager =
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private val readerLock = Any()
    private val scope = CoroutineScope(Dispatchers.Default)
    private var framePollingJob: Job? = null

    private val _isSharing = MutableStateFlow(false)
    val isSharingFlow: StateFlow<Boolean> = _isSharing.asStateFlow()

    private val _latestFrameBase64 = MutableStateFlow<String?>(null)
    val latestFrameBase64Flow: StateFlow<String?> = _latestFrameBase64.asStateFlow()

    private val _latestFrameTimestamp = MutableStateFlow(0L)
    val latestFrameTimestampFlow: StateFlow<Long> = _latestFrameTimestamp.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastErrorFlow: StateFlow<String?> = _lastError.asStateFlow()

    var onFrameCaptured: ((String) -> Unit)? = null
    var onSharingStateChanged: ((Boolean) -> Unit)? = null

    companion object {
        const val PREFS_NAME = "RafelPrefs"
        const val KEY_SCREEN_PRIVACY_NOTICE_ACCEPTED = "screen_privacy_notice_accepted"
        private const val MIN_LISTENER_INTERVAL_MS = 1200L

        @Volatile
        private var instance: ScreenCaptureManager? = null

        fun getInstance(context: Context): ScreenCaptureManager {
            return instance ?: synchronized(this) {
                instance ?: ScreenCaptureManager(context.applicationContext).also { instance = it }
            }
        }

        fun isPrivacyNoticeAccepted(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return prefs.getBoolean(KEY_SCREEN_PRIVACY_NOTICE_ACCEPTED, false)
        }

        fun setPrivacyNoticeAccepted(context: Context, accepted: Boolean = true) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putBoolean(KEY_SCREEN_PRIVACY_NOTICE_ACCEPTED, accepted).apply()
        }
    }

    /**
     * Creates the official system Screen Capture Intent for the user consent dialog.
     */
    fun createScreenCaptureIntent(): Intent {
        return mediaProjectionManager.createScreenCaptureIntent()
    }

    /**
     * Starts screen capture session using the result from the official consent dialog.
     */
    fun startProjection(resultCode: Int, data: Intent): Boolean {
        if (resultCode != Activity.RESULT_OK) {
            _lastError.value = "Screen share permission was denied by the user."
            RafelLogger.logError("MediaProjection consent denied by user.")
            return false
        }

        try {
            stopProjectionInternal(stopForegroundService = false)

            val projection = mediaProjectionManager.getMediaProjection(resultCode, data)
            if (projection == null) {
                _lastError.value = "Failed to obtain MediaProjection token."
                RafelLogger.logError("MediaProjection returned null.")
                return false
            }

            mediaProjection = projection

            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    super.onStop()
                    RafelLogger.logDiagnostic("MediaProjection stopped by system/user.")
                    stopProjection()
                }
            }, null)

            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)

            val fallbackMetrics = context.resources.displayMetrics
            val screenWidth = (if (metrics.widthPixels > 0) metrics.widthPixels else fallbackMetrics.widthPixels)
                .coerceAtLeast(1)
            val screenHeight = (if (metrics.heightPixels > 0) metrics.heightPixels else fallbackMetrics.heightPixels)
                .coerceAtLeast(1)
            val density = (if (metrics.densityDpi > 0) metrics.densityDpi else fallbackMetrics.densityDpi)
                .coerceAtLeast(DisplayMetrics.DENSITY_DEFAULT)

            val targetWidth = (if (screenWidth > 720) 720 else screenWidth).coerceAtLeast(1)
            val targetHeight = (screenHeight * (targetWidth.toFloat() / screenWidth.toFloat())).toInt()
                .coerceAtLeast(1)

            val thread = HandlerThread("RafelScreenCaptureThread").apply { start() }
            handlerThread = thread
            val handler = Handler(thread.looper)
            backgroundHandler = handler

            val reader = ImageReader.newInstance(
                targetWidth,
                targetHeight,
                PixelFormat.RGBA_8888,
                2
            )
            synchronized(readerLock) {
                imageReader = reader
            }

            reader.setOnImageAvailableListener({ availableReader ->
                val now = System.currentTimeMillis()
                val shouldEncode = _latestFrameBase64.value == null ||
                    (now - _latestFrameTimestamp.value >= MIN_LISTENER_INTERVAL_MS)
                if (shouldEncode) {
                    acquireAndEncodeFromReader(availableReader)
                }
            }, handler)

            virtualDisplay = projection.createVirtualDisplay(
                "RafelScreenSharing",
                targetWidth,
                targetHeight,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )

            _isSharing.value = true
            _lastError.value = null
            onSharingStateChanged?.invoke(true)
            RafelLogger.logDiagnostic("Screen capture started: ${targetWidth}x${targetHeight} @ ${density}dpi")

            startControlledFramePolling()
            return true
        } catch (e: Exception) {
            _lastError.value = "Error starting screen capture: ${e.message}"
            RafelLogger.logError("Failed to start MediaProjection: ${e.message}", e)
            stopProjection()
            return false
        }
    }

    /**
     * Captures the current visible frame immediately (on-demand), or returns the most recent
     * cached frame when the screen is static and VirtualDisplay has not emitted a new frame.
     */
    fun captureCurrentFrame(): String? {
        val reader = synchronized(readerLock) { imageReader } ?: return _latestFrameBase64.value
        val captured = acquireAndEncodeFromReader(reader)
        if (captured != null) {
            return captured
        }

        // If projection just started and the very first frame is still rendering onto VirtualDisplay,
        // wait briefly (up to ~500ms) for the initial frame instead of immediately failing.
        if (_isSharing.value && _latestFrameBase64.value == null) {
            repeat(5) {
                try {
                    Thread.sleep(100L)
                } catch (_: InterruptedException) {
                    return _latestFrameBase64.value
                }
                val retryFrame = _latestFrameBase64.value ?: acquireAndEncodeFromReader(reader)
                if (retryFrame != null) {
                    return retryFrame
                }
            }
        }
        return _latestFrameBase64.value
    }

    private fun acquireAndEncodeFromReader(reader: ImageReader): String? {
        var image: Image? = null
        return synchronized(readerLock) {
            if (!_isSharing.value || imageReader !== reader) {
                return@synchronized _latestFrameBase64.value
            }
            try {
                image = reader.acquireLatestImage()
                val img = image ?: return@synchronized _latestFrameBase64.value

                val planes = img.planes
                if (planes.isEmpty()) return@synchronized _latestFrameBase64.value
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                if (pixelStride <= 0 || img.width <= 0 || img.height <= 0) {
                    return@synchronized _latestFrameBase64.value
                }
                val rowPadding = (rowStride - pixelStride * img.width).coerceAtLeast(0)

                val bitmap = Bitmap.createBitmap(
                    img.width + rowPadding / pixelStride,
                    img.height,
                    Bitmap.Config.ARGB_8888
                )
                bitmap.copyPixelsFromBuffer(buffer)

                val cleanBitmap = if (rowPadding > 0) {
                    Bitmap.createBitmap(bitmap, 0, 0, img.width, img.height).also {
                        bitmap.recycle()
                    }
                } else {
                    bitmap
                }

                val outputStream = ByteArrayOutputStream()
                cleanBitmap.compress(Bitmap.CompressFormat.JPEG, 75, outputStream)
                cleanBitmap.recycle()

                val base64 = Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
                _latestFrameBase64.value = base64
                _latestFrameTimestamp.value = System.currentTimeMillis()
                onFrameCaptured?.invoke(base64)
                base64
            } catch (e: Exception) {
                RafelLogger.logError("Error capturing screen frame: ${e.message}", e)
                _latestFrameBase64.value
            } finally {
                try {
                    image?.close()
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Controlled polling loop keeps Gemini Live screen context refreshed at 4-second intervals
     * even on static screens where OnImageAvailableListener doesn't repeatedly fire.
     */
    private fun startControlledFramePolling() {
        framePollingJob?.cancel()
        framePollingJob = scope.launch {
            delay(800L)
            while (isActive && _isSharing.value) {
                try {
                    val frame = captureCurrentFrame()
                    if (frame != null) {
                        RafelLogger.logDiagnostic("Periodic screen frame captured (size: ${frame.length} chars)")
                    }
                } catch (e: Exception) {
                    RafelLogger.logError("Periodic frame capture failed: ${e.message}")
                }
                delay(4000L)
            }
        }
    }

    /**
     * Cleanly stops screen sharing and releases all media projection and virtual display resources.
     */
    fun stopProjection() {
        stopProjectionInternal(stopForegroundService = true)
    }

    private fun stopProjectionInternal(stopForegroundService: Boolean) {
        framePollingJob?.cancel()
        framePollingJob = null

        val wasSharing = _isSharing.value
        _isSharing.value = false

        try {
            virtualDisplay?.release()
        } catch (_: Exception) {}
        virtualDisplay = null

        synchronized(readerLock) {
            try {
                imageReader?.setOnImageAvailableListener(null, null)
                imageReader?.close()
            } catch (_: Exception) {}
            imageReader = null
        }

        try {
            handlerThread?.quitSafely()
        } catch (_: Exception) {}
        handlerThread = null
        backgroundHandler = null

        try {
            mediaProjection?.stop()
        } catch (_: Exception) {}
        mediaProjection = null

        _latestFrameBase64.value = null
        _latestFrameTimestamp.value = 0L
        if (wasSharing) {
            if (stopForegroundService) {
                ScreenProjectionForegroundService.stop(context)
            }
            com.example.RafelForegroundService.activeService?.updateForegroundServiceTypes()
            onSharingStateChanged?.invoke(false)
            RafelLogger.logDiagnostic("Screen capture cleanly stopped and released.")
        }
    }
}
