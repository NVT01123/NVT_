package dev.nvt.screenrelay;

/** Flatten small, light-on-colour badges on white UI backgrounds for OCR.
 * Only the scratch image is modified. A rounded border can look like a digit or ')'. */
final class BadgeInk {
    private BadgeInk() {}

    private static int low(int c) {
        return Math.min(c & 255, Math.min(c >>> 8 & 255, c >>> 16 & 255));
    }

    private static boolean coloured(int c) {
        return low(c) < 175 && Math.max(c & 255, Math.max(c >>> 8 & 255, c >>> 16 & 255)) - low(c) > 50;
    }

    static boolean flatten(int[] pixels, int width, int height) {
        boolean changed = false;
        // Locate the solid band above the glyphs, then trace its two sides.
        for (int y = 3; y + 14 < height; y += 2) {
            int row = y * width;
            for (int x = 3; x < width - 24; x += 3) {
                int colour = pixels[row + x];
                if (!coloured(colour) || low(pixels[row + x - 3 * width]) < 210) continue;
                int left = x;
                while (left > 0 && similar(pixels[row + left - 1], colour)) left--;
                while (x < width && similar(pixels[row + x], colour)) x++;
                if (x - left < 24 || x - left > 320) continue;
                int bottom = y;
                while (bottom < height && bottom - y < 96
                        && similar(pixels[bottom * width + left + 1], colour)
                        && similar(pixels[bottom * width + x - 2], colour)) bottom++;
                int h = bottom - y;
                if (h < 12 || bottom + 3 >= height || x - left < h || x - left > h * 7) continue;
                int mid = (y + bottom) / 2 * width;
                int right = x;
                while (left > 0 && similar(pixels[mid + left - 1], colour)) left--;
                while (right < width && similar(pixels[mid + right], colour)) right++;
                if (left < 3 || right + 3 >= width || right - left > 7 * h) continue;
                if (flattenBox(pixels, width, left, y, right, bottom, colour)) changed = true;
            }
        }
        return changed;
    }

    private static boolean similar(int a, int b) {
        return ScreenChangeDetector.difference(a, b) < 40;
    }

    private static boolean flattenBox(int[] p, int width, int left, int top, int right, int bottom, int colour) {
        int centre = (left + right) / 2;
        while (top > 0 && similar(p[(top - 1) * width + centre], colour)) top--;
        while (bottom < p.length / width && similar(p[bottom * width + centre], colour)) bottom++;
        int h = bottom - top;
        if (top < 2 || bottom + 2 >= p.length / width || h > 96 || right - left < h * 1.4f) return false;
        int margin = Math.max(2, h / 8);
        int solid = 0, ink = 0, transitions = 0;
        for (int x = left; x < right; x++) {
            if (low(p[(top - 2) * width + x]) < 210 || low(p[(bottom + 1) * width + x]) < 210) return false;
        }
        for (int y = top; y < bottom; y++) {
            int row = y * width;
            if (low(p[row + left - 2]) < 210 || low(p[row + right + 1]) < 210) return false;
            boolean previous = false;
            for (int x = left; x < right; x++) {
                int c = p[row + x];
                if (similar(c, colour)) solid++;
                if (y < top + margin || y >= bottom - margin || x < left + margin || x >= right - margin) continue;
                boolean bright = low(c) > 200;
                if (bright) ink++;
                if (bright && !previous) transitions++;
                previous = bright;
            }
        }
        int area = (right - left) * h;
        if (solid < area / 2 || ink < area / 24 || transitions < 2 * h) return false;
        int background = low(colour);
        for (int y = top - 1; y <= bottom; y++) {
            for (int x = left - 1; x <= right; x++) {
                int i = y * width + x;
                int grey = 255;
                if (y >= top + margin && y < bottom - margin && x >= left + margin && x < right - margin) {
                    grey = Math.min(255, (255 - low(p[i])) * 255 / (255 - background));
                }
                p[i] = 0xff000000 | grey * 0x10101;
            }
        }
        return true;
    }
}
