package dev.nvt.screenrelay;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class ScreenCanvas extends View {
    record Frame(Bitmap bitmap, Rect bounds) {}

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ValueAnimator confirmation = ValueAnimator.ofFloat(0, 1);
    private final SelectionOutline outline;
    private boolean holdingSelection;
    private float lastX;
    private float lastY;
    private float progress;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path();
    private final RectF pathBounds = new RectF();
    private final int[] origin = new int[2];
    private final Consumer<Rect> select;
    private final float overlayOpacity;
    private Frame frame;
    private List<ScreenText.Caption> captions = List.of();
    private List<Label> labels;
    private Rect labelDisplay;
    private Rect suppressedArea;
    private Runnable afterDraw;
    private boolean selectionMode;
    private boolean drawing;

    private record Label(ScreenText.Caption caption, Rect sourceBox, RectF card, Bitmap background, StaticLayout text,
                         float textLeft, float textTop, float textScale) {}

    ScreenCanvas(Context context, float overlayOpacity, Consumer<Rect> select) {
        super(context);
        this.overlayOpacity = overlayOpacity;
        this.select = select;
        outline = new SelectionOutline(dp(1));
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        confirmation.setDuration(165);
        confirmation.addUpdateListener(animation -> {
            progress = animation.getAnimatedFraction();
            if (progress >= 1) {
                submitSelection();
            } else {
                invalidate();
            }
        });
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void showSelection() {
        frame = null;
        captions = List.of();
        suppressedArea = null;
        labels = null;
        selectionMode = true;
        clearTrace();
        invalidate();
    }

    void showCaptions(Frame frame, List<ScreenText.Caption> captions) {
        this.frame = frame;
        this.captions = captions;
        suppressedArea = null;
        labels = null;
        selectionMode = false;
        clearTrace();
        invalidate();
    }

    void updateCaptions(Frame frame, List<ScreenText.Caption> captions) {
        // replaceRegion preserves the original caption objects outside the changed area.
        this.frame = frame;
        this.captions = captions;
        if (labels != null) {
            java.util.Map<ScreenText.Caption, Label> retained = new java.util.IdentityHashMap<>();
            for (Label label : labels) {
                retained.put(label.caption(), label);
            }
            labels = buildLabels(labelDisplay, retained);
        }
        invalidate();
    }

    void afterNextDraw(Runnable callback) {
        afterDraw = callback;
    }

    boolean hasCaptions() {
        return !captions.isEmpty();
    }

    void suppressCaptionsIn(Rect area) {
        suppressedArea = area;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (selectionMode) {
            drawTrace(canvas);
            return;
        }
        if (frame == null) {
            return;
        }
        getLocationOnScreen(origin);
        Rect display = new Rect(frame.bounds());
        display.offset(-origin[0], -origin[1]);

        if (labels == null || !display.equals(labelDisplay)) {
            labels = buildLabels(display, java.util.Map.of());
            labelDisplay = display;
        }
        paint.setColor(0xff000000);
        for (Label label : labels) {
            if (isSuppressed(label)) {
                continue;
            }
            canvas.save();
            canvas.clipRect(label.card());
            canvas.drawBitmap(label.background(), null, label.card(), paint);
            canvas.restore();
        }
        for (Label label : labels) {
            if (isSuppressed(label)) {
                continue;
            }
            canvas.save();
            canvas.clipRect(label.card());
            canvas.translate(label.textLeft(), label.textTop());
            canvas.scale(label.textScale(), label.textScale());
            label.text().draw(canvas);
            canvas.restore();
        }
        if (afterDraw != null) {
            Runnable callback = afterDraw;
            afterDraw = null;
            callback.run();
        }
    }

    private boolean isSuppressed(Label label) {
        return suppressedArea != null && Rect.intersects(suppressedArea, label.sourceBox());
    }

    private List<Label> buildLabels(Rect display, java.util.Map<ScreenText.Caption, Label> retained) {
        Bitmap source = frame.bitmap();
        float scaleX = (float) display.width() / source.getWidth();
        float scaleY = (float) display.height() / source.getHeight();
        List<Label> result = new ArrayList<>(captions.size());
        for (ScreenText.Caption caption : captions) {
            Label existing = retained.get(caption);
            if (existing != null) {
                result.add(existing);
                continue;
            }
            Rect sourceBox = new Rect(caption.bounds());
            if (!sourceBox.intersect(0, 0, source.getWidth(), source.getHeight())) {
                continue;
            }
            result.add(buildLabel(display, caption, sourceBox, scaleX, scaleY));
        }
        return result;
    }

    private Label buildLabel(Rect display, ScreenText.Caption caption, Rect sourceBox,
            float scaleX, float scaleY) {
        RectF card = new RectF(display.left + sourceBox.left * scaleX, display.top + sourceBox.top * scaleY,
                display.left + sourceBox.right * scaleX, display.top + sourceBox.bottom * scaleY);
        float sidePadding = Math.min(dp(1.5f), card.width() * 0.035f);
        float verticalPadding = Math.min(dp(0.75f), card.height() * 0.05f);
        float width = card.width() - 2 * sidePadding;
        float height = card.height() - 2 * verticalPadding;
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        paint.setTextSize(Math.max(dp(7), Math.min(dp(32), caption.lineHeight() * scaleY * 1.05f)));

        CaptionText.Fit fit = CaptionText.fit(caption.text(), paint, width, height, caption.lineCount() == 1);
        if (caption.style().emphasized()) {
            TextPaint medium = new TextPaint(paint);
            medium.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            CaptionText.Fit weighted = CaptionText.fit(caption.text(), medium, width, height, caption.lineCount() == 1);
            if (weighted.scale() >= fit.scale()) {
                fit = weighted;
            }
        }
        CaptionBackground.Patch patch =
                CaptionBackground.create(frame.bitmap(), sourceBox, sourceBox, overlayOpacity);
        fit.layout().getPaint().setColor(patch.textColor());
        float left = card.left + sidePadding - fit.bounds().left * fit.scale();
        if (caption.style().centered() && fit.layout().getLineCount() == 1) {
            left += Math.max(0, width - fit.bounds().width() * fit.scale()) / 2;
        }
        float top = card.top + (card.height() - fit.bounds().height() * fit.scale()) / 2
                - fit.bounds().top * fit.scale();
        return new Label(caption, sourceBox, card, patch.bitmap(), fit.layout(), left, top, fit.scale());
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        clearTrace();
    }

    private void drawTrace(Canvas canvas) {
        if (!drawing && !holdingSelection && !confirmation.isRunning()) {
            return;
        }
        float traceAlpha = 1 - Math.min(1, progress * 1.8f);
        if (traceAlpha > 0) {
            drawStroke(canvas, path, 10, 0.18f * traceAlpha, outline.halo(getWidth()));
            drawStroke(canvas, path, 6, 0.75f * traceAlpha, outline.halo(getWidth()));
            drawStroke(canvas, path, 3.2f, traceAlpha, null);
        }
        if (drawing) {
            stroke.setStyle(Paint.Style.FILL);
            stroke.setColor(0x5573c9ff);
            canvas.drawCircle(lastX, lastY, dp(10), stroke);
            stroke.setColor(0xffffffff);
            canvas.drawCircle(lastX, lastY, dp(3), stroke);
            stroke.setStyle(Paint.Style.STROKE);
        } else {
            outline.draw(canvas, pathBounds, progress, getWidth());
        }
    }

    private void drawStroke(Canvas canvas, Path line, float width, float alpha, Shader shader) {
        stroke.setColor(0xffffffff);
        stroke.setShader(shader);
        stroke.setAlpha(Math.round(255 * alpha));
        stroke.setStrokeWidth(dp(width));
        canvas.drawPath(line, stroke);
    }

    private void appendPoint(float x, float y) {
        path.quadTo(lastX, lastY, (lastX + x) / 2, (lastY + y) / 2);
        // The crop follows the raw gesture, including extrema rounded off by smoothing.
        pathBounds.union(x, y);
        lastX = x;
        lastY = y;
    }

    private void submitSelection() {
        holdingSelection = true;
        progress = 1;
        path.reset();
        invalidate();
        getLocationOnScreen(origin);
        Rect area = new Rect();
        pathBounds.roundOut(area);
        area.offset(origin[0], origin[1]);
        select.accept(area);
    }

    private void clearTrace() {
        confirmation.cancel();
        holdingSelection = false;
        drawing = false;
        progress = 0;
        path.reset();
    }

    @Override
    protected void onDetachedFromWindow() {
        clearTrace();
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!selectionMode) {
            return false;
        }
        if (holdingSelection || confirmation.isRunning()) {
            return true;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                clearTrace();
                lastX = event.getX();
                lastY = event.getY();
                pathBounds.set(lastX, lastY, lastX, lastY);
                path.moveTo(lastX, lastY);
                drawing = true;
            }
            case MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (!drawing) {
                    return true;
                }
                for (int i = 0; i < event.getHistorySize(); i++) {
                    appendPoint(event.getHistoricalX(i), event.getHistoricalY(i));
                }
                appendPoint(event.getX(), event.getY());
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    drawing = false;
                    path.lineTo(lastX, lastY);
                    if (pathBounds.width() >= dp(14) && pathBounds.height() >= dp(14)) {
                        performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                        if (ValueAnimator.areAnimatorsEnabled()) {
                            confirmation.start();
                        } else {
                            submitSelection();
                        }
                    } else {
                        clearTrace();
                    }
                }
            }
            case MotionEvent.ACTION_CANCEL -> clearTrace();
            default -> { }
        }
        invalidate();
        return true;
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
