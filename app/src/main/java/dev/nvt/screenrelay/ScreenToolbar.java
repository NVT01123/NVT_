package dev.nvt.screenrelay;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewConfiguration;
import android.os.SystemClock;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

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

    private static final int INK = 0xff122a36;
    private static final long ENTER_MS = 235;
    private static final long EXIT_MS = 180;
    private static final PathInterpolator ENTER = new PathInterpolator(0.17f, 0.84f, 0.24f, 1f);
    private static final PathInterpolator EXIT = new PathInterpolator(0.38f, 0f, 0.82f, 0.48f);
    private final Button language;
    private final Button vietnamese;
    private final Button english;
    private final TextView grip;
    private final LinearLayout menu;
    private final LinearLayout row;
    private final Button toggle;
    private final Button close;
    private final GlassSurface panel;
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
        setOrientation(VERTICAL);
        setGravity(Gravity.START);
        setClipChildren(false);
        setClipToPadding(false);
        panel = new GlassSurface(true, density);
        languageSurface = new GlassSurface(false, density);
        toggleSurface = new GlassSurface(false, density);
        closeSurface = new GlassSurface(false, density);
        menuSurface = new GlassSurface(true, density);
        vietnameseSurface = new GlassSurface(false, density);
        englishSurface = new GlassSurface(false, density);

        menu = new LinearLayout(context);
        menu.setOrientation(VERTICAL);
        menu.setPadding(dp(6), dp(6), dp(6), dp(6));
        menu.setBackground(menuSurface);
        menu.setElevation(dp(8));
        vietnamese = button(context, vietnameseSurface);
        vietnamese.setText("Tiếng Việt");
        vietnamese.setOnClickListener(view -> chooseLanguage(actions, "vi"));
        vietnamese.setOnTouchListener(this::trackMenuPress);
        menu.addView(vietnamese, new LayoutParams(LayoutParams.MATCH_PARENT, dp(44)));
        english = button(context, englishSurface);
        english.setText("English");
        english.setOnClickListener(view -> chooseLanguage(actions, "en"));
        english.setOnTouchListener(this::trackMenuPress);
        LayoutParams option = new LayoutParams(LayoutParams.MATCH_PARENT, dp(44));
        option.topMargin = dp(4);
        menu.addView(english, option);

        row = new LinearLayout(context);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), dp(6), dp(6), dp(6));
        row.setElevation(dp(8));
        row.setBackground(panel);
        addView(row, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        grip = new TextView(context);
        grip.setText("⠿");
        grip.setTextSize(20);
        grip.setTextColor(INK);
        grip.setGravity(Gravity.CENTER);
        grip.setContentDescription("Kéo để di chuyển thanh công cụ");
        grip.setOnTouchListener(new DragHandle(actions, ViewConfiguration.get(context).getScaledTouchSlop()));
        row.addView(grip, new LayoutParams(dp(36), dp(48)));

        language = button(context, languageSurface);
        language.setOnClickListener(view -> setMenuOpen(actions, !menuOpen()));
        row.addView(language, new LayoutParams(dp(108), dp(48)));

        toggle = button(context, toggleSurface);
        toggle.setMinWidth(dp(82));
        toggle.setPadding(dp(10), 0, dp(10), 0);
        toggle.setOnClickListener(view -> {
            setMenuOpen(actions, false);
            actions.toggleTranslation();
        });
        addSpaced(toggle, LayoutParams.WRAP_CONTENT);

        close = button(context, closeSurface);
        close.setText("×");
        close.setTextSize(25);
        close.setIncludeFontPadding(false);
        close.setContentDescription("Đóng thanh công cụ");
        close.setOnClickListener(view -> actions.dismissTools());
        addSpaced(close, dp(48));

        sensors = context.getSystemService(SensorManager.class);
        lightSensor = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
    }

    private Button button(Context context, GlassSurface surface) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setTextColor(INK);
        button.setTextSize(14);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(0, 0, 0, 0);
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        button.setBackground(interactive(surface));
        return button;
    }

    private RippleDrawable interactive(GlassSurface surface) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(24));
        return new RippleDrawable(ColorStateList.valueOf(0x40ffffff), surface, mask);
    }

    private void addSpaced(View child, int width) {
        LayoutParams params = new LayoutParams(width, dp(48));
        params.setMarginStart(dp(5));
        row.addView(child, params);
    }

    private void chooseLanguage(Actions actions, String target) {
        setMenuOpen(actions, false);
        actions.changeLanguage(target);
    }

    boolean menuOpen() {
        return menuOpen;
    }

    View languageMenu() {
        return menu;
    }

    int languageOffset() {
        return row.getLeft() + language.getLeft();
    }

    private void setMenuOpen(Actions actions, boolean open) {
        if (menuOpen != open) {
            menuOpen = open;
            actions.toolbarMenuChanged(open);
        }
    }

    void update(String target, boolean translating) {
        boolean isEnglish = "en".equals(target);
        String name = isEnglish ? "English" : "Tiếng Việt";
        language.setText(name + "  ▾");
        language.setContentDescription("Ngôn ngữ đích: " + name);
        vietnameseSurface.setActive(!isEnglish);
        englishSurface.setActive(isEnglish);
        toggle.setText(translating ? "Tắt dịch" : "Bật dịch");
        toggleSurface.setActive(translating);
    }

    void reveal() {
        boolean animateIn = !shown && ValueAnimator.areAnimatorsEnabled();
        shown = true;
        if (animateIn) {
            setAlpha(0f);
            setScaleX(0.94f);
            setScaleY(0.94f);
            setTranslationY(dp(18));
        }
        setVisibility(VISIBLE);
        if (animateIn) {
            animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                    .setDuration(ENTER_MS).setInterpolator(ENTER).start();
        }
    }

    void dismiss(Runnable end) {
        animate().cancel();
        language.setEnabled(false);
        toggle.setEnabled(false);
        close.setEnabled(false);
        english.setEnabled(false);
        vietnamese.setEnabled(false);
        grip.setEnabled(false);
        if (getVisibility() != VISIBLE || !ValueAnimator.areAnimatorsEnabled()) {
            end.run();
            return;
        }
        animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).translationY(dp(16))
                .setDuration(EXIT_MS).setInterpolator(EXIT).withEndAction(end).start();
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
        animate().cancel();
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

    private boolean trackMenuPress(View view, MotionEvent event) {
        trackPress(event);
        return false;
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
        panel.setLight(x, y);
        languageSurface.setLight(x, y);
        toggleSurface.setLight(x, y);
        closeSurface.setLight(x, y);
        menuSurface.setLight(x, y);
        vietnameseSurface.setLight(x, y);
        englishSurface.setLight(x, y);
    }

    private final class DragHandle implements View.OnTouchListener {
        private final Actions actions;
        private final int slop;
        private float x;
        private float y;
        private boolean dragging;

        private DragHandle(Actions actions, int slop) {
            this.actions = actions;
            this.slop = slop;
        }

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            if (!view.isEnabled()) {
                return false;
            }
            float rawX = event.getRawX();
            float rawY = event.getRawY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    dragging = false;
                    x = rawX;
                    y = rawY;
                }
                case MotionEvent.ACTION_MOVE -> {
                    float dx = rawX - x;
                    float dy = rawY - y;
                    if (!dragging && dx * dx + dy * dy >= slop * slop) {
                        dragging = true;
                        actions.toolbarDragStarted();
                        setMenuOpen(actions, false);
                    }
                    if (dragging) {
                        actions.moveToolbar(dx, dy);
                        x = rawX;
                        y = rawY;
                    }
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false;
                        actions.toolbarDragFinished();
                    }
                }
                default -> { }
            }
            return true;
        }
    }

    private static float clamp(float value) {
        return Math.min(1f, Math.max(0f, value));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
