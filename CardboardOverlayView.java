package com.cardboard.mrnative;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;

/**
 * Resmi Google Cardboard arayüz katmanı:
 * - Ortada beyaz dikey çizgi
 * - Sol üstte geri oku (←)
 * - Alt ortada ayar dişlisi (⚙)
 * - Her iki gözde merkez nişan noktası (reticle)
 */
public class CardboardOverlayView extends View {

    public interface OverlayListener {
        void onBackPressed();
        void onSettingsPressed();
    }

    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reticlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final OverlayListener listener;

    public CardboardOverlayView(Context context, OverlayListener listener) {
        super(context);
        this.listener = listener;

        linePaint.setColor(Color.WHITE);
        linePaint.setStrokeWidth(5f);

        iconPaint.setColor(Color.WHITE);
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeWidth(6f);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);

        reticlePaint.setColor(Color.argb(210, 255, 255, 255));
        reticlePaint.setStyle(Paint.Style.FILL);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        float cx = w / 2f;

        // 1. Dikey beyaz ayırıcı çizgi
        canvas.drawLine(cx, h * 0.06f, cx, h - 96f, linePaint);

        // 2. Sol üst geri oku (←)
        Path arrow = new Path();
        arrow.moveTo(78f, 52f);
        arrow.lineTo(44f, 52f);
        arrow.moveTo(58f, 38f);
        arrow.lineTo(44f, 52f);
        arrow.lineTo(58f, 66f);
        canvas.drawPath(arrow, iconPaint);

        // 3. Alt orta ayar dişlisi (⚙)
        float gy = h - 48f;
        canvas.drawCircle(cx, gy, 15f, iconPaint);
        for (int i = 0; i < 8; i++) {
            double ang = i * Math.PI / 4.0;
            float x1 = cx + (float) Math.cos(ang) * 19f;
            float y1 = gy + (float) Math.sin(ang) * 19f;
            float x2 = cx + (float) Math.cos(ang) * 26f;
            float y2 = gy + (float) Math.sin(ang) * 26f;
            canvas.drawLine(x1, y1, x2, y2, iconPaint);
        }

        // 4. İki göz merkez bakış noktası (Reticle)
        canvas.drawCircle(w * 0.25f, h * 0.5f, 5f, reticlePaint);
        canvas.drawCircle(w * 0.75f, h * 0.5f, 5f, reticlePaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_UP) {
            float x = event.getX();
            float y = event.getY();
            int w = getWidth();
            int h = getHeight();

            // Sol üst geri oku tıklama alanı
            if (x < 140 && y < 120) {
                if (listener != null) listener.onBackPressed();
                return true;
            }
            // Alt orta dişli tıklama alanı
            if (Math.abs(x - w / 2f) < 90 && y > h - 110) {
                if (listener != null) listener.onSettingsPressed();
                return true;
            }
        }
        return true;
    }
}
