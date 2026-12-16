package dev.nvt.screenrelay;

import android.graphics.RectF;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

final class CaptionText {
    record Fit(StaticLayout layout, RectF bounds, float scale) {}

    private CaptionText() {}

    static Fit fit(String text, TextPaint paint, float width, float height, boolean singleLine) {
        String content = singleLine ? text.replaceAll("\\R", " ").strip() : text.strip();
        // An unwrapped layout provides a feasible starting point even for very long translations.
        int unwrappedWidth = Math.max(1, (int) Math.ceil(Layout.getDesiredWidth(content, paint)) + 1);
        StaticLayout unwrapped = layout(content, paint, unwrappedWidth);
        RectF unwrappedBounds = drawingBounds(unwrapped);
        float scale = Math.min(1f, Math.min(width / unwrappedBounds.width(), height / unwrappedBounds.height()));
        Fit best = new Fit(unwrapped, unwrappedBounds, scale);
        if (scale == 1f || (singleLine && (scale >= 0.5f || !content.contains(" ")))) {
            return best;
        }

        float upper = 1f;
        float trial = upper;
        for (int attempt = 0; attempt < 10; attempt++) {
            // Lay out at the original font size, in coordinates before the Canvas scale.
            int layoutWidth = Math.min(unwrappedWidth, Math.max(1, (int) Math.floor(width / trial)));
            StaticLayout wrapped = layout(content, paint, layoutWidth);
            RectF bounds = drawingBounds(wrapped);
            if (bounds.width() * trial <= width && bounds.height() * trial <= height) {
                best = new Fit(wrapped, bounds, trial);
                if (trial == 1f) {
                    break;
                }
            } else {
                upper = trial;
            }
            trial = (best.scale() + upper) / 2f;
            if (trial - best.scale() < 0.002f) {
                break;
            }
        }
        // Preserve a single line unless wrapping makes a substantial legibility gain.
        if (singleLine && (best.layout().getLineCount() > 2 || best.scale() < scale * 1.15f)) {
            return new Fit(unwrapped, unwrappedBounds, scale);
        }
        return best;
    }

    private static StaticLayout layout(String text, TextPaint paint, int width) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(true)
                .setUseLineSpacingFromFallbacks(true)
                .build();
    }

    private static RectF drawingBounds(StaticLayout layout) {
        RectF bounds = new RectF(0, 0, 0, layout.getHeight());
        for (int i = 0; i < layout.getLineCount(); i++) {
            bounds.left = Math.min(bounds.left, layout.getLineLeft(i));
            bounds.right = Math.max(bounds.right, layout.getLineRight(i));
        }
        if (Build.VERSION.SDK_INT >= 35) {
            RectF glyphs = layout.computeDrawingBoundingBox();
            bounds.left = Math.min(bounds.left, glyphs.left);
            bounds.top = Math.min(bounds.top, glyphs.top);
            bounds.right = Math.max(bounds.right, glyphs.right);
            bounds.bottom = Math.max(bounds.bottom, glyphs.bottom);
        }
        return bounds;
    }
}
