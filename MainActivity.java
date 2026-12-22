package com.cardboard.mrnative;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.MediaPlayer;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.Collections;

public class MainActivity extends AppCompatActivity {

    private static final int REQ_CAMERA = 101;
    private static final int REQ_PICK_VIDEO = 102;

    private GLSurfaceView glView;
    private CardboardGLRenderer renderer;
    private HeadTracker headTracker;
    private CardboardOverlayView overlay;

    private SurfaceTexture cameraTexture;
    private SurfaceTexture videoTexture;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private HandlerThread camThread;
    private Handler camHandler;

    private MediaPlayer mediaPlayer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUI();

        headTracker = new HeadTracker(this);

        FrameLayout root = new FrameLayout(this);
        glView = new GLSurfaceView(this);
        glView.setEGLContextClientVersion(2);

        renderer = new CardboardGLRenderer(headTracker, (camTex, vidTex) -> {
            cameraTexture = camTex;
            videoTexture = vidTex;
            runOnUiThread(() -> {
                if (hasCameraPermission()) openRearCamera();
                else ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            });
        });
        glView.setRenderer(renderer);
        glView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);

        overlay = new CardboardOverlayView(this, new CardboardOverlayView.OverlayListener() {
            @Override
            public void onBackPressed() {
                showControlDialog();
            }

            @Override
            public void onSettingsPressed() {
                showCalibrationDialog();
            }
        });

        root.addView(glView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(overlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        setContentView(root);
        Toast.makeText(this, "Alt ortadaki ⚙ dişlisine dokunarak video seç ve mercek ayarla!", Toast.LENGTH_LONG).show();
    }

    private boolean hasCameraPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void openRearCamera() {
        if (!hasCameraPermission() || cameraTexture == null) return;
        startCamThread();
        CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
        try {
            String camId = cm.getCameraIdList()[0];
            cm.openCamera(camId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(@NonNull CameraDevice camera) {
                    cameraDevice = camera;
                    startCameraPreview();
                }

                @Override
                public void onDisconnected(@NonNull CameraDevice camera) {
                    camera.close();
                    cameraDevice = null;
                }

                @Override
                public void onError(@NonNull CameraDevice camera, int error) {
                    camera.close();
                    cameraDevice = null;
                }
            }, camHandler);
        } catch (CameraAccessException | SecurityException e) {
            Toast.makeText(this, "Kamera açılamadı: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void startCameraPreview() {
        if (cameraDevice == null || cameraTexture == null) return;
        try {
            cameraTexture.setDefaultBufferSize(1280, 720);
            Surface surface = new Surface(cameraTexture);
            CaptureRequest.Builder req = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            req.addTarget(surface);
            req.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);

            cameraDevice.createCaptureSession(Collections.singletonList(surface), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(@NonNull CameraCaptureSession session) {
                    captureSession = session;
                    try {
                        session.setRepeatingRequest(req.build(), null, camHandler);
                    } catch (CameraAccessException ignored) {}
                }

                @Override
                public void onConfigureFailed(@NonNull CameraCaptureSession session) {}
            }, camHandler);
        } catch (CameraAccessException ignored) {}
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
                Toast.makeText(this, "Video oynatılıyor (Tek ses kaynağı, senkron çift göz!)", Toast.LENGTH_SHORT).show();
            });
            mediaPlayer.prepareAsync();
        } catch (Exception e) {
            Toast.makeText(this, "Video açılamadı: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showControlDialog() {
        String[] items = {
                "Telefondan Video Seç (MP4/MKV)",
                "Direkt Video URL Gir (.mp4 / .m3u8)",
                "Kafa Takibini Ortala (Recenter)",
                "Tavan Modu Aç / Kapat",
                "Uygulamadan Çık"
        };
        new AlertDialog.Builder(this)
                .setTitle("Cardboard MR Native")
                .setItems(items, (d, which) -> {
                    if (which == 0) pickLocalVideo();
                    else if (which == 1) promptStreamUrl();
                    else if (which == 2) headTracker.recenter();
                    else if (which == 3) {
                        renderer.ceilingPitch = renderer.ceilingPitch == 0f ? 0.55f : 0f;
                        headTracker.recenter();
                    } else if (which == 4) finish();
                }).show();
    }

    private void pickLocalVideo() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        startActivityForResult(intent, REQ_PICK_VIDEO);
    }

    private void promptStreamUrl() {
        EditText input = new EditText(this);
        input.setHint("https://.../video.mp4 veya .m3u8");
        new AlertDialog.Builder(this)
                .setTitle("Direkt Video Stream URL")
                .setMessage("Native MediaPlayer tek sesle iki göze render için direkt MP4 veya HLS (.m3u8) akışı kullanır.")
                .setView(input)
                .setPositiveButton("Oynat", (d, w) -> {
                    String u = input.getText().toString().trim();
                    if (!u.isEmpty()) playVideoUri(Uri.parse(u));
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private void showCalibrationDialog() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48, 24, 48, 12);

        addSlider(layout, "Barrel Kavis (K1)", (int) (renderer.k1 * 100), 60, p -> renderer.k1 = p / 100f);
        addSlider(layout, "Göz Aralığı (IPD)", (int) (renderer.ipdOffset * 500), 60, p -> renderer.ipdOffset = p / 500f);
        addSlider(layout, "Ekran Boyutu", (int) (renderer.screenScale * 100), 100, p -> renderer.screenScale = Math.max(0.35f, p / 100f));
        addSlider(layout, "Kenar Karartma (Vignette)", (int) (renderer.vignetteStrength * 100), 85, p -> renderer.vignetteStrength = p / 100f);

        new AlertDialog.Builder(this)
                .setTitle("Cardboard Optik Kalibrasyon")
                .setView(layout)
                .setNeutralButton("Video Seç", (d, w) -> pickLocalVideo())
                .setNegativeButton("Passthrough Aç/Kapat", (d, w) -> renderer.passthroughEnabled = !renderer.passthroughEnabled)
                .setPositiveButton("Tamam", (d, w) -> hideSystemUI())
                .show();
    }

    private interface IntCallback { void onVal(int v); }

    private void addSlider(LinearLayout parent, String title, int val, int max, IntCallback cb) {
        TextView tv = new TextView(this);
        tv.setText(title + ": " + val);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max);
        sb.setProgress(Math.min(max, Math.max(0, val)));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tv.setText(title + ": " + progress);
                cb.onVal(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        parent.addView(tv);
        parent.addView(sb);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_VIDEO && resultCode == RESULT_OK && data != null && data.getData() != null) {
            playVideoUri(data.getData());
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            openRearCamera();
        }
    }

    private void startCamThread() {
        if (camThread == null) {
            camThread = new HandlerThread("CardboardCamera");
            camThread.start();
            camHandler = new Handler(camThread.getLooper());
        }
    }

    private void releaseCamera() {
        if (captureSession != null) { captureSession.close(); captureSession = null; }
        if (cameraDevice != null) { cameraDevice.close(); cameraDevice = null; }
        if (camThread != null) { camThread.quitSafely(); camThread = null; camHandler = null; }
    }

    private void releasePlayer() {
        if (mediaPlayer != null) {
            try { mediaPlayer.stop(); } catch (Exception ignored) {}
            mediaPlayer.release();
            mediaPlayer = null;
        }
        renderer.videoReady = false;
    }

    private void hideSystemUI() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        );
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUI();
        glView.onResume();
        headTracker.start();
    }

    @Override
    protected void onPause() {
        headTracker.stop();
        glView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        releasePlayer();
        releaseCamera();
        super.onDestroy();
    }
}
