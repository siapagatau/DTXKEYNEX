package com.kendang.realpads.skin

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Gambar siap pakai. [active] diisi BERTAHAP di latar belakang (state map -> layar menggambar ulang sendiri saat ada yang siap). */
internal class LayerImages(
    val base: ImageBitmap,
    val rotary: Map<String, ImageBitmap>,
    val active: Map<String, ImageBitmap>
)

/**
 * Satu sesi render skin: hasil gambar + pekerjaan render-nya hidup di LEVEL APLIKASI, bukan di dalam komposisi SkinHost.
 *
 * Kenapa: dulu gambar skin disimpan lewat `remember` di SkinHost. Setiap pindah ke mode YouTube / Kit / Mixer, SkinHost
 * keluar dari komposisi -> gambar hilang dan render yang sedang jalan DIBATALKAN. Begitu kembali ke skin, semuanya
 * dimuat / dirender dari awal. Sekarang sesi tetap ada selama skin yang sama dipakai, jadi kembali ke skin = langsung
 * tampil (dan render yang belum selesai tetap dilanjutkan di latar belakang walau layar skin sedang tidak tampil).
 */
internal class SkinRenderSession(val key: String, val w: Int, val h: Int, val visiblePads: Int) {
    var layers by mutableStateOf<LayerImages?>(null)
    var error by mutableStateOf<String?>(null)
    var failed by mutableStateOf(false)
    var job: Job? = null

    /**
     * Sesi sebelumnya untuk skin yang sama tapi ukuran render lain (mis. setelah rotasi). Selama gambar sesi ini belum siap,
     * gambar sesi lama tetap dipakai ([currentLayers]) -> layar tunggu tidak muncul lagi. Dilepas begitu gambar sesi ini siap.
     */
    @Volatile var previous: SkinRenderSession? = null

    /** Gambar yang boleh ditampilkan sekarang: milik sesi ini, atau (sementara) milik sesi sebelumnya. */
    fun currentLayers(): LayerImages? = layers ?: previous?.currentLayers()
}

internal object SkinSessionStore {
    private const val TAG = "SkinSessionStore"
    /** Satu sesi saja yang disimpan (bitmap skin besar): skin lain / ukuran layar sangat beda menggantikan yang lama. */
    private const val MAX_SESSIONS = 1

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sessions = ArrayList<SkinRenderSession>()

    /** Ambil sesi yang cocok (skin + jumlah pad + ukuran yang masih layak, lihat SkinRenderCache.fits) atau buat baru. Panggil dari main thread. */
    fun obtain(context: Context, skin: SkinDefinition, visiblePads: Int, w: Int, h: Int): SkinRenderSession {
        val app = context.applicationContext
        val key = SkinRenderCache.keyOf(skin, visiblePads)
        synchronized(sessions) {
            // sesi gagal dibuang supaya percobaan berikutnya (mis. pilih ulang skin) merender lagi
            sessions.removeAll { it.failed }
            val found = sessions.firstOrNull { it.key == key && SkinRenderCache.fits(it.w, it.h, w.toFloat(), h.toFloat()) }
            if (found != null) return found

            val s = SkinRenderSession(key, w, h, visiblePads)
            // Skin lain dibuang langsung. Sesi skin YANG SAMA (ukuran lain) dipertahankan sebagai gambar sementara
            // sampai sesi baru siap (lihat retireOlder) -> ganti ukuran tidak menampilkan layar tunggu.
            val sameSkin = sessions.lastOrNull { it.key == key }
            sessions.filter { it.key != key }.forEach { it.job?.cancel(); sessions.remove(it) }
            s.previous = sameSkin
            sessions.add(s)
            s.job = scope.launch { render(app, skin, s) }
            return s
        }
    }

    /** Sesi [s] sudah punya gambar -> sesi-sesi lama (ukuran lain) tidak diperlukan lagi: batalkan dan lepas dari memori. */
    private fun retireOlder(s: SkinRenderSession) {
        synchronized(sessions) {
            val older = sessions.filter { it !== s && it.key == s.key }
            older.forEach { it.job?.cancel(); sessions.remove(it) }
            s.previous = null
            while (sessions.size > MAX_SESSIONS) { val old = sessions.removeAt(0); old.job?.cancel() }
        }
    }

    /** Lepas semua gambar skin di memori (mis. sistem kekurangan memori). Sesi berikutnya memuat dari cache disk. */
    fun clear() {
        synchronized(sessions) {
            sessions.forEach { it.job?.cancel() }
            sessions.clear()
        }
    }

    private suspend fun CoroutineScope.render(app: Context, skin: SkinDefinition, s: SkinRenderSession) {
        val spec = RenderSpec(s.w, s.h)
        val visiblePads = s.visiblePads

        // 1) cache disk: sudah pernah dirender -> tinggal memuat gambar
        val cached = withContext(Dispatchers.IO) { runCatching { SkinRenderCache.load(app, skin, visiblePads, spec) }.getOrNull() }
        if (cached != null) {
            s.layers = LayerImages(
                cached.core.base.asImageBitmap(),
                cached.core.rotary.mapValues { it.value.asImageBitmap() },
                cached.active.mapValues { it.value.asImageBitmap() }
            )
            retireOlder(s)
            return
        }

        // 2) render INTI (seluruh skin + knob): skin langsung tampil begitu ini selesai
        val core = try {
            SkinRenderer.buildCore(skin, spec, visiblePads)
        } catch (e: Throwable) {
            Log.e(TAG, "render gagal", e)
            s.error = "${e.javaClass.simpleName}: ${e.message}"
            null
        }
        if (core == null) { s.failed = true; return }
        val activeMap = mutableStateMapOf<String, ImageBitmap>()
        s.layers = LayerImages(
            core.base.asImageBitmap(),
            core.rotary.mapValues { it.value.asImageBitmap() },
            activeMap
        )
        retireOlder(s)

        // 3) state tekan pad/tombol, satu per satu di latar belakang (sebelum siap: highlight bawaan)
        val collected = HashMap<String, Bitmap>()
        SkinRenderer.buildDetails(skin, spec, visiblePads, { isActive }) { id, bmp ->
            collected[id] = bmp
            activeMap[id] = bmp.asImageBitmap()
        }

        // 4) simpan ke cache disk untuk pembukaan berikutnya (dilewati bila dibatalkan di tengah jalan)
        if (isActive) withContext(Dispatchers.IO) { runCatching { SkinRenderCache.save(app, skin, visiblePads, spec, core, collected) } }
    }
}
