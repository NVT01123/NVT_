package dev.nvt.screenrelay;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.animation.LinearInterpolator;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewConfiguration;
import android.os.SystemClock;
import android.widget.LinearLayout;

final class ScreenToolbar extends LinearLayout implements SensorEventListener {
    interface Actions {
        void changeLanguage(String target);
        void toggleTranslation();
        void dismissTools();
        void toolbarMenuChanged(boolean open);
        void toolbarDragStarted();
        void moveToolbar(float dx, float dy);
        void toolbarDragFinished();
    }

    private final ValueAnimator visibilityMotion = timeline();
    private final ValueAnimator menuMotion = timeline();
    private final ValueAnimator dragMotion = timeline();
    private final java.util.List<GradientDrawable> washes = new java.util.ArrayList<>();
    private final GlassButton[] controls;
    private final GlassSurface[] surfaces;
    private float menuProgress;
    private boolean closeAtButton;
    private GlassButton leader;
    private float lagX;
    private float lagY;
    private long lastDragTime;

    private static ValueAnimator timeline() {
        ValueAnimator motion = ValueAnimator.ofFloat(0, 1);
        motion.setInterpolator(new LinearInterpolator());
        return motion;
    }

    private final int ink;
    private final Actions actions;
    private final int touchSlop;
    private float dragX;
    private float dragY;
    private boolean dragging;
    private GlassBackdrop backdrop;
    private final Rect toolbarBounds = new Rect();
    private final Rect menuBounds = new Rect();
    private final GlassButton language;
    private final GlassButton vietnamese;
    private final GlassButton english;
    private final LinearLayout menu;
    private final GlassButton toggle;
    private final GlassButton close;
    private final GlassSurface languageSurface;
    private final GlassSurface toggleSurface;
    private final GlassSurface closeSurface;
    private final GlassSurface menuSurface;
    private final GlassSurface vietnameseSurface;
    private final GlassSurface englishSurface;
    private final SensorManager sensors;
    private final Sensor lightSensor;
    private boolean sensing;
    private boolean pressing;
    private boolean menuOpen;
    private long holdReflectionUntil;
    private boolean shown;
    private float reflectedX = 0.25f;
    private float reflectedY = 0.15f;

    ScreenToolbar(Context context, Actions actions) {
        super(context);
        float density = getResources().getDisplayMetrics().density;
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        ink = 0xff172029;
        this.actions = actions;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(dp(8), dp(6), dp(8), dp(10));
        setClipToPadding(false);
        setClipChildren(false);
        languageSurface = new GlassSurface(GlassSurface.Kind.BUTTON, density, dark);
        toggleSurface = new GlassSurface(GlassSurface.Kind.BUTTON, density, dark);
        closeSurface = new GlassSurface(GlassSurface.Kind.BUTTON, density, dark);
        menuSurface = new GlassSurface(GlassSurface.Kind.PANEL, density, dark, 22f);
        vietnameseSurface = new GlassSurface(GlassSurface.Kind.BUTTON, density, dark);
        englishSurface = new GlassSurface(GlassSurface.Kind.BUTTON, density, dark);

        menu = new LinearLayout(context);
        menu.setOrientation(VERTICAL);
        menu.setPadding(dp(6), dp(6), dp(6), dp(6));
        menu.setBackground(menuSurface);
        menu.setClipToOutline(true);
        vietnamese = button(context, vietnameseSurface);
        vietnamese.setOnClickListener(view -> chooseLanguage("vi"));
        menu.addView(vietnamese, new LayoutParams(LayoutParams.MATCH_PARENT, dp(44)));
        english = button(context, englishSurface);
        english.setOnClickListener(view -> chooseLanguage("en"));
        LayoutParams option = new LayoutParams(LayoutParams.MATCH_PARENT, dp(44));
        option.topMargin = dp(4);
        menu.addView(english, option);
        menu.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                updateOptionBackdrops());

        language = button(context, languageSurface);
        language.setArrow(0);
        language.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            setMenuOpen(!menuOpen());
        });
        addView(language, new LayoutParams(dp(106), dp(43)));

        toggle = button(context, toggleSurface);
        toggle.setOnClickListener(view -> {
            setMenuOpen(false);
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            actions.toggleTranslation();
        });
        LayoutParams toggleParams = new LayoutParams(dp(88), dp(43));
        toggleParams.setMarginStart(dp(12));
        addView(toggle, toggleParams);

        close = button(context, closeSurface);
        close.setText("×");
        close.setTextSize(23);
        close.setIncludeFontPadding(false);
        close.setContentDescription("Đóng thanh công cụ");
        close.setOnClickListener(view -> {
            closeAtButton = true;
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            actions.dismissTools();
        });
        LayoutParams closeParams = new LayoutParams(dp(43), dp(43));
        closeParams.setMarginStart(dp(12));
        addView(close, closeParams);

        controls = new GlassButton[]{language, toggle, close};
        surfaces = new GlassSurface[]{languageSurface, toggleSurface, closeSurface};
        setMotionEventSplittingEnabled(false);
        sensors = context.getSystemService(SensorManager.class);
        lightSensor = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
    }

    private GlassButton button(Context context, GlassSurface surface) {
        GlassButton button = new GlassButton(context, surface);
        button.setAllCaps(false);
        button.setTextColor(ink);
        button.setTextSize(surface == vietnameseSurface || surface == englishSurface ? 14 : 13);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setLetterSpacing(0f);
        if (surface == vietnameseSurface || surface == englishSurface) {
            button.setOnTouchListener((view, event) -> {
                trackPress(event);
                return false;
            });
        } else {
            button.setFloatingElevation(dp(2));
        }
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(0, 0, 0, 0);
        button.setBackgroundTintList(null);
        button.setBackground(new LayerDrawable(new Drawable[]{surface, pressHighlight()}));
        return button;
    }

    void setPalette(ButtonPalette palette) {
        for (GradientDrawable wash : washes) {
            wash.setColor(palette.wash());
        }
        for (GlassSurface surface : surfaces) {
            surface.setPalette(palette);
        }
        vietnameseSurface.setPalette(palette);
        englishSurface.setPalette(palette);
    }

    private StateListDrawable pressHighlight() {
        GradientDrawable wash = new GradientDrawable();
        washes.add(wash);
        wash.setColor(ButtonPalette.FALLBACK.wash());
        wash.setCornerRadius(dp(24));
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_enabled, android.R.attr.state_pressed}, wash);
        states.setExitFadeDuration(ValueAnimator.areAnimatorsEnabled() ? 155 : 0);
        return states;
    }

    private void chooseLanguage(String target) {
        setMenuOpen(false);
        language.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        actions.changeLanguage(target);
    }

    boolean menuOpen() {
        return menuOpen;
    }

    View languageMenu() {
        return menu;
    }

    void setBackdrop(GlassBackdrop backdrop, Rect bounds) {
        this.backdrop = backdrop;
        toolbarBounds.set(bounds);
        if (isLaidOut()) {
            updateButtonBackdrops();
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        updateButtonBackdrops();
    }

    private void updateButtonBackdrops() {
        for (int i = 0; i < controls.length; i++) {
            updateBackdrop(controls[i], surfaces[i], toolbarBounds);
        }
    }

    private void updateBackdrop(GlassButton button, GlassSurface surface, Rect parentBounds) {
        Rect buttonBounds = new Rect(button.getLeft(), button.getTop(), button.getRight(), button.getBottom());
        buttonBounds.offset(parentBounds.left, parentBounds.top);
        surface.setBackdrop(backdrop, buttonBounds);
    }

    void setMenuBackdrop(GlassBackdrop backdrop, Rect bounds) {
        menuSurface.setBackdrop(backdrop, bounds);
        menuBounds.set(bounds);
        if (menu.isLaidOut()) {
            updateOptionBackdrops();
        }
    }

    private void updateOptionBackdrops() {
        updateBackdrop(vietnamese, vietnameseSurface, menuBounds);
        updateBackdrop(english, englishSurface, menuBounds);
    }

    int languageOffset() {
        return language.getLeft();
    }

    int languageCenter() {
        return languageOffset() + language.getWidth() / 2;
    }

    void cancelMenuMotion() {
        menuMotion.cancel();
        menuMotion.removeAllUpdateListeners();
    }

    void resetMenu() {
        cancelMenuMotion();
        menuOpen = false;
        languageSurface.setActive(false);
        drawMenu(0);
    }

    void animateLanguageMenu(boolean open, boolean newlyAttached, Runnable end) {
        cancelMenuMotion();
        vietnamese.setEnabled(open);
        english.setEnabled(open);
        float start = newlyAttached ? 0 : menuProgress;
        float target = open ? 1 : 0;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            drawMenu(target);
            if (end != null) {
                end.run();
            }
            return;
        }
        drawMenu(start);
        SpringCurve spring = open ? SpringCurve.MENU_OPEN : SpringCurve.MENU_CLOSE;
        menuMotion.setDuration(open ? 320 : 200);
        menuMotion.addUpdateListener(animation -> {
            float t = animation.getAnimatedFraction();
            float progress = spring.at(t * animation.getDuration());
            drawMenu(t >= 1 ? target : start + (target - start) * progress);
            if (t >= 1 && end != null) {
                end.run();
            }
        });
        menuMotion.start();
    }

    private void drawMenu(float progress) {
        menuProgress = progress;
        float visible = clamp(progress);
        menu.setAlpha(clamp(visible * 2));
        menu.setScaleX(0.68f + 0.32f * visible);
        menu.setScaleY(0.18f + 0.82f * (1 - (1 - visible) * (1 - visible)));
        language.setArrow(progress);
        boolean above = menu.getPivotY() > 0;
        animateOption(vietnamese, visible, above);
        animateOption(english, visible, !above);
    }

    private void animateOption(View option, float progress, boolean delayed) {
        float amount = clamp((progress - (delayed ? 0.38f : 0.12f)) / 0.60f);
        option.setAlpha(amount);
        option.setTranslationY((menu.getPivotY() > 0 ? 1 : -1) * dp(7) * (1 - amount));
    }

    private void setMenuOpen(boolean open) {
        if (menuOpen != open) {
            menuOpen = open;
            languageSurface.setActive(open);
            actions.toolbarMenuChanged(open);
        }
    }

    void update(String target, boolean translating) {
        boolean isEnglish = "en".equals(target);
        String name = isEnglish ? "English" : "Tiếng Việt";
        language.setText(name);
        language.setContentDescription("Ngôn ngữ đích: " + name);
        vietnamese.setSelected(!isEnglish);
        english.setSelected(isEnglish);
        vietnamese.setText(isEnglish ? "Tiếng Việt" : "✓  Tiếng Việt");
        english.setText(isEnglish ? "✓  English" : "English");
        vietnameseSurface.setActive(!isEnglish);
        englishSurface.setActive(isEnglish);
        toggle.changeLabel(translating ? "Tắt dịch" : "Bật dịch");
        toggle.setSelected(translating);
        toggleSurface.setActive(translating);
    }

    void reveal() {
        setVisibility(VISIBLE);
        if (!shown) {
            shown = true;
            animateControls(true, null);
        }
    }

    void reopen() {
        resetMenu();
        animateControls(true, null);
    }

    void dismiss(Runnable end) {
        if (getVisibility() != VISIBLE) {
            end.run();
            return;
        }
        animateControls(false, end);
    }

    private void animateControls(boolean opening, Runnable end) {
        boolean reversing = visibilityMotion.isRunning();
        visibilityMotion.cancel();
        visibilityMotion.removeAllUpdateListeners();
        dragMotion.cancel();
        dragging = false;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            for (int i = 0; i < controls.length; i++) {
                controls[i].setEnabled(opening);
                controls[i].setTranslationX(0);
                controls[i].setTranslationY(0);
                controls[i].setShape(1, 1);
                controls[i].setAlpha(opening ? 1 : 0);
                surfaces[i].setSweep(0);
            }
            if (end != null) {
                end.run();
            }
            return;
        }
        boolean fromCenter = opening && !reversing;
        float[] startX = new float[controls.length];
        float[] startAlpha = new float[controls.length];
        float[] startWidth = new float[controls.length];
        float[] startHeight = new float[controls.length];
        for (int i = 0; i < controls.length; i++) {
            GlassButton button = controls[i];
            button.setEnabled(opening);
            startX[i] = button.getTranslationX();
            startAlpha[i] = fromCenter ? 0 : button.getAlpha();
            startWidth[i] = fromCenter ? 0.65f : button.shapeWidth();
            startHeight[i] = fromCenter ? 0.65f : button.shapeHeight();
            button.setTranslationY(0);
        }
        SpringCurve spring = opening ? SpringCurve.OPEN : SpringCurve.CLOSE;
        int duration = opening ? 390 : 245;
        visibilityMotion.setDuration(duration + (fromCenter ? 50 : 0));
        visibilityMotion.addUpdateListener(animation -> {
            float fraction = animation.getAnimatedFraction();
            float elapsed = fraction * animation.getDuration();
            float center = closeAtButton ? close.getLeft() + close.getWidth() / 2f : getWidth() / 2f;
            for (int i = 0; i < controls.length; i++) {
                GlassButton button = controls[i];
                float offset = center - button.getLeft() - button.getWidth() / 2f;
                float from = fromCenter ? offset : startX[i];
                float delay = fromCenter ? i * 25 : 0;
                float time = Math.max(0, elapsed - delay);
                float k = time >= duration ? 1 : spring.at(time);
                float target = opening ? 1 : 0.65f;
                float bounce = opening ? Math.max(0, k - 1) : 0;
                float width = startWidth[i] + (target - startWidth[i]) * clamp(k);
                float height = startHeight[i] + (target - startHeight[i]) * clamp(k);
                float stretch = (float) Math.sin(Math.PI * clamp(k)) * 0.075f;
                button.setTranslationX(from + ((opening ? 0 : offset) - from) * k);
                button.setShape(width + bounce + stretch, height + bounce - stretch);
                float fade = opening ? clamp(time / 105) : clamp((time - 45) / 185);
                button.setAlpha(startAlpha[i] + ((opening ? 1 : 0) - startAlpha[i]) * fade);
                surfaces[i].setSweep(opening ? clamp(time / 340) : 0);
            }
            if (fraction >= 1) {
                closeAtButton = false;
                if (end != null) {
                    end.run();
                }
            }
        });
        visibilityMotion.start();
    }

    @Override
    public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible && lightSensor != null && !sensing) {
            sensing = sensors.registerListener(this, lightSensor, SensorManager.SENSOR_DELAY_UI);
        } else if (!visible) {
            stopLighting();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopLighting();
        visibilityMotion.cancel();
        dragMotion.cancel();
        cancelMenuMotion();
        super.onDetachedFromWindow();
    }

    private void stopLighting() {
        if (sensing) {
            sensors.unregisterListener(this);
            sensing = false;
        }
        pressing = false;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        trackPress(event);
        return super.dispatchTouchEvent(event);
    }

    private void trackPress(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> pressing = true;
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressing = false;
                holdReflectionUntil = SystemClock.uptimeMillis() + 180;
            }
            default -> { }
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        Display display = getDisplay();
        int rotation = display == null ? Surface.ROTATION_0 : display.getRotation();
        float x = event.values[0];
        float y = event.values[1];
        float horizontal = switch (rotation) {
            case Surface.ROTATION_90 -> -y;
            case Surface.ROTATION_180 -> -x;
            case Surface.ROTATION_270 -> y;
            default -> x;
        };
        float vertical = switch (rotation) {
            case Surface.ROTATION_90 -> x;
            case Surface.ROTATION_180 -> -y;
            case Surface.ROTATION_270 -> -x;
            default -> y;
        };
        reflectedX += 0.18f * (clamp(0.38f + horizontal * 0.060f) - reflectedX);
        reflectedY += 0.18f * (clamp(0.24f - vertical * 0.046f) - reflectedY);
        if (!pressing && SystemClock.uptimeMillis() >= holdReflectionUntil) {
            applyLight(reflectedX, reflectedY);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    private void applyLight(float x, float y) {
        languageSurface.setLight(x, y);
        toggleSurface.setLight(x, y);
        closeSurface.setLight(x, y);
        menuSurface.setLight(x, y);
        vietnameseSurface.setLight(x, y);
        englishSurface.setLight(x, y);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            lastDragTime = event.getEventTime();
            leader = language;
            for (GlassButton control : controls) {
                if (event.getX() >= control.getX() && event.getX() <= control.getX() + control.getWidth()) {
                    leader = control;
                }
            }
            dragX = event.getRawX();
            dragY = event.getRawY();
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && toggle.isEnabled()) {
            float dx = event.getRawX() - dragX;
            float dy = event.getRawY() - dragY;
            if (dx * dx + dy * dy > touchSlop * touchSlop) {
                // Intercepting cancels the button's pending click.
                if (visibilityMotion.isRunning()) {
                    visibilityMotion.end();
                }
                dragging = true;
                actions.toolbarDragStarted();
                setMenuOpen(false);
                moveToFinger(event);
                return true;
            }
        }
        return false;
    }

    private void moveToFinger(MotionEvent event) {
        float dx = event.getRawX() - dragX;
        float dy = event.getRawY() - dragY;
        int oldX = toolbarBounds.left;
        int oldY = toolbarBounds.top;
        actions.moveToolbar(dx, dy);
        dragX = event.getRawX();
        dragY = event.getRawY();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            return;
        }
        float movedX = toolbarBounds.left - oldX;
        float movedY = toolbarBounds.top - oldY;
        // Follow the finger with a 28 ms time constant, independent of the input rate.
        long elapsed = Math.max(1, event.getEventTime() - lastDragTime);
        lastDragTime = event.getEventTime();
        float retention = (float) Math.exp(-elapsed / 28.0);
        lagX = limit((lagX - movedX) * retention, dp(5));
        lagY = limit((lagY - movedY) * retention, dp(4));
        float pushX = limit((dx - movedX) * 0.3f, dp(3));
        float pushY = limit((dy - movedY) * 0.3f, dp(2));
        settleDrag(pushX, pushY);
    }

    private static float limit(float distance, int maximum) {
        return Math.max(-maximum, Math.min(maximum, distance));
    }

    private void settleDrag(float pushX, float pushY) {
        dragMotion.cancel();
        dragMotion.removeAllUpdateListeners();
        float x = lagX;
        float y = lagY;
        dragMotion.setDuration(260);
        dragMotion.addUpdateListener(animation -> {
            float t = animation.getAnimatedFraction();
            float residual = t >= 1 ? 0 : 1 - SpringCurve.DRAG.at(t * animation.getDuration());
            lagX = x * residual;
            lagY = y * residual;
            for (GlassButton button : controls) {
                float follow = button == leader ? 0 : 1;
                button.setTranslationX(limit(pushX * residual + lagX * follow, dp(5)));
                button.setTranslationY(limit(pushY * residual + lagY * follow, dp(4)));
                button.setShape(1 + Math.abs(lagX) / dp(190), 1 + Math.abs(lagY) / dp(180));
            }
        });
        dragMotion.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!dragging) {
            return super.onTouchEvent(event);
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE -> moveToFinger(event);
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false;
                actions.toolbarDragFinished();
            }
            default -> { }
        }
        return true;
    }

    private static float clamp(float value) {
        return Math.min(1f, Math.max(0f, value));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
