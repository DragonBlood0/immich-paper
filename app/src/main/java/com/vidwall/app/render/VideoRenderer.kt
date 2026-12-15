package com.vidwall.app.render

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.vidwall.app.model.Placement
import com.vidwall.app.model.VideoItem
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Draws decoded video frames onto a window surface with OpenGL ES, so that the
 * video can be stretched, letterboxed, cropped, panned and zoomed freely.
 *
 * The decoder [Surface] handed to [onDecoderSurface] stays valid for the life of
 * the renderer, even while the window surface comes and goes.
 */
class VideoRenderer(private val onDecoderSurface: (Surface) -> Unit) : SurfaceTexture.OnFrameAvailableListener {

    private val thread = HandlerThread("VideoGL").also { it.start() }
    private val gl = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var released = false

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var windowRef: Surface? = null
    private var sw = 0
    private var sh = 0

    private var program = 0
    private var aPos = 0
    private var aTex = 0
    private var uTexM = 0
    private var texId = 0
    private var st: SurfaceTexture? = null
    private var decoder: Surface? = null
    private val texMatrix = FloatArray(16)
    private var hasFrame = false

    // Still image mode: a plain 2D texture instead of the video's external texture.
    private var imageProgram = 0
    private var imgPos = 0
    private var imgTex = 0
    private var imgTexM = 0
    private var imageTexId = 0
    private var imageMode = false
    /** Bitmap rows run top-down: flip t so the image is upright with our quad's texture coords. */
    private val flipY = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)

    // Layout currently used, and layout waiting for the first frame of a new video.
    private var videoW = 0
    private var videoH = 0
    private var placement = Placement()
    private var pending: Triple<Int, Int, Placement>? = null

    private val verts = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    init {
        gl.post { runCatching { setup() }.onFailure { Log.e(TAG, "GL setup failed", it) } }
    }

    // ---- public API (any thread) -------------------------------------------------

    fun attachWindow(surface: Surface, w: Int, h: Int) {
        gl.post { attachOnGl(surface, w, h) }
    }

    private fun attachOnGl(surface: Surface, w: Int, h: Int) {
        if (context == EGL14.EGL_NO_CONTEXT) return
        if (windowRef !== surface || window == EGL14.EGL_NO_SURFACE) {
            destroyWindow()
            val s = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            if (s != null && s != EGL14.EGL_NO_SURFACE) {
                window = s
                windowRef = surface
            } else {
                Log.e(TAG, "eglCreateWindowSurface failed: ${EGL14.eglGetError()}")
            }
        }
        sw = w
        sh = h
        draw()
    }

    /** Must be called from SurfaceHolder.Callback.surfaceDestroyed: waits until GL lets go of the surface. */
    fun detachWindowBlocking() {
        val latch = CountDownLatch(1)
        if (!gl.post { destroyWindow(); latch.countDown() }) return
        latch.await(2, TimeUnit.SECONDS)
    }

    /**
     * Set the video geometry. With [newVideo] the change waits for the first frame of the
     * new video, so the old frame is never shown with the wrong layout.
     */
    fun setVideo(v: VideoItem, newVideo: Boolean) {
        val w = v.width
        val h = v.height
        val p = v.placement.copy()
        gl.post {
            if (newVideo && hasFrame) {
                pending = Triple(w, h, p)
            } else {
                pending = null
                videoW = w; videoH = h; placement = p
                draw()
            }
        }
    }

    fun setPlacement(p: Placement) {
        val copy = p.copy()
        gl.post {
            val pd = pending
            if (pd != null) {
                pending = Triple(pd.first, pd.second, copy)
            } else {
                placement = copy
                draw()
            }
        }
    }

    fun setVideoSize(w: Int, h: Int) {
        gl.post {
            val pd = pending
            if (pd != null) {
                pending = Triple(w, h, pd.third)
            } else {
                videoW = w; videoH = h
                draw()
            }
        }
    }

    /** Draw the current frame or image again (e.g. after rotation or when the wallpaper becomes visible). */
    fun redraw() {
        gl.post { draw() }
    }

    /**
     * A small copy (long side [maxSide]) of exactly what the wallpaper shows now: placement, rotation and
     * mirror included. Used for the widgets' blurred background. [cb] runs on the main thread (null if
     * nothing is shown yet).
     */
    fun snapshot(maxSide: Int, cb: (Bitmap?) -> Unit) {
        gl.post {
            val bmp = runCatching { readSmall(maxSide) }.onFailure { Log.w(TAG, "snapshot failed", it) }.getOrNull()
            main.post { cb(bmp) }
        }
    }

    fun clear() {
        gl.post { hasFrame = false; imageMode = false; pending = null; draw() }
    }

    /**
     * Show a still image (instead of video frames) with the given geometry. The bitmap is uploaded
     * on the GL thread, so the caller must not recycle it. The next video frame switches back to video.
     */
    fun showImage(bmp: Bitmap, w: Int, h: Int, p: Placement) {
        val pl = p.copy()
        gl.post {
            if (context == EGL14.EGL_NO_CONTEXT || released) return@post
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
            if (imageTexId == 0) {
                val t = IntArray(1)
                GLES20.glGenTextures(1, t, 0)
                imageTexId = t[0]
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            runCatching { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0) }
                .onFailure { Log.e(TAG, "image upload failed", it); return@post }
            imageMode = true
            hasFrame = true
            pending = null
            videoW = w; videoH = h; placement = pl
            draw()
        }
    }

    fun release() {
        if (released) return
        released = true
        gl.post {
            runCatching {
                destroyWindow()
                decoder?.release()
                st?.release()
                if (context != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
                    if (program != 0) GLES20.glDeleteProgram(program)
                    if (texId != 0) GLES20.glDeleteTextures(1, intArrayOf(texId), 0)
                    if (imageProgram != 0) GLES20.glDeleteProgram(imageProgram)
                    if (imageTexId != 0) GLES20.glDeleteTextures(1, intArrayOf(imageTexId), 0)
                    if (fbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
                    if (fboTex != 0) GLES20.glDeleteTextures(1, intArrayOf(fboTex), 0)
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
                    EGL14.eglDestroyContext(display, context)
                }
            }
            context = EGL14.EGL_NO_CONTEXT
            thread.quitSafely()
        }
    }

    // ---- GL thread ----------------------------------------------------------------

    private fun setup() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        check(EGL14.eglInitialize(display, ver, 0, ver, 1)) { "eglInitialize" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) { "eglChooseConfig" }
        config = configs[0]
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        pbuffer = EGL14.eglCreatePbufferSurface(
            display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)

        program = buildProgram(external = true)
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aTex = GLES20.glGetAttribLocation(program, "aTex")
        uTexM = GLES20.glGetUniformLocation(program, "uTexM")
        imageProgram = buildProgram(external = false)
        imgPos = GLES20.glGetAttribLocation(imageProgram, "aPos")
        imgTex = GLES20.glGetAttribLocation(imageProgram, "aTex")
        imgTexM = GLES20.glGetUniformLocation(imageProgram, "uTexM")

        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        texId = t[0]
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, texId)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val surfaceTexture = SurfaceTexture(texId)
        surfaceTexture.setOnFrameAvailableListener(this, gl)
        st = surfaceTexture
        val d = Surface(surfaceTexture)
        decoder = d
        main.post { if (!released) onDecoderSurface(d) }
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture) {
        if (context == EGL14.EGL_NO_CONTEXT || released) return
        val target = if (window != EGL14.EGL_NO_SURFACE) window else pbuffer
        EGL14.eglMakeCurrent(display, target, target, context)
        runCatching {
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(texMatrix)
            hasFrame = true
            imageMode = false
        }
        pending?.let {
            videoW = it.first; videoH = it.second; placement = it.third
            pending = null
        }
        draw()
    }

    private fun draw() {
        if (window == EGL14.EGL_NO_SURFACE || context == EGL14.EGL_NO_CONTEXT || sw <= 0 || sh <= 0) return
        if (!EGL14.eglMakeCurrent(display, window, window, context)) return
        GLES20.glViewport(0, 0, sw, sh)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (hasFrame) drawQuad()
        EGL14.eglSwapBuffers(display, window)
    }

    // Offscreen target for snapshot().
    private var fbo = 0
    private var fboTex = 0
    private var fboW = 0
    private var fboH = 0

    private fun readSmall(maxSide: Int): Bitmap? {
        if (context == EGL14.EGL_NO_CONTEXT || released || !hasFrame || sw <= 0 || sh <= 0) return null
        val k = maxSide.toFloat() / maxOf(sw, sh)
        val w = (sw * k).toInt().coerceAtLeast(1)
        val h = (sh * k).toInt().coerceAtLeast(1)
        val target = if (window != EGL14.EGL_NO_SURFACE) window else pbuffer
        if (!EGL14.eglMakeCurrent(display, target, target, context)) return null
        if (fbo == 0 || fboW != w || fboH != h) {
            if (fbo != 0) {
                GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
                GLES20.glDeleteTextures(1, intArrayOf(fboTex), 0)
            }
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            fboTex = t[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glGenFramebuffers(1, t, 0)
            fbo = t[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTex, 0)
            fboW = w; fboH = h
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        try {
            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            drawQuad()
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            buf.rewind()
            val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            raw.copyPixelsFromBuffer(buf)
            // GL rows run bottom-up.
            val flip = android.graphics.Matrix().apply { preScale(1f, -1f) }
            return Bitmap.createBitmap(raw, 0, 0, w, h, flip, false).also { if (it !== raw) raw.recycle() }
        } finally {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }
    }

    /** The current frame / image as a quad (NDC, so it fits any viewport). */
    private fun drawQuad() {
        run {
            // Mode, position, rotation and mirror (same maths as the editor preview).
            val g = Layout.geometry(placement, videoW, videoH, sw, sh)
            verts.clear()
            for (i in 0 until 4) {
                verts.put(g.x[i] / sw * 2 - 1).put(1 - g.y[i] / sh * 2).put(g.u[i]).put(g.v[i])
            }
            val img = imageMode
            val prog = if (img) imageProgram else program
            val pos = if (img) imgPos else aPos
            val tex = if (img) imgTex else aTex
            GLES20.glUseProgram(prog)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            if (img) GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexId)
            else GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            verts.position(0)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, verts)
            GLES20.glEnableVertexAttribArray(pos)
            verts.position(2)
            GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 16, verts)
            GLES20.glEnableVertexAttribArray(tex)
            GLES20.glUniformMatrix4fv(if (img) imgTexM else uTexM, 1, false, if (img) flipY else texMatrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
    }

    private fun destroyWindow() {
        if (window != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
            EGL14.eglDestroySurface(display, window)
        }
        window = EGL14.EGL_NO_SURFACE
        windowRef = null
    }

    private fun buildProgram(external: Boolean): Int {
        val vs = compile(GLES20.GL_VERTEX_SHADER, """
            attribute vec4 aPos;
            attribute vec4 aTex;
            uniform mat4 uTexM;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vTex = (uTexM * aTex).xy;
            }
        """.trimIndent())
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, if (external) """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES sTex;
            varying vec2 vTex;
            void main() {
                gl_FragColor = texture2D(sTex, vTex);
            }
        """.trimIndent() else """
            precision mediump float;
            uniform sampler2D sTex;
            varying vec2 vTex;
            void main() {
                gl_FragColor = texture2D(sTex, vTex);
            }
        """.trimIndent())
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) Log.e(TAG, "link: " + GLES20.glGetProgramInfoLog(p))
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) Log.e(TAG, "shader: " + GLES20.glGetShaderInfoLog(s))
        return s
    }

    companion object { private const val TAG = "VideoRenderer" }
}
