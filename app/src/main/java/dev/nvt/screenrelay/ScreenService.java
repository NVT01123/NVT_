package dev.nvt.screenrelay;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ActivityNotFoundException;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ScreenService extends Service implements ScreenToolbar.Actions {
    private static final String START = "dev.nvt.screenrelay.START_PROJECTION";
    private static final String STOP = "dev.nvt.screenrelay.STOP_PROJECTION";
    private static final String CONSENT = "projection_consent";
    private static final String CHANNEL = "screen_projection";
    private static final long SAMPLE_INTERVAL_MS = 850;
    private static final long MIN_PREVIEW_INTERVAL_MS = 65;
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
    private WindowManager.LayoutParams canvasParams;
    private WindowManager.LayoutParams toolbarParams;
    private final ToolbarPosition toolbarPosition = new ToolbarPosition();
    private final Paint captureMask = new Paint();
    private Rect toolbarBounds;
    private Rect exposedToolbar;
    private boolean draggingToolbar;
    private float passThroughOpacity;
    private String target;
    private boolean translating;
    private boolean translationInFlight;
    private boolean searchInFlight;
    private boolean dismissingTools;
    private long session;
    private long retryTranslationAt;
    private Scan lastScan;
    private Rect previewBounds;
    private long firstPreviewFrame;
    private long previewAllowedAt;
    private long previewScheduledAt = Long.MAX_VALUE;

    private record Sample(ScreenCanvas.Frame frame, int[] pixels) {}
    private record Scan(Sample sample, List<ScreenText.Caption> captions, List<ScreenText.Block> blocks) {}
    private record LocalUpdate(Rect area, ScreenChangeDetector.Region grid, int[] before) {}
    private LocalUpdate localUpdate;
    private ScreenChangeDetector.Region previewRebase;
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
            if (service.toolbar == null) {
                service.open();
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

    private void open() {
        canvas = new ScreenCanvas(overlay, passThroughOpacity, this::searchSelection);
        toolbar = new ScreenToolbar(overlay, this);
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
        toolbar.reveal();
    }

    private WindowManager.LayoutParams toolWindowParams() {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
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
        if (toolbar.getParent() != null) {
            windows.updateViewLayout(toolbar, toolbarParams);
        }
        if (toolbar.languageMenu().getParent() != null) {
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
        if (menu.getParent() == null) {
            windows.addView(menu, params);
        } else {
            windows.updateViewLayout(menu, params);
        }
    }

    private void removeLanguageMenu() {
        if (toolbar != null && toolbar.languageMenu().getParent() != null) {
            windows.removeViewImmediate(toolbar.languageMenu());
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
        return toolbar != null && (draggingToolbar || toolbar.menuOpen());
    }

    @Override
    public void toolbarMenuChanged(boolean open) {
        if (dismissingTools) {
            return;
        }
        if (open) {
            pauseTranslationForToolbar();
            layoutLanguageMenu(toolbarTravelBounds());
        } else {
            removeLanguageMenu();
            resumeTranslationAfterToolbar();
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
        if (toolbar != null && !dismissingTools) {
            layoutToolbar();
            enterMode(translating);
        }
    }

    private void enterMode(boolean translate) {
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
        if (localUpdate != null || previewBounds == null || toolbarInteracting()
                || canvas.getVisibility() != View.VISIBLE) {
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
        previewRebase = null;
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
            if (previewRebase != null) {
                screenChanges.updateRegion(preview, previewRebase);
                previewRebase = null;
            }
            ScreenChangeDetector.Region change = screenChanges.settledChange(preview, now);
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
                // Scrolling and other broad changes invalidate the full layout.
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
        int width = reference.bitmap().getWidth();
        int height = reference.bitmap().getHeight();
        Rect area = new Rect(change.left() * width / ScreenChangeDetector.WIDTH,
                change.top() * height / ScreenChangeDetector.HEIGHT,
                (int) Math.ceil(change.right() * (double) width / ScreenChangeDetector.WIDTH),
                (int) Math.ceil(change.bottom() * (double) height / ScreenChangeDetector.HEIGHT));
        int padding = Math.max(2, width / 180);
        area.inset(-padding, -padding);
        // Include complete OCR blocks intersected by the patch so replacing it cannot cut a caption in two.
        boolean expanded;
        do {
            expanded = false;
            for (ScreenText.Block block : lastScan.blocks()) {
                if (Rect.intersects(area, block.bounds()) && !area.contains(block.bounds())) {
                    area.union(block.bounds());
                    expanded = true;
                }
            }
        } while (expanded);
        area.intersect(0, 0, width, height);
        ScreenChangeDetector.Region grid = new ScreenChangeDetector.Region(
                Math.max(0, area.left * ScreenChangeDetector.WIDTH / width - 1),
                Math.max(0, area.top * ScreenChangeDetector.HEIGHT / height - 1),
                Math.min(ScreenChangeDetector.WIDTH,
                        (int) Math.ceil(area.right * (double) ScreenChangeDetector.WIDTH / width) + 1),
                Math.min(ScreenChangeDetector.HEIGHT,
                        (int) Math.ceil(area.bottom * (double) ScreenChangeDetector.HEIGHT / height) + 1));
        LocalUpdate update = new LocalUpdate(area, grid, preview);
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
                blocks.add(new ScreenText.Block(offset(block.bounds(), area), block.text(), block.lineHeight(),
                        block.lineCount(), block.languageHint()));
            }
            List<ScreenText.Block> previous = lastScan.blocks().stream()
                    .filter(block -> Rect.intersects(area, block.bounds())).toList();
            if (sameTextAndPosition(previous, blocks)) {
                finishLocalRegion(update, false, true);
                return;
            }

            text().translate(ocr.getResult(), target).addOnCompleteListener(translated -> {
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
                List<ScreenText.Caption> captions = new ArrayList<>();
                for (ScreenText.Caption caption : translated.getResult()) {
                    captions.add(new ScreenText.Caption(offset(caption.bounds(), area), caption.text(),
                            caption.lineHeight(), caption.lineCount()));
                }
                replaceRegion(update, patch, captions, blocks);
            });
        });
    }

    private void replaceRegion(LocalUpdate update, Bitmap patch, List<ScreenText.Caption> captions,
            List<ScreenText.Block> blocks) {
        Rect area = update.area();
        ScreenCanvas.Frame previous = lastScan.sample().frame();
        Bitmap merged = previous.bitmap().copy(Bitmap.Config.ARGB_8888, true);
        if (merged == null) {
            finishLocalRegion(update, false, false);
            return;
        }
        new Canvas(merged).drawBitmap(patch, area.left, area.top, null);
        lastScan.captions().stream().filter(caption -> !Rect.intersects(area, caption.bounds()))
                .forEach(captions::add);
        lastScan.blocks().stream().filter(block -> !Rect.intersects(area, block.bounds()))
                .forEach(blocks::add);
        blocks.sort(Comparator.comparingInt((ScreenText.Block block) -> block.bounds().top)
                .thenComparingInt(block -> block.bounds().left));
        ScreenCanvas.Frame frame = new ScreenCanvas.Frame(merged, previous.bounds());
        lastScan = new Scan(new Sample(frame, fingerprint(merged)), captions, blocks);
        firstPreviewFrame = capture.nextFrameNumber();
        canvas.showCaptions(frame, captions);
        finishLocalRegion(update, true, true);
    }

    private void finishLocalRegion(LocalUpdate update, boolean redrawn, boolean inspected) {
        localUpdate = null;
        if (inspected) {
            // Keep the old reference outside this patch. Otherwise a concurrent scroll could be lost.
            if (redrawn) {
                previewRebase = update.grid();
            } else {
                screenChanges.updateRegion(update.before(), update.grid());
            }
        }
        if (!redrawn) {
            quietRegion = update.grid();
            quietUntil = SystemClock.uptimeMillis() + UNCHANGED_REGION_RETRY_MS;
        }
        previewAllowedAt = Math.max(previewAllowedAt,
                SystemClock.uptimeMillis() + (redrawn ? CAPTION_COMPOSITION_MS : 0));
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
            if (!old.text().equals(changed.text()) || Math.abs(a.left - b.left) > 3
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
        ScreenCanvas.Frame content = excludeSystemBarsAndToolbar(frame);
        if (content == null) {
            return;
        }
        Sample latestSample = new Sample(content, fingerprint(content.bitmap()));
        if (lastScan != null && similar(latestSample, lastScan.sample())) {
            drawTranslation(latestSample.frame(), lastScan.captions());
            return;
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
        Rect excluded = toolbarMask();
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

    private void translate(Sample sample) {
        translationInFlight = true;
        long currentSession = session;
        String language = target;
        text().recognize(sample.frame().bitmap()).addOnCompleteListener(ocr -> {
            if (toolbar == null || session != currentSession) {
                return;
            }
            if (!ocr.isSuccessful()) {
                Log.w("ScreenRelay", "OCR could not read the selected display", ocr.getException());
                translationFailed("Chưa nhận dạng được chữ trên màn hình.");
                return;
            }
            text().translate(ocr.getResult(), language).addOnCompleteListener(result -> {
                if (toolbar == null || session != currentSession) {
                    return;
                }
                if (!result.isSuccessful()) {
                    Log.w("ScreenRelay", "Local translation failed for target " + language, result.getException());
                    translationFailed("Chưa tải được mô hình dịch " + ("vi".equals(language) ? "tiếng Việt" : "tiếng Anh") + ".");
                    return;
                }
                translationInFlight = false;
                Log.d("ScreenRelay", "Dịch " + language + ": OCR=" + ocr.getResult().size()
                        + ", bản dịch=" + result.getResult().size());
                lastScan = new Scan(sample, result.getResult(), ocr.getResult());
                // OCR may finish after the user has scrolled again. Validate against the newest clean frame.
                capture.requestFrame(false, newest -> {
                    if (toolbar == null || session != currentSession) {
                        return;
                    }
                    scheduleSample(SAMPLE_INTERVAL_MS);
                    if (newest != null) {
                        acceptTranslationFrame(newest);
                    }
                });
            });
        });
    }

    private void translationFailed(String message) {
        translationInFlight = false;
        retryTranslationAt = SystemClock.uptimeMillis() + 3000;
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void drawTranslation(ScreenCanvas.Frame frame, List<ScreenText.Caption> captions) {
        resetPreview();
        main.removeCallbacks(sampleNext);
        boolean hasCaptions = !captions.isEmpty();
        firstPreviewFrame = capture.nextFrameNumber() - (hasCaptions ? 0 : 1);
        previewBounds = frame.bounds();
        previewAllowedAt = SystemClock.uptimeMillis() + (hasCaptions ? CAPTION_COMPOSITION_MS : 0);
        canvas.showCaptions(frame, captions);
        canvas.setVisibility(View.VISIBLE);
        onProjectedFrame();
    }

    private static int[] fingerprint(Bitmap bitmap) {
        Bitmap thumbnail = Bitmap.createScaledBitmap(bitmap, 48, 72, true);
        int[] pixels = new int[48 * 72];
        thumbnail.getPixels(pixels, 0, 48, 0, 0, 48, 72);
        if (thumbnail != bitmap) {
            thumbnail.recycle();
        }
        return pixels;
    }

    private static boolean similar(Sample first, Sample second) {
        if (second == null || !first.frame().bounds().equals(second.frame().bounds())) {
            return false;
        }
        int[] a = first.pixels();
        int[] b = second.pixels();
        int changed = 0;
        for (int i = 0; i < a.length; i++) {
            int r = Math.abs((a[i] >> 16 & 255) - (b[i] >> 16 & 255));
            int g = Math.abs((a[i] >> 8 & 255) - (b[i] >> 8 & 255));
            int blue = Math.abs((a[i] & 255) - (b[i] & 255));
            if (Math.max(r, Math.max(g, blue)) > 20 && ++changed > 12) {
                return false;
            }
        }
        return true;
    }

    private ScreenText text() {
        if (screenText == null) {
            screenText = new ScreenText();
        }
        return screenText;
    }

    private void searchSelection(Rect area) {
        if (searchInFlight || translating || dismissingTools || toolbarInteracting()) {
            return;
        }
        searchInFlight = true;
        long currentSession = session;
        boolean hideToolbar = Rect.intersects(area, toolbarMask());
        if (hideToolbar) {
            toolbar.setVisibility(View.INVISIBLE);
        }
        // The outline has just been erased. Wait for a composed frame of the selected area.
        capture.requestFrame(true, frame -> {
            if (toolbar == null || session != currentSession) {
                return;
            }
            if (hideToolbar) {
                toolbar.reveal();
            }
            if (!pauseCapture() || toolbar == null) {
                return;
            }
            if (toolbarInteracting()) {
                searchInFlight = false;
                return;
            }
            ScreenCanvas.Frame crop = frame == null ? null : cropFrame(frame, area);
            if (crop == null) {
                searchInFlight = false;
                Toast.makeText(this, "Chưa lấy được ảnh vùng khoanh.", Toast.LENGTH_SHORT).show();
                return;
            }
            searchImage(crop.bitmap(), currentSession);
        });
    }

    private void searchImage(Bitmap crop, long currentSession) {
        worker.execute(() -> {
            Intent intent;
            try {
                intent = LensActivity.imageSearchIntent(this, crop);
            } catch (IllegalArgumentException failure) {
                intent = null;
            }
            Intent search = intent;
            main.post(() -> {
                if (toolbar == null || session != currentSession) {
                    return;
                }
                searchInFlight = false;
                if (search == null) {
                    Toast.makeText(this, "Chưa đọc được vùng ảnh đã khoanh.", Toast.LENGTH_SHORT).show();
                    return;
                }
                try {
                    startActivity(search.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    hideTools();
                } catch (ActivityNotFoundException | SecurityException failure) {
                    Toast.makeText(this, "Chưa mở được Google Lens.", Toast.LENGTH_LONG).show();
                }
            });
        });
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
        removeLanguageMenu();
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

    private void hideTools() {
        detachTools();
        pauseCapture();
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
        session++;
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
