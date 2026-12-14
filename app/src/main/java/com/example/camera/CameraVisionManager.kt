package com.example.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.example.voice.RafelLogger
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class QrScanResult(
    val rawValue: String,
    val type: String, // "UPI", "URL", "WIFI", "PHONE", "TEXT"
    val displaySummary: String,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Lightweight CameraX manager for Live Camera Vision (~1 fps throttled JPEG frames)
 * and one-shot snapshot capture streamed to Gemini Live.
 */
class CameraVisionManager private constructor(private val context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    private val _isVisionActive = MutableStateFlow(false)
    val isVisionActiveFlow: StateFlow<Boolean> = _isVisionActive.asStateFlow()

    private val _latestFrameBase64 = MutableStateFlow<String?>(null)
    val latestFrameBase64Flow: StateFlow<String?> = _latestFrameBase64.asStateFlow()

    private val _lastFrameTimestampMs = MutableStateFlow(0L)
    val lastFrameTimestampFlow: StateFlow<Long> = _lastFrameTimestampMs.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastErrorFlow: StateFlow<String?> = _lastError.asStateFlow()

    private val _lensFacing = MutableStateFlow(CameraSelector.LENS_FACING_BACK)
    val lensFacingFlow: StateFlow<Int> = _lensFacing.asStateFlow()

    private val _lastScannedQr = MutableStateFlow<QrScanResult?>(null)
    val lastScannedQrFlow: StateFlow<QrScanResult?> = _lastScannedQr.asStateFlow()

    private val _isQrScanning = MutableStateFlow(false)
    val isQrScanningFlow: StateFlow<Boolean> = _isQrScanning.asStateFlow()

    @Volatile
    var onFrameCaptured: ((String) -> Unit)? = null

    @Volatile
    var onVisionStateChanged: ((Boolean) -> Unit)? = null

    @Volatile
    var frameIntervalMs: Long = 1000L

    private val lastFrameSentMs = AtomicLong(0L)
    private val pendingOneShot = AtomicBoolean(false)
    private var pendingOneShotCallback: ((String) -> Unit)? = null
    private val pendingQrScan = AtomicBoolean(false)
    private var pendingQrCallback: ((QrScanResult) -> Unit)? = null
    private val barcodeScanner by lazy { BarcodeScanning.getClient() }
    private var lastBoundLifecycleOwner: LifecycleOwner? = null
    private var lastBoundPreviewView: PreviewView? = null

    private var cameraProvider: ProcessCameraProvider? = null
    private val fallbackLifecycleOwner = ServiceLifecycleOwner()

    fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startCameraVision(
        lifecycleOwner: LifecycleOwner? = null,
        previewView: PreviewView? = null
    ): String {
        if (!hasCameraPermission()) {
            val msg = "PERMISSION_REQUIRED: Camera permission is needed for Live Camera Vision. Please allow Camera permission first."
            _lastError.value = msg
            return msg
        }

        _lastError.value = null
        val alreadyActive = _isVisionActive.value
        _isVisionActive.value = true
        if (!alreadyActive) {
            onVisionStateChanged?.invoke(true)
        }

        bindCameraUseCases(lifecycleOwner ?: fallbackLifecycleOwner.also { it.start() }, previewView)
        return "Live Camera Vision started. Point your camera at anything and ask Rafel."
    }

    fun attachPreviewView(lifecycleOwner: LifecycleOwner, previewView: PreviewView?) {
        if (!_isVisionActive.value || !hasCameraPermission()) return
        bindCameraUseCases(lifecycleOwner, previewView)
    }

    fun stopCameraVision(): String {
        val wasActive = _isVisionActive.value
        _isVisionActive.value = false
        pendingOneShot.set(false)
        pendingOneShotCallback = null

        mainHandler.post {
            try {
                cameraProvider?.unbindAll()
            } catch (e: Exception) {
                RafelLogger.logDiagnostic("CameraVision unbind error: ${e.message}")
            }
            fallbackLifecycleOwner.stop()
        }

        if (wasActive) {
            onVisionStateChanged?.invoke(false)
        }
        return "Live Camera Vision stopped."
    }

    fun captureSnapshot(onReady: ((String) -> Unit)? = null): String {
        if (!hasCameraPermission()) {
            val msg = "PERMISSION_REQUIRED: Camera permission is needed to take a camera snapshot."
            _lastError.value = msg
            return msg
        }

        val now = System.currentTimeMillis()
        val existing = _latestFrameBase64.value
        if (existing != null && _isVisionActive.value && now - _lastFrameTimestampMs.value <= 2500L) {
            onFrameCaptured?.invoke(existing)
            onReady?.invoke(existing)
            return "SNAPSHOT_SENT: Camera frame captured and sent for visual analysis."
        }

        pendingOneShotCallback = onReady
        pendingOneShot.set(true)
        if (!_isVisionActive.value) {
            _lastError.value = null
            bindCameraUseCases(fallbackLifecycleOwner.also { it.start() }, previewView = null)
        }
        return "SNAPSHOT_REQUESTED: Capturing camera frame for visual analysis."
    }

    fun flipCamera(
        lifecycleOwner: LifecycleOwner? = null,
        previewView: PreviewView? = null
    ): String {
        val nextFacing = if (_lensFacing.value == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        _lensFacing.value = nextFacing
        val label = if (nextFacing == CameraSelector.LENS_FACING_FRONT) "front" else "back"
        if (_isVisionActive.value && hasCameraPermission()) {
            val owner = lifecycleOwner ?: lastBoundLifecycleOwner ?: fallbackLifecycleOwner.also { it.start() }
            val preview = previewView ?: lastBoundPreviewView
            bindCameraUseCases(owner, preview)
        }
        return "SUCCESS: Camera flipped to $label camera."
    }

    fun clearLastScannedQr() {
        _lastScannedQr.value = null
    }

    fun scanQrBarcode(
        lifecycleOwner: LifecycleOwner? = null,
        previewView: PreviewView? = null,
        onDetected: ((QrScanResult) -> Unit)? = null
    ): String {
        if (!hasCameraPermission()) {
            val msg = "PERMISSION_REQUIRED: Camera permission is needed to scan QR/barcodes."
            _lastError.value = msg
            return msg
        }
        _lastError.value = null
        _isQrScanning.value = true
        pendingQrCallback = onDetected
        pendingQrScan.set(true)
        if (!_isVisionActive.value) {
            val owner = lifecycleOwner ?: fallbackLifecycleOwner.also { it.start() }
            bindCameraUseCases(owner, previewView)
        } else if (lifecycleOwner != null && previewView != null) {
            bindCameraUseCases(lifecycleOwner, previewView)
        }
        return "QR_SCAN_STARTED: Point your camera at a QR code, barcode, or UPI code."
    }

    fun cancelQrScan() {
        pendingQrScan.set(false)
        pendingQrCallback = null
        _isQrScanning.value = false
    }

    private fun bindCameraUseCases(lifecycleOwner: LifecycleOwner, previewView: PreviewView?) {
        lastBoundLifecycleOwner = lifecycleOwner
        lastBoundPreviewView = previewView
        val providerFuture = try {
            ProcessCameraProvider.getInstance(appContext)
        } catch (e: Exception) {
            val err = "Camera unavailable: ${e.message}"
            _lastError.value = err
            RafelLogger.logError(err, e)
            return
        }

        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                provider.unbindAll()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { analysis ->
                        analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                            processImageProxy(imageProxy)
                        }
                    }

                val preferredSelector = if (_lensFacing.value == CameraSelector.LENS_FACING_FRONT) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                val selector = when {
                    provider.hasCamera(preferredSelector) -> preferredSelector
                    provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                    else -> CameraSelector.DEFAULT_FRONT_CAMERA
                }

                if (previewView != null) {
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, imageAnalysis)
                } else {
                    provider.bindToLifecycle(lifecycleOwner, selector, imageAnalysis)
                }
                RafelLogger.logDiagnostic("CameraVisionManager bound successfully (hasPreview=${previewView != null}, lensFacing=${_lensFacing.value})")
            } catch (e: Exception) {
                val err = "Failed to start Camera Vision: ${e.message}"
                _lastError.value = err
                RafelLogger.logError(err, e)
                if (!_isVisionActive.value) {
                    pendingOneShot.set(false)
                }
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    private fun processImageProxy(imageProxy: ImageProxy) {
        try {
            val isOneShot = pendingOneShot.get()
            val isQrMode = pendingQrScan.get()
            if (!_isVisionActive.value && !isOneShot && !isQrMode) return

            val now = System.currentTimeMillis()
            val shouldStreamFrame = _isVisionActive.value && shouldEmitFrame(now, frameIntervalMs)
            if (!isOneShot && !isQrMode && !shouldStreamFrame) {
                return
            }

            val bitmap = imageProxyToBitmap(imageProxy) ?: return
            val rotated = rotateBitmapIfNeeded(bitmap, imageProxy.imageInfo.rotationDegrees)
            if (rotated !== bitmap) bitmap.recycle()

            if (isQrMode) {
                val qrBitmapCopy = rotated.copy(Bitmap.Config.ARGB_8888, false)
                runMlKitQrScan(qrBitmapCopy)
            }

            if (shouldStreamFrame || isOneShot) {
                val base64 = encodeBitmapToBase64Jpeg(rotated, maxDim = 640, quality = 70)
                if (base64.isNotEmpty()) {
                    _latestFrameBase64.value = base64
                    _lastFrameTimestampMs.value = now
                    lastFrameSentMs.set(now)
                    onFrameCaptured?.invoke(base64)

                    if (pendingOneShot.compareAndSet(true, false)) {
                        pendingOneShotCallback?.invoke(base64)
                        pendingOneShotCallback = null
                        if (!_isVisionActive.value && !pendingQrScan.get()) {
                            mainHandler.post {
                                try {
                                    cameraProvider?.unbindAll()
                                } catch (_: Exception) {}
                                fallbackLifecycleOwner.stop()
                            }
                        }
                    }
                }
            }
            rotated.recycle()
        } catch (e: Exception) {
            RafelLogger.logDiagnostic("CameraVision frame error: ${e.message}")
        } finally {
            imageProxy.close()
        }
    }

    private fun runMlKitQrScan(bitmap: Bitmap) {
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            barcodeScanner.process(image)
                .addOnSuccessListener { barcodes ->
                    val raw = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue?.trim()
                    if (!raw.isNullOrBlank() && pendingQrScan.compareAndSet(true, false)) {
                        val parsed = parseQrPayload(raw)
                        _lastScannedQr.value = parsed
                        _isQrScanning.value = false
                        pendingQrCallback?.invoke(parsed)
                        pendingQrCallback = null
                        if (!_isVisionActive.value) {
                            mainHandler.post {
                                try {
                                    cameraProvider?.unbindAll()
                                } catch (_: Exception) {}
                                fallbackLifecycleOwner.stop()
                            }
                        }
                    }
                }
                .addOnCompleteListener {
                    try {
                        bitmap.recycle()
                    } catch (_: Exception) {}
                }
        } catch (e: Exception) {
            RafelLogger.logDiagnostic("ML Kit barcode scan error: ${e.message}")
            try {
                bitmap.recycle()
            } catch (_: Exception) {}
        }
    }

    internal fun shouldEmitFrame(nowMs: Long, minIntervalMs: Long = frameIntervalMs): Boolean {
        val prev = lastFrameSentMs.get()
        if (prev == 0L || nowMs - prev >= minIntervalMs) {
            lastFrameSentMs.set(nowMs)
            return true
        }
        return false
    }

    internal fun encodeBitmapToBase64Jpeg(bitmap: Bitmap, maxDim: Int = 640, quality: Int = 70): String {
        val width = bitmap.width
        val height = bitmap.height
        val scaled = if (width > maxDim || height > maxDim) {
            val ratio = maxDim.toFloat() / maxOf(width, height).toFloat()
            val newW = (width * ratio).toInt().coerceAtLeast(1)
            val newH = (height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, newW, newH, true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 95), out)
        if (scaled !== bitmap) scaled.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun imageProxyToBitmap(imageProxy: ImageProxy): Bitmap? {
        return try {
            if (imageProxy.format == ImageFormat.JPEG && imageProxy.planes.isNotEmpty()) {
                val buf = imageProxy.planes[0].buffer
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } else if (imageProxy.planes.size >= 3) {
                val yBuffer = imageProxy.planes[0].buffer
                val uBuffer = imageProxy.planes[1].buffer
                val vBuffer = imageProxy.planes[2].buffer
                val ySize = yBuffer.remaining()
                val uSize = uBuffer.remaining()
                val vSize = vBuffer.remaining()
                val nv21 = ByteArray(ySize + uSize + vSize)
                yBuffer.get(nv21, 0, ySize)
                vBuffer.get(nv21, ySize, vSize)
                uBuffer.get(nv21, ySize + vSize, uSize)
                val yuvImage = YuvImage(nv21, ImageFormat.NV21, imageProxy.width, imageProxy.height, null)
                val out = ByteArrayOutputStream()
                yuvImage.compressToJpeg(Rect(0, 0, imageProxy.width, imageProxy.height), 75, out)
                val jpegBytes = out.toByteArray()
                BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun rotateBitmapIfNeeded(bitmap: Bitmap, rotationDegrees: Int): Bitmap {
        if (rotationDegrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private class ServiceLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun start() {
            val postStart = {
                try {
                    if (registry.currentState != Lifecycle.State.RESUMED) {
                        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
                        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
                        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
                    }
                } catch (_: Exception) {}
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                postStart()
            } else {
                Handler(Looper.getMainLooper()).post(postStart)
            }
        }

        fun stop() {
            try {
                if (registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                    registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                }
            } catch (_: Exception) {}
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: CameraVisionManager? = null

        fun parseQrPayload(rawValue: String): QrScanResult {
            val clean = rawValue.trim()
            val lower = clean.lowercase()
            return when {
                lower.startsWith("upi://") -> {
                    val uri = android.net.Uri.parse(clean)
                    val payee = uri.getQueryParameter("pn") ?: uri.getQueryParameter("pa") ?: "UPI Merchant"
                    val amount = uri.getQueryParameter("am")
                    val summary = if (!amount.isNullOrBlank()) {
                        "UPI Payment to $payee (₹$amount)"
                    } else {
                        "UPI Payment to $payee"
                    }
                    QrScanResult(rawValue = clean, type = "UPI", displaySummary = summary)
                }
                lower.startsWith("http://") || lower.startsWith("https://") -> {
                    QrScanResult(rawValue = clean, type = "URL", displaySummary = "Web Link: $clean")
                }
                lower.startsWith("wifi:") -> {
                    val ssid = Regex("S:([^;]+)").find(clean)?.groupValues?.getOrNull(1) ?: "Network"
                    QrScanResult(rawValue = clean, type = "WIFI", displaySummary = "Wi-Fi Network: $ssid")
                }
                lower.startsWith("tel:") -> {
                    QrScanResult(rawValue = clean, type = "PHONE", displaySummary = "Phone Number: ${clean.removePrefix("tel:")}")
                }
                else -> {
                    QrScanResult(rawValue = clean, type = "TEXT", displaySummary = clean.take(180))
                }
            }
        }

        fun getInstance(context: Context): CameraVisionManager {
            return INSTANCE ?: synchronized(this) {
                val inst = CameraVisionManager(context.applicationContext)
                INSTANCE = inst
                inst
            }
        }
    }
}
