package com.cardboard.mrnative;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/**
 * Native Android sensör füzyonu ile kafa takibi (WebView yok).
 */
public class HeadTracker implements SensorEventListener {

    private final SensorManager sensorManager;
    private final Sensor rotationSensor;
    private final float[] rotMatrix = new float[9];
    private final float[] orientation = new float[3];

    private boolean hasBase = false;
    private float baseYaw = 0f;
    private float basePitch = 0f;

    public volatile float yawOffset = 0f;
    public volatile float pitchOffset = 0f;

    public HeadTracker(Context ctx) {
        sensorManager = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        Sensor s = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
        if (s == null) {
            s = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        }
        rotationSensor = s;
    }

    public void start() {
        if (rotationSensor != null) {
            hasBase = false;
            sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME);
        }
    }

    public void stop() {
        sensorManager.unregisterListener(this);
    }

    public void recenter() {
        hasBase = false;
        yawOffset = 0f;
        pitchOffset = 0f;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        SensorManager.getRotationMatrixFromVector(rotMatrix, event.values);
        SensorManager.getOrientation(rotMatrix, orientation);
        float yaw = orientation[0];
        float pitch = orientation[1];

        if (!hasBase) {
            baseYaw = yaw;
            basePitch = pitch;
            hasBase = true;
            return;
        }

        float dYaw = yaw - baseYaw;
        while (dYaw > Math.PI) dYaw -= (float) (2 * Math.PI);
        while (dYaw < -Math.PI) dYaw += (float) (2 * Math.PI);
        float dPitch = pitch - basePitch;

        // Yumuşak alçak geçiren filtre (low-pass)
        yawOffset = yawOffset * 0.82f + dYaw * 0.18f;
        pitchOffset = pitchOffset * 0.82f + dPitch * 0.18f;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // Kullanılmıyor
    }
}
