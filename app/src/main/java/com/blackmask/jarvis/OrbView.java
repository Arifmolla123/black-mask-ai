package com.blackmask.jarvis;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.util.Random;

/**
 * Arc-reactor / BLACK MASK HUD core - the face of Black Mask AI.
 * Rotating tick ring + dashed arc ring + reactor coils around a pulsing core,
 * with procedural red lightning crackling from the core to the rings.
 * Bolts flicker in at random intervals; a tap fires a bigger strike burst.
 * Spins and crackles faster while listening, slow and steady when idle.
 *
 * Performance: redraw capped at ~30fps, animation stops when hidden/detached,
 * all Paint/Path/bolt/spark storage preallocated and reused.
 */
public class OrbView extends View {

    private static final int MAX_BOLTS = 7;
    private static final int MAX_POINTS = 26;
    private static final int MAX_SPARKS = 26;
    private static final long FRAME_MS = 33; // ~30fps cap

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path boltPath = new Path();
    private final Random rnd = new Random();

    private float pulse = 0f;
    private float rot = 0f;
    private float flash = 0f; // core flash after a strike, decays to 0
    private boolean listening = false;
    private ValueAnimator animator;
    private long lastFrameAt = 0L;
    private long nextStrikeAt = 0L;

    /** One lightning bolt: jagged polyline in normalized coords (x,y in units of base radius). */
    private static class Bolt {
        final float[] xs = new float[MAX_POINTS];
        final float[] ys = new float[MAX_POINTS];
        final float[] bxs = new float[10]; // branch polyline
        final float[] bys = new float[10];
        int points = 0;
        int branchPoints = 0;
        long bornAt = 0L;
        long lifeMs = 0L;
        boolean active = false;
    }

    private final Bolt[] bolts = new Bolt[MAX_BOLTS];

    /** Tiny drifting spark particle, normalized coords. */
    private static class Spark {
        float x, y, vx, vy;
        long bornAt, lifeMs;
        boolean active = false;
    }

    private final Spark[] sparks = new Spark[MAX_SPARKS];

    public OrbView(Context context) {
        super(context);
        init();
    }

    public OrbView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < MAX_BOLTS; i++) bolts[i] = new Bolt();
        for (int i = 0; i < MAX_SPARKS; i++) sparks[i] = new Spark();
        // Visual only: a tap fires a big lightning burst. Returning false lets
        // the existing click listener (listen) run exactly as before.
        setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                long now = System.currentTimeMillis();
                spawnStrike(now, 3);
                flash = 1f;
            }
            return false;
        });
    }

    public void setListening(boolean listening) {
        this.listening = listening;
        startAnimator();
    }

    private void startAnimator() {
        if (animator != null) animator.cancel();
        lastFrameAt = System.currentTimeMillis();
        nextStrikeAt = lastFrameAt + 350;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(1000);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setRepeatMode(ValueAnimator.RESTART);
        animator.addUpdateListener(a -> {
            long now = System.currentTimeMillis();
            if (now - lastFrameAt < FRAME_MS) return; // cap at ~30fps
            float dt = Math.min(now - lastFrameAt, 100L) / 1000f;
            lastFrameAt = now;
            // Breathing phase: fast while listening, slow when idle.
            pulse += dt / (listening ? 0.7f : 2.2f);
            if (pulse >= 1f) pulse -= 1f;
            rot += dt * (listening ? 150f : 30f);
            if (rot >= 360f) rot -= 360f;
            flash = Math.max(0f, flash - dt * 3.5f);
            if (now >= nextStrikeAt) {
                int count = 1;
                float roll = rnd.nextFloat();
                if (roll > 0.82f) count = 3;
                else if (roll > 0.55f) count = 2;
                spawnStrike(now, count);
                flash = Math.max(flash, count >= 3 ? 0.8f : 0.45f);
                nextStrikeAt = now + (listening
                        ? 150 + rnd.nextInt(350)
                        : 400 + rnd.nextInt(1100));
            }
            invalidate();
        });
        animator.start();
    }

    private void stopAnimator() {
        if (animator != null) animator.cancel();
        animator = null;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (getVisibility() == VISIBLE) startAnimator();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnimator();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE) {
            if (isAttachedToWindow() && animator == null) startAnimator();
        } else {
            stopAnimator();
        }
    }

    // ---- Lightning generation -------------------------------------------------

    private void spawnStrike(long now, int count) {
        for (int n = 0; n < count; n++) {
            Bolt b = null;
            for (Bolt candidate : bolts) {
                if (!candidate.active || now - candidate.bornAt > candidate.lifeMs) {
                    b = candidate;
                    break;
                }
            }
            if (b == null) return;
            buildBolt(b, now);
            spawnSparks(now, b);
        }
    }

    /**
     * Build one jagged bolt via midpoint displacement. Two kinds:
     * core -> outer ring (radial), or ring -> ring arc across the dial.
     */
    private void buildBolt(Bolt b, long now) {
        float startAngle = rnd.nextFloat() * (float) (Math.PI * 2);
        float x0, y0, x1, y1;
        if (rnd.nextFloat() < 0.68f) {
            // Core edge out to the tick ring.
            float r0 = 0.30f;
            float endAngle = startAngle + (rnd.nextFloat() - 0.5f) * 1.1f;
            float r1 = 0.90f + rnd.nextFloat() * 0.10f;
            x0 = r0 * (float) Math.cos(startAngle);
            y0 = r0 * (float) Math.sin(startAngle);
            x1 = r1 * (float) Math.cos(endAngle);
            y1 = r1 * (float) Math.sin(endAngle);
        } else {
            // Arc between two points on the outer ring.
            float sweep = (0.7f + rnd.nextFloat() * 1.4f) * (rnd.nextBoolean() ? 1 : -1);
            float r = 0.86f + rnd.nextFloat() * 0.12f;
            x0 = r * (float) Math.cos(startAngle);
            y0 = r * (float) Math.sin(startAngle);
            x1 = r * (float) Math.cos(startAngle + sweep);
            y1 = r * (float) Math.sin(startAngle + sweep);
        }
        int segments = 9 + rnd.nextInt(6); // 9..14 segments
        b.points = segments + 1;
        float dx = x1 - x0, dy = y1 - y0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        float px = len > 0 ? -dy / len : 0f; // perpendicular unit vector
        float py = len > 0 ? dx / len : 0f;
        float amp = 0.16f * len; // jaggedness
        for (int i = 0; i <= segments; i++) {
            float t = (float) i / segments;
            float envelope = (float) Math.sin(t * Math.PI); // pin both ends
            float off = (rnd.nextFloat() * 2f - 1f) * amp * envelope;
            // Extra small zigzag so it reads as lightning, not a wavy line.
            off += ((i % 2 == 0) ? 1 : -1) * amp * 0.35f * envelope * rnd.nextFloat();
            b.xs[i] = x0 + dx * t + px * off;
            b.ys[i] = y0 + dy * t + py * off;
        }
        // Branch: shorter jagged fork from a middle point.
        b.branchPoints = 0;
        if (rnd.nextFloat() < 0.65f) {
            int from = 2 + rnd.nextInt(Math.max(1, segments - 4));
            float bx = b.xs[from], by = b.ys[from];
            float bAngle = (float) Math.atan2(by, bx) + (rnd.nextFloat() - 0.5f) * 1.6f;
            float bLen = 0.18f + rnd.nextFloat() * 0.22f;
            float ex = bx + bLen * (float) Math.cos(bAngle);
            float ey = by + bLen * (float) Math.sin(bAngle);
            int bSeg = 4 + rnd.nextInt(3);
            b.branchPoints = bSeg + 1;
            float bdx = ex - bx, bdy = ey - by;
            float bl = (float) Math.sqrt(bdx * bdx + bdy * bdy);
            float bpx = bl > 0 ? -bdy / bl : 0f;
            float bpy = bl > 0 ? bdx / bl : 0f;
            for (int i = 0; i <= bSeg; i++) {
                float t = (float) i / bSeg;
                float off = (rnd.nextFloat() * 2f - 1f) * 0.05f
                        * (float) Math.sin(t * Math.PI);
                b.bxs[i] = bx + bdx * t + bpx * off;
                b.bys[i] = by + bdy * t + bpy * off;
            }
        }
        b.bornAt = now;
        b.lifeMs = 90 + rnd.nextInt(140); // 90..230ms flicker
        b.active = true;
    }

    private void spawnSparks(long now, Bolt b) {
        int want = 2 + rnd.nextInt(3);
        int spawned = 0;
        for (Spark s : sparks) {
            if (spawned >= want) break;
            if (s.active && now - s.bornAt <= s.lifeMs) continue;
            int idx = rnd.nextInt(b.points);
            s.x = b.xs[idx];
            s.y = b.ys[idx];
            float a = rnd.nextFloat() * (float) (Math.PI * 2);
            float speed = 0.10f + rnd.nextFloat() * 0.22f;
            s.vx = speed * (float) Math.cos(a);
            s.vy = speed * (float) Math.sin(a);
            s.bornAt = now;
            s.lifeMs = 350 + rnd.nextInt(450);
            s.active = true;
            spawned++;
        }
    }

    // ---- Drawing --------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float base = Math.min(getWidth(), getHeight()) / 2f;
        long now = System.currentTimeMillis();

        // Breathing outer glow (smooth sine wave, not a linear pulse).
        float breath = (float) (0.5f + 0.5f * Math.sin(pulse * Math.PI * 2f));
        for (int i = 3; i >= 1; i--) {
            float r = base * (0.55f + 0.15f * i) * (1f + 0.06f * breath + 0.05f * flash);
            int alpha = (int) (24 + 26 * (1f - breath) + (listening ? 24 : 0) + 40 * flash);
            fill.setColor(Color.argb(Math.min(alpha, 110), 255, 42, 60));
            canvas.drawCircle(cx, cy, r, fill);
        }

        // Radar sweep - a bright arc that circles the dial like a scanner.
        stroke.setStrokeWidth(base * 0.045f);
        stroke.setColor(Color.argb(listening ? 220 : 150, 255, 42, 60));
        float sweepStart = rot * 1.2f;
        canvas.drawArc(cx - base * 0.80f, cy - base * 0.80f,
                cx + base * 0.80f, cy + base * 0.80f, sweepStart, 55, false, stroke);
        stroke.setColor(Color.argb(60, 255, 42, 60));
        canvas.drawArc(cx - base * 0.80f, cy - base * 0.80f,
                cx + base * 0.80f, cy + base * 0.80f, sweepStart + 55, 40, false, stroke);

        // Outer rotating tick ring - the BLACK MASK HUD dial.
        stroke.setStrokeWidth(base * 0.02f);
        for (int i = 0; i < 60; i++) {
            float a = (float) Math.toRadians(i * 6 + rot);
            float cos = (float) Math.cos(a);
            float sin = (float) Math.sin(a);
            float r1 = base * 0.97f;
            float r2 = base * (i % 5 == 0 ? 0.88f : 0.93f);
            stroke.setColor(Color.argb(i % 5 == 0 ? 220 : 110, 255, 42, 60));
            canvas.drawLine(cx + r1 * cos, cy + r1 * sin, cx + r2 * cos, cy + r2 * sin, stroke);
        }

        // Dashed arc ring, rotating the other way.
        stroke.setStrokeWidth(base * 0.035f);
        stroke.setColor(Color.argb(150, 255, 42, 60));
        for (int i = 0; i < 12; i++) {
            float start = i * 30 - rot * 1.5f;
            canvas.drawArc(cx - base * 0.80f, cy - base * 0.80f,
                    cx + base * 0.80f, cy + base * 0.80f, start, 18, false, stroke);
        }

        // Thin static ring.
        stroke.setStrokeWidth(base * 0.015f);
        stroke.setColor(Color.argb(120, 255, 90, 100));
        canvas.drawCircle(cx, cy, base * 0.66f, stroke);

        // Middle ring.
        fill.setColor(Color.argb(listening ? 200 : 140, 139, 0, 18));
        canvas.drawCircle(cx, cy, base * 0.52f, fill);

        // Reactor coils - 4 arc segments slowly rotating.
        stroke.setStrokeWidth(base * 0.05f);
        stroke.setColor(Color.argb(200, 255, 42, 60));
        for (int i = 0; i < 4; i++) {
            float start = i * 90 + rot * 0.8f + 10;
            canvas.drawArc(cx - base * 0.44f, cy - base * 0.44f,
                    cx + base * 0.44f, cy + base * 0.44f, start, 60, false, stroke);
        }

        // Red lightning bolts over the rings, under the core.
        drawBolts(canvas, cx, cy, base, now);
        drawSparks(canvas, cx, cy, base, now);

        // Core (breathes with the sine wave, flares on a strike).
        fill.setColor(Color.argb(255, 255, 42, 60));
        canvas.drawCircle(cx, cy, base * (0.34f + 0.05f * breath + 0.04f * flash), fill);
        // Hot center.
        fill.setColor(Color.argb(230, 255, 255, 255));
        canvas.drawCircle(cx, cy, base * (0.13f + 0.03f * breath + 0.05f * flash), fill);

        // Orbiting dot on the thin ring.
        float oa = (float) Math.toRadians(rot * 2);
        fill.setColor(Color.argb(255, 255, 120, 130));
        canvas.drawCircle(cx + base * 0.66f * (float) Math.cos(oa),
                cy + base * 0.66f * (float) Math.sin(oa), base * 0.035f, fill);
        // Second dot, counter-rotating on the middle ring.
        float ob = (float) Math.toRadians(-rot * 1.4f + 120);
        fill.setColor(Color.argb(220, 255, 200, 205));
        canvas.drawCircle(cx + base * 0.52f * (float) Math.cos(ob),
                cy + base * 0.52f * (float) Math.sin(ob), base * 0.028f, fill);
    }

    private void drawBolts(Canvas canvas, float cx, float cy, float base, long now) {
        for (Bolt b : bolts) {
            if (!b.active) continue;
            long age = now - b.bornAt;
            if (age > b.lifeMs) {
                b.active = false;
                continue;
            }
            float t = (float) age / b.lifeMs;
            // Fast attack, flickery decay - like a real strike.
            float alpha = (t < 0.25f ? t / 0.25f : 1f - (t - 0.25f) / 0.75f);
            alpha *= 0.65f + 0.35f * rnd.nextFloat();
            if (alpha <= 0.02f) continue;
            drawBoltPass(canvas, cx, cy, base, b, alpha, base * 0.034f,
                    Color.argb((int) (alpha * 90), 255, 30, 45));   // wide red glow
            drawBoltPass(canvas, cx, cy, base, b, alpha, base * 0.014f,
                    Color.argb((int) (alpha * 230), 255, 60, 70));  // bright red body
            drawBoltPass(canvas, cx, cy, base, b, alpha, base * 0.005f,
                    Color.argb((int) (alpha * 255), 255, 235, 238)); // white-hot core
        }
    }

    private void drawBoltPass(Canvas canvas, float cx, float cy, float base,
                              Bolt b, float alpha, float width, int color) {
        stroke.setStrokeWidth(width);
        stroke.setColor(color);
        boltPath.reset();
        boltPath.moveTo(cx + b.xs[0] * base, cy + b.ys[0] * base);
        for (int i = 1; i < b.points; i++) {
            boltPath.lineTo(cx + b.xs[i] * base, cy + b.ys[i] * base);
        }
        canvas.drawPath(boltPath, stroke);
        if (b.branchPoints > 1) {
            boltPath.reset();
            boltPath.moveTo(cx + b.bxs[0] * base, cy + b.bys[0] * base);
            for (int i = 1; i < b.branchPoints; i++) {
                boltPath.lineTo(cx + b.bxs[i] * base, cy + b.bys[i] * base);
            }
            canvas.drawPath(boltPath, stroke);
        }
    }

    private void drawSparks(Canvas canvas, float cx, float cy, float base, long now) {
        for (Spark s : sparks) {
            if (!s.active) continue;
            long age = now - s.bornAt;
            if (age > s.lifeMs) {
                s.active = false;
                continue;
            }
            float t = (float) age / s.lifeMs;
            float ageSec = age / 1000f;
            float x = s.x + s.vx * ageSec;
            float y = s.y + s.vy * ageSec;
            int alpha = (int) ((1f - t) * 220);
            fill.setColor(Color.argb(alpha, 255, 150, 155));
            canvas.drawCircle(cx + x * base, cy + y * base,
                    base * 0.012f * (1f - t * 0.6f), fill);
        }
    }
}
