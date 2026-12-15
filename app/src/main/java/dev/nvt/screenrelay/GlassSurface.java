package dev.nvt.screenrelay;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

final class GlassSurface extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF face = new RectF();
    private final RectF rim = new RectF();
    private final Matrix lighting = new Matrix();
    private final boolean panel;
    private final float density;
    private final RadialGradient reflection;
    private LinearGradient tint;
    private LinearGradient outline;
    private float lightX = 0.25f;
    private float lightY = 0.15f;
    private int alpha = 255;
    private boolean active;

    GlassSurface(boolean panel, float density) {
        this.panel = panel;
        this.density = density;
        reflection = new RadialGradient(0, 0, 1,
                new int[]{panel ? 0x64ffffff : 0x99ffffff, 0x27ffffff, 0x00ffffff},
                new float[]{0f, 0.44f, 1f}, Shader.TileMode.CLAMP);
    }

    void setActive(boolean active) {
        if (this.active != active) {
            this.active = active;
            updateTint();
            invalidateSelf();
        }
    }

    void setLight(float x, float y) {
        if (Math.abs(lightX - x) > 0.012f || Math.abs(lightY - y) > 0.012f) {
            lightX = x;
            lightY = y;
            updateLighting();
            invalidateSelf();
        }
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        face.set(bounds);
        rim.set(face);
        rim.inset(density * 0.55f, density * 0.55f);
        if (face.isEmpty()) {
            return;
        }
        outline = new LinearGradient(face.left, face.top, face.right, face.bottom,
                new int[]{0xd9ffffff, 0x99799caa, 0xafffffff},
                new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP);
        updateTint();
        updateLighting();
    }

    private void updateTint() {
        if (face.isEmpty()) {
            return;
        }
        int[] colors = panel ? new int[]{0xd9edf9fc, 0xd1b6cdd7, 0xe1dae9f0}
                : active ? new int[]{0xf3d1fcdf, 0xe68ed4b2, 0xedb8efd6}
                : new int[]{0xeef6fcff, 0xd6d0e3eb, 0xe5e8f5fa};
        tint = new LinearGradient(face.left, face.top, face.left + face.width() * 0.48f, face.bottom,
                colors, new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP);
    }

    private void updateLighting() {
        if (face.isEmpty()) {
            return;
        }
        float radiusX = Math.max(face.height() * 0.7f, face.width() * 0.52f);
        float radiusY = face.height() * 0.77f;
        lighting.setScale(radiusX, radiusY);
        lighting.postTranslate(face.left + lightX * face.width(), face.top + lightY * face.height());
        reflection.setLocalMatrix(lighting);
    }

    @Override
    public void draw(Canvas canvas) {
        if (face.isEmpty()) {
            return;
        }
        float radius = Math.min(face.width(), face.height()) / 2f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff000000);
        paint.setAlpha(alpha);
        paint.setShader(tint);
        canvas.drawRoundRect(face, radius, radius, paint);
        paint.setShader(reflection);
        canvas.drawRoundRect(face, radius, radius, paint);
        paint.setShader(outline);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(density * 1.1f);
        canvas.drawRoundRect(rim, radius, radius, paint);
    }

    @Override
    public void getOutline(Outline outline) {
        if (!face.isEmpty()) {
            outline.setRoundRect(getBounds(), Math.min(face.width(), face.height()) / 2f);
            outline.setAlpha(panel ? 0.52f : 0.25f);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        this.alpha = alpha;
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
