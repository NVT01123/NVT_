package dev.nvt.screenrelay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class ScreenCanvas extends View {
    record Frame(Bitmap bitmap, Rect bounds) {}

    private static final int MINT = 0xffa3f4d5;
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
    private boolean selectionMode;
    private boolean drawing;

    private record Label(Rect sourceBox, RectF card, Bitmap background, StaticLayout text,
                         float textLeft, float textTop, float textScale) {}

    ScreenCanvas(Context context, float overlayOpacity, Consumer<Rect> select) {
        super(context);
        this.overlayOpacity = overlayOpacity;
        this.select = select;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void showSelection() {
        frame = null;
        captions = List.of();
        suppressedArea = null;
        labels = null;
        selectionMode = true;
        drawing = false;
        path.reset();
        invalidate();
    }

    void showCaptions(Frame frame, List<ScreenText.Caption> captions) {
        this.frame = frame;
        this.captions = captions;
        suppressedArea = null;
        labels = null;
        selectionMode = false;
        invalidate();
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
            paint.setColor(MINT);
            paint.setStrokeWidth(dp(3));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            return;
        }
        if (frame == null) {
            return;
        }
        getLocationOnScreen(origin);
        Rect display = new Rect(frame.bounds());
        display.offset(-origin[0], -origin[1]);

        if (labels == null || !display.equals(labelDisplay)) {
            labels = buildLabels(display);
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
    }

    private boolean isSuppressed(Label label) {
        return suppressedArea != null && Rect.intersects(suppressedArea, label.sourceBox());
    }

    private List<Label> buildLabels(Rect display) {
        Bitmap source = frame.bitmap();
        float scaleX = (float) display.width() / source.getWidth();
        float scaleY = (float) display.height() / source.getHeight();
        List<Label> result = new ArrayList<>(captions.size());
        for (ScreenText.Caption caption : captions) {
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
        CaptionBackground.Patch patch =
                CaptionBackground.create(frame.bitmap(), sourceBox, sourceBox, overlayOpacity);
        fit.layout().getPaint().setColor(patch.textColor());
        float left = card.left + sidePadding - fit.bounds().left * fit.scale();
        float top = card.top + (card.height() - fit.bounds().height() * fit.scale()) / 2
                - fit.bounds().top * fit.scale();
        return new Label(sourceBox, card, patch.bitmap(), fit.layout(), left, top, fit.scale());
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean onTouchEvent(MotionEvent event) {
        if (!selectionMode) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                path.reset();
                path.moveTo(event.getX(), event.getY());
                drawing = true;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (drawing) {
                    path.lineTo(event.getX(), event.getY());
                }
            }
            case MotionEvent.ACTION_UP -> {
                if (drawing) {
                    path.lineTo(event.getX(), event.getY());
                    path.close();
                    path.computeBounds(pathBounds, true);
                    path.reset();
                    drawing = false;
                    invalidate();
                    if (pathBounds.width() >= dp(14) && pathBounds.height() >= dp(14)) {
                        getLocationOnScreen(origin);
                        Rect area = new Rect();
                        pathBounds.roundOut(area);
                        area.offset(origin[0], origin[1]);
                        select.accept(area);
                    }
                }
            }
            case MotionEvent.ACTION_CANCEL -> {
                drawing = false;
                path.reset();
            }
            default -> { }
        }
        invalidate();
        return true;
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
