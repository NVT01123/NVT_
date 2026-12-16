package dev.nvt.screenrelay;

import java.util.Arrays;
import static dev.nvt.screenrelay.ScreenChangeDetector.*;

public final class TranslationChecks {
    public static void main(String[] args) {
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
