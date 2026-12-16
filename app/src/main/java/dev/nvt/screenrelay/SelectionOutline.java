package dev.nvt.screenrelay;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;

final class SelectionOutline {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF border = new RectF();
    private final float density;
    private LinearGradient halo;
    private int width;

    SelectionOutline(float density) {
        this.density = density;
        paint.setStyle(Paint.Style.STROKE);
    }

    LinearGradient halo(int screenWidth) {
        if (halo == null || width != screenWidth) {
            width = screenWidth;
            halo = new LinearGradient(0, 0, Math.max(1, width), Math.max(1, width * 0.6f),
                    new int[]{0xff467cfa, 0xff65d8ff, 0xffa585ff, 0xff467cfa},
                    null, Shader.TileMode.REPEAT);
        }
        return halo;
    }

    void draw(Canvas canvas, RectF area, float progress, int screenWidth) {
        // Keep the rounded corners and the full stroke outside the Lens crop.
        float outset = (10 + 7 * (1 - progress)) * density;
        border.set(area);
        border.inset(-outset, -outset);
        float radius = Math.min(18 * density, Math.min(border.width(), border.height()) * 0.4f);
        float alpha = Math.min(1, progress * 4);
        paint.setShader(halo(screenWidth));
        paint.setAlpha(Math.round(alpha * 190));
        paint.setStrokeWidth(5 * density);
        canvas.drawRoundRect(border, radius, radius, paint);
        paint.setShader(null);
        paint.setColor(0xffffffff);
        paint.setAlpha(Math.round(alpha * 255));
        paint.setStrokeWidth(2 * density);
        canvas.drawRoundRect(border, radius, radius, paint);
    }
}
