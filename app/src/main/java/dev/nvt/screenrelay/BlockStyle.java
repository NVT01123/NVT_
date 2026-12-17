package dev.nvt.screenrelay;

import android.graphics.Bitmap;
import android.graphics.Rect;
import java.util.List;

final class BlockStyle {
    private BlockStyle() {}

    static TextStyle measure(Bitmap image, ScreenText.Block block, float median) {
        Rect box = block.bounds();
        int w = image.getWidth();
        if (box.left < 1 || box.right >= w || box.top < 1 || box.bottom >= image.getHeight()) {
            return TextStyle.NORMAL;
        }
        int[] row = new int[w];
        int ink = 0, total = 0;
        int left = 0, right = 0, samples = 0;
        for (int y = box.top; y < box.bottom; y += Math.max(1, box.height() / 12)) {
            image.getPixels(row, 0, w, 0, y, w, 1);
            int bg = row[box.left - 1];
            if (ScreenChangeDetector.difference(bg, row[box.right]) > 24) {
                continue;
            }
            for (int x = box.left; x < box.right; x++) {
                if (ScreenChangeDetector.difference(bg, row[x]) > 80) {
                    ink++;
                }
                total++;
            }
            int a = box.left, b = box.right;
            while (a > 0 && ScreenChangeDetector.difference(bg, row[a - 1]) < 24) {
                a--;
            }
            while (b < w && ScreenChangeDetector.difference(bg, row[b]) < 24) {
                b++;
            }
            left += box.left - a;
            right += b - box.right;
            samples++;
        }
        if (samples < 4) {
            return TextStyle.NORMAL;
        }
        return TextStyle.estimate(block.lineHeight(), median, block.lineCount(), box.width(),
                left / samples, right / samples, (float) ink / total);
    }

    static List<ScreenText.Block> apply(Bitmap image, List<ScreenText.Block> blocks) {
        if (blocks.isEmpty() || !TranslationOptions.STYLES) {
            return blocks;
        }
        double[] heights = blocks.stream().mapToDouble(ScreenText.Block::lineHeight).sorted().toArray();
        float median = (float) heights[(heights.length - 1) / 2];
        return blocks.stream().map(b -> {
            TextStyle style = measure(image, b, median);
            return b.styled(b.style().centered() ? new TextStyle(style.emphasized(), true) : style);
        }).toList();
    }
}
