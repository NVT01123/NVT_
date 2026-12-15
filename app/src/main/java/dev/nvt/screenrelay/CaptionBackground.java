package dev.nvt.screenrelay;

import android.graphics.Bitmap;
import android.graphics.Rect;

final class CaptionBackground {
    record Patch(Bitmap bitmap, int textColor) {}

    private static final int CHANNEL_MAX = 255;
    private static final int EDGE_SAMPLES = 24;

    private CaptionBackground() {}

    static Patch create(Bitmap frame, Rect original, Rect area, float opacity) {
        int color = surroundingColor(frame, original);
        int width = area.width();
        int height = area.height();
        int[] pixels = new int[width * height];
        frame.getPixels(pixels, 0, width, area.left, area.top, width, height);
        int minR = CHANNEL_MAX;
        int minG = CHANNEL_MAX;
        int minB = CHANNEL_MAX;
        int maxR = 0;
        int maxG = 0;
        int maxB = 0;
        for (int pixel : pixels) {
            int r = pixel >> 16 & CHANNEL_MAX;
            int g = pixel >> 8 & CHANNEL_MAX;
            int b = pixel & CHANNEL_MAX;
            minR = Math.min(minR, r);
            minG = Math.min(minG, g);
            minB = Math.min(minB, b);
            maxR = Math.max(maxR, r);
            maxG = Math.max(maxG, g);
            maxB = Math.max(maxB, b);
        }

        int r = balancedChannel(color >> 16 & CHANNEL_MAX, minR, maxR, opacity);
        int g = balancedChannel(color >> 8 & CHANNEL_MAX, minG, maxG, opacity);
        int b = balancedChannel(color & CHANNEL_MAX, minB, maxB, opacity);
        int[] red = compensation(r, opacity, 16);
        int[] green = compensation(g, opacity, 8);
        int[] blue = compensation(b, opacity, 0);
        for (int i = 0; i < pixels.length; i++) {
            int pixel = pixels[i];
            pixels[i] = 0xff000000 | red[pixel >> 16 & CHANNEL_MAX]
                    | green[pixel >> 8 & CHANNEL_MAX] | blue[pixel & CHANNEL_MAX];
        }
        double luminance = 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b);
        int textColor = luminance >= 0.18 ? 0xff111111 : 0xfffafafa;
        return new Patch(Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888), textColor);
    }

    private static int surroundingColor(Bitmap frame, Rect original) {
        int left = clamp(original.left - 2, 0, frame.getWidth() - 1);
        int right = clamp(original.right + 1, 0, frame.getWidth() - 1);
        int top = clamp(original.top - 2, 0, frame.getHeight() - 1);
        int bottom = clamp(original.bottom + 1, 0, frame.getHeight() - 1);
        int[] samples = new int[EDGE_SAMPLES * 4];
        int[] histogram = new int[4096];
        int best = 0;
        for (int i = 0; i < EDGE_SAMPLES; i++) {
            int x = left + (right - left) * i / (EDGE_SAMPLES - 1);
            int y = top + (bottom - top) * i / (EDGE_SAMPLES - 1);
            int at = i * 4;
            samples[at] = frame.getPixel(x, top);
            samples[at + 1] = frame.getPixel(x, bottom);
            samples[at + 2] = frame.getPixel(left, y);
            samples[at + 3] = frame.getPixel(right, y);
            for (int j = at; j < at + 4; j++) {
                int bucket = bucket(samples[j]);
                if (++histogram[bucket] > histogram[best]) {
                    best = bucket;
                }
            }
        }
        int red = 0;
        int green = 0;
        int blue = 0;
        for (int sample : samples) {
            if (bucket(sample) == best) {
                red += sample >> 16 & CHANNEL_MAX;
                green += sample >> 8 & CHANNEL_MAX;
                blue += sample & CHANNEL_MAX;
            }
        }
        int count = histogram[best];
        return (red / count << 16) | (green / count << 8) | blue / count;
    }

    private static int bucket(int rgb) {
        return (rgb >> 12 & 0xf00) | (rgb >> 8 & 0xf0) | (rgb >> 4 & 0xf);
    }

    static int balancedChannel(int desired, int sourceMin, int sourceMax, float opacity) {
        float bleed = 1f - opacity;
        float lowest = sourceMax * bleed;
        float highest = CHANNEL_MAX * opacity + sourceMin * bleed;
        float achievable = Math.max(lowest, Math.min(highest, desired));
        // Preserve some of the surrounding color if full cancellation would visibly tint it.
        return Math.round(desired + 0.70f * (achievable - desired));
    }

    private static int[] compensation(int target, float opacity, int channelShift) {
        int[] correction = new int[256];
        for (int underlay = 0; underlay < correction.length; underlay++) {
            correction[underlay] = correctedChannel(target, underlay, opacity) << channelShift;
        }
        return correction;
    }

    static int correctedChannel(int target, int underlay, float opacity) {
        return clamp(Math.round((target - underlay * (1f - opacity)) / opacity), 0, CHANNEL_MAX);
    }

    private static double linear(int channel) {
        double encoded = channel / 255.0;
        return encoded <= 0.04045 ? encoded / 12.92
                : Math.pow((encoded + 0.055) / 1.055, 2.4);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
