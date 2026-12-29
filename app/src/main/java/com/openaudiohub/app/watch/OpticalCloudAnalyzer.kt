package com.openaudiohub.app.watch

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import androidx.core.content.ContextCompat
import com.openaudiohub.app.drivers.NativeProtocolBridge
import java.io.ByteArrayOutputStream

/**
 * Clean-room Camera2 Temporal Chrominance Optical Analyzer for Apple Watch Particle Cloud.
 *
 * Strictly locks:
 *  - `CONTROL_AE_LOCK = true` & `CONTROL_AWB_LOCK = true`
 *  - Manual fast exposure (`<= 1/240s` = `4_000_000 ns`) where hardware supports manual sensor control
 *  - Drops luminance (`Y`) plane and samples the center watch-face ROI from raw `U` (Cb) & `V` (Cr)
 *    opponent chrominance planes into a 16x16 grid over 11–36 consecutive frames.
 *  - Feeds accumulated Cb/Cr batches into `#![forbid(unsafe_code)]` Rust `nativeAnalyzeOpticalChromaBatch`.
 */
class OpticalCloudAnalyzer(private val context: Context) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    private val cbAccum = ByteArrayOutputStream()
    private val crAccum = ByteArrayOutputStream()
    @Volatile private var capturedFrames = 0
    @Volatile private var active = false

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun startCapture(
        gridSize: Int = 16,
        targetFrames: Int = 24,
        onProgress: (frames: Int, demod: NativeProtocolBridge.OpticalDemodResult?) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        if (!hasCameraPermission()) {
            onError("CAMERA permission required for locked-exposure optical chroma capture.")
            return false
        }
        val mgr = cameraManager ?: run {
            onError("Camera2 service unavailable.")
            return false
        }
        val rearId = findRearCameraId(mgr) ?: run {
            onError("No rear camera found.")
            return false
        }

        stopCapture()
        cbAccum.reset()
        crAccum.reset()
        capturedFrames = 0
        active = true

        val thread = HandlerThread("OpticalCloudCam2").apply { start() }
        val handler = Handler(thread.looper)
        bgThread = thread
        bgHandler = handler

        val reader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 4)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                if (!active) return@setOnImageAvailableListener
                val (cbGrid, crGrid) = extractCenterChromaGrid(img, gridSize)
                synchronized(cbAccum) {
                    if (capturedFrames >= targetFrames) {
                        cbAccum.reset()
                        crAccum.reset()
                        capturedFrames = 0
                    }
                    cbAccum.write(cbGrid)
                    crAccum.write(crGrid)
                    capturedFrames++
                    val n = capturedFrames
                    val demod = if (n >= 4) {
                        NativeProtocolBridge.analyzeOpticalChromaBatch(
                            gridSize,
                            cbAccum.toByteArray(),
                            crAccum.toByteArray()
                        )
                    } else null
                    onProgress(n, demod)
                }
            } finally {
                img.close()
            }
        }, handler)

        return try {
            mgr.openCamera(rearId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    startLockedSession(mgr, rearId, camera, reader, handler, onError)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    stopCapture()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    stopCapture()
                    onError("Camera2 hardware error code $error")
                }
            }, handler)
            true
        } catch (e: Exception) {
            stopCapture()
            onError("Failed to open Camera2: ${e.message}")
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun startLockedSession(
        mgr: CameraManager,
        cameraId: String,
        camera: CameraDevice,
        reader: ImageReader,
        handler: Handler,
        onError: (String) -> Unit
    ) {
        try {
            val chars = mgr.getCameraCharacteristics(cameraId)
            val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
            val bestFps = fpsRanges.maxByOrNull { it.upper } ?: Range(30, 60)

            val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(reader.surface)
                // Critical for temporal chrominance modulation: lock AE & AWB + fast shutter <= 1/240s
                set(CaptureRequest.CONTROL_AE_LOCK, true)
                set(CaptureRequest.CONTROL_AWB_LOCK, true)
                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, bestFps)
                val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)) {
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    set(CaptureRequest.SENSOR_EXPOSURE_TIME, 4_000_000L) // 1/250s (<= 1/240s)
                    set(CaptureRequest.SENSOR_SENSITIVITY, 400)
                }
            }.build()

            camera.createCaptureSession(
                listOf(reader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        runCatching { session.setRepeatingRequest(req, null, handler) }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        onError("Camera2 session configuration failed.")
                        stopCapture()
                    }
                },
                handler
            )
        } catch (e: Exception) {
            onError("Camera2 session error: ${e.message}")
            stopCapture()
        }
    }

    /**
     * Extracts centered square watch-face ROI from YUV_420_888 U (Cb) and V (Cr) planes,
     * dropping Y (luminance) completely so swirling white particles cancel out.
     */
    private fun extractCenterChromaGrid(image: Image, gridSize: Int): Pair<ByteArray, ByteArray> {
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val uRowStride = uPlane.rowStride
        val uPixStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixStride = vPlane.pixelStride

        val chromaW = (image.width / 2).coerceAtLeast(1)
        val chromaH = (image.height / 2).coerceAtLeast(1)
        val roiSide = (minOf(chromaW, chromaH) * 6 / 10).coerceAtLeast(gridSize)
        val startX = (chromaW - roiSide) / 2
        val startY = (chromaH - roiSide) / 2

        val cbOut = ByteArray(gridSize * gridSize)
        val crOut = ByteArray(gridSize * gridSize)

        for (gy in 0 until gridSize) {
            val cy = (startY + (gy * roiSide) / gridSize).coerceIn(0, chromaH - 1)
            for (gx in 0 until gridSize) {
                val cx = (startX + (gx * roiSide) / gridSize).coerceIn(0, chromaW - 1)
                val uIdx = (cy * uRowStride + cx * uPixStride).coerceIn(0, uBuf.limit() - 1)
                val vIdx = (cy * vRowStride + cx * vPixStride).coerceIn(0, vBuf.limit() - 1)
                val uSigned = (uBuf.get(uIdx).toInt() and 0xFF) - 128
                val vSigned = (vBuf.get(vIdx).toInt() and 0xFF) - 128
                val cell = gy * gridSize + gx
                cbOut[cell] = uSigned.coerceIn(-128, 127).toByte()
                crOut[cell] = vSigned.coerceIn(-128, 127).toByte()
            }
        }
        return Pair(cbOut, crOut)
    }

    private fun findRearCameraId(mgr: CameraManager): String? {
        return mgr.cameraIdList.firstOrNull { id ->
            mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: mgr.cameraIdList.firstOrNull()
    }

    fun stopCapture() {
        active = false
        runCatching { captureSession?.close() }
        runCatching { cameraDevice?.close() }
        runCatching { imageReader?.close() }
        captureSession = null
        cameraDevice = null
        imageReader = null
        bgThread?.quitSafely()
        bgThread = null
        bgHandler = null
    }
}
