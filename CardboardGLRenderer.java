package com.cardboard.mrnative;

import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Gerçek Native OpenGL ES 2.0 Çift Göz (SBS) + K1/K2 Barrel Distortion Renderer.
 * - TEK kamera dokusu (SurfaceTexture) -> İKİ göze birden çizilir (Passthrough MR).
 * - TEK video dokusu (MediaPlayer -> SurfaceTexture) -> İKİ göze birden çizilir (TEKs es, sıfır yankı!).
 */
public class CardboardGLRenderer implements GLSurfaceView.Renderer {

    public interface OnTexturesReadyListener {
        void onTexturesReady(SurfaceTexture cameraTexture, SurfaceTexture videoTexture);
    }

    private static final String VERTEX_SHADER =
            "attribute vec4 aPos;\n" +
            "attribute vec2 aTex;\n" +
            "varying vec2 vTex;\n" +
            "uniform mat4 uMVP;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "void main() {\n" +
            "  gl_Position = uMVP * aPos;\n" +
            "  vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;\n" +
            "}\n";

    // Gerçek Google Cardboard K1/K2 Barrel Distortion Fragment Shader
    private static final String FRAGMENT_SHADER_OES =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "varying vec2 vTex;\n" +
            "uniform samplerExternalOES sTexture;\n" +
            "uniform float uK1;\n" +
            "uniform float uK2;\n" +
            "uniform float uVignette;\n" +
            "void main() {\n" +
            "  vec2 c = vTex * 2.0 - 1.0;\n" +
            "  float r2 = dot(c, c);\n" +
            "  float dist = 1.0 + uK1 * r2 + uK2 * r2 * r2;\n" +
            "  vec2 uv = (c * dist) * 0.5 + 0.5;\n" +
            "  if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {\n" +
            "    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);\n" +
            "    return;\n" +
            "  }\n" +
            "  vec4 col = texture2D(sTexture, uv);\n" +
            "  float vig = smoothstep(1.25, 1.25 - uVignette, sqrt(r2));\n" +
            "  gl_FragColor = vec4(col.rgb * vig, 1.0);\n" +
            "}\n";

    private static final String FRAGMENT_SHADER_VIDEO =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "varying vec2 vTex;\n" +
            "uniform samplerExternalOES sTexture;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(sTexture, vTex);\n" +
            "}\n";

    private static final float[] QUAD_POS = {
            -1f, -1f, 0f,
             1f, -1f, 0f,
            -1f,  1f, 0f,
             1f,  1f, 0f
    };

    private static final float[] QUAD_TEX = {
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
    };

    private final FloatBuffer posBuffer;
    private final FloatBuffer texBuffer;
    private final float[] camTexMatrix = new float[16];
    private final float[] vidTexMatrix = new float[16];
    private final float[] mvp = new float[16];

    private int progBg = 0;
    private int progVid = 0;
    private int camTexId = 0;
    private int vidTexId = 0;

    private SurfaceTexture camSurfaceTexture;
    private SurfaceTexture vidSurfaceTexture;
    private volatile boolean camFrameAvailable = false;
    private volatile boolean vidFrameAvailable = false;

    private int surfaceWidth = 1;
    private int surfaceHeight = 1;

    private final HeadTracker headTracker;
    private final OnTexturesReadyListener listener;

    // Canlı Cardboard kalibrasyon ayarları
    public volatile boolean passthroughEnabled = true;
    public volatile boolean videoReady = false;
    public volatile float k1 = 0.22f;
    public volatile float k2 = 0.10f;
    public volatile float ipdOffset = 0.03f;
    public volatile float screenScale = 0.72f;
    public volatile float ceilingPitch = 0.0f;
    public volatile float vignetteStrength = 0.45f;

    public CardboardGLRenderer(HeadTracker tracker, OnTexturesReadyListener listener) {
        this.headTracker = tracker;
        this.listener = listener;

        posBuffer = ByteBuffer.allocateDirect(QUAD_POS.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        posBuffer.put(QUAD_POS).position(0);

        texBuffer = ByteBuffer.allocateDirect(QUAD_TEX.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        texBuffer.put(QUAD_TEX).position(0);

        Matrix.setIdentityM(camTexMatrix, 0);
        Matrix.setIdentityM(vidTexMatrix, 0);
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        progBg = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER_OES);
        progVid = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER_VIDEO);

        camTexId = createOESTexture();
        vidTexId = createOESTexture();

        camSurfaceTexture = new SurfaceTexture(camTexId);
        camSurfaceTexture.setOnFrameAvailableListener(st -> camFrameAvailable = true);

        vidSurfaceTexture = new SurfaceTexture(vidTexId);
        vidSurfaceTexture.setOnFrameAvailableListener(st -> vidFrameAvailable = true);

        if (listener != null) {
            listener.onTexturesReady(camSurfaceTexture, vidSurfaceTexture);
        }
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        surfaceWidth = Math.max(1, width);
        surfaceHeight = Math.max(1, height);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        if (camFrameAvailable && camSurfaceTexture != null) {
            camSurfaceTexture.updateTexImage();
            camSurfaceTexture.getTransformMatrix(camTexMatrix);
            camFrameAvailable = false;
        }
        if (vidFrameAvailable && vidSurfaceTexture != null) {
            vidSurfaceTexture.updateTexImage();
            vidSurfaceTexture.getTransformMatrix(vidTexMatrix);
            vidFrameAvailable = false;
        }

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        int halfW = surfaceWidth / 2;

        // SOL GÖZ
        renderEye(0, 0, halfW, surfaceHeight, -ipdOffset);
        // SAĞ GÖZ (Birebir aynı video dokusu, tek ses kaynağı!)
        renderEye(halfW, 0, halfW, surfaceHeight, ipdOffset);
    }

    private void renderEye(int vx, int vy, int vw, int vh, float eyeShift) {
        GLES20.glViewport(vx, vy, vw, vh);

        // 1. Arka Plan: Canlı Kamera Passthrough (K1/K2 Barrel Distortion ile)
        if (passthroughEnabled) {
            GLES20.glUseProgram(progBg);
            Matrix.setIdentityM(mvp, 0);
            Matrix.translateM(mvp, 0, eyeShift * 0.5f, 0f, 0f);
            drawQuadOES(progBg, camTexId, mvp, camTexMatrix, true);
        }

        // 2. Odanın Ortasındaki Sanal Video Ekranı (Tek Texture -> İki Göz)
        if (videoReady) {
            GLES20.glUseProgram(progVid);
            Matrix.setIdentityM(mvp, 0);

            float headX = (float) Math.sin(headTracker.yawOffset) * 0.65f;
            float headY = (float) Math.sin(headTracker.pitchOffset + ceilingPitch) * 0.65f;

            Matrix.translateM(mvp, 0, eyeShift - headX, headY, 0f);
            // 16:9 oranı koru
            float eyeAspect = (float) vw / (float) Math.max(1, vh);
            float sx = screenScale;
            float sy = screenScale * (eyeAspect / (16f / 9f));
            Matrix.scaleM(mvp, 0, sx, sy, 1f);

            drawQuadOES(progVid, vidTexId, mvp, vidTexMatrix, false);
        }
    }

    private void drawQuadOES(int prog, int texId, float[] mvpMat, float[] texMat, boolean useDistortion) {
        int aPos = GLES20.glGetAttribLocation(prog, "aPos");
        int aTex = GLES20.glGetAttribLocation(prog, "aTex");
        int uMVP = GLES20.glGetUniformLocation(prog, "uMVP");
        int uTex = GLES20.glGetUniformLocation(prog, "uTexMatrix");
        int uSamp = GLES20.glGetUniformLocation(prog, "sTexture");

        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, posBuffer);

        GLES20.glEnableVertexAttribArray(aTex);
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texBuffer);

        GLES20.glUniformMatrix4fv(uMVP, 1, false, mvpMat, 0);
        GLES20.glUniformMatrix4fv(uTex, 1, false, texMat, 0);

        if (useDistortion) {
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uK1"), k1);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uK2"), k2);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uVignette"), vignetteStrength);
        }

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glUniform1i(uSamp, 0);

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

        GLES20.glDisableVertexAttribArray(aPos);
        GLES20.glDisableVertexAttribArray(aTex);
    }

    private int createOESTexture() {
        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex[0]);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return tex[0];
    }

    private int buildProgram(String vs, String fs) {
        int v = compileShader(GLES20.GL_VERTEX_SHADER, vs);
        int f = compileShader(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        return p;
    }

    private int compileShader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }
}
