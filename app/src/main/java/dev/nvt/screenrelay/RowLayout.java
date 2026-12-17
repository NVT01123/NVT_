package dev.nvt.screenrelay;

import android.graphics.Bitmap;
import android.graphics.Paint;
import android.graphics.Rect;
import java.util.List;

/** One scratch buffer shared by both recognizers for a single captured image. */
final class RowLayout {
    private final Bitmap image;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int[] pixels = new int[0];

    RowLayout(Bitmap image) {
        this.image = image;
        paint.setTextSize(32);
    }

    List<TextRow.Part> resolve(Rect box, String text, List<TextRow.Part> ocr) {
        if (box.width() < box.height() * 2 || box.height() < 6 || box.top < 0
                || box.bottom > image.getHeight() || box.left < 0 || box.right > image.getWidth()
                || text.length() < 2 || text.length() > 256) {
            return ocr;
        }
        int left = Math.max(0, box.left - 2);
        int width = Math.min(image.getWidth(), box.right + 2) - left;
        int size = width * box.height();
        if (pixels.length < size) pixels = new int[size];
        image.getPixels(pixels, 0, width, left, box.top, width, box.height());
        List<RowInk.Span> spans = RowInk.spans(pixels, width, box.height());
        if (spans.isEmpty() || spans.size() < ocr.size()) return ocr;
        float[] advances = new float[text.length()];
        paint.getTextWidths(text, advances);
        return RowInk.resolve(text, advances, spans, left, box.top, box.bottom, ocr);
    }
}
