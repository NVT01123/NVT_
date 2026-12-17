package dev.nvt.screenrelay;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.WallpaperColors;
import android.app.WallpaperManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Paint;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Toast;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ScreenService extends Service implements ScreenToolbar.Actions {
    private static final String START = "dev.nvt.screenrelay.START_PROJECTION";
    private static final String STOP = "dev.nvt.screenrelay.STOP_PROJECTION";
    private static final String CONSENT = "projection_consent";
    private static final String CHANNEL = "screen_projection";
    private static final long SAMPLE_INTERVAL_MS = 850;
    private static final long MIN_PREVIEW_INTERVAL_MS = 48;
    private static final long CAPTION_COMPOSITION_MS = 65;
    private static final long UNCHANGED_REGION_RETRY_MS = 1200;
    private static ScreenService active;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable sampleNext = () -> sample(false);
    private final Runnable previewTick = this::checkVisibleTranslation;
    private final ScreenChangeDetector screenChanges = new ScreenChangeDetector();
    private ScreenText screenText;
    private ProjectionCapture capture;
    private Context overlay;
    private WindowManager windows;
    private ScreenCanvas canvas;
    private ScreenToolbar toolbar;
    private GlassBackdrop backdrop;
    private WindowManager.LayoutParams canvasParams;
    private WindowManager.LayoutParams toolbarParams;
    private final ToolbarPosition toolbarPosition = new ToolbarPosition();
    private final Paint captureMask = new Paint();
    private Rect toolbarBounds;
    private Rect exposedToolbar;
    private Rect pendingRegion;
    private boolean draggingToolbar;
    private float passThroughOpacity;
    private String target;
    private boolean translating;
    private boolean translationInFlight;
    private long refreshStart;
    private int reusedBlocks;
    private int fullPasses;
    private boolean searchInFlight;
    private ResultsSheet resultsSheet;
    private boolean dismissingTools;
    private long session;
    private long retryTranslationAt;
    private Scan lastScan;
    private final PageHistory<ScreenText.Block> history = new PageHistory<>();
    private Rect previewBounds;
    private long firstPreviewFrame;
    private long previewAllowedAt;
    private long previewScheduledAt = Long.MAX_VALUE;

    private record Sample(ScreenCanvas.Frame frame, int[] pixels) {}
    private record Scan(Sample sample, List<ScreenText.Caption> captions, List<ScreenText.Block> blocks) {}
    private record LocalUpdate(Rect area, ScreenChangeDetector.Region grid, int[] before, boolean restore) {}
    private LocalUpdate localUpdate;
    private ScreenChangeDetector.Region quietRegion;
    private long quietUntil;

    static void start(Context context, Intent consent) {
        context.startForegroundService(new Intent(context, ScreenService.class)
                .setAction(START).putExtra(CONSENT, consent));
    }

    static boolean toggleActiveTools() {
        ScreenService service = active;
        if (service == null) {
            return false;
        }
        if (!Settings.canDrawOverlays(service)) {
            service.close();
            return false;
        }
        try {
            if (service.resultsSheet != null) {
                service.resultsSheet.closeFromShortcut();
            } else if (service.toolbar == null) {
                service.open();
            } else if (service.dismissingTools) {
                service.dismissingTools = false;
                service.draggingToolbar = false;
                service.removeLanguageMenu();
                service.toolbar.reopen();
                service.enterMode(service.translating);
            } else {
                service.dismissTools();
            }
            return true;
        } catch (RuntimeException failure) {
            Log.w("ScreenRelay", "Unable to reuse the screen session", failure);
            service.close();
            return false;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            close();
            return START_NOT_STICKY;
        }
        if (capture != null) {
            return START_NOT_STICKY;
        }
        Intent consent = intent.getParcelableExtra(CONSENT, Intent.class);
        if (!START.equals(intent.getAction()) || consent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        try {
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            Display screen = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            if (screen == null) {
                throw new IllegalStateException("Default display unavailable");
            }
            overlay = createDisplayContext(screen)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
            windows = overlay.getSystemService(WindowManager.class);
            passThroughOpacity = Math.min(0.80f,
                    getSystemService(InputManager.class).getMaximumObscuringOpacityForTouch());
            target = getSharedPreferences("settings", MODE_PRIVATE).getString("target", "vi");
            MediaProjection projection = getSystemService(MediaProjectionManager.class)
                    .getMediaProjection(Activity.RESULT_OK, consent);
            if (projection == null) {
                throw new IllegalStateException("MediaProjection consent unavailable");
            }
            capture = new ProjectionCapture(main, projection, windows.getMaximumWindowMetrics().getBounds(),
                    overlay.getResources().getDisplayMetrics().densityDpi, this::close, this::captureResized,
                    this::onProjectedFrame);
            active = this;
            open();
        } catch (RuntimeException failure) {
            Log.w("ScreenRelay", "Unable to start the screen session", failure);
            Toast.makeText(this, "Không mở được phiên dịch màn hình. Kiểm tra quyền hiển thị trên ứng dụng khác.",
                    Toast.LENGTH_LONG).show();
            close();
        }
        return START_NOT_STICKY;
    }

    private Notification notification() {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL, getString(R.string.capture_channel), NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, ScreenService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.capture_notification))
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        null, getString(R.string.stop_capture), stop).build())
                .build();
    }

    private ButtonPalette wallpaperPalette() {
        try {
            WallpaperManager manager = getSystemService(WallpaperManager.class);
            WallpaperColors colors = manager == null ? null
                    : manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM);
            if (colors != null) {
                return ButtonPalette.from(colors.getPrimaryColor().toArgb());
            }
        } catch (RuntimeException unavailable) {
            // Some vendor builds restrict access to wallpaper colors.
        }
        return ButtonPalette.FALLBACK;
    }

    private void open() {
        canvas = new ScreenCanvas(overlay, passThroughOpacity, this::searchSelection);
        toolbar = new ScreenToolbar(overlay, this);
        ScreenToolbar opened = toolbar;
        worker.execute(() -> {
            ButtonPalette palette = wallpaperPalette();
            main.post(() -> {
                if (toolbar == opened && !dismissingTools) {
                    opened.setPalette(palette);
                }
            });
        });
        canvas.setVisibility(View.INVISIBLE);
        toolbar.setVisibility(View.INVISIBLE);
        canvasParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        canvasParams.gravity = Gravity.TOP | Gravity.START;
        canvasParams.setFitInsetsTypes(0);
        toolbarParams = toolWindowParams();
        layoutToolbar();
        windows.addView(canvas, canvasParams);
        windows.addView(toolbar, toolbarParams);
        enterMode(false);
        if (toolbar == null) {
            return;
        }
        canvas.setVisibility(View.INVISIBLE);
        long opening = session;
        Runnable reveal = () -> {
            if (opening == session && toolbar != null && pauseCapture()) {
                canvas.setVisibility(View.VISIBLE);
                toolbar.reveal();
            }
        };
        // A slow projection must not block the shortcut or delay a circle gesture.
        main.postDelayed(reveal, 110);
        capture.requestFrame(false, frame -> {
            main.removeCallbacks(reveal);
            if (frame != null && opening == session && toolbar != null) {
                updateBackdrop(frame, null);
            }
            reveal.run();
        });
    }

    private void updateBackdrop(ScreenCanvas.Frame frame, Rect excluded) {
        backdrop = new GlassBackdrop(frame, excluded, overlay.getResources().getDisplayMetrics().density);
        toolbar.setBackdrop(backdrop, toolbarBounds);
    }

    private WindowManager.LayoutParams toolWindowParams() {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.setFitInsetsTypes(0);
        return params;
    }

    private Rect safeDisplay(Rect bounds) {
        Insets insets = windows.getMaximumWindowMetrics().getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        return new Rect(bounds.left + insets.left, bounds.top + insets.top,
                bounds.right - insets.right, bounds.bottom - insets.bottom);
    }

    private Rect toolbarTravelBounds() {
        Rect safe = safeDisplay(windows.getMaximumWindowMetrics().getBounds());
        safe.inset(dp(6), dp(8));
        return safe;
    }

    private void layoutToolbar() {
        Rect safe = toolbarTravelBounds();
        toolbar.measure(View.MeasureSpec.makeMeasureSpec(safe.width(), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int width = toolbar.getMeasuredWidth();
        int height = toolbar.getMeasuredHeight();
        toolbarBounds = toolbarPosition.resolve(safe, width, height);
        toolbarParams.width = width;
        toolbarParams.height = height;
        toolbarParams.x = toolbarBounds.left;
        toolbarParams.y = toolbarBounds.top;
        toolbar.setBackdrop(backdrop, toolbarBounds);
        if (toolbar.getParent() != null) {
            windows.updateViewLayout(toolbar, toolbarParams);
        }
        if (toolbar.menuOpen() && toolbar.languageMenu().getParent() != null) {
            layoutLanguageMenu(safe);
        }
    }

    private void layoutLanguageMenu(Rect safe) {
        View menu = toolbar.languageMenu();
        int width = Math.min(dp(146), safe.width());
        menu.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(safe.height(), View.MeasureSpec.AT_MOST));
        Rect bounds = ToolbarPosition.placeMenu(safe, toolbarBounds, toolbar.languageOffset(),
                width, menu.getMeasuredHeight(), dp(6));
        WindowManager.LayoutParams params = toolWindowParams();
        params.width = bounds.width();
        params.height = bounds.height();
        params.x = bounds.left;
        params.y = bounds.top;
        toolbar.setMenuBackdrop(backdrop, bounds);
        int anchor = toolbarBounds.left + toolbar.languageCenter() - bounds.left;
        menu.setPivotX(Math.max(0, Math.min(bounds.width(), anchor)));
        menu.setPivotY(bounds.top < toolbarBounds.top ? bounds.height() : 0);
        if (menu.getParent() == null) {
            windows.addView(menu, params);
        } else {
            windows.updateViewLayout(menu, params);
        }
    }

    private void removeLanguageMenu() {
        if (toolbar != null && toolbar.languageMenu().getParent() != null) {
            View menu = toolbar.languageMenu();
            toolbar.cancelMenuMotion();
            windows.removeViewImmediate(menu);
        }
    }

    private void dismissLanguageMenu() {
        if (toolbar.languageMenu().getParent() != null) {
            toolbar.animateLanguageMenu(false, false, () -> {
                removeLanguageMenu();
                resumeTranslationAfterToolbar();
            });
        }
    }

    private Rect toolbarMask() {
        Rect mask = new Rect(toolbarBounds);
        mask.inset(-dp(10), -dp(12));
        return mask;
    }

    private int dp(int value) {
        return Math.round(value * overlay.getResources().getDisplayMetrics().density);
    }

    private boolean toolbarInteracting() {
        return toolbar != null && (draggingToolbar || toolbar.menuOpen()
                || toolbar.languageMenu().getParent() != null);
    }

    @Override
    public void toolbarMenuChanged(boolean open) {
        if (dismissingTools) {
            return;
        }
        if (open) {
            boolean newlyAttached = toolbar.languageMenu().getParent() == null;
            pauseTranslationForToolbar();
            layoutLanguageMenu(toolbarTravelBounds());
            toolbar.animateLanguageMenu(true, newlyAttached, null);
        } else {
            dismissLanguageMenu();
        }
    }

    @Override
    public void toolbarDragStarted() {
        if (dismissingTools) {
            return;
        }
        exposedToolbar = translating && lastScan != null ? toolbarMask() : null;
        draggingToolbar = true;
        pauseTranslationForToolbar();
    }

    @Override
    public void moveToolbar(float dx, float dy) {
        if (!draggingToolbar || dismissingTools) {
            return;
        }
        toolbarPosition.move(toolbarTravelBounds(), toolbar.getMeasuredWidth(), toolbar.getMeasuredHeight(), dx, dy);
        layoutToolbar();
    }

    @Override
    public void toolbarDragFinished() {
        draggingToolbar = false;
        resumeTranslationAfterToolbar();
    }

    private void pauseTranslationForToolbar() {
        if (!translating) {
            return;
        }
        refreshStart = 0;
        session++;
        capture.cancelRequest();
        main.removeCallbacks(sampleNext);
        resetPreview();
        translationInFlight = false;
        canvas.suppressCaptionsIn(null);
        canvas.setVisibility(View.VISIBLE);
    }

    private void resumeTranslationAfterToolbar() {
        if (!translating || dismissingTools || toolbarInteracting()) {
            return;
        }
        if (lastScan != null) {
            drawTranslation(lastScan.sample().frame(), lastScan.captions());
        } else {
            scheduleSample(CAPTION_COMPOSITION_MS);
        }
    }

    @Override
    public void toggleTranslation() {
        if (!dismissingTools) {
            enterMode(!translating);
        }
    }

    private void captureResized() {
        if (toolbar != null && !dismissingTools && resultsSheet == null) {
            backdrop = null;
            layoutToolbar();
            enterMode(translating);
            toolbar.reveal();
        }
    }

    private void enterMode(boolean translate) {
        refreshStart = 0;
        session++;
        capture.cancelRequest();
        main.removeCallbacks(sampleNext);
        boolean wasVisible = canvas.getVisibility() == View.VISIBLE;
        canvas.animate().cancel();
        canvas.setAlpha(1f);
        canvas.setVisibility(View.INVISIBLE);
        translating = translate;
        translationInFlight = false;
        searchInFlight = false;
        lastScan = null;
        exposedToolbar = null;
        resetPreview();
        retryTranslationAt = 0;
        toolbar.update(target, translating);
        if (translating) {
            canvasParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            canvasParams.alpha = passThroughOpacity;
            canvas.showCaptions(null, List.of());
        } else {
            canvasParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            canvasParams.alpha = 1f;
            canvas.showSelection();
        }
        windows.updateViewLayout(canvas, canvasParams);

        if (translate) {
            sample(wasVisible);
        } else if (pauseCapture()) {
            canvas.setVisibility(View.VISIBLE);
        }
    }

    @Override
    public void changeLanguage(String language) {
        if (dismissingTools || target.equals(language)) {
            return;
        }
        target = language;
        getSharedPreferences("settings", MODE_PRIVATE).edit().putString("target", language).apply();
        toolbar.update(target, translating);
        if (translating) {
            enterMode(true);
        }
    }

    private void sample(boolean priorOverlayChanged) {
        if (capture == null || toolbar == null || dismissingTools || localUpdate != null
                || !translating || toolbarInteracting()) {
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            close();
            return;
        }
        if (previewBounds != null && canvas.getVisibility() == View.VISIBLE) {
            onProjectedFrame();
            return;
        }
        captureCleanFrame(priorOverlayChanged);
    }

    private void onProjectedFrame() {
        schedulePreview(SystemClock.uptimeMillis());
    }

    private void schedulePreview(long when) {
        if (firstPreviewFrame == Long.MAX_VALUE || localUpdate != null || previewBounds == null
                || toolbarInteracting() || canvas.getVisibility() != View.VISIBLE) {
            return;
        }
        long at = Math.max(when, previewAllowedAt);
        if (at >= previewScheduledAt) {
            return;
        }
        main.removeCallbacks(previewTick);
        previewScheduledAt = at;
        main.postAtTime(previewTick, at);
    }

    private void resetPreview() {
        main.removeCallbacks(previewTick);
        previewScheduledAt = Long.MAX_VALUE;
        previewBounds = null;
        if (canvas != null) canvas.afterNextDraw(null);
        pendingRegion = null;
        localUpdate = null;
        quietRegion = null;
        screenChanges.reset();
    }

    private void checkVisibleTranslation() {
        previewScheduledAt = Long.MAX_VALUE;
        if (capture == null || localUpdate != null || previewBounds == null || toolbarInteracting()
                || canvas.getVisibility() != View.VISIBLE) {
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            close();
            return;
        }
        long now = SystemClock.uptimeMillis();
        previewAllowedAt = now + MIN_PREVIEW_INTERVAL_MS;
        int[] preview = capture.samplePreview(previewBounds, toolbarMask(), firstPreviewFrame);
        if (preview != null) {
            ScreenChangeDetector.Region change = screenChanges.settledChange(preview, now);
            if (pendingRegion != null) {
                Rect region = pendingRegion;
                pendingRegion = null;
                refreshPatch(region, preview, true);
                return;
            }
            if (exposedToolbar != null) {
                Rect exposed = exposedToolbar;
                exposedToolbar = null;
                if (lastScan != null && !toolbarMask().contains(exposed) && exposed.intersect(previewBounds)) {
                    refreshLocalRegion(toPreviewRegion(exposed, previewBounds), preview);
                    return;
                }
            }
            if (change != null) {
                if (change.local() && lastScan != null) {
                    if (now < quietUntil && overlaps(change, quietRegion)) {
                        schedulePreview(quietUntil);
                    } else {
                        refreshLocalRegion(change, preview);
                    }
                    return;
                }
                refreshStart = now;
                fullPasses = 0;
                reusedBlocks = 0;
                boolean hasCaptions = canvas.hasCaptions();
                if (hasCaptions) {
                    canvas.setVisibility(View.INVISIBLE);
                }
                captureCleanFrame(hasCaptions);
                return;
            }
        }
        schedulePreview(screenChanges.nextConfirmationAt());
    }

    private void refreshLocalRegion(ScreenChangeDetector.Region change, int[] preview) {
        ScreenCanvas.Frame reference = lastScan.sample().frame();
        refreshPatch(patchBounds(change, reference.bitmap().getWidth(), reference.bitmap().getHeight()), preview, false);
    }

    private void refreshPatch(Rect area, int[] preview, boolean restore) {
        ScreenCanvas.Frame reference = lastScan.sample().frame();
        int width = reference.bitmap().getWidth();
        int height = reference.bitmap().getHeight();
        ScreenChangeDetector.Region grid = patchGrid(area, width, height);
        LocalUpdate update = new LocalUpdate(area, grid, preview, restore);
        localUpdate = update;
        boolean hidesCaptions = lastScan.captions().stream()
                .anyMatch(caption -> Rect.intersects(area, caption.bounds()));
        if (hidesCaptions) {
            canvas.suppressCaptionsIn(area);
        }

        capture.requestFrame(hidesCaptions, frame -> {
            if (localUpdate != update) {
                return;
            }
            if (hidesCaptions) {
                firstPreviewFrame = capture.nextFrameNumber();
                previewAllowedAt = SystemClock.uptimeMillis() + CAPTION_COMPOSITION_MS;
                canvas.suppressCaptionsIn(null);
            }
            ScreenCanvas.Frame clean = frame == null ? null : excludeSystemBarsAndToolbar(frame);
            if (clean == null || !clean.bounds().equals(reference.bounds())
                    || clean.bitmap().getWidth() != width || clean.bitmap().getHeight() != height) {
                finishLocalRegion(update, false, false);
                return;
            }
            Bitmap patch = Bitmap.createBitmap(clean.bitmap(), area.left, area.top, area.width(), area.height());
            recognizeLocalRegion(update, patch);
        });
    }

    private Rect patchBounds(ScreenChangeDetector.Region change, int width, int height) {
        Rect area = new Rect(change.left() * width / ScreenChangeDetector.WIDTH,
                change.top() * height / ScreenChangeDetector.HEIGHT,
                (int) Math.ceil(change.right() * (double) width / ScreenChangeDetector.WIDTH),
                (int) Math.ceil(change.bottom() * (double) height / ScreenChangeDetector.HEIGHT));
        int padding = Math.max(2, width / 180);
        area.inset(-padding, -padding);
        expandToBlocks(area, lastScan.blocks());
        area.intersect(0, 0, width, height);
        return area;
    }

    // Include complete OCR blocks so replacing a patch never cuts a caption in two.
    private static void expandToBlocks(Rect area, List<ScreenText.Block> blocks) {
        boolean expanded;
        do {
            expanded = false;
            for (ScreenText.Block block : blocks) {
                if (Rect.intersects(area, block.bounds()) && !area.contains(block.bounds())) {
                    area.union(block.bounds());
                    expanded = true;
                }
            }
        } while (expanded);
    }

    private static ScreenChangeDetector.Region patchGrid(Rect area, int width, int height) {
        return new ScreenChangeDetector.Region(
                Math.max(0, area.left * ScreenChangeDetector.WIDTH / width - 1),
                Math.max(0, area.top * ScreenChangeDetector.HEIGHT / height - 1),
                Math.min(ScreenChangeDetector.WIDTH,
                        (int) Math.ceil(area.right * (double) ScreenChangeDetector.WIDTH / width) + 1),
                Math.min(ScreenChangeDetector.HEIGHT,
                        (int) Math.ceil(area.bottom * (double) ScreenChangeDetector.HEIGHT / height) + 1));
    }

    private void recognizeLocalRegion(LocalUpdate update, Bitmap patch) {
        Rect area = update.area();
        text().recognize(patch).addOnCompleteListener(ocr -> {
            if (localUpdate != update) {
                return;
            }
            if (!ocr.isSuccessful()) {
                Log.w("ScreenRelay", "Could not read the changed screen region", ocr.getException());
                finishLocalRegion(update, false, false);
                return;
            }
            List<ScreenText.Block> blocks = new ArrayList<>();
            for (ScreenText.Block block : ocr.getResult()) {
                blocks.add(block.at(offset(block.bounds(), area)));
            }
            List<ScreenText.Block> previous = lastScan.blocks().stream()
                    .filter(block -> Rect.intersects(area, block.bounds())).toList();
            Bitmap before = lastScan.sample().frame().bitmap();
            int[] oldPixels = new int[area.width() * 8];
            int[] newPixels = new int[oldPixels.length];
            blocks = ScreenText.restoreUnchanged(blocks, previous, box -> {
                if (!area.contains(box)) return false;
                for (int y = box.top; y < box.bottom; y += 8) {
                    int rows = Math.min(8, box.bottom - y);
                    int width = box.width();
                    before.getPixels(oldPixels, 0, width, box.left, y, width, rows);
                    patch.getPixels(newPixels, 0, width, box.left - area.left, y - area.top, width, rows);
                    if (!java.util.Arrays.equals(oldPixels, 0, width * rows, newPixels, 0, width * rows)) {
                        return false;
                    }
                }
                return true;
            });
            if (!update.restore() && sameTextAndPosition(previous, blocks)
                    && lastScan.captions().stream().noneMatch(caption -> Rect.intersects(area, caption.bounds())
                            && backgroundChanged(caption.bounds(), area, patch))) {
                finishLocalRegion(update, false, true);
                return;
            }

            // Compare neighbours in full-screen coordinates, including headings outside the crop.
            lastScan.blocks().stream().filter(block -> !Rect.intersects(area, block.bounds()))
                    .forEach(blocks::add);
            blocks.sort(Comparator.comparingInt((ScreenText.Block block) -> block.bounds().top)
                    .thenComparingInt(block -> block.bounds().left));
            text().translatePage(blocks, target, previous, true).addOnCompleteListener(translated -> {
                if (localUpdate != update) {
                    return;
                }
                if (!translated.isSuccessful()) {
                    Log.w("ScreenRelay", "Could not translate the changed screen region", translated.getException());
                    finishLocalRegion(update, false, false);
                    return;
                }
                int[] newest = capture.samplePreview(previewBounds, toolbarMask(), firstPreviewFrame);
                if (newest != null && (ScreenChangeDetector.isWideChange(update.before(), newest, update.grid())
                        || ScreenChangeDetector.changedInside(update.before(), newest, update.grid()))) {
                    finishLocalRegion(update, false, false);
                    return;
                }
                replaceRegion(update, patch, translated.getResult());
            });
        });
    }

    private boolean backgroundChanged(Rect box, Rect area, Bitmap patch) {
        Bitmap previous = lastScan.sample().frame().bitmap();
        Rect local = new Rect(box);
        if (!local.intersect(area)) {
            return false;
        }
        int changes = 0;
        for (int y = local.top; y < local.bottom; y += Math.max(1, local.height() / 6)) {
            for (int x = local.left; x < local.right; x += Math.max(1, local.width() / 10)) {
                if (ScreenChangeDetector.difference(previous.getPixel(x, y),
                        patch.getPixel(x - area.left, y - area.top)) > 24 && ++changes >= 8) {
                    return true;
                }
            }
        }
        return false;
    }

    private void replaceRegion(LocalUpdate update, Bitmap patch, List<ScreenText.Block> blocks) {
        Rect area = update.area();
        ScreenCanvas.Frame previous = lastScan.sample().frame();
        Bitmap merged = previous.bitmap().copy(Bitmap.Config.ARGB_8888, true);
        if (merged == null) {
            finishLocalRegion(update, false, false);
            return;
        }
        new Canvas(merged).drawBitmap(patch, area.left, area.top, null);
        List<ScreenText.Caption> captions = ScreenText.captions(blocks);
        ScreenCanvas.Frame frame = new ScreenCanvas.Frame(merged, previous.bounds());
        screenChanges.expectOverlay(update.before(), update.grid());
        // A changed heading can also change a nearby label outside this patch.
        // Only mark captions added, removed or replaced by this update.
        includeCaptionAreas(frame, lastScan.captions(), captions);
        includeCaptionAreas(frame, captions, lastScan.captions());
        lastScan = new Scan(new Sample(frame, fingerprint(merged)), captions, blocks);
        if (!blocks.isEmpty()) {
            String language = target;
            ProjectionCapture owner = capture;
            worker.execute(() -> {
                PageHistory.Key key = pageKey(language, merged);
                main.post(() -> {
                    if (owner == capture) history.remember(key, blocks);
                });
            });
        }
        waitForCaptionDraw();
        canvas.updateCaptions(frame, captions);
        finishLocalRegion(update, true, true);
    }

    private void finishLocalRegion(LocalUpdate update, boolean redrawn, boolean inspected) {
        localUpdate = null;
        if (redrawn) return; // The draw callback resumes preview sampling.
        if (inspected) {
            screenChanges.updateRegion(update.before(), update.grid());
        }
        quietRegion = update.grid();
        quietUntil = SystemClock.uptimeMillis() + UNCHANGED_REGION_RETRY_MS;
        onProjectedFrame();
    }

    private static Rect offset(Rect bounds, Rect area) {
        Rect shifted = new Rect(bounds);
        shifted.offset(area.left, area.top);
        return shifted;
    }

    private static boolean overlaps(ScreenChangeDetector.Region a, ScreenChangeDetector.Region b) {
        return b != null && a.left() < b.right() && a.right() > b.left()
                && a.top() < b.bottom() && a.bottom() > b.top();
    }

    private static boolean sameTextAndPosition(List<ScreenText.Block> oldBlocks, List<ScreenText.Block> newBlocks) {
        if (oldBlocks.size() != newBlocks.size()) {
            return false;
        }
        for (int i = 0; i < oldBlocks.size(); i++) {
            ScreenText.Block old = oldBlocks.get(i);
            ScreenText.Block changed = newBlocks.get(i);
            Rect a = old.bounds();
            Rect b = changed.bounds();
            if (!old.text().equals(changed.text())
                    || !old.style().equals(changed.style()) || old.lineCount() != changed.lineCount() || Math.abs(a.left - b.left) > 3
                    || Math.abs(a.top - b.top) > 3 || Math.abs(a.right - b.right) > 3
                    || Math.abs(a.bottom - b.bottom) > 3) {
                return false;
            }
        }
        return true;
    }

    private void captureCleanFrame(boolean priorOverlayChanged) {
        long currentSession = session;
        capture.requestFrame(priorOverlayChanged, frame -> {
            if (toolbar == null || session != currentSession) {
                return;
            }
            if (frame == null) {
                canvas.setVisibility(View.VISIBLE);
                // Allow the system time to recompose captions before checking again.
                firstPreviewFrame = capture.nextFrameNumber();
                previewAllowedAt = SystemClock.uptimeMillis() + CAPTION_COMPOSITION_MS;
                scheduleSample(SAMPLE_INTERVAL_MS);
                return;
            }
            scheduleSample(SAMPLE_INTERVAL_MS);
            acceptTranslationFrame(frame);
        });
    }

    private void scheduleSample(long delay) {
        main.removeCallbacks(sampleNext);
        main.postDelayed(sampleNext, delay);
    }

    private void acceptTranslationFrame(ScreenCanvas.Frame frame) {
        updateBackdrop(frame, toolbarMask());
        ScreenCanvas.Frame content = excludeSystemBarsAndToolbar(frame);
        if (content == null) {
            return;
        }
        Sample latestSample = new Sample(content, fingerprint(content.bitmap()));
        if (lastScan != null && content.bounds().equals(lastScan.sample().frame().bounds())) {
            ScreenChangeDetector.Region change = ScreenChangeDetector.cleanChange(
                    latestSample.pixels(), lastScan.sample().pixels());
            if (change == null) {
                lastScan = new Scan(latestSample, lastScan.captions(), lastScan.blocks());
                drawTranslation(content, lastScan.captions());
                return;
            }
            if (change.local()) {
                Rect area = patchBounds(change, content.bitmap().getWidth(), content.bitmap().getHeight());
                List<ScreenText.Caption> stable = lastScan.captions().stream()
                        .filter(caption -> !Rect.intersects(area, caption.bounds())).toList();
                // Keep decisions for matching, but do not draw them until the patch is verified.
                // Keep the original pixels paired with their OCR until the patch is committed.
                lastScan = new Scan(lastScan.sample(), stable, lastScan.blocks());
                drawTranslation(content, stable);
                pendingRegion = area;
                return;
            }
        }

        resetPreview();
        canvas.showCaptions(null, List.of());
        canvas.setVisibility(View.VISIBLE);
        if (!translationInFlight && SystemClock.uptimeMillis() >= retryTranslationAt) {
            translate(latestSample);
        }
    }

    private ScreenCanvas.Frame excludeSystemBarsAndToolbar(ScreenCanvas.Frame frame) {
        Rect content = safeDisplay(frame.bounds());
        ScreenCanvas.Frame cropped = cropFrame(frame, content);
        if (cropped == null) {
            return null;
        }
        // Preview needs a shadow margin. For OCR, mask just the visible controls
        // so the padding cannot cut through a row of labels below the toolbar.
        Rect excluded = new Rect(toolbarBounds);
        excluded.left += toolbar.getPaddingLeft();
        excluded.right -= toolbar.getPaddingRight();
        excluded.top += toolbar.getPaddingTop();
        excluded.bottom -= toolbar.getPaddingBottom();
        if (!excluded.intersect(cropped.bounds())) {
            return cropped;
        }
        Bitmap bitmap = cropped.bitmap();
        Rect pixels = pixelsInFrame(cropped, excluded);
        if (!bitmap.isMutable()) {
            bitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true);
        }
        if (bitmap == null) {
            return null;
        }
        new Canvas(bitmap).drawRect(pixels, captureMask);
        return new ScreenCanvas.Frame(bitmap, cropped.bounds());
    }

    private static ScreenCanvas.Frame cropFrame(ScreenCanvas.Frame frame, Rect area) {
        Rect bounds = new Rect(area);
        if (!bounds.intersect(frame.bounds())) {
            return null;
        }
        Rect pixels = pixelsInFrame(frame, bounds);
        if (pixels.isEmpty()) {
            return null;
        }
        return new ScreenCanvas.Frame(Bitmap.createBitmap(frame.bitmap(), pixels.left, pixels.top,
                pixels.width(), pixels.height()), bounds);
    }

    private static Rect pixelsInFrame(ScreenCanvas.Frame frame, Rect area) {
        Rect screen = frame.bounds();
        float x = (float) frame.bitmap().getWidth() / screen.width();
        float y = (float) frame.bitmap().getHeight() / screen.height();
        return new Rect(Math.round((area.left - screen.left) * x), Math.round((area.top - screen.top) * y),
                Math.round((area.right - screen.left) * x), Math.round((area.bottom - screen.top) * y));
    }

    private static ScreenChangeDetector.Region toPreviewRegion(Rect area, Rect bounds) {
        return new ScreenChangeDetector.Region(
                (area.left - bounds.left) * ScreenChangeDetector.WIDTH / bounds.width(),
                (area.top - bounds.top) * ScreenChangeDetector.HEIGHT / bounds.height(),
                (int) Math.ceil((area.right - bounds.left) * (double) ScreenChangeDetector.WIDTH / bounds.width()),
                (int) Math.ceil((area.bottom - bounds.top) * (double) ScreenChangeDetector.HEIGHT / bounds.height()));
    }

    private static PageHistory.Key pageKey(String target, Bitmap image) {
        int width = image.getWidth();
        return PageHistory.Key.read(target, width, image.getHeight(),
                (y, rows, buffer) -> image.getPixels(buffer, 0, width, 0, y, width, rows));
    }

    private void translate(Sample sample) {
        main.removeCallbacks(sampleNext);
        translationInFlight = true;
        long currentSession = session;
        String language = target;
        Bitmap image = sample.frame().bitmap();
        Scan previous = lastScan;
        worker.execute(() -> {
            PageHistory.Key key = pageKey(language, image);
            ScrollReuse match = TranslationOptions.SCROLL && previous != null
                    && previous.sample().frame().bounds().equals(sample.frame().bounds())
                    ? ScrollReuse.compare(previous.sample().frame().bitmap(), image, previous.blocks()) : null;
            main.post(() -> {
                if (toolbar == null || currentSession != session) return;
                PageHistory.Page<ScreenText.Block> saved = history.closest(key);
                if (saved != null && key.identical(saved.key()) && ScreenText.complete(saved.blocks())) {
                    reusedBlocks = saved.blocks().size();
                    finishTranslation(sample, currentSession, key, saved.blocks());
                } else {
                    recognizeFrame(sample, currentSession, key, match, saved);
                }
            });
        });
    }

    private Task<List<ScreenText.Block>> recognizeStrips(Bitmap image, ScrollReuse match) {
        int width = image.getWidth();
        // Batch the two exposed strips in a single OCR pass. Reject any block bridging the gutter.
        int gutter = Math.max(48, image.getHeight() / 25);
        int lowerStart = match.top() + gutter;
        Bitmap strips = Bitmap.createBitmap(width, lowerStart + image.getHeight() - match.bottom(),
                Bitmap.Config.ARGB_8888);
        Canvas batch = new Canvas(strips);
        batch.drawColor(0xffffffff);
        Rect upper = new Rect(0, 0, width, match.top());
        Rect lower = new Rect(0, match.bottom(), width, image.getHeight());
        batch.drawBitmap(image, upper, upper, null);
        batch.drawBitmap(image, lower, new Rect(0, lowerStart, width, strips.getHeight()), null);
        return text().recognize(strips).onSuccessTask(blocks -> {
            List<ScreenText.Block> all = new ArrayList<>(match.retained());
            for (ScreenText.Block block : blocks) {
                Rect box = new Rect(block.bounds());
                if (box.top >= lowerStart) {
                    box.offset(0, match.bottom() - lowerStart);
                } else if (box.bottom > match.top()) {
                    return Tasks.forException(new IllegalStateException("Uncertain strip boundary"));
                }
                all.add(block.at(box));
            }
            all.sort(Comparator.comparingInt((ScreenText.Block block) -> block.bounds().top)
                    .thenComparingInt(block -> block.bounds().left));
            return Tasks.forResult(all);
        });
    }

    private Task<List<ScreenText.Block>> recognizeAfterToggle(Bitmap image, PageHistory.Key key,
            PageHistory.Page<ScreenText.Block> saved) {
        PageHistory.Band band = key.changedBand(saved.key());
        if (band == null) {
            fullPasses++;
            return text().recognize(image);
        }
        Rect area = new Rect(0, band.top(), image.getWidth(), band.bottom());
        expandToBlocks(area, saved.blocks());
        if (area.top < 0 || area.bottom > image.getHeight() || area.height() * 2 > image.getHeight()) {
            fullPasses++;
            return text().recognize(image);
        }
        Bitmap patch = Bitmap.createBitmap(image, 0, area.top, image.getWidth(), area.height());
        List<ScreenText.Block> blocks = new ArrayList<>();
        for (ScreenText.Block old : saved.blocks()) {
            if (!Rect.intersects(area, old.bounds())) blocks.add(old);
        }
        reusedBlocks = blocks.size();
        long currentSession = session;
        return text().recognize(patch).continueWithTask(changed -> {
            if (!changed.isSuccessful()) {
                if (session != currentSession || toolbar == null) return changed;
                fullPasses++;
                reusedBlocks = 0;
                return text().recognize(image);
            }
            for (ScreenText.Block block : changed.getResult()) {
                blocks.add(block.at(offset(block.bounds(), area)));
            }
            return Tasks.forResult(blocks);
        });
    }

    private void recognizeFrame(Sample sample, long currentSession, PageHistory.Key key, ScrollReuse match,
            PageHistory.Page<ScreenText.Block> saved) {
        String language = key.target();
        Bitmap image = sample.frame().bitmap();
        reusedBlocks = match == null ? 0 : match.retained().size();
        Task<List<ScreenText.Block>> recognition;
        if (match != null) {
            recognition = recognizeStrips(image, match);
        } else if (lastScan == null && saved != null) {
            recognition = recognizeAfterToggle(image, key, saved);
        } else {
            fullPasses++;
            recognition = text().recognize(image);
        }
        recognition.addOnCompleteListener(ocr -> {
            if (toolbar == null || session != currentSession) {
                return;
            }
            if (!ocr.isSuccessful()) {
                if (match != null) {
                    recognizeFrame(sample, currentSession, key, null, saved);
                    return;
                }
                Log.w("ScreenRelay", "OCR could not read the selected display", ocr.getException());
                translationFailed("Chưa nhận dạng được chữ trên màn hình.");
                return;
            }
            List<ScreenText.Block> previous = lastScan != null
                    && lastScan.sample().frame().bounds().equals(sample.frame().bounds())
                    ? lastScan.blocks() : List.of();
            List<ScreenText.Block> blocks = ocr.getResult();
            if (saved != null) {
                blocks = ScreenText.restoreUnchanged(blocks, saved.blocks(), box ->
                        (match == null || box.bottom <= match.top() || box.top >= match.bottom())
                                && key.unchanged(saved.key(), box.left, box.top, box.right, box.bottom));
            }
            text().translatePage(blocks, language, previous, false).addOnCompleteListener(result -> {
                if (toolbar == null || session != currentSession) {
                    return;
                }
                if (!result.isSuccessful()) {
                    Log.w("ScreenRelay", "Local translation failed for target " + language, result.getException());
                    translationFailed("Chưa tải được mô hình dịch " + ("vi".equals(language) ? "tiếng Việt" : "tiếng Anh") + ".");
                    return;
                }
                finishTranslation(sample, currentSession, key, result.getResult());
            });
        });
    }

    private void finishTranslation(Sample sample, long currentSession, PageHistory.Key key,
            List<ScreenText.Block> blocks) {
        translationInFlight = false;
        List<ScreenText.Caption> captions = ScreenText.captions(blocks);
        history.remember(key, blocks);
        lastScan = new Scan(sample, captions, blocks);
        // Validate even a cache hit against the latest frame in case the user scrolled.
        capture.requestFrame(false, newest -> {
            if (toolbar == null || session != currentSession) return;
            scheduleSample(SAMPLE_INTERVAL_MS);
            if (newest != null) acceptTranslationFrame(newest);
        });
    }

    private void translationFailed(String message) {
        translationInFlight = false;
        retryTranslationAt = SystemClock.uptimeMillis() + 3000;
        scheduleSample(3000);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void includeCaptionAreas(ScreenCanvas.Frame frame, List<ScreenText.Caption> captions,
            List<ScreenText.Caption> other) {
        int width = frame.bitmap().getWidth();
        int height = frame.bitmap().getHeight();
        Rect bounds = new Rect(0, 0, width, height);
        Set<ScreenText.Caption> retained = Collections.newSetFromMap(new IdentityHashMap<>());
        if (other != null) retained.addAll(other);
        for (ScreenText.Caption caption : captions) {
            if (retained.contains(caption)) continue;
            Rect box = new Rect(caption.bounds());
            // Allow a pixel of rounding between the cropped bitmap and projection.
            box.inset(-1, -1);
            if (box.intersect(bounds)) {
                screenChanges.includeOverlay(toPreviewRegion(box, bounds));
            }
        }
    }

    private void waitForCaptionDraw() {
        firstPreviewFrame = Long.MAX_VALUE;
        canvas.afterNextDraw(() -> {
            firstPreviewFrame = capture.nextFrameNumber();
            previewAllowedAt = SystemClock.uptimeMillis();
            screenChanges.overlayDrawn(previewAllowedAt);
        });
    }

    private void drawTranslation(ScreenCanvas.Frame frame, List<ScreenText.Caption> captions) {
        resetPreview();
        main.removeCallbacks(sampleNext);
        previewBounds = frame.bounds();
        previewAllowedAt = SystemClock.uptimeMillis();
        firstPreviewFrame = capture.nextFrameNumber() - 1;
        if (!captions.isEmpty()) {
            int[] before = capture.samplePreview(previewBounds, toolbarMask(), firstPreviewFrame);
            screenChanges.expectOverlay(before, null);
            includeCaptionAreas(frame, captions, null);
            waitForCaptionDraw();
        }
        canvas.showCaptions(frame, captions);
        canvas.setVisibility(View.VISIBLE);
        if (refreshStart != 0 && (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            Log.d("ScreenRelay", "refresh_ms=" + (SystemClock.uptimeMillis() - refreshStart)
                    + " full=" + fullPasses + " reused=" + reusedBlocks);
        }
        refreshStart = 0;
        onProjectedFrame();
    }

    private static int[] fingerprint(Bitmap bitmap) {
        int width = ScreenChangeDetector.WIDTH;
        int height = ScreenChangeDetector.HEIGHT;
        Bitmap thumbnail = Bitmap.createScaledBitmap(bitmap, width, height, true);
        int[] pixels = new int[width * height];
        thumbnail.getPixels(pixels, 0, width, 0, 0, width, height);
        if (thumbnail != bitmap) {
            thumbnail.recycle();
        }
        return pixels;
    }

    private ScreenText text() {
        if (screenText == null) {
            screenText = new ScreenText();
        }
        return screenText;
    }

    private void searchSelection(Rect area) {
        if (searchInFlight || translating || dismissingTools || draggingToolbar) {
            if (!translating && !searchInFlight) {
                canvas.showSelection();
            }
            return;
        }
        searchInFlight = true;
        if (toolbar.menuOpen() || toolbar.languageMenu().getParent() != null) {
            removeLanguageMenu();
            toolbar.resetMenu();
        }
        toolbar.setVisibility(View.INVISIBLE);
        captureSelection(area, session, true);
    }

    private void captureSelection(Rect area, long currentSession, boolean retry) {
        // Capture before showing the sheet, including when the selection is near the bottom.
        capture.requestFrame(true, frame -> {
            if (toolbar == null || session != currentSession) {
                return;
            }
            if (!pauseCapture()) {
                return;
            }
            if (frame == null && retry) {
                Log.w("ScreenRelay", "No selection frame, restarting capture once");
                captureSelection(area, currentSession, false);
                return;
            }
            ScreenCanvas.Frame crop = frame == null ? null : cropFrame(frame, area);
            showResults(area, crop);
        });
    }

    private void showResults(Rect area, ScreenCanvas.Frame crop) {
        LensContent content = new LensContent(overlay);
        ResultsSheet sheet = new ResultsSheet(overlay, content, area, this::detachTools, this::resumeSelection);
        WindowManager.LayoutParams params = toolWindowParams();
        params.width = WindowManager.LayoutParams.MATCH_PARENT;
        params.height = WindowManager.LayoutParams.MATCH_PARENT;
        params.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        try {
            windows.addView(sheet, params);
        } catch (WindowManager.BadTokenException | WindowManager.InvalidDisplayException | SecurityException failure) {
            Log.w("ScreenRelay", "Unable to attach search results", failure);
            if (Settings.canDrawOverlays(this)) {
                resumeSelection();
                Toast.makeText(this, "Chưa mở được bảng kết quả. Hãy khoanh lại.", Toast.LENGTH_SHORT).show();
            } else {
                close();
            }
            return;
        }
        resultsSheet = sheet;
        canvas.setVisibility(View.INVISIBLE);
        if (crop == null) {
            content.showFailure("Chưa lấy được ảnh. Kéo xuống để khoanh lại.");
            return;
        }
        worker.execute(() -> {
            byte[] photo;
            try {
                photo = LensContent.encode(crop.bitmap());
            } catch (RuntimeException failure) {
                Log.w("ScreenRelay", "Unable to encode selection", failure);
                main.post(() -> {
                    if (resultsSheet == sheet) {
                        content.showFailure("Chưa xử lý được ảnh. Kéo xuống để khoanh lại.");
                    }
                });
                return;
            }
            main.post(() -> {
                if (resultsSheet != sheet) {
                    return;
                }
                try {
                    content.load(photo);
                } catch (RuntimeException failure) {
                    Log.w("ScreenRelay", "Unable to load Lens WebView", failure);
                    content.showFailure("Chưa mở được Google Lens. Kéo xuống để khoanh lại.");
                }
            });
        });
    }

    private void removeResults() {
        if (resultsSheet != null) {
            ResultsSheet sheet = resultsSheet;
            resultsSheet = null;
            windows.removeViewImmediate(sheet);
        }
        searchInFlight = false;
    }

    private void resumeSelection() {
        removeResults();
        layoutToolbar();
        canvas.showSelection();
        canvas.setVisibility(View.VISIBLE);
        toolbar.reveal();
    }

    public void close() {
        releaseSession();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void dismissTools() {
        if (toolbar == null || dismissingTools) {
            return;
        }
        dismissingTools = true;
        dismissLanguageMenu();
        refreshStart = 0;
        session++;
        main.removeCallbacks(sampleNext);
        resetPreview();
        if (!pauseCapture()) {
            return;
        }
        canvas.animate().cancel();
        if (ValueAnimator.areAnimatorsEnabled()) {
            canvas.animate().alpha(0f).setDuration(150).start();
        }
        toolbar.dismiss(this::detachTools);
    }

    private boolean pauseCapture() {
        if (capture != null) {
            try {
                capture.pauseFrames();
            } catch (RuntimeException failure) {
                Log.w("ScreenRelay", "Unable to pause the screen session", failure);
                close();
                return false;
            }
        }
        return true;
    }

    private void releaseSession() {
        history.clear();
        if (active == this) {
            active = null;
        }
        detachTools();
        if (capture != null) {
            capture.close();
            capture = null;
        }
    }

    private void detachTools() {
        refreshStart = 0;
        session++;
        removeResults();
        main.removeCallbacks(sampleNext);
        removeLanguageMenu();
        if (toolbar != null && toolbar.getParent() != null) {
            windows.removeViewImmediate(toolbar);
        }
        if (canvas != null && canvas.getParent() != null) {
            canvas.animate().cancel();
            windows.removeViewImmediate(canvas);
        }
        canvas = null;
        toolbar = null;
        backdrop = null;
        toolbarBounds = null;
        exposedToolbar = null;
        draggingToolbar = false;
        dismissingTools = false;
        lastScan = null;
        resetPreview();
    }

    @Override
    public void onDestroy() {
        releaseSession();
        if (screenText != null) {
            screenText.close();
        }
        worker.shutdown();
        super.onDestroy();
    }
}
