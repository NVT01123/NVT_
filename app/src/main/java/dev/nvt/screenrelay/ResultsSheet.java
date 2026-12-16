package dev.nvt.screenrelay;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;
import android.window.OnBackInvokedDispatcher;

final class ResultsSheet extends FrameLayout implements OnBackAnimationCallback {
    private static final PathInterpolator OPEN = new PathInterpolator(0.18f, 0.88f, 0.23f, 1f);
    private static final PathInterpolator CLOSE = new PathInterpolator(0.36f, 0f, 0.72f, 0.46f);
    private OnBackInvokedDispatcher backDispatcher;
    private final FrameLayout panel;
    private final View handle;
    private final int slop;
    private final LensContent content;
    private final Runnable finish;
    private boolean previewingDismissal;
    private final Runnable resumeSelection;
    private final SelectionOutline outline;
    private final RectF localArea = new RectF();
    private final int[] origin = new int[2];
    private Rect selection;
    private boolean expanded;
    private boolean closing;
    private boolean dragging;
    private boolean fromHandle;
    private float downX;
    private float downY;
    private float startOffset;
    private float backOffset;
    private int available;
    private int previewOffset;

    ResultsSheet(Context context, LensContent content,
            Rect selection, Runnable finish, Runnable resumeSelection) {
        super(context);
        this.content = content;
        this.finish = finish;
        this.resumeSelection = resumeSelection;
        this.selection = selection;
        outline = new SelectionOutline(getResources().getDisplayMetrics().density);
        setWillNotDraw(false);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        panel = new FrameLayout(context);
        panel.setBackground(new GlassSurface(GlassSurface.Kind.RESULTS, getResources().getDisplayMetrics().density, dark, 26));
        panel.setClipToOutline(true);
        panel.setElevation(dp(10));
        panel.setClickable(true);
        addView(panel, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LayoutParams body = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        body.topMargin = dp(22);
        panel.addView(content, body);

        FrameLayout header = new FrameLayout(context);
        handle = header;
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(dark ? 0xbbe6edff : 0x99505b72);
        pill.setCornerRadius(dp(3));
        View indicator = new View(context);
        indicator.setBackground(pill);
        header.addView(indicator, new LayoutParams(dp(22), Math.round(2.5f * getResources().getDisplayMetrics().density), Gravity.CENTER));
        header.setOnClickListener(view -> settle(!this.expanded));
        panel.addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, dp(22)));
        setOnClickListener(view -> dismiss(finish));
        setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            setPadding(bars.left, bars.top + dp(6), bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        int height = panel.getHeight();
        if (closing || height == available || height <= 0) {
            return;
        }
        boolean first = available == 0;
        available = height;
        previewOffset = height - Math.round(height * 0.08f);
        dragging = false;
        panel.animate().cancel();
        if (first) {
            panel.setTranslationY(height);
            settle(expanded);
        } else {
            panel.setTranslationY(expanded ? 0 : previewOffset);
            fitContent();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (selection != null) {
            getLocationOnScreen(origin);
            localArea.set(selection);
            localArea.offset(-origin[0], -origin[1]);
            outline.draw(canvas, localArea, 1, getWidth());
        }
    }

    private void clearSelection() {
        selection = null;
        invalidate();
    }

    private void settle(boolean expand) {
        if (closing) {
            return;
        }
        expanded = expand;
        handle.setContentDescription(expand ? "Thu gọn kết quả" : "Mở rộng kết quả");
        panel.animate().cancel();
        if (expand) {
            clearSelection();
            fitContent();
        }
        panel.animate().translationY(expand ? 0 : previewOffset)
                .setInterpolator(OPEN).setDuration(300).withEndAction(this::fitContent).start();
    }

    private void fitContent() {
        // Resize the web viewport once at rest, keeping it full height during a drag.
        panel.setPadding(0, 0, 0, expanded ? 0 : previewOffset);
    }

    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallow) {
        if (expanded || !disallow) {
            super.requestDisallowInterceptTouchEvent(disallow);
        }
    }

    @Override
    public void onBackStarted(BackEvent event) {
        previewingDismissal = !closing && !content.canGoBack();
        if (previewingDismissal) {
            dragging = false;
            panel.animate().cancel();
            backOffset = panel.getTranslationY();
        }
    }

    @Override
    public void onBackProgressed(BackEvent event) {
        if (previewingDismissal && !closing) {
            panel.setTranslationY(backOffset + (available - backOffset) * event.getProgress() * 0.32f);
        }
    }

    @Override
    public void onBackCancelled() {
        if (previewingDismissal) {
            previewingDismissal = false;
            settle(expanded);
        }
    }

    @Override
    public void onBackInvoked() {
        if (closing) {
            return;
        }
        if (content.goBack()) {
            onBackCancelled();
            return;
        }
        dismiss(resumeSelection);
    }

    void closeFromShortcut() {
        dismiss(finish);
    }

    private void dismiss(Runnable afterClose) {
        if (closing) {
            return;
        }
        closing = true;
        clearSelection();
        panel.animate().cancel();
        panel.animate().translationY(available).setDuration(190).setInterpolator(CLOSE)
                .withEndAction(afterClose).start();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (closing) {
            return true;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                dragging = false;
                downX = event.getX();
                downY = event.getY();
                startOffset = panel.getTranslationY();
                float localY = downY - panel.getY();
                fromHandle = localY >= 0 && localY < Math.max(handle.getHeight(), dp(40));
            }
            case MotionEvent.ACTION_MOVE -> {
                float dy = event.getY() - downY;
                boolean fromPreview = !expanded && downY >= panel.getY();
                if ((fromHandle || fromPreview) && Math.abs(dy) > slop
                        && Math.abs(dy) > Math.abs(event.getX() - downX)) {
                    panel.animate().cancel();
                    panel.setPadding(0, 0, 0, 0);
                    dragging = true;
                    return true;
                }
            }
            default -> { }
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (closing) {
            return true;
        }
        if (!dragging) {
            return super.onTouchEvent(event);
        }
        float dy = event.getY() - downY;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE ->
                    panel.setTranslationY(Math.max(0, Math.min(available, startOffset + dy)));
            case MotionEvent.ACTION_UP -> {
                dragging = false;
                int threshold = expanded ? dp(36) : Math.min(dp(24), (available - previewOffset) / 3);
                threshold = Math.max(slop, threshold);
                if (!expanded && dy > threshold) {
                    dismiss(resumeSelection);
                } else {
                    settle(Math.abs(dy) < threshold ? expanded : dy < 0);
                }
            }
            case MotionEvent.ACTION_CANCEL -> {
                dragging = false;
                settle(expanded);
            }
            default -> { }
        }
        return true;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        backDispatcher = findOnBackInvokedDispatcher();
        if (backDispatcher != null) {
            backDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                onBackInvoked();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (backDispatcher != null) {
            backDispatcher.unregisterOnBackInvokedCallback(this);
            backDispatcher = null;
        }
        panel.animate().cancel();
        super.onDetachedFromWindow();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
