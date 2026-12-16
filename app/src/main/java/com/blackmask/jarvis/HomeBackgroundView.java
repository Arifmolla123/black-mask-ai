package com.blackmask.jarvis;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import java.util.Random;

/**
 * Animated app background (v4.9.58, sunlight-brightened v4.9.67): an "other world" sky behind every
 * page - a brighter red nebula space (layered red / magenta / purple /
 * blue nebula clouds drifting slowly, twinkling stars, cross-sparkle
 * stars, an occasional shooting star) under a thunderstorm sky (dark
 * storm clouds along the top with a red rim, distant gentle lightning
 * flashes and a rare faint bolt silhouette at an edge). Embers from the
 * old background stay. Plain Canvas only, no libraries, no images.
 * Redraws at ~30fps while visible and pauses when hidden/detached, so
 * it costs no battery on pages that are not showing. All paints, paths
 * and particle data are preallocated - zero allocation in onDraw.
 */
public class HomeBackgroundView extends View {

    private static final int STAR_COUNT = 140;
    private static final int SPARKLE_COUNT = 8;
    private static final int EMBER_COUNT = 22;
    private static final int CLOUD_COUNT = 14;
    private static final int BOLT_POINTS = 9;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random random = new Random(1337);
    private final RectF dst = new RectF();
    private final Path boltPath = new Path();

    // Positions are fractions of width/height, so a rotation keeps them valid.
    private float[] starX, starY, starR, starPhase, starSpeed;
    private int[] starColor;
    private float[] sparkX, sparkY, sparkPhase, sparkSpeed;
    private float[] emberX, emberY, emberR, emberSpeed, emberSway, emberPhase;
    private int[] emberColor;
    private float[] cloudX, cloudY, cloudRx, cloudRy, cloudDrift;
    private int[] cloudShade;

    private Bitmap nebulaRed, nebulaMagenta, nebulaPurple, nebulaBlue, flashGlow;
    private Bitmap cloudDark, cloudLight, cloudFlash;
    private LinearGradient bgGradient;
    private RadialGradient vignette;
    private int viewW, viewH;

    // Distant lightning state (times in seconds on the animation clock).
    private float nextFlashAt = 2.5f;
    private float flashStart = -10f;
    private float flashX = 0.5f;      // fraction of width
    private boolean flashHasBolt = false;
    private final float[] boltX = new float[BOLT_POINTS];
    private final float[] boltY = new float[BOLT_POINTS];

    // Shooting star state.
    private float nextShootAt = 4f;
    private float shootStart = -10f;
    private float shootX, shootY, shootVx, shootVy;

    private final Handler animHandler = new Handler(Looper.getMainLooper());
    private boolean animating = false;
    private double timeSec = 0;
    private long lastFrameMs = 0;
    private final Runnable frame = new Runnable() {
        @Override
        public void run() {
            if (!animating) return;
            long now = SystemClock.uptimeMillis();
            if (lastFrameMs != 0) timeSec += (now - lastFrameMs) / 1000.0;
            lastFrameMs = now;
            invalidate();
            animHandler.postDelayed(this, 33);
        }
    };

    public HomeBackgroundView(Context context) {
        super(context);
        init();
    }

    public HomeBackgroundView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        paint.setStyle(Paint.Style.FILL);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        nebulaRed = makeGlowBitmap(0xFFFF3348);
        nebulaMagenta = makeGlowBitmap(0xFFFF3385);
        nebulaPurple = makeGlowBitmap(0xFF8B3DFF);
        nebulaBlue = makeGlowBitmap(0xFF3D66FF);
        flashGlow = makeGlowBitmap(0xFFD9C8FF);
        cloudDark = makeCloudBitmap(0xFF1E2A4D);
        cloudLight = makeCloudBitmap(0xFF2E3E6B);
        cloudFlash = makeCloudBitmap(0xFFB9A8E8);
    }

    /** A soft radial glow, pre-rendered once into a bitmap. */
    private Bitmap makeGlowBitmap(int color) {
        int s = 256;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int transparent = Color.argb(0, Color.red(color), Color.green(color), Color.blue(color));
        p.setShader(new RadialGradient(s / 2f, s / 2f, s / 2f,
                new int[]{color, transparent}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, s, s, p);
        return b;
    }

    /** A soft-edged cloud puff, pre-rendered once (solid core, fading rim). */
    private Bitmap makeCloudBitmap(int color) {
        int w = 256, h = 160;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int core = Color.argb(238, Color.red(color), Color.green(color), Color.blue(color));
        int mid = Color.argb(190, Color.red(color), Color.green(color), Color.blue(color));
        int edge = Color.argb(0, Color.red(color), Color.green(color), Color.blue(color));
        p.setShader(new RadialGradient(w / 2f, h / 2f, w / 2f,
                new int[]{core, mid, edge}, new float[]{0f, 0.62f, 1f},
                Shader.TileMode.CLAMP));
        c.save();
        c.scale(1f, (float) h / w);
        c.drawCircle(w / 2f, w / 2f, w / 2f, p);
        c.restore();
        return b;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        viewW = w;
        viewH = h;
        if (w <= 0 || h <= 0) return;
        // Brighter deep-space base: navy -> purple -> deep red.
        bgGradient = new LinearGradient(0, 0, 0, h,
                new int[]{0xFF1A1448, 0xFF33124D, 0xFF52101F},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        vignette = new RadialGradient(w / 2f, h * 0.42f, Math.max(w, h) * 0.78f,
                new int[]{0x00000000, 0x40000000}, new float[]{0.55f, 1f},
                Shader.TileMode.CLAMP);
        if (starX != null) return; // positions are fractions - generate once
        starX = new float[STAR_COUNT];
        starY = new float[STAR_COUNT];
        starR = new float[STAR_COUNT];
        starPhase = new float[STAR_COUNT];
        starSpeed = new float[STAR_COUNT];
        starColor = new int[STAR_COUNT];
        for (int i = 0; i < STAR_COUNT; i++) {
            starX[i] = random.nextFloat();
            starY[i] = random.nextFloat();
            starR[i] = 1.0f + random.nextFloat() * 2.1f;
            starPhase[i] = random.nextFloat() * (float) (Math.PI * 2);
            starSpeed[i] = 0.4f + random.nextFloat() * 1.6f;
            float c = random.nextFloat();
            starColor[i] = c < 0.7f ? 0xFFFFFFFF : (c < 0.9f ? 0xFFFFD9DE : 0xFFC9D6FF);
        }
        sparkX = new float[SPARKLE_COUNT];
        sparkY = new float[SPARKLE_COUNT];
        sparkPhase = new float[SPARKLE_COUNT];
        sparkSpeed = new float[SPARKLE_COUNT];
        for (int i = 0; i < SPARKLE_COUNT; i++) {
            sparkX[i] = 0.06f + random.nextFloat() * 0.88f;
            sparkY[i] = 0.05f + random.nextFloat() * 0.8f;
            sparkPhase[i] = random.nextFloat() * (float) (Math.PI * 2);
            sparkSpeed[i] = 0.6f + random.nextFloat() * 0.9f;
        }
        emberX = new float[EMBER_COUNT];
        emberY = new float[EMBER_COUNT];
        emberR = new float[EMBER_COUNT];
        emberSpeed = new float[EMBER_COUNT];
        emberSway = new float[EMBER_COUNT];
        emberPhase = new float[EMBER_COUNT];
        emberColor = new int[EMBER_COUNT];
        for (int i = 0; i < EMBER_COUNT; i++) {
            emberX[i] = random.nextFloat();
            emberY[i] = random.nextFloat();
            emberR[i] = 1.2f + random.nextFloat() * 2.4f;
            emberSpeed[i] = 6f + random.nextFloat() * 14f;
            emberSway[i] = 8f + random.nextFloat() * 18f;
            emberPhase[i] = random.nextFloat() * (float) (Math.PI * 2);
            emberColor[i] = random.nextFloat() < 0.6f ? 0xFFFF2A3C : 0xFFFF7A3D;
        }
        cloudX = new float[CLOUD_COUNT];
        cloudY = new float[CLOUD_COUNT];
        cloudRx = new float[CLOUD_COUNT];
        cloudRy = new float[CLOUD_COUNT];
        cloudDrift = new float[CLOUD_COUNT];
        cloudShade = new int[CLOUD_COUNT];
        for (int i = 0; i < CLOUD_COUNT; i++) {
            cloudX[i] = (i + random.nextFloat() * 0.8f) / (CLOUD_COUNT - 1f) * 1.15f - 0.07f;
            cloudY[i] = -0.02f + random.nextFloat() * 0.08f;
            cloudRx[i] = 0.13f + random.nextFloat() * 0.13f;
            cloudRy[i] = 0.055f + random.nextFloat() * 0.045f;
            cloudDrift[i] = 0.004f + random.nextFloat() * 0.008f;
            cloudShade[i] = random.nextFloat() < 0.5f ? 0 : 1;
        }
    }

    private void startAnim() {
        if (animating) return;
        animating = true;
        lastFrameMs = 0;
        animHandler.post(frame);
    }

    private void stopAnim() {
        animating = false;
        animHandler.removeCallbacks(frame);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (getVisibility() == VISIBLE) startAnim();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnim();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE) startAnim();
        else stopAnim();
    }

    /** Distant flash brightness 0..1: a gentle double pulse over ~0.55s. */
    private float flashLevel(float t) {
        float age = t - flashStart;
        if (age < 0f || age > 0.55f) return 0f;
        float p1 = (float) Math.exp(-age * 14f);
        float p2 = age > 0.16f ? 0.65f * (float) Math.exp(-(age - 0.16f) * 10f) : 0f;
        return Math.min(1f, p1 + p2);
    }

    private void scheduleEvents(float t) {
        if (t >= nextFlashAt) {
            flashStart = t;
            nextFlashAt = t + 3f + random.nextFloat() * 4f; // every 3-7s
            flashX = 0.08f + random.nextFloat() * 0.84f;
            flashHasBolt = random.nextFloat() < 0.45f;
            if (flashHasBolt) {
                // Faint bolt silhouette dropping from the clouds, biased to an edge.
                float bx = (random.nextBoolean() ? 0.05f + random.nextFloat() * 0.18f
                        : 0.77f + random.nextFloat() * 0.18f);
                flashX = bx;
                float x = bx;
                for (int i = 0; i < BOLT_POINTS; i++) {
                    boltX[i] = x;
                    boltY[i] = 0.06f + (0.30f * i) / (BOLT_POINTS - 1f);
                    x += (random.nextFloat() - 0.5f) * 0.045f;
                }
            }
        }
        if (t >= nextShootAt) {
            shootStart = t;
            nextShootAt = t + 6f + random.nextFloat() * 6f; // every 6-12s
            boolean leftToRight = random.nextBoolean();
            shootX = leftToRight ? 0.05f + random.nextFloat() * 0.3f
                    : 0.65f + random.nextFloat() * 0.3f;
            shootY = 0.06f + random.nextFloat() * 0.3f;
            shootVx = (leftToRight ? 1f : -1f) * (0.55f + random.nextFloat() * 0.3f);
            shootVy = 0.38f + random.nextFloat() * 0.2f;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (viewW <= 0 || viewH <= 0 || starX == null) return;
        float t = (float) timeSec;
        scheduleEvents(t);
        float flash = flashLevel(t);

        // Deep-space gradient.
        paint.setShader(bgGradient);
        paint.setAlpha(255);
        canvas.drawRect(0, 0, viewW, viewH, paint);
        paint.setShader(null);

        // Nebula clouds: layered glows drifting very slowly.
        drawGlow(canvas, nebulaRed,
                viewW * (0.42f + 0.30f * (float) Math.sin(t * 0.045f)),
                viewH * (0.30f + 0.14f * (float) Math.cos(t * 0.033f)),
                viewW * 1.25f, 165);
        drawGlow(canvas, nebulaMagenta,
                viewW * (0.72f + 0.22f * (float) Math.cos(t * 0.038f + 1.3f)),
                viewH * (0.58f + 0.16f * (float) Math.sin(t * 0.041f + 0.6f)),
                viewW * 1.0f, 120);
        drawGlow(canvas, nebulaPurple,
                viewW * (0.28f + 0.26f * (float) Math.cos(t * 0.028f + 2.1f)),
                viewH * (0.78f + 0.12f * (float) Math.sin(t * 0.036f + 1.1f)),
                viewW * 1.05f, 115);
        drawGlow(canvas, nebulaBlue,
                viewW * (0.82f + 0.16f * (float) Math.sin(t * 0.024f + 3.4f)),
                viewH * (0.16f + 0.10f * (float) Math.cos(t * 0.03f + 2.6f)),
                viewW * 0.8f, 75);

        // Stars, twinkling.
        for (int i = 0; i < STAR_COUNT; i++) {
            float tw = 0.5f + 0.5f * (float) Math.sin(t * starSpeed[i] + starPhase[i]);
            paint.setColor(starColor[i]);
            paint.setAlpha((int) (110 + 145 * tw));
            canvas.drawCircle(starX[i] * viewW, starY[i] * viewH, starR[i], paint);
        }

        // Brighter cross-sparkle stars.
        linePaint.setColor(0xFFFFFFFF);
        for (int i = 0; i < SPARKLE_COUNT; i++) {
            float tw = 0.5f + 0.5f * (float) Math.sin(t * sparkSpeed[i] + sparkPhase[i]);
            float cx = sparkX[i] * viewW;
            float cy = sparkY[i] * viewH;
            float arm = 5f + 9f * tw;
            linePaint.setAlpha((int) (70 + 170 * tw));
            linePaint.setStrokeWidth(1.6f);
            canvas.drawLine(cx - arm, cy, cx + arm, cy, linePaint);
            canvas.drawLine(cx, cy - arm, cx, cy + arm, linePaint);
            paint.setColor(0xFFFFFFFF);
            paint.setAlpha((int) (90 + 165 * tw));
            canvas.drawCircle(cx, cy, 1.8f + 1.2f * tw, paint);
        }

        // Shooting star: bright head with a fading trail.
        float shootAge = t - shootStart;
        if (shootAge >= 0f && shootAge < 0.9f) {
            float hx = (shootX + shootVx * shootAge) * viewW;
            float hy = (shootY + shootVy * shootAge) * viewH;
            float fade = 1f - shootAge / 0.9f;
            for (int s = 0; s < 6; s++) {
                float back = s * 0.018f;
                float tx = hx - shootVx * back * viewW;
                float ty = hy - shootVy * back * viewH;
                paint.setColor(0xFFFFFFFF);
                paint.setAlpha((int) (200 * fade * (1f - s / 6f)));
                canvas.drawCircle(tx, ty, 2.4f - s * 0.32f, paint);
            }
        }

        // Distant lightning glow behind the clouds (gentle, never strobe).
        if (flash > 0.01f) {
            drawGlow(canvas, flashGlow, flashX * viewW, viewH * 0.05f,
                    viewW * 1.15f, (int) (74 * flash));
        }

        // Storm clouds along the top: red rim light first, then dark bodies.
        for (int i = 0; i < CLOUD_COUNT; i++) {
            float cx = (cloudX[i] + cloudDrift[i] * (float) Math.sin(t * 0.05f + i)) * viewW;
            float cy = cloudY[i] * viewH;
            float rx = cloudRx[i] * viewW;
            float ry = cloudRy[i] * viewH;
            // Red rim light under each puff (soft glow bitmap, stretched).
            dst.set(cx - rx, cy - ry + ry * 0.42f, cx + rx, cy + ry + ry * 0.42f);
            paint.setAlpha(80);
            canvas.drawBitmap(nebulaRed, null, dst, paint);
            // Soft dark cloud body.
            dst.set(cx - rx, cy - ry, cx + rx, cy + ry);
            paint.setAlpha(255);
            canvas.drawBitmap(cloudShade[i] == 0 ? cloudDark : cloudLight, null, dst, paint);
            if (flash > 0.01f) {
                // Clouds catch the distant flash.
                paint.setAlpha((int) (46 * flash));
                canvas.drawBitmap(cloudFlash, null, dst, paint);
            }
        }

        // Rare faint bolt silhouette at an edge, under the clouds.
        if (flashHasBolt && flash > 0.01f) {
            boltPath.reset();
            boltPath.moveTo(boltX[0] * viewW, boltY[0] * viewH);
            for (int i = 1; i < BOLT_POINTS; i++) {
                boltPath.lineTo(boltX[i] * viewW, boltY[i] * viewH);
            }
            linePaint.setColor(0xFFFF5A6E);
            linePaint.setAlpha((int) (52 * flash));
            linePaint.setStrokeWidth(5f);
            canvas.drawPath(boltPath, linePaint);
            linePaint.setColor(0xFFFFE3E8);
            linePaint.setAlpha((int) (95 * flash));
            linePaint.setStrokeWidth(1.8f);
            canvas.drawPath(boltPath, linePaint);
        }

        // Embers rising from the bottom, swaying side to side.
        float span = viewH + 40;
        for (int i = 0; i < EMBER_COUNT; i++) {
            float y = emberY[i] * viewH - t * emberSpeed[i];
            y = ((y % span) + span) % span - 20;
            float x = emberX[i] * viewW + emberSway[i] * (float) Math.sin(t * 0.5f + emberPhase[i]);
            float edge = Math.min(y, viewH - y);
            float fade = Math.min(1f, edge / 100f);
            paint.setColor(emberColor[i]);
            paint.setAlpha((int) (205 * fade));
            canvas.drawCircle(x, y, emberR[i], paint);
        }

        // Soft top wash while the distant flash lasts (modest alpha).
        if (flash > 0.01f) {
            paint.setColor(0xFFCDBEFF);
            paint.setAlpha((int) (24 * flash));
            canvas.drawRect(0, 0, viewW, viewH * 0.45f, paint);
        }

        // Vignette keeps edges deep so cards and text pop.
        paint.setShader(vignette);
        paint.setAlpha(255);
        canvas.drawRect(0, 0, viewW, viewH, paint);
        paint.setShader(null);
        paint.setAlpha(255);
    }

    private void drawGlow(Canvas canvas, Bitmap glow, float cx, float cy, float size, int alpha) {
        dst.set(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f);
        paint.setAlpha(alpha);
        canvas.drawBitmap(glow, null, dst, paint);
    }
}
