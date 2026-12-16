package dev.nvt.screenrelay;

import java.util.Arrays;

/** A verified interval in the new, clean image. Old y + dy = new y. */
record ScrollMatch(int dy, int top, int bottom) {
    static ScrollMatch find(int[] before, int[] after, int width, int height) {
        if (width < 64 || height < 128 || before.length != width * height || after.length != before.length) {
            return null;
        }
        // Sample edges that actually moved. Flat areas and stationary headers cannot vote.
        int[] scores = new int[height + 1];
        int[] bands = new int[scores.length];
        int step = Math.max(1, width / 48);
        for (int y = 1; y < height; y += Math.max(1, height / 160)) {
            int band = 1 << (y * 8 / height);
            int votes = 0;
            for (int x = step; x < width && votes < 8; x += step) {
                int i = y * width + x;
                int c = after[i];
                if (delta(c, before[i]) < 32 || delta(c, after[i - step]) < 32) {
                    continue;
                }
                votes++;
                for (int oldY = Math.max(0, y - height / 2); oldY <= Math.min(height - 1, y + height / 2); oldY++) {
                    int old = oldY * width + x;
                    if (delta(before[old], c) <= 12 && delta(before[old - step], after[i - step]) <= 12) {
                        int index = y - oldY + height / 2;
                        scores[index]++;
                        bands[index] |= band;
                    }
                }
            }
        }
        int best = 0;
        for (int i = 1; i < scores.length; i++) {
            if (scores[i] > scores[best]) {
                best = i;
            }
        }
        int dy = best - height / 2;
        if (scores[best] < 20 || Integer.bitCount(bands[best]) < 3 || Math.abs(dy) < 3) {
            return null;
        }
        for (int i = 0; i < scores.length; i++) {
            if (Math.abs(i - best) > 2 && scores[i] * 10 >= scores[best] * 9) {
                return null; // Repetitive lists or multiple scroll containers.
            }
        }
        int start = Math.max(0, dy);
        int end = Math.min(height, height + dy);
        int top = 0, bottom = 0;
        for (int y = start; y < end; y++) {
            int old = (y - dy) * width;
            int now = y * width;
            if (!Arrays.equals(before, old, old + width, after, now, now + width)) {
                int differences = 0;
                for (int x = 0; x < width; x++) {
                    if (delta(before[old + x], after[now + x]) > 16 && ++differences > width / 250) {
                        start = y + 1;
                        break;
                    }
                }
            }
            if (y + 1 - start > bottom - top) {
                top = start;
                bottom = y + 1;
            }
        }
        return (bottom - top) * 5 >= height * 2 ? new ScrollMatch(dy, top, bottom) : null;
    }

    private static int delta(int a, int b) {
        return ScreenChangeDetector.difference(a, b);
    }
}
