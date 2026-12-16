package dev.nvt.screenrelay;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

final class GlassSurface extends Drawable {
    private static final String LENS = """
            uniform shader scene;
            uniform float2 origin, ratio, size, light;
            uniform float4 mask;
            uniform float2 displaySize;
            uniform float radius, density, pressure, button;

            half4 sampleScene(float2 p) {
                // A translation frame already contains the toolbar. Blend its clean margins.
                if (p.x >= mask.x && p.x < mask.z && p.y >= mask.y && p.y < mask.w) {
                    float2 low = mask.xy - 3.0 * density;
                    float2 high = mask.zw + 3.0 * density;
                    float2 t = smoothstep(mask.xy, mask.zw, p);
                    if (low.x < 0.0) t.x = 1.0;
                    if (low.y < 0.0) t.y = 1.0;
                    if (high.x >= displaySize.x) t.x = 0.0;
                    if (high.y >= displaySize.y) t.y = 0.0;
                    half4 vertical = mix(scene.eval(float2(p.x, low.y) * ratio),
                                         scene.eval(float2(p.x, high.y) * ratio), half(t.y));
                    float2 gap = min(p - mask.xy, mask.zw - p);
                    float side = smoothstep(-6.0 * density, 6.0 * density, gap.y - gap.x);
                    if (side <= 0.0) return vertical;
                    half4 horizontal = mix(scene.eval(float2(low.x, p.y) * ratio),
                                           scene.eval(float2(high.x, p.y) * ratio), half(t.x));
                    return mix(vertical, horizontal, half(side));
                }
                return scene.eval(p * ratio);
            }

            half4 main(float2 p) {
                float2 centered = p - size * 0.5;
                float2 q = abs(centered) - (size * 0.5 - radius);
                float2 curve = max(q, float2(0.0));
                float distanceIn = radius - length(curve) - min(max(q.x, q.y), 0.0);
                float2 normal = sign(centered) * curve / max(length(curve), 0.001);
                float edge = 1.0 - smoothstep(0.0, min(radius, density * 5.0), distanceIn);
                float2 uv = origin + p;
                float2 axis = centered / (size * 0.5);
                float depth = clamp(distanceIn / radius, 0.0, 1.0);
                // A capsule has a flat centre line. Add longitudinal curvature along that line.
                float curvature = 1.0 - depth * (1.0 - 0.38 * axis.x * axis.x);
                if (button > 0.5) {
                    float2 slope = mix(axis, normal, 1.0 - depth);
                    uv += slope * density * (2.0 + 8.5 * curvature * curvature + pressure * 2.5);
                    uv += (light - 0.5) * density * (0.45 + 1.8 * curvature);
                } else {
                    uv += normal * density * (edge * edge * 4.5 + edge * pressure * 2.5);
                    uv += (light - 0.5) * (edge * density * 1.5);
                }
                float spread = button > 0.5 ? mix(3.8, 0.65, curvature) : 2.6 * (1.0 - edge * 0.8);
                float2 blur = float2(spread * density);
                half4 color = (sampleScene(uv + blur) + sampleScene(uv - blur)
                        + sampleScene(uv + float2(blur.x, -blur.y))
                        + sampleScene(uv + float2(-blur.x, blur.y))) * 0.25;
                if (button > 0.5) {
                    float2 direction = normalize(float2(-0.45, -0.8) + (light - 0.5) * 0.75);
                    float facing = dot(normal, direction);
                    float shine = 0.26 + pow(curvature, 6.0) * (0.22 + 0.50 * facing * facing);
                    float strength = 0.085 + 0.12 * curvature + 0.44 * curvature * curvature;
                    color = mix(color, sampleScene(uv), 0.2);
                    half4 glass = mix(color, half4(1.0), half(shine));
                    return glass * half(strength);
                }
                return color * half(0.79 + 0.19 * edge);
            }
            """;
    private RuntimeShader lens;
    private boolean lensUnavailable;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF face = new RectF();
    private final RectF rim = new RectF();
    private final Matrix lighting = new Matrix();
    enum Kind { BUTTON, PANEL, RESULTS }

    private final Kind kind;
    private final boolean panel;
    private final boolean dark;
    private final float density;
    private final float maxCornerRadius;
    private final RadialGradient reflection;
    private final RadialGradient gleam = new RadialGradient(0, 0, 1,
            0xbaffffff, 0x00ffffff, Shader.TileMode.CLAMP);
    private ButtonPalette palette = ButtonPalette.FALLBACK;
    private RadialGradient wave = createWave(palette.wave());
    private final Matrix highlight = new Matrix();
    private float touchX;
    private float touchY;
    private float pressure;
    private float sweep;
    private LinearGradient tint;
    private LinearGradient selectedTint;
    private ValueAnimator selection;
    private float selectionAmount;
    private LinearGradient outline;
    private float lightX = 0.25f;
    private float lightY = 0.15f;
    private int alpha = 255;
    private boolean active;

    GlassSurface(Kind kind, float density, boolean dark) {
        this(kind, density, dark, Float.POSITIVE_INFINITY);
    }

    GlassSurface(Kind kind, float density, boolean dark, float maxCornerRadiusDp) {
        this.kind = kind;
        panel = kind != Kind.BUTTON;
        this.dark = dark;
        this.density = density;
        maxCornerRadius = maxCornerRadiusDp * density;
        reflection = new RadialGradient(0, 0, 1,
                new int[]{dark ? 0x28ffffff : 0x4cffffff, 0x10ffffff, 0x00ffffff},
                new float[]{0f, 0.38f, 1f}, Shader.TileMode.CLAMP);
    }

    void setActive(boolean active) {
        if (this.active == active) {
            return;
        }
        this.active = active;
        if (selection != null) {
            selection.cancel();
        }
        float target = active ? 1f : 0f;
        if (face.isEmpty() || !ValueAnimator.areAnimatorsEnabled()) {
            selectionAmount = target;
            invalidateSelf();
            return;
        }
        selection = ValueAnimator.ofFloat(selectionAmount, target);
        selection.setDuration(210);
        selection.addUpdateListener(animation -> {
            selectionAmount = (float) animation.getAnimatedValue();
            invalidateSelf();
        });
        selection.start();
    }

    void setTouchPoint(float x, float y) {
        touchX = x;
        touchY = y;
        invalidateSelf();
    }

    void setPressure(float amount) {
        if (pressure != amount) {
            pressure = amount;
            if (lens != null) {
                lens.setFloatUniform("pressure", pressure);
            }
            invalidateSelf();
        }
    }

    void setSweep(float progress) {
        sweep = progress;
        invalidateSelf();
    }

    void setBackdrop(GlassBackdrop backdrop, Rect bounds) {
        if (lensUnavailable) {
            return;
        }
        try {
            if (backdrop == null) {
                lens = null;
            } else {
                if (lens == null) {
                    lens = new RuntimeShader(LENS);
                    lens.setFloatUniform("density", density);
                    lens.setFloatUniform("button", panel ? 0f : 1f);
                    lens.setFloatUniform("pressure", pressure);
                }
                backdrop.bind(lens, bounds);
                lens.setFloatUniform("size", bounds.width(), bounds.height());
                lens.setFloatUniform("radius", Math.min(maxCornerRadius,
                        Math.min(bounds.width(), bounds.height()) * 0.5f));
                lens.setFloatUniform("light", lightX, lightY);
            }
        } catch (IllegalArgumentException failure) {
            lens = null;
            lensUnavailable = true;
            android.util.Log.w("ScreenRelay", "Glass shader unavailable", failure);
        }
        invalidateSelf();
    }

    void setLight(float x, float y) {
        if (Math.abs(lightX - x) > 0.012f || Math.abs(lightY - y) > 0.012f) {
            lightX = x;
            lightY = y;
            if (lens != null) {
                lens.setFloatUniform("light", x, y);
            }
            updateLighting();
            invalidateSelf();
        }
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        face.set(bounds);
        rim.set(face);
        rim.inset(density * 0.55f, density * 0.55f);
        if (face.isEmpty()) {
            return;
        }
        if (panel) {
            int[] rimColors = dark ? new int[]{0xedffffff, 0x60717d85, 0xbbffffff}
                    : new int[]{0xfaffffff, 0x476a7a84, 0xeaffffff};
            outline = new LinearGradient(face.left, face.top, face.right, face.bottom,
                    rimColors, new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP);
        }
        tint = createTint(false);
        if (!panel) {
            selectedTint = createTint(true);
        }
        updateLighting();
    }

    private static RadialGradient createWave(int rgb) {
        return new RadialGradient(0, 0, 1, new int[]{rgb, 0x70000000 | rgb, rgb},
                new float[]{0, 0.65f, 1}, Shader.TileMode.CLAMP);
    }

    void setPalette(ButtonPalette colors) {
        palette = colors;
        wave = createWave(colors.wave());
        if (!face.isEmpty()) {
            selectedTint = createTint(true);
            invalidateSelf();
        }
    }

    private LinearGradient createTint(boolean selected) {
        int[] colors;
        if (kind == Kind.RESULTS) {
            colors = dark ? new int[]{0xe2363739, 0xe01e2022, 0xe42c2e30}
                    : new int[]{0xeafffffe, 0xe2e8eae9, 0xe8f5f6f5};
        } else if (panel) {
            colors = dark ? new int[]{0xe8f5f9fc, 0xcbdce5eb, 0xe0f3f7fb}
                    : new int[]{0xeaffffff, 0xc9f2f7fa, 0xe2ffffff};
        } else if (selected) {
            colors = new int[]{palette.top(), palette.middle(), palette.bottom()};
        } else {
            colors = new int[]{0xfaffffff, 0xf0f6f9fc, 0xf7ffffff};
        }
        return new LinearGradient(face.left, face.top, face.left + face.width() * 0.48f, face.bottom,
                colors, new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP);
    }

    private void updateLighting() {
        if (face.isEmpty()) {
            return;
        }
        float radiusX = Math.max(face.height() * 0.7f, face.width() * 0.52f);
        float radiusY = face.height() * 0.64f;
        lighting.setScale(radiusX, radiusY);
        lighting.postTranslate(face.left + lightX * face.width(), face.top + lightY * face.height());
        reflection.setLocalMatrix(lighting);
    }

    @Override
    public void draw(Canvas canvas) {
        if (face.isEmpty()) {
            return;
        }
        float radius = cornerRadius();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff000000);
        boolean refract = lens != null && canvas.isHardwareAccelerated();
        if (refract && panel) {
            paint.setAlpha(alpha);
            paint.setShader(lens);
            canvas.drawRoundRect(face, radius, radius, paint);
        }
        paint.setAlpha(refract && panel ? Math.round(alpha * 0.55f) : alpha);
        paint.setShader(tint);
        canvas.drawRoundRect(face, radius, radius, paint);
        if (selectionAmount > 0f && selectedTint != null) {
            paint.setAlpha(Math.round(alpha * selectionAmount));
            paint.setShader(selectedTint);
            canvas.drawRoundRect(face, radius, radius, paint);
            if (active && selection != null && selection.isRunning()) {
                float spread = 1 + selectionAmount * (face.width() + face.height());
                highlight.setScale(spread, spread);
                highlight.postTranslate(touchX, touchY);
                wave.setLocalMatrix(highlight);
                paint.setShader(wave);
                paint.setAlpha(Math.round(alpha * (1 - selectionAmount)));
                canvas.drawRoundRect(face, radius, radius, paint);
            }
        }
        paint.setAlpha(alpha);
        if (refract && !panel) {
            paint.setShader(lens);
            canvas.drawRoundRect(face, radius, radius, paint);
        }
        paint.setShader(reflection);
        canvas.drawRoundRect(face, radius, radius, paint);
        if (pressure > 0 || sweep > 0 && sweep < 1 || selection != null && selection.isRunning()) {
            boolean sweeping = sweep > 0 && sweep < 1;
            float pulse = selection != null && selection.isRunning()
                    ? (float) Math.sin(Math.PI * selection.getAnimatedFraction()) : 0;
            float intensity = sweeping ? 0.58f : Math.max(pressure * 0.70f, pulse * 0.65f);
            float spread = sweeping ? face.width() * 0.30f
                    : face.height() * 0.82f + pulse * face.width() * 0.6f;
            highlight.setScale(spread, sweeping ? face.height() : spread);
            highlight.postTranslate(sweeping ? face.width() * (1.6f * sweep - 0.3f) : touchX,
                    sweeping ? 0 : touchY);
            gleam.setLocalMatrix(highlight);
            paint.setShader(gleam);
            paint.setAlpha(Math.round(alpha * intensity));
            canvas.drawRoundRect(face, radius, radius, paint);
            paint.setAlpha(Math.round(alpha * Math.max(pulse, pressure)));
            paint.setStrokeWidth(2 * density);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawRoundRect(rim, radius, radius, paint);
            paint.setAlpha(alpha);
        }
        if (panel) {
            paint.setShader(outline);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(density * 1.1f);
            float rimRadius = Math.max(0, radius - density * 0.55f);
            canvas.drawRoundRect(rim, rimRadius, rimRadius, paint);
            paint.setShader(reflection);
            canvas.drawRoundRect(rim, rimRadius, rimRadius, paint);
        }
    }

    @Override
    public void getOutline(Outline outline) {
        if (!face.isEmpty()) {
            outline.setRoundRect(getBounds(), cornerRadius());
            outline.setAlpha(panel ? 0.52f : 0.86f);
        }
    }

    private float cornerRadius() {
        return Math.min(maxCornerRadius, Math.min(face.width(), face.height()) / 2f);
    }

    @Override
    public void setAlpha(int alpha) {
        this.alpha = alpha;
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
