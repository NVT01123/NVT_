package dev.nvt.screenrelay;

import java.util.Arrays;
import static dev.nvt.screenrelay.ScreenChangeDetector.*;

public final class TranslationChecks {
    private static void checkCaptionComposition() {
        ScreenChangeDetector detector = new ScreenChangeDetector();
        Region first = new Region(4, 8, 42, 12);
        Region second = new Region(8, 76, 58, 80);
        int[] clean = new int[WIDTH * HEIGHT];
        int[] translated = clean.clone();
        for (Region box : new Region[]{first, second}) {
            for (int y = box.top(); y < box.bottom(); y++) {
                Arrays.fill(translated, y * WIDTH + box.left(), y * WIDTH + box.right(), 0xeeeeee);
            }
        }

        for (int delay : new int[]{45, 85, 90, 110, 125, 240}) {
            detector.reset();
            detector.expectOverlay(clean, null);
            detector.includeOverlay(first);
            detector.includeOverlay(second);
            detector.overlayDrawn(500);
            // The projection may still contain clean frames after onDraw.
            for (int t = 10; t < delay; t += 48) {
                assert detector.settledChange(clean, 500 + t) == null;
            }
            assert detector.settledChange(translated, 500 + delay) == null;
            assert detector.nextConfirmationAt() == Long.MAX_VALUE;
            assert detector.settledChange(translated, 700 + delay) == null;
            // A real change under the overlay must be detected immediately afterwards.
            assert detector.settledChange(clean, 710 + delay) == null;
            assert !detector.settledChange(clean, 800 + delay).local();
        }

        detector.reset();
        detector.expectOverlay(clean, null);
        detector.includeOverlay(first);
        detector.includeOverlay(second);
        detector.overlayDrawn(0);
        int[] scroll = translated.clone();
        Arrays.fill(scroll, WIDTH * 15, WIDTH * 67, 0x777777);
        assert detector.settledChange(scroll, 30) == null;
        assert !detector.settledChange(scroll, 120).local();

        // A local re-render must not absorb a concurrent edit elsewhere.
        detector.reset();
        assert detector.settledChange(clean.clone(), 0) == null;
        detector.expectOverlay(clean, first);
        detector.includeOverlay(first);
        detector.overlayDrawn(10);
        assert detector.settledChange(clean, 75) == null;
        assert detector.settledChange(translated, 125) == null;
        assert second.equals(detector.settledChange(translated, 265));

        // No visible difference from the overlay. Do not swallow a later edit.
        detector.reset();
        detector.expectOverlay(clean, null);
        detector.includeOverlay(first);
        detector.includeOverlay(second);
        detector.overlayDrawn(0);
        assert detector.settledChange(clean, 30) == null;
        assert detector.settledChange(translated, 900) == null;
        assert !detector.settledChange(translated, 990).local();
    }

    public static void main(String[] args) {
        checkCaptionComposition();
        assert TextGeometry.continues(10, 300, 30, 20, 10, 165, 35, 19);
        assert TextGeometry.continues(10, 300, 30, 20, 95, 215, 35, 19);
        assert !TextGeometry.continues(10, 300, 30, 30, 10, 300, 35, 16);
        assert !TextGeometry.continues(10, 300, 30, 20, 10, 300, 65, 20);
        assert !TextGeometry.continues(10, 100, 30, 20, 130, 240, 35, 20);
        assert !TextGeometry.continues(10, 100, 30, 20, 10, 100, 10, 20);

        int[] base = new int[WIDTH * HEIGHT];
        int[] patch = base.clone();
        assert cleanChange(base, patch) == null;
        patch[0] = 0xffffff;
        assert cleanChange(base, patch) == null;
        Arrays.fill(patch, 0, 6, 0xffffff);
        assert cleanChange(base, patch).equals(new Region(0, 0, 6, 1));
        for (int row = 0; row < 8; row++) {
            Arrays.fill(patch, row * WIDTH, row * WIDTH + 8, 0xffffff);
        }
        Region local = cleanChange(base, patch);
        assert local.local() && local.equals(new Region(0, 0, 8, 8));
        assert !isWideChange(base, patch, local);
        assert changedInside(base, patch, local);
        ScreenChangeDetector detector = new ScreenChangeDetector();
        assert detector.settledChange(base.clone(), 0) == null;
        assert detector.settledChange(patch, 10) == null;
        assert detector.settledChange(patch, 149) == null;
        assert detector.settledChange(patch, 150).equals(local);
        detector.updateRegion(patch, local);
        assert detector.settledChange(patch, 600) == null;
        int[] scroll = new int[base.length];
        Arrays.fill(scroll, 0x808080);
        assert !cleanChange(patch, scroll).local();
        assert isWideChange(patch, scroll, local);
        assert detector.settledChange(scroll, 650) == null;
        assert !detector.settledChange(scroll, 740).local();
        detector.reset();
        assert detector.settledChange(scroll, 800) == null;
        System.out.println("Translation checks passed");
    }
}
