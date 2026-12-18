package com.kendang.realpads

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface

/**
 * Kamera untuk KENDANG CAM (Camera2). Frame kamera dikirim ke Surface milik CamComposer, yang
 * menggabungkannya dengan layar kendang. Kegagalan kamera TIDAK menghentikan rekaman: panel kamera
 * cukup berhenti memperbarui gambar dan [onWarning] dipanggil sekali.
 */
class CameraFeed(context: Context, private val wantFront: Boolean) {

    class Info(
        val id: String,
        val front: Boolean,
        val sensorOrientation: Int,
        val width: Int,   // ukuran buffer mentah sensor
        val height: Int,
        val fellBack: Boolean // true = kamera yang diminta tidak ada, dipakai kamera lainnya
    )

    companion object {
        private const val TAG = "CameraFeed"
        private const val MAX_PIXELS = 1280 * 720
    }

    private val manager = context.applicationContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var thread: HandlerThread? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    @Volatile private var closed = false
    @Volatile private var warned = false
    var onWarning: ((String) -> Unit)? = null

    private fun warn(message: String) {
        if (warned) return
        warned = true
        Log.w(TAG, message)
        onWarning?.invoke(message)
    }

    /** Pilih kamera (depan/belakang) + ukuran buffer. Null kalau HP tidak punya kamera sama sekali. */
    fun pick(): Info? {
        val ids = try {
            manager.cameraIdList
        } catch (t: Throwable) {
            Log.w(TAG, "cameraIdList gagal", t)
            return null
        }
        fun find(front: Boolean): String? {
            val facing = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            return ids.firstOrNull { id ->
                runCatching {
                    manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == facing
                }.getOrDefault(false)
            }
        }
        var id = find(wantFront)
        var front = wantFront
        var fellBack = false
        if (id == null) {
            id = find(!wantFront)
            front = !wantFront
            fellBack = true
        }
        if (id == null) return null
        return try {
            val chars = manager.getCameraCharacteristics(id)
            val sensor = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val sizes = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(SurfaceTexture::class.java)
            val size = pickSize(sizes) ?: Size(1280, 720)
            Info(id, front, sensor, size.width, size.height, fellBack)
        } catch (t: Throwable) {
            Log.w(TAG, "baca karakteristik kamera gagal", t)
            null
        }
    }

    // Terbesar yang masih <= 1280x720 (cukup untuk setengah video; ringan untuk encoder), utamakan 16:9.
    private fun pickSize(sizes: Array<Size>?): Size? {
        if (sizes == null || sizes.isEmpty()) return null
        val fit = sizes.filter { it.width * it.height <= MAX_PIXELS }
        val wide = fit.filter { it.width * 9 == it.height * 16 }
        val pool = if (wide.isNotEmpty()) wide else fit
        return pool.maxByOrNull { it.width * it.height } ?: sizes.minByOrNull { it.width * it.height }
    }

    @SuppressLint("MissingPermission")
    fun open(info: Info, target: Surface) {
        val ht = HandlerThread("KendangCam").also { it.start() }
        thread = ht
        val handler = Handler(ht.looper)
        try {
            manager.openCamera(info.id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (closed) {
                        camera.close()
                        return
                    }
                    device = camera
                    startSession(camera, info, target, handler)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (!closed) warn("Kamera terputus, panel kamera berhenti")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (!closed) warn("Kamera error ($error), panel kamera berhenti")
                }
            }, handler)
        } catch (t: Throwable) {
            warn("Gagal membuka kamera: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    @Suppress("DEPRECATION")
    private fun startSession(camera: CameraDevice, info: Info, target: Surface, handler: Handler) {
        try {
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(target)
                runCatching {
                    val chars = manager.getCameraCharacteristics(info.id)
                    val modes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                    if (modes != null && modes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)) {
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    }
                    val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                    val best = ranges?.filter { it.lower <= 30 && it.upper >= 30 }?.minByOrNull { it.upper - it.lower }
                    if (best != null) set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, best)
                }
            }.build()
            camera.createCaptureSession(listOf(target), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (closed) {
                        s.close()
                        return
                    }
                    session = s
                    try {
                        s.setRepeatingRequest(request, null, handler)
                    } catch (t: Throwable) {
                        warn("Gagal menjalankan kamera: ${t.message ?: t.javaClass.simpleName}")
                    }
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    warn("Kamera gagal dikonfigurasi")
                }
            }, handler)
        } catch (t: Throwable) {
            warn("Gagal memulai kamera: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun stop() {
        closed = true
        runCatching { session?.stopRepeating() }
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        runCatching { thread?.quitSafely() }
        thread = null
    }
}
