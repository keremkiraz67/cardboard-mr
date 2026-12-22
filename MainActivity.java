package com.cardboard.mrnative;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.SurfaceTexture;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.MediaPlayer;
import android.net.Uri;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public class MainActivity extends AppCompatActivity implements SensorEventListener {

    private static final int REQ_CAMERA = 101;
    private static final int REQ_PICK_VIDEO = 102;

    private GLSurfaceView glView;
    private CardboardRenderer renderer;
    private SensorManager sensorManager;
    private Sensor rotationSensor;

    private final float[] rotMatrix = new float[9];
    private final float[] orientation = new float[3];
    private boolean hasBase = false;
    private float baseYaw = 0f, basePitch = 0f;
    private volatile float yawOffset = 0f, pitchOffset = 0f;

    private SurfaceTexture cameraTexture, videoTexture;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private HandlerThread camThread;
    private Handler camHandler;
    private MediaPlayer mediaPlayer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Herhangi bir hata olursa uygulamadan atmak yerine ekranda göster
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> showCrashScreen(e));

        try {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

            sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
            if (sensorManager != null) {
                rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
                if (rotationSensor == null) {
                    rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
                }
            }

            FrameLayout root = new FrameLayout(this);
            root.setBackgroundColor(Color.BLACK);

            glView = new GLSurfaceView(this);
            glView.setEGLContextClientVersion(2);
            renderer = new CardboardRenderer();
            glView.setRenderer(renderer);
            glView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);

            CardboardOverlay overlay = new CardboardOverlay(this);

            root.addView(glView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            root.addView(overlay, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            setContentView(root);
            hideSystemUI();

            Toast.makeText(this, "Alt ortadaki dişliye dokunup video seç!", Toast.LENGTH_LONG).show();
        } catch (Throwable e) {
            showCrashScreen(e);
        }
    }

    private void showCrashScreen(Throwable e) {
        runOnUiThread(() -> {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                ScrollView scroll = new ScrollView(this);
                scroll.setBackgroundColor(Color.rgb(20, 0, 0));
                TextView tv = new TextView(this);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(12f);
                tv.setPadding(32, 32, 32, 32);
                tv.setGravity(Gravity.START);
                tv.setText("HATA DETAYI (Bunu kopyalayıp at):\n\n" + sw.toString());
                scroll.addView(tv);
                setContentView(scroll);
            } catch (Throwable ignored) {}
        });
    }

    private boolean hasCameraPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void openRearCamera() {
        if (!hasCameraPermission() || cameraTexture == null) return;
        try {
            if (camThread == null) {
                camThread = new HandlerThread("CardboardCam");
                camThread.start();
                camHandler = new Handler(camThread.getLooper());
            }
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            if (cm == null) return;
            String[] ids = cm.getCameraIdList();
            if (ids == null || ids.length == 0) return;

            cm.openCamera(ids[0], new CameraDevice.StateCallback() {
                @Override
                public void onOpened(@NonNull CameraDevice camera) {
                    cameraDevice = camera;
                    startPreview();
                }
                @Override public void onDisconnected(@NonNull CameraDevice c) { c.close(); cameraDevice = null; }
                @Override public void onError(@NonNull CameraDevice c, int e) { c.close(); cameraDevice = null; }
            }, camHandler);
        } catch (Throwable e) {
            runOnUiThread(() -> Toast.makeText(this, "Kamera açılamadı: " + e.getMessage(), Toast.LENGTH_SHORT).show());
        }
    }

    private void startPreview() {
        if (cameraDevice == null || cameraTexture == null) return;
        try {
            cameraTexture.setDefaultBufferSize(1280, 720);
            Surface s = new Surface(cameraTexture);
            CaptureRequest.Builder req = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            req.addTarget(s);
            req.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            cameraDevice.createCaptureSession(Collections.singletonList(s), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(@NonNull CameraCaptureSession session) {
                    captureSession = session;
                    try { session.setRepeatingRequest(req.build(), null, camHandler); }
                    catch (Throwable ignored) {}
                }
                @Override public void onConfigureFailed(@NonNull CameraCaptureSession session) {}
            }, camHandler);
        } catch (Throwable ignored) {}
    }

    private void playVideoUri(Uri uri) {
        if (videoTexture == null) return;
        releasePlayer();
        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setSurface(new Surface(videoTexture));
            mediaPlayer.setDataSource(this, uri);
            mediaPlayer.setLooping(true);
            mediaPlayer.setOnPreparedListener(mp -> {
                renderer.videoReady = true;
                mp.start();
                Toast.makeText(this, "Video oynatılıyor (Tek ses, senkron çift göz)", Toast.LENGTH_SHORT).show();
            });
            mediaPlayer.prepareAsync();
        } catch (Throwable e) {
            Toast.makeText(this, "Video açılamadı: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showMenu() {
        String[] items = {
                "Telefondan Video Seç (MP4/MKV)",
                "Direkt Video URL Gir (.mp4 / .m3u8)",
                "Kafa Takibini Ortala",
                "Tavan Modu Aç / Kapat",
                "Çıkış"
        };
        new AlertDialog.Builder(this)
                .setTitle("Cardboard MR Native")
                .setItems(items, (d, i) -> {
                    if (i == 0) pickVideo();
                    else if (i == 1) promptUrl();
                    else if (i == 2) { hasBase = false; yawOffset = 0f; pitchOffset = 0f; }
                    else if (i == 3) {
                        renderer.ceilingPitch = renderer.ceilingPitch == 0f ? 0.55f : 0f;
                        hasBase = false;
                    } else if (i == 4) finish();
                }).show();
    }

    private void pickVideo() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("video/*");
        startActivityForResult(i, REQ_PICK_VIDEO);
    }

    private void promptUrl() {
        EditText et = new EditText(this);
        et.setHint("https://.../video.mp4 veya .m3u8");
        new AlertDialog.Builder(this)
                .setTitle("Video Stream URL")
                .setView(et)
                .setPositiveButton("Oynat", (d, w) -> {
                    String u = et.getText().toString().trim();
                    if (!u.isEmpty()) playVideoUri(Uri.parse(u));
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private void showCalibration() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 24, 48, 12);

        addSlider(box, "Barrel Kavis (K1)", (int) (renderer.k1 * 100), 60, v -> renderer.k1 = v / 100f);
        addSlider(box, "Göz Aralığı (IPD)", (int) (renderer.ipdOffset * 500), 60, v -> renderer.ipdOffset = v / 500f);
        addSlider(box, "Ekran Boyutu", (int) (renderer.screenScale * 100), 100, v -> renderer.screenScale = Math.max(0.35f, v / 100f));
        addSlider(box, "Vignette", (int) (renderer.vignette * 100), 85, v -> renderer.vignette = v / 100f);

        new AlertDialog.Builder(this)
                .setTitle("Cardboard Kalibrasyon")
                .setView(box)
                .setNeutralButton("Video Seç", (d, w) -> pickVideo())
                .setNegativeButton("Passthrough", (d, w) -> renderer.passthrough = !renderer.passthrough)
                .setPositiveButton("Tamam", (d, w) -> hideSystemUI())
                .show();
    }

    private interface IntCb { void onVal(int v); }

    private void addSlider(LinearLayout p, String title, int val, int max, IntCb cb) {
        TextView tv = new TextView(this);
        tv.setText(title + ": " + val);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max);
        sb.setProgress(Math.min(max, Math.max(0, val)));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int pr, boolean f) {
                tv.setText(title + ": " + pr);
                cb.onVal(pr);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        p.addView(tv);
        p.addView(sb);
    }

    @Override
    protected void onActivityResult(int req, int res, @Nullable Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK_VIDEO && res == RESULT_OK && data != null && data.getData() != null) {
            playVideoUri(data.getData());
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, @NonNull String[] perms, @NonNull int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_CAMERA && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
            openRearCamera();
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        try {
            if (event == null || event.values == null) return;
            SensorManager.getRotationMatrixFromVector(rotMatrix, event.values);
            SensorManager.getOrientation(rotMatrix, orientation);
            if (!hasBase) {
                baseYaw = orientation[0];
                basePitch = orientation[1];
                hasBase = true;
                return;
            }
            float dY = orientation[0] - baseYaw;
            while (dY > Math.PI) dY -= (float) (2 * Math.PI);
            while (dY < -Math.PI) dY += (float) (2 * Math.PI);
            float dP = orientation[1] - basePitch;
            yawOffset = yawOffset * 0.82f + dY * 0.18f;
            pitchOffset = pitchOffset * 0.82f + dP * 0.18f;
        } catch (Throwable ignored) {}
    }

    @Override public void onAccuracyChanged(Sensor s, int a) {}

    private void releasePlayer() {
        if (mediaPlayer != null) {
            try { mediaPlayer.stop(); } catch (Throwable ignored) {}
            try { mediaPlayer.release(); } catch (Throwable ignored) {}
            mediaPlayer = null;
        }
        if (renderer != null) renderer.videoReady = false;
    }

    private void releaseCamera() {
        try { if (captureSession != null) captureSession.close(); } catch (Throwable ignored) {}
        captureSession = null;
        try { if (cameraDevice != null) cameraDevice.close(); } catch (Throwable ignored) {}
        cameraDevice = null;
        try { if (camThread != null) camThread.quitSafely(); } catch (Throwable ignored) {}
        camThread = null;
        camHandler = null;
    }

    private void hideSystemUI() {
        try {
            View decor = getWindow().getDecorView();
            if (decor != null) {
                decor.setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                );
            }
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUI();
        if (glView != null) glView.onResume();
        if (sensorManager != null && rotationSensor != null) {
            hasBase = false;
            try { sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME); }
            catch (Throwable ignored) {}
        }
    }

    @Override
    protected void onPause() {
        if (sensorManager != null) {
            try { sensorManager.unregisterListener(this); } catch (Throwable ignored) {}
        }
        if (glView != null) glView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        releasePlayer();
        releaseCamera();
        super.onDestroy();
    }

    // ========= NATIVE OPENGL ES 2.0 ÇİFT GÖZ + BARREL SHADER =========
    private class CardboardRenderer implements GLSurfaceView.Renderer {
        private final String VS =
                "attribute vec4 aPos; attribute vec2 aTex; varying vec2 vTex;" +
                "uniform mat4 uMVP; uniform mat4 uTexMatrix;" +
                "void main(){ gl_Position = uMVP * aPos; vTex = (uTexMatrix * vec4(aTex,0.0,1.0)).xy; }";

        private final String FS_BG =
                "#extension GL_OES_EGL_image_external : require\n" +
                "precision mediump float; varying vec2 vTex; uniform samplerExternalOES sTex;" +
                "uniform float uK1; uniform float uVig;" +
                "void main(){ vec2 c=vTex*2.0-1.0; float r2=dot(c,c);" +
                "vec2 uv=(c*(1.0+uK1*r2+0.10*r2*r2))*0.5+0.5;" +
                "if(uv.x<0.0||uv.x>1.0||uv.y<0.0||uv.y>1.0){gl_FragColor=vec4(0.0,0.0,0.0,1.0);return;}" +
                "vec4 col=texture2D(sTex,uv); float v=smoothstep(1.25,1.25-uVig,sqrt(r2));" +
                "gl_FragColor=vec4(col.rgb*v,1.0); }";

        private final String FS_VID =
                "#extension GL_OES_EGL_image_external : require\n" +
                "precision mediump float; varying vec2 vTex; uniform samplerExternalOES sTex;" +
                "void main(){ gl_FragColor=texture2D(sTex,vTex); }";

        private final float[] POS = {-1,-1,0, 1,-1,0, -1,1,0, 1,1,0};
        private final float[] TEX = {0,0, 1,0, 0,1, 1,1};
        private final FloatBuffer pb, tb;
        private final float[] camM = new float[16], vidM = new float[16], mvp = new float[16];

        private int pBg, pVid, tCam, tVid, w = 1, h = 1;
        private volatile boolean camDirty = false, vidDirty = false;
        volatile boolean passthrough = true, videoReady = false;
        volatile float k1 = 0.22f, ipdOffset = 0.03f, screenScale = 0.72f, ceilingPitch = 0f, vignette = 0.45f;

        CardboardRenderer() {
            pb = ByteBuffer.allocateDirect(POS.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            pb.put(POS).position(0);
            tb = ByteBuffer.allocateDirect(TEX.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            tb.put(TEX).position(0);
            Matrix.setIdentityM(camM, 0);
            Matrix.setIdentityM(vidM, 0);
        }

        @Override
        public void onSurfaceCreated(GL10 gl, EGLConfig c) {
            try {
                GLES20.glClearColor(0f, 0f, 0f, 1f);
                pBg = link(VS, FS_BG);
                pVid = link(VS, FS_VID);
                tCam = genTex();
                tVid = genTex();
                cameraTexture = new SurfaceTexture(tCam);
                cameraTexture.setOnFrameAvailableListener(st -> camDirty = true);
                videoTexture = new SurfaceTexture(tVid);
                videoTexture.setOnFrameAvailableListener(st -> vidDirty = true);
                runOnUiThread(() -> {
                    if (hasCameraPermission()) openRearCamera();
                    else ActivityCompat.requestPermissions(MainActivity.this, new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
                });
            } catch (Throwable e) {
                showCrashScreen(e);
            }
        }

        @Override
        public void onSurfaceChanged(GL10 gl, int width, int height) {
            w = Math.max(1, width);
            h = Math.max(1, height);
        }

        @Override
        public void onDrawFrame(GL10 gl) {
            try {
                if (camDirty && cameraTexture != null) {
                    cameraTexture.updateTexImage();
                    cameraTexture.getTransformMatrix(camM);
                    camDirty = false;
                }
                if (vidDirty && videoTexture != null) {
                    videoTexture.updateTexImage();
                    videoTexture.getTransformMatrix(vidM);
                    vidDirty = false;
                }
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                int hw = w / 2;
                drawEye(0, hw, h, -ipdOffset);
                drawEye(hw, hw, h, ipdOffset);
            } catch (Throwable ignored) {}
        }

        private void drawEye(int vx, int vw, int vh, float shift) {
           
