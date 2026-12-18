package com.kendang.realpads

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Penggabung video KENDANG CAM (v1.20), berjalan LIVE saat rekaman (tanpa proses edit setelahnya):
 *
 *     +---------------------+
 *     |  KAMERA (atas)      |   <- frame Camera2, diputar/dipotong supaya tegak & memenuhi panel
 *     +---------------------+
 *     |  LAYAR KENDANG      |   <- VirtualDisplay (MediaProjection), utuh tanpa dipotong
 *     |  (bawah)            |
 *     +---------------------+
 *
 * Dua SurfaceTexture (layar & kamera) digambar ke satu EGL window surface = input surface encoder video.
 * Ukuran keluaran = panelW x (2 * panelH); panelW x panelH = ukuran VirtualDisplay (rasio layar tetap utuh).
 * Digambar tiap ~33 ms (30 fps) di thread GL sendiri, jadi encoder selalu dapat frame walau layar diam.
 * Jalur audio (AacPcmPump) sama sekali tidak disentuh.
 */
class CamComposer(
    private val encoderSurface: Surface,
    private val panelW: Int,
    private val panelH: Int,
    private val cam: CameraFeed.Info,
    private val displayRotation: Int,   // 0/90/180/270 (Display.getRotation * 90)
    private val userRot: Int,           // koreksi manual, kelipatan 90 searah jarum jam
    private val userMirror: Boolean,    // koreksi manual: cermin horizontal
    // True = PRATINJAU di dialog Kendang Cam: hanya panel kamera (ukuran panelW x panelH) ke surface TextureView,
    // tanpa panel layar. Rumus orientasi/potong sama persis dengan rekaman.
    private val previewOnly: Boolean = false,
    // True = panel kamera di ATAS, layar di BAWAH (default). False = kamera di BAWAH, layar di ATAS.
    private val cameraOnTop: Boolean = true
) {
    companion object {
        private const val TAG = "CamComposer"
        private const val FRAME_MS = 33L
        private const val EGL_RECORDABLE = 0x3142 // EGL_RECORDABLE_ANDROID

        private const val VERTEX = """
            attribute vec4 aPos;
            attribute vec2 aTex;
            uniform mat3 uQ2T;
            uniform mat4 uSTM;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vec3 t = uQ2T * vec3(aTex, 1.0);
                vTex = (uSTM * vec4(t.xy, 0.0, 1.0)).xy;
            }
        """
        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTex;
            void main() {
                gl_FragColor = texture2D(sTex, vTex);
            }
        """

        private fun norm90(deg: Int): Int = ((deg % 360) + 360) % 360
    }

    /** Transformasi affine 2D kecil: x' = a*x + c*y + tx ; y' = b*x + d*y + ty. */
    private class Aff(val a: Float, val b: Float, val c: Float, val d: Float, val tx: Float, val ty: Float) {
        // Terapkan this dulu, lalu next.
        fun then(next: Aff) = Aff(
            next.a * a + next.c * b, next.b * a + next.d * b,
            next.a * c + next.c * d, next.b * c + next.d * d,
            next.a * tx + next.c * ty + next.tx, next.b * tx + next.d * ty + next.ty
        )

        fun toMat3(): FloatArray = floatArrayOf(a, b, 0f, c, d, 0f, tx, ty, 1f)

        companion object {
            val IDENTITY = Aff(1f, 0f, 0f, 1f, 0f, 0f)
            fun translate(x: Float, y: Float) = Aff(1f, 0f, 0f, 1f, x, y)
            fun scale(sx: Float, sy: Float) = Aff(sx, 0f, 0f, sy, 0f, 0f)
            fun flipX() = Aff(-1f, 0f, 0f, 1f, 0f, 0f)
            // Putar berlawanan arah jarum jam (sumbu y ke atas), kelipatan 90.
            fun rotCcw(deg: Int): Aff = when (norm90(deg)) {
                90 -> Aff(0f, 1f, -1f, 0f, 0f, 0f)
                180 -> Aff(-1f, 0f, 0f, -1f, 0f, 0f)
                270 -> Aff(0f, -1f, 1f, 0f, 0f, 0f)
                else -> IDENTITY
            }
        }
    }

    @Volatile var screenSurface: Surface? = null
        private set
    @Volatile var cameraSurface: Surface? = null
        private set

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val stopped = AtomicBoolean(false)
    @Volatile private var active = false
    private var nextAt = 0L

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var program = 0
    private var aPosLoc = 0
    private var aTexLoc = 0
    private var uQ2TLoc = 0
    private var uSTMLoc = 0
    private var uTexLoc = 0
    private var screenTex = 0
    private var camTex = 0
    private var screenST: SurfaceTexture? = null
    private var camST: SurfaceTexture? = null

    private val screenDirty = AtomicBoolean(false)
    private val camDirty = AtomicBoolean(false)
    private var screenHasFrame = false
    private var camHasFrame = false
    private val screenMtx = FloatArray(16)
    private val camMtx = FloatArray(16)
    private val screenMap = Aff.IDENTITY.toMat3()
    private var camMap = Aff.IDENTITY.toMat3()

    private val posBuf: FloatBuffer = floatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val texBuf: FloatBuffer = floatBuffer(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))

    private fun floatBuffer(v: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(v)
            position(0)
        }

    // ---------------------------------------------------------------------
    // LIFECYCLE
    // ---------------------------------------------------------------------

    /** Siapkan GL (blocking, maks 4 detik). True = [screenSurface] & [cameraSurface] siap dipakai. */
    fun start(): Boolean {
        val ht = HandlerThread("CamComposer").also { it.start() }
        thread = ht
        val h = Handler(ht.looper)
        handler = h
        val ok = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        h.post {
            val result = try {
                initGl()
                true
            } catch (t: Throwable) {
                Log.e(TAG, "init GL gagal", t)
                releaseGl()
                false
            }
            ok.set(result)
            if (result) {
                active = true
                nextAt = SystemClock.uptimeMillis()
                h.post(tick)
            }
            latch.countDown()
        }
        val done = try {
            latch.await(4, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            false
        }
        return done && ok.get()
    }

    /** Hentikan & lepas semua (blocking). Aman dipanggil berkali-kali. Panggil SEBELUM signalEndOfInputStream. */
    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        active = false
        val h = handler
        val ht = thread
        if (h != null && ht != null && ht.isAlive) {
            val latch = CountDownLatch(1)
            val posted = h.post {
                h.removeCallbacks(tick)
                releaseGl()
                latch.countDown()
            }
            if (posted) {
                try {
                    latch.await(3, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                }
            }
        }
        runCatching { ht?.quitSafely() }
        thread = null
        handler = null
    }

    // ---------------------------------------------------------------------
    // GL SETUP (thread GL)
    // ---------------------------------------------------------------------

    private fun initGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "EGL display tidak ada" }
        val ver = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) { "eglInitialize gagal" }

        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) { "eglChooseConfig gagal" }
        val config = configs[0]!!

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext gagal" }

        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface gagal" }
        check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent gagal" }

        val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT)
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] == GLES20.GL_TRUE) { "link shader gagal: " + GLES20.glGetProgramInfoLog(program) }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        aPosLoc = GLES20.glGetAttribLocation(program, "aPos")
        aTexLoc = GLES20.glGetAttribLocation(program, "aTex")
        uQ2TLoc = GLES20.glGetUniformLocation(program, "uQ2T")
        uSTMLoc = GLES20.glGetUniformLocation(program, "uSTM")
        uTexLoc = GLES20.glGetUniformLocation(program, "sTex")

        screenTex = newExternalTexture()
        camTex = newExternalTexture()
        val h = handler
        val sst = if (previewOnly) null else SurfaceTexture(screenTex).also {
            it.setDefaultBufferSize(panelW, panelH)
            it.setOnFrameAvailableListener({ screenDirty.set(true) }, h)
        }
        val cst = SurfaceTexture(camTex).also {
            it.setDefaultBufferSize(cam.width, cam.height)
            it.setOnFrameAvailableListener({ camDirty.set(true) }, h)
        }
        screenST = sst
        camST = cst
        screenSurface = if (sst != null) Surface(sst) else null
        cameraSurface = Surface(cst)
        Log.i(TAG, "siap: keluaran ${panelW}x${panelH * 2}, kamera ${cam.width}x${cam.height} sensor=${cam.sensorOrientation} front=${cam.front}")
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] == GLES20.GL_TRUE) { "compile shader gagal: " + GLES20.glGetShaderInfoLog(s) }
        return s
    }

    private fun newExternalTexture(): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, t[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private fun releaseGl() {
        active = false
        runCatching { screenSurface?.release() }
        runCatching { cameraSurface?.release() }
        screenSurface = null
        cameraSurface = null
        runCatching { screenST?.setOnFrameAvailableListener(null) }
        runCatching { camST?.setOnFrameAvailableListener(null) }
        runCatching { screenST?.release() }
        runCatching { camST?.release() }
        screenST = null
        camST = null
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                if (program != 0) GLES20.glDeleteProgram(program)
                val tex = intArrayOf(screenTex, camTex)
                GLES20.glDeleteTextures(2, tex, 0)
            }
            program = 0
            runCatching {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            if (eglSurface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
            if (eglContext != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
            runCatching { EGL14.eglTerminate(eglDisplay) }
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    // ---------------------------------------------------------------------
    // RENDER LOOP (thread GL)
    // ---------------------------------------------------------------------

    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            try {
                renderFrame()
            } catch (t: Throwable) {
                Log.w(TAG, "render frame gagal", t)
            }
            val h = handler ?: return
            nextAt += FRAME_MS
            val now = SystemClock.uptimeMillis()
            if (nextAt < now) nextAt = now
            h.postAtTime(this, nextAt)
        }
    }

    private fun renderFrame() {
        if (screenDirty.getAndSet(false)) {
            val st = screenST
            if (st != null) {
                st.updateTexImage()
                st.getTransformMatrix(screenMtx)
                screenHasFrame = true
            }
        }
        if (camDirty.getAndSet(false)) {
            val st = camST
            if (st != null) {
                st.updateTexImage()
                st.getTransformMatrix(camMtx)
                camMap = computeCameraMap(camMtx)
                camHasFrame = true
            }
        }

        GLES20.glViewport(0, 0, panelW, if (previewOnly) panelH else panelH * 2)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // Panel ATAS = kamera, panel BAWAH = layar kendang (viewport GL: y=0 ada di bawah).
        if (previewOnly) {
            if (camHasFrame) drawPanel(0, camMap, camMtx, camTex)
        } else {
            // Viewport GL: y=0 ada di bawah, jadi panel ATAS = y panelH.
            val camY = if (cameraOnTop) panelH else 0
            val screenY = if (cameraOnTop) 0 else panelH
            if (camHasFrame) drawPanel(camY, camMap, camMtx, camTex)
            if (screenHasFrame) drawPanel(screenY, screenMap, screenMtx, screenTex)
        }

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, System.nanoTime())
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun drawPanel(viewportY: Int, q2t: FloatArray, stm: FloatArray, tex: Int) {
        GLES20.glViewport(0, viewportY, panelW, panelH)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glUniform1i(uTexLoc, 0)
        GLES20.glUniformMatrix3fv(uQ2TLoc, 1, false, q2t, 0)
        GLES20.glUniformMatrix4fv(uSTMLoc, 1, false, stm, 0)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, posBuf)
        GLES20.glEnableVertexAttribArray(aTexLoc)
        GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 0, texBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPosLoc)
        GLES20.glDisableVertexAttribArray(aTexLoc)
    }

    // ---------------------------------------------------------------------
    // ORIENTASI KAMERA
    //
    // Matriks SurfaceTexture ([m]) sudah membawa sebagian rotasi/cermin dari sistem kamera. Di sini rotasi yang
    // SUDAH dibawa matriks itu dibaca (phi, mirror), lalu dihitung sisa putaran supaya hasil akhirnya = gambar
    // sensor diputar searah jarum jam sebesar (sensor -/+ rotasi layar), tidak dicermin (hasil video = pandangan
    // asli kamera), ditambah koreksi manual dari dialog. Hasil: pemetaan panel -> koordinat tekstur.
    // ---------------------------------------------------------------------
    private fun computeCameraMap(m: FloatArray): FloatArray {
        val det = m[0] * m[5] - m[4] * m[1]
        val matMirror = det > 0f
        val phiRad = if (!matMirror) Math.atan2((-m[1]).toDouble(), m[0].toDouble())
        else Math.atan2((-m[1]).toDouble(), (-m[0]).toDouble())
        val phi = norm90(Math.round(Math.toDegrees(phiRad) / 90.0).toInt() * 90)

        val sensor = cam.sensorOrientation
        val rTotal = norm90(if (cam.front) sensor + displayRotation else sensor - displayRotation)
        val total = norm90(rTotal + userRot)
        val swap = (total / 90) % 2 == 1
        val wf = (if (swap) cam.height else cam.width).toFloat()
        val hf = (if (swap) cam.width else cam.height).toFloat()

        // Isi panel penuh (potong sisi yang berlebih di tengah).
        val k = maxOf(panelW / wf, panelH / hf)
        val vx = panelW / (k * wf)
        val vy = panelH / (k * hf)

        var chain = Aff.translate(-0.5f, -0.5f).then(Aff.scale(vx, vy))
        if (userMirror) chain = chain.then(Aff.flipX())
        chain = chain.then(Aff.rotCcw(userRot))
        chain = if (!matMirror) {
            chain.then(Aff.rotCcw(norm90(rTotal - phi)))
        } else {
            chain.then(Aff.rotCcw(norm90(rTotal + phi))).then(Aff.flipX())
        }
        return chain.then(Aff.translate(0.5f, 0.5f)).toMat3()
    }
}
