package dev.nvt.screenrelay;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;

// Keep only a low-resolution texture for the lifetime of the visible controls.
final class GlassBackdrop {
    private final BitmapShader image;
    private final float scaleX;
    private final float scaleY;
    private final Rect bounds;
    private final Rect excluded;

    GlassBackdrop(ScreenCanvas.Frame frame, Rect excluded, float density) {
        Bitmap source = frame.bitmap();
        bounds = new Rect(frame.bounds());
        this.excluded = excluded == null ? new Rect() : new Rect(excluded);
        int width = Math.max(1, Math.round(bounds.width() / (2.5f * density)));
        int height = Math.max(1, Math.round(bounds.height() / (2.5f * density)));
        Bitmap texture = Bitmap.createScaledBitmap(source, width, height, true);
        image = new BitmapShader(texture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        image.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        scaleX = (float) width / bounds.width();
        scaleY = (float) height / bounds.height();
    }

    void bind(RuntimeShader lens, Rect panel) {
        lens.setInputShader("scene", image);
        lens.setFloatUniform("origin", panel.left - bounds.left, panel.top - bounds.top);
        lens.setFloatUniform("ratio", scaleX, scaleY);
        lens.setFloatUniform("mask", excluded.left - bounds.left, excluded.top - bounds.top,
                excluded.right - bounds.left, excluded.bottom - bounds.top);
        lens.setFloatUniform("displaySize", bounds.width(), bounds.height());
    }
}
