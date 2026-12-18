package com.kendang.realpads

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraFront
import androidx.compose.material.icons.filled.CameraRear
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.viewinterop.AndroidView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Dialog KENDANG CAM (v1.20), dibuka dari tombol kamera di tab samping (sejajar YouTube / Kit).
 *
 *  - Switch: Kendang Cam NYALA/MATI. Nyala -> REC LAYAR otomatis ikut merekam kamera dan hasil akhirnya digabung
 *    (kamera di atas, layar main kendang di bawah). Mati -> REC LAYAR seperti biasa.
 *  - Pilih kamera BELAKANG / DEPAN.
 *  - Pratinjau tata letak hasil video.
 *  - Penyesuaian gambar (putar / cermin): cadangan kalau orientasi kamera di HP tertentu meleset.
 *
 * Semua pengaturan tersimpan otomatis dan berlaku di rekaman BERIKUTNYA ([locked] = sedang merekam).
 */
@Composable
fun KendangCamDialog(locked: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    remember { KendangCamState.ensureLoaded(context) }
    val accent = ThemeState.accentColor
    val on = KendangCamState.enabled
    val front = KendangCamState.front

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            KendangCamState.setEnabled(context, true)
        } else {
            Toast.makeText(context, "Izin kamera ditolak. Kendang Cam butuh izin kamera", Toast.LENGTH_LONG).show()
        }
    }

    fun requestEnabled(want: Boolean) {
        if (!want) {
            KendangCamState.setEnabled(context, false)
            return
        }
        when {
            !KendangCamState.deviceHasCamera(context) ->
                Toast.makeText(context, "Perangkat ini tidak punya kamera", Toast.LENGTH_LONG).show()
            KendangCamState.hasCameraPermission(context) -> KendangCamState.setEnabled(context, true)
            else -> permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    AppDialog(
        title = "KENDANG CAM",
        subtitle = if (KendangCamState.camTop) "Kamera di atas, layar kendang di bawah" else "Layar kendang di atas, kamera di bawah",
        onDismiss = onDismiss,
        buttons = {
            DialogButton("RESET", { KendangCamState.resetAdjust(context) }, enabled = !locked)
            DialogButton("TUTUP", onDismiss, primary = true)
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Switch utama (gaya sama dengan baris Reverb / Kit).
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CtrlPanelColor, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Kendang Cam", color = PadTextColor, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text(
                        if (on) "Nyala: REC LAYAR ikut merekam kamera"
                        else "Mati: REC LAYAR seperti biasa",
                        color = TextDim,
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = on,
                    onCheckedChange = { requestEnabled(it) },
                    enabled = !locked,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = accent,
                        checkedTrackColor = accent.copy(alpha = 0.35f)
                    )
                )
            }

            // PREVIEW kamera langsung (sebelum REC): sama dengan panel atas di hasil video.
            CameraPreviewCard(
                active = on && !locked && KendangCamState.hasCameraPermission(context),
                locked = locked,
                front = front,
                rot = KendangCamState.rot,
                mirror = KendangCamState.mirror
            )

            // Pratinjau tata letak + pilihan kamera.
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                LayoutPreview(on = on, cameraOnTop = KendangCamState.camTop, modifier = Modifier.width(104.dp))
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .alpha(if (on) 1f else 0.5f)
                ) {
                    Text("Kamera", color = TextDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    CamChoice("BELAKANG", Icons.Filled.CameraRear, selected = !front, enabled = !locked) {
                        KendangCamState.setFront(context, false)
                    }
                    CamChoice("DEPAN", Icons.Filled.CameraFront, selected = front, enabled = !locked) {
                        KendangCamState.setFront(context, true)
                    }
                }
            }

            // Posisi kamera di video hasil (atas / bawah layar kendang).
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (on) 1f else 0.5f)
            ) {
                Text("Posisi kamera di video", color = TextDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PositionChoice(
                        label = "ATAS LAYAR", cameraOnTop = true,
                        selected = KendangCamState.camTop, enabled = !locked,
                        modifier = Modifier.weight(1f)
                    ) { KendangCamState.setCamTop(context, true) }
                    PositionChoice(
                        label = "BAWAH LAYAR", cameraOnTop = false,
                        selected = !KendangCamState.camTop, enabled = !locked,
                        modifier = Modifier.weight(1f)
                    ) { KendangCamState.setCamTop(context, false) }
                }
            }

            // Penyesuaian gambar kamera.
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CtrlPanelColor, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .alpha(if (on) 1f else 0.5f)
            ) {
                Text(
                    "Penyesuaian gambar kamera ${if (front) "depan" else "belakang"}",
                    color = PadTextColor, fontWeight = FontWeight.SemiBold, fontSize = 13.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    AdjButton("PUTAR ${KendangCamState.rot}°", active = KendangCamState.rot != 0, enabled = !locked) {
                        KendangCamState.cycleRot(context)
                    }
                    AdjButton(
                        if (KendangCamState.mirror) "CERMIN: ON" else "CERMIN: OFF",
                        active = KendangCamState.mirror, enabled = !locked
                    ) { KendangCamState.toggleMirror(context) }
                }
                Text(
                    "Biarkan default. Ubah hanya kalau gambar kamera di hasil video miring, terbalik, atau tertukar kiri-kanan.",
                    color = TextDim, fontSize = 11.sp, lineHeight = 15.sp
                )
            }

            if (locked) {
                Text(
                    "Sedang merekam. Pengaturan dikunci sampai rekaman selesai.",
                    color = accent, fontSize = 11.sp, lineHeight = 15.sp
                )
            } else {
                Text(
                    "• Nyalakan lalu tekan REC LAYAR seperti biasa. Hasil akhir langsung jadi: kamera dan rekaman layar main kendang bertumpuk, posisinya sesuai pilihanmu.\n" +
                        "• Izin kamera diminta sekali saat dinyalakan. Pengaturan berlaku di rekaman berikutnya.",
                    color = TextDim, fontSize = 11.sp, lineHeight = 16.sp
                )
            }
        }
    }
}

/** Gambaran hasil video: panel kamera di atas, panel layar kendang (pad) di bawah. */
@Composable
private fun LayoutPreview(on: Boolean, cameraOnTop: Boolean = true, modifier: Modifier = Modifier) {
    val accent = ThemeState.accentColor
    val cameraPanel: @Composable ColumnScope.() -> Unit = {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(7.dp))
                .background(accent.copy(alpha = 0.18f))
                .border(BorderStroke(1.dp, accent.copy(alpha = 0.7f)), RoundedCornerShape(7.dp))
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.Videocam, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                Text("KAMERA", color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    val screenPanel: @Composable ColumnScope.() -> Unit = {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(7.dp))
                .background(CtrlPanelColor)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(2) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        repeat(3) {
                            Box(
                                Modifier
                                    .size(11.dp)
                                    .clip(CircleShape)
                                    .background(PadTextColor.copy(alpha = 0.55f))
                            )
                        }
                    }
                }
                Text("LAYAR", color = TextDim, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    Column(
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .height(112.dp)
            .alpha(if (on) 1f else 0.45f)
            .clip(RoundedCornerShape(10.dp))
            .border(BorderStroke(1.dp, PadLineColor), RoundedCornerShape(10.dp))
            .background(PadLineColor)
            .padding(3.dp)
    ) {
        if (cameraOnTop) {
            cameraPanel()
            screenPanel()
        } else {
            screenPanel()
            cameraPanel()
        }
    }
}

/** Pilihan posisi kamera: tombol dengan gambar mini (dua panel, panel kamera disorot aksen di posisinya). */
@Composable
private fun PositionChoice(
    label: String, cameraOnTop: Boolean, selected: Boolean, enabled: Boolean,
    modifier: Modifier = Modifier, onClick: () -> Unit
) {
    val accent = ThemeState.accentColor
    val fg = if (selected) ThemeState.accentTextColor else PadTextColor
    val camBox: @Composable () -> Unit = {
        Box(
            Modifier
                .width(34.dp)
                .height(9.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (selected) ThemeState.accentTextColor else accent)
        )
    }
    val screenBox: @Composable () -> Unit = {
        Box(
            Modifier
                .width(34.dp)
                .height(9.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(fg.copy(alpha = 0.35f))
        )
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accent else CtrlPanelColor)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (cameraOnTop) { camBox(); screenBox() } else { screenBox(); camBox() }
        }
        Spacer(Modifier.width(8.dp))
        Text(label, color = fg, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun CamChoice(label: String, icon: ImageVector, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val accent = ThemeState.accentColor
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accent else CtrlPanelColor)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp)
    ) {
        Icon(
            icon, contentDescription = null,
            tint = if (selected) ThemeState.accentTextColor else PadTextColor,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            label,
            color = if (selected) ThemeState.accentTextColor else PadTextColor,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            maxLines = 1,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun RowScope.AdjButton(label: String, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (active) ThemeState.accentColor else PanelColor,
            contentColor = if (active) ThemeState.accentTextColor else PadTextColor
        ),
        modifier = Modifier
            .weight(1f)
            .height(34.dp)
    ) { Text(label, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 1) }
}


// ---------------------------------------------------------------------------------------------
// PREVIEW KAMERA (v1.20): CameraFeed + CamComposer(previewOnly) -> TextureView. Memakai jalur gambar yang SAMA dengan
// rekaman (rotasi, cermin, potong tengah), jadi yang terlihat di sini = panel atas hasil video.
// Mati otomatis saat dialog ditutup, app di-pause, atau REC dimulai (kamera hanya boleh dibuka satu pemakai).
// ---------------------------------------------------------------------------------------------

private fun Context.findComponentActivity(): ComponentActivity? {
    var c: Context = this
    while (c !is ComponentActivity && c is ContextWrapper) c = c.baseContext
    return c as? ComponentActivity
}

/** Satu sesi preview. Semua kerja berat di satu thread antrean supaya thread UI tidak menunggu kamera/GL. */
private class PreviewSession {
    private val exec: ExecutorService = Executors.newSingleThreadExecutor()
    private var composer: CamComposer? = null
    private var feed: CameraFeed? = null
    private var surface: Surface? = null

    fun start(
        context: Context, target: Surface, w: Int, h: Int,
        front: Boolean, rot: Int, mirror: Boolean, displayRotation: Int,
        onNotice: (String) -> Unit
    ) {
        surface = target
        val appContext = context.applicationContext
        runCatching {
            exec.execute {
                try {
                    val f = CameraFeed(appContext, front)
                    val info = f.pick()
                    if (info == null) {
                        onNotice("Kamera tidak ditemukan")
                        return@execute
                    }
                    if (info.fellBack) {
                        onNotice(if (front) "Kamera depan tidak ada, memakai kamera belakang" else "Kamera belakang tidak ada, memakai kamera depan")
                    }
                    val c = CamComposer(target, w, h, info, displayRotation, rot, mirror, previewOnly = true)
                    if (!c.start()) {
                        c.stop()
                        onNotice("Preview gagal disiapkan")
                        return@execute
                    }
                    f.onWarning = { msg -> onNotice(msg) }
                    composer = c
                    feed = f
                    f.open(info, c.cameraSurface ?: return@execute)
                } catch (t: Throwable) {
                    onNotice("Preview gagal: ${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }

    fun stop() {
        runCatching {
            exec.execute {
                runCatching { feed?.stop() }
                feed = null
                runCatching { composer?.stop() }
                composer = null
                runCatching { surface?.release() }
                surface = null
            }
            exec.shutdown()
        }
    }
}

@Composable
private fun CameraPreviewCard(active: Boolean, locked: Boolean, front: Boolean, rot: Int, mirror: Boolean) {
    val context = LocalContext.current
    val accent = ThemeState.accentColor
    val dm = context.resources.displayMetrics
    // Rasio panel kamera di hasil video = rasio layar (panel layar dijaga utuh, panel kamera dibuat sama besar).
    val aspect = (maxOf(dm.widthPixels, dm.heightPixels).toFloat() / minOf(dm.widthPixels, dm.heightPixels).toFloat())
        .coerceIn(1.2f, 2.6f)
    var notice by remember { mutableStateOf<String?>(null) }

    // App di-pause (mis. ke layar kunci) -> matikan preview, lanjut lagi saat kembali.
    var resumed by remember { mutableStateOf(true) }
    DisposableEffect(context) {
        val lifecycle = context.findComponentActivity()?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) resumed = false
            if (event == Lifecycle.Event.ON_RESUME) resumed = true
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(10.dp))
            .background(PadLineColor)
            .border(BorderStroke(1.dp, if (active) accent.copy(alpha = 0.7f) else PadLineColor), RoundedCornerShape(10.dp))
    ) {
        if (active && resumed) {
            // key(): ganti kamera / putar / cermin -> tampilan dibuat ulang dengan pengaturan baru.
            key(front, rot, mirror) {
                val pw = 480
                val ph = (pw / aspect).toInt().let { it - it % 2 }.coerceAtLeast(2)
                val rotation = remember { KendangCamState.displayRotationDegrees(context) }
                val session = remember { PreviewSession() }
                DisposableEffect(Unit) { onDispose { session.stop() } }
                AndroidView(
                    modifier = Modifier.matchParentSize(),
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                                    notice = null
                                    st.setDefaultBufferSize(pw, ph)
                                    session.start(ctx, Surface(st), pw, ph, front, rot, mirror, rotation) { msg ->
                                        post { notice = msg }
                                    }
                                }

                                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}

                                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                    session.stop()
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                            }
                        }
                    }
                )
            }
            Text(
                "PREVIEW",
                color = ThemeState.accentTextColor,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .background(accent, RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
            notice?.let {
                Text(
                    it,
                    color = PadTextColor,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(6.dp)
                        .background(CtrlPanelColor.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Filled.Videocam, contentDescription = null, tint = TextDim, modifier = Modifier.size(24.dp))
                Text(
                    when {
                        locked -> "Preview mati saat merekam"
                        !KendangCamState.enabled -> "Nyalakan Kendang Cam untuk melihat preview kamera"
                        else -> "Preview berhenti sementara"
                    },
                    color = TextDim, fontSize = 11.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            }
        }
    }
}
