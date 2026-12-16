package dev.nvt.screenrelay;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.animation.LinearInterpolator;
import android.widget.Button;

final class GlassButton extends Button {
    private final GlassSurface glass;
    private final float density;
    private final Paint arrow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ValueAnimator pressure = ValueAnimator.ofFloat(0, 1);
    private final ValueAnimator label = ValueAnimator.ofFloat(0, 1);
    private boolean held;
    private boolean dropdown;
    private float rotation;
    private float compression;
    private float initialCompression;
    private float widthFactor = 1;
    private float heightFactor = 1;
    private float restingElevation;
    private String previousLabel;

    GlassButton(Context context, GlassSurface glass) {
        super(context);
        this.glass = glass;
        density = getResources().getDisplayMetrics().density;
        setStateListAnimator(null);
        pressure.setInterpolator(new LinearInterpolator());
        pressure.addUpdateListener(animation -> {
            float fraction = animation.getAnimatedFraction();
            float time = fraction * animation.getDuration();
            float target = held ? 1 : 0;
            float progress = (held ? SpringCurve.PRESS : SpringCurve.RELEASE).at(time);
            compression = initialCompression + (target - initialCompression) * progress;
            if (fraction >= 1) {
                compression = target;
            }
            updateShape();
        });
        label.setDuration(170);
        label.addUpdateListener(animation -> invalidate());
    }

    void setFloatingElevation(float elevation) {
        restingElevation = elevation;
        setElevation(elevation);
    }

    void setShape(float width, float height) {
        widthFactor = width;
        heightFactor = height;
        updateShape();
    }

    float shapeWidth() {
        return widthFactor;
    }

    float shapeHeight() {
        return heightFactor;
    }

    private void updateShape() {
        setScaleX(widthFactor * (1 + compression * 0.009f));
        setScaleY(heightFactor * (1 - compression * 0.025f));
        setElevation(restingElevation * (1 - 0.22f * compression));
        glass.setPressure(0.45f * Math.max(0, Math.min(1, compression)));
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        if (glass == null || held == isPressed()) {
            return;
        }
        held = isPressed();
        pressure.cancel();
        initialCompression = compression;
        if (ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow()) {
            pressure.setDuration(held ? 105 : 165);
            pressure.start();
        } else {
            compression = 0;
            updateShape();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                || event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            glass.setTouchPoint(event.getX(), event.getY());
        }
        return super.onTouchEvent(event);
    }

    void setArrow(float progress) {
        if (!dropdown) {
            dropdown = true;
            setPadding(0, 0, Math.round(16 * density), 0);
            arrow.setColor(getCurrentTextColor());
            arrow.setStrokeCap(Paint.Cap.ROUND);
            arrow.setStrokeWidth(1.8f * density);
        }
        rotation = progress * 180;
        invalidate();
    }

    void changeLabel(String text) {
        if (text.contentEquals(getText())) {
            return;
        }
        label.cancel();
        previousLabel = getText().toString();
        setText(text);
        if (!previousLabel.isEmpty() && isShown() && ValueAnimator.areAnimatorsEnabled()) {
            label.start();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (label.isRunning()) {
            float progress = label.getAnimatedFraction();
            Paint paint = getPaint();
            int oldAlpha = paint.getAlpha();
            paint.setColor(getCurrentTextColor());
            paint.setAlpha(Math.round(255 * (1 - progress)));
            canvas.drawText(previousLabel, (getWidth() - paint.measureText(previousLabel)) / 2,
                    getBaseline() - 4 * density * progress, paint);
            paint.setAlpha(oldAlpha);
            canvas.saveLayerAlpha(0, 0, getWidth(), getHeight(), Math.round(255 * progress));
            canvas.translate(0, 4 * density * (1 - progress));
            super.onDraw(canvas);
            canvas.restore();
        } else {
            super.onDraw(canvas);
        }
        if (dropdown) {
            canvas.save();
            canvas.translate(getWidth() - 17 * density, getHeight() * 0.5f);
            canvas.rotate(rotation);
            canvas.drawLine(-4 * density, -2 * density, 0, 2 * density, arrow);
            canvas.drawLine(0, 2 * density, 4 * density, -2 * density, arrow);
            canvas.restore();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        pressure.cancel();
        label.cancel();
        held = false;
        compression = 0;
        updateShape();
    }
}
