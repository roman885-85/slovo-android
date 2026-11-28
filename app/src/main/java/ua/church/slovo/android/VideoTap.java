package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/// Кадри ролика як картинки — щоб накласти їх на слайд презентації.
///
/// Ролик у слайді PowerPoint — частина слайда, а не окремий шар: він лежить під написами й під ефектами. Тому
/// відео не можна віддати поверхні зали — його кадри треба взяти й намалювати в кадр слайда. MediaPlayer
/// малює на `Surface` з `SurfaceTexture`; тут на власному потоці з невидимим контекстом OpenGL кожен новий
/// кадр перетворюється на картинку потрібного розміру (відеокарта розтягує й перевертає, процесор лише
/// копіює готові байти). Від вікна програми це не залежить: працює й коли екран телефона вимкнено.
final class VideoTap {

    private static final int RING = 3;

    private final int width, height;
    private final HandlerThread thread = new HandlerThread("slovo-video-tap");
    private Handler gl;
    private Surface surface;
    private SurfaceTexture texture;
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface pbuffer = EGL14.EGL_NO_SURFACE;
    private int oes, program, fbo, fboTexture;
    private int aPos, aTex, uMatrix, uTexture;
    private final float[] matrix = new float[16];
    private ByteBuffer pixels;
    private FloatBuffer quad;
    private final Bitmap[] ring = new Bitmap[RING];
    private int next;
    private volatile Bitmap frame;
    private volatile long frames, available;
    private volatile boolean released;
    volatile String problem = "";

    private static final String VERTEX = "attribute vec4 aPos; attribute vec2 aTex; uniform mat4 uMatrix; varying vec2 vTex;"
        + "void main() { gl_Position = aPos; vTex = (uMatrix * vec4(aTex, 0.0, 1.0)).xy; }";
    private static final String FRAGMENT = "#extension GL_OES_EGL_image_external : require\n"
        + "precision mediump float; uniform samplerExternalOES uTexture; varying vec2 vTex;"
        + "void main() { gl_FragColor = texture2D(uTexture, vTex); }";

    /// `width` × `height` — розмір картинок, які віддаватиме (зазвичай розмір ролика, не більший за 960 по довшій стороні).
    VideoTap(int width, int height) {
        this.width = Math.max(2, width & ~1);
        this.height = Math.max(2, height & ~1);
        thread.start();
        gl = new Handler(thread.getLooper());
        CountDownLatch ready = new CountDownLatch(1);
        gl.post(() -> {
            try {
                setup();
            } catch (Throwable e) {
                problem = String.valueOf(e);
                released = true;
            }
            ready.countDown();
        });
        try {
            ready.await(4, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /// Поверхня для MediaPlayer; `null`, коли відеокарта не дала контексту.
    Surface surface() { return released ? null : surface; }

    /// Останній кадр; `null`, поки відео не дало жодного.
    Bitmap frame() { return frame; }

    long frames() { return frames; }

    /// Скільки разів відео сповістило про новий кадр (навіть якщо малювання не вдалось).
    long available() { return available; }

    private void setup() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw new IllegalStateException("EGL не запустився");
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        int[] want = {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE};
        if (!EGL14.eglChooseConfig(display, want, 0, configs, 0, 1, count, 0) || count[0] == 0) throw new IllegalStateException("немає придатної конфігурації EGL");
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, new int[] {0x3098, 2, EGL14.EGL_NONE}, 0);
        pbuffer = EGL14.eglCreatePbufferSurface(display, configs[0], new int[] {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        if (!EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) throw new IllegalStateException("EGL не став поточним");

        int[] ids = new int[2];
        GLES20.glGenTextures(1, ids, 0);
        oes = ids[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        // Цільова картинка: кадр width × height, з якого читаємо байти.
        GLES20.glGenTextures(1, ids, 1);
        fboTexture = ids[1];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexture);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        int[] buffers = new int[1];
        GLES20.glGenFramebuffers(1, buffers, 0);
        fbo = buffers[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTexture, 0);
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("буфер кадру неповний");

        program = link(compile(GLES20.GL_VERTEX_SHADER, VERTEX), compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT));
        aPos = GLES20.glGetAttribLocation(program, "aPos");
        aTex = GLES20.glGetAttribLocation(program, "aTex");
        uMatrix = GLES20.glGetUniformLocation(program, "uMatrix");
        uTexture = GLES20.glGetUniformLocation(program, "uTexture");
        // Рядки читаються знизу: щоб картинка вийшла «догори головою», переворот зроблено вже тут — у координатах.
        float[] data = {
            -1f, -1f, 0f, 1f,
            1f, -1f, 1f, 1f,
            -1f, 1f, 0f, 0f,
            1f, 1f, 1f, 0f};
        quad = ByteBuffer.allocateDirect(data.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(data).position(0);
        pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());

        texture = new SurfaceTexture(oes);
        texture.setDefaultBufferSize(width, height);
        texture.setOnFrameAvailableListener(t -> {
            available++;
            gl.post(this::draw);
        });
        surface = new Surface(texture);
    }

    private static int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("шейдер: " + GLES20.glGetShaderInfoLog(shader));
        return shader;
    }

    private static int link(int vertex, int fragment) {
        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vertex);
        GLES20.glAttachShader(program, fragment);
        GLES20.glLinkProgram(program);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("програма: " + GLES20.glGetProgramInfoLog(program));
        return program;
    }

    /// Новий кадр відео: на текстуру, з неї на буфер потрібного розміру, звідти — у картинку.
    private void draw() {
        if (released) return;
        try {
            texture.updateTexImage();
            texture.getTransformMatrix(matrix);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            GLES20.glViewport(0, 0, width, height);
            GLES20.glUseProgram(program);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes);
            GLES20.glUniform1i(uTexture, 0);
            GLES20.glUniformMatrix4fv(uMatrix, 1, false, matrix, 0);
            quad.position(0);
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
            GLES20.glEnableVertexAttribArray(aPos);
            quad.position(2);
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad);
            GLES20.glEnableVertexAttribArray(aTex);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            pixels.position(0);
            GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
            Bitmap bitmap = ring[next];
            if (bitmap == null) {
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                ring[next] = bitmap;
            }
            next = (next + 1) % RING;
            pixels.position(0);
            bitmap.copyPixelsFromBuffer(pixels);
            frame = bitmap;
            frames++;
        } catch (Throwable e) {
            problem = String.valueOf(e);
        }
    }

    void release() {
        if (released && texture == null) return;
        released = true;
        CountDownLatch done = new CountDownLatch(1);
        gl.post(() -> {
            try {
                if (texture != null) texture.release();
                if (surface != null) surface.release();
                texture = null;
                surface = null;
                if (display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                    if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer);
                    if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
                    // eglTerminate не викликаємо: екран спільний з «програмою» (Program.java), яка теж на ньому працює.
                }
            } catch (Throwable ignored) {
            }
            done.countDown();
        });
        try {
            done.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        thread.quitSafely();
    }
}
