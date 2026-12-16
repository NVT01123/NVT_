package dev.nvt.screenrelay;

import android.graphics.Bitmap;
import android.graphics.Rect;
import java.util.ArrayList;
import java.util.List;

record ScrollReuse(int top, int bottom, List<ScreenText.Block> retained) {
    static ScrollReuse compare(Bitmap previous, Bitmap current, List<ScreenText.Block> blocks) {
        int width = current.getWidth(), height = current.getHeight();
        if (previous.getWidth() != width || previous.getHeight() != height || blocks.isEmpty()) {
            return null;
        }
        int[] before = new int[width * height], after = new int[before.length];
        previous.getPixels(before, 0, width, 0, 0, width, height);
        current.getPixels(after, 0, width, 0, 0, width, height);
        ScrollMatch match = ScrollMatch.find(before, after, width, height);
        if (match == null) {
            return null;
        }
        int margin = Math.max(8, height / 48);
        int top = match.top() + margin, bottom = match.bottom() - margin;
        // Move both seams into whitespace, including any overlapping columns.
        boolean adjusted;
        do {
            adjusted = false;
            for (ScreenText.Block block : blocks) {
                int a = block.bounds().top + match.dy() - 3;
                int b = block.bounds().bottom + match.dy() + 3;
                if (a < top && b > top) {
                    top = b;
                    adjusted = true;
                }
                if (a < bottom && b > bottom) {
                    bottom = a;
                    adjusted = true;
                }
            }
        } while (adjusted && top < bottom);
        if ((bottom - top) * 3 < height) {
            return null;
        }
        List<ScreenText.Block> retained = new ArrayList<>();
        for (ScreenText.Block block : blocks) {
            Rect box = new Rect(block.bounds());
            box.offset(0, match.dy());
            if (box.top >= top && box.bottom <= bottom) {
                if (box.left < 0 || box.right > width) {
                    return null;
                }
                for (int y = box.top; y < box.bottom; y++) {
                    for (int i = y * width + box.left; i < y * width + box.right; i++) {
                        if (ScreenChangeDetector.difference(before[i - match.dy() * width], after[i]) > 16) {
                            return null;
                        }
                    }
                }
                retained.add(block.at(box));
            }
        }
        return retained.isEmpty() ? null : new ScrollReuse(top, bottom, retained);
    }
}
