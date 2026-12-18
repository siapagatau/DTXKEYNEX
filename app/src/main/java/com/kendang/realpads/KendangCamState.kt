package com.kendang.realpads

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

/**
 * Pengaturan KENDANG CAM (v1.20): kamera asli ikut menyala saat REC LAYAR. Kalau nyala, hasil rekaman
 * otomatis digabung: KAMERA di atas + LAYAR main kendang di bawah (lihat CamComposer.kt, ScreenRecordService.kt).
 *
 * Semua nilai disimpan di SharedPreferences dan baru dipakai di rekaman BERIKUTNYA.
 * rot/mirror = penyesuaian manual gambar kamera (cadangan kalau orientasi kamera di HP tertentu meleset),
 * disimpan terpisah untuk kamera belakang dan depan.
 */
object KendangCamState {
    private const val PREFS = "realpads_kendang_cam"

    var enabled by mutableStateOf(false)
        private set
    var front by mutableStateOf(false)
        private set
    // Posisi panel kamera di video hasil: true = kamera di ATAS layar (default), false = kamera di BAWAH layar.
    var camTop by mutableStateOf(true)
        private set
    var rotBack by mutableIntStateOf(0)
        private set
    var rotFront by mutableIntStateOf(0)
        private set
    var mirrorBack by mutableStateOf(false)
        private set
    var mirrorFront by mutableStateOf(false)
        private set

    private var loaded = false

    val rot: Int get() = if (front) rotFront else rotBack
    val mirror: Boolean get() = if (front) mirrorFront else mirrorBack

    fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        enabled = p.getBoolean("enabled", false)
        front = p.getBoolean("front", false)
        camTop = p.getBoolean("cam_top", true)
        rotBack = p.getInt("rot_back", 0).coerceIn(0, 270) / 90 * 90
        rotFront = p.getInt("rot_front", 0).coerceIn(0, 270) / 90 * 90
        mirrorBack = p.getBoolean("mirror_back", false)
        mirrorFront = p.getBoolean("mirror_front", false)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun setEnabled(context: Context, value: Boolean) {
        enabled = value
        prefs(context).edit().putBoolean("enabled", value).apply()
    }

    fun setCamTop(context: Context, value: Boolean) {
        camTop = value
        prefs(context).edit().putBoolean("cam_top", value).apply()
    }

    fun setFront(context: Context, value: Boolean) {
        front = value
        prefs(context).edit().putBoolean("front", value).apply()
    }

    /** Putar gambar kamera 90 derajat searah jarum jam (0 -> 90 -> 180 -> 270 -> 0) untuk kamera yang dipilih. */
    fun cycleRot(context: Context) {
        val next = (rot + 90) % 360
        if (front) {
            rotFront = next
            prefs(context).edit().putInt("rot_front", next).apply()
        } else {
            rotBack = next
            prefs(context).edit().putInt("rot_back", next).apply()
        }
    }

    fun toggleMirror(context: Context) {
        val next = !mirror
        if (front) {
            mirrorFront = next
            prefs(context).edit().putBoolean("mirror_front", next).apply()
        } else {
            mirrorBack = next
            prefs(context).edit().putBoolean("mirror_back", next).apply()
        }
    }

    fun resetAdjust(context: Context) {
        rotBack = 0; rotFront = 0; mirrorBack = false; mirrorFront = false
        prefs(context).edit()
            .putInt("rot_back", 0).putInt("rot_front", 0)
            .putBoolean("mirror_back", false).putBoolean("mirror_front", false)
            .apply()
    }

    fun hasCameraPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun deviceHasCamera(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    /** Rotasi layar saat ini dalam derajat (0/90/180/270). App dikunci landscape, jadi default 90. */
    fun displayRotationDegrees(context: Context): Int {
        var c: Context = context
        while (c !is Activity && c is ContextWrapper) c = c.baseContext
        val act = c as? Activity
        val rot = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                act?.display?.rotation
            } else {
                @Suppress("DEPRECATION")
                act?.windowManager?.defaultDisplay?.rotation
            }
        } catch (_: Throwable) {
            null
        }
        return when (rot) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 90
        }
    }
}
