package dev.nvt.screenrelay;

import java.util.Arrays;

public final class BadgeInkChecks {
    public static void main(String[] args) {
        for (int scale : new int[]{1, 2, 3}) {
            int width = 120 * scale, height = 48 * scale;
            int[] image = new int[width * height];
            Arrays.fill(image, 0xffffffff);
            for (int y = 12 * scale; y < 36 * scale; y++) {
                Arrays.fill(image, y * width + 30 * scale, y * width + 90 * scale, 0xff489872);
            }
            int[] solid = image.clone();
            assert !BadgeInk.flatten(image, width, height) && Arrays.equals(image, solid);
            for (int y = 16 * scale; y < 32 * scale; y++) {
                for (int x = 36 * scale; x < 85 * scale; x += 8 * scale) {
                    Arrays.fill(image, y * width + x, y * width + x + 3 * scale, 0xffffffff);
                }
            }
            assert BadgeInk.flatten(image, width, height);
            assert image[24 * scale * width + 36 * scale] == 0xff000000;
            assert image[24 * scale * width + 31 * scale] == 0xffffffff;
            assert !BadgeInk.flatten(image, width, height);
        }
        System.out.println("Badge contrast and solid background checks passed");
    }
}
