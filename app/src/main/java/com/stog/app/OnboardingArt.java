package com.stog.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.Nullable;

import com.google.android.material.color.MaterialColors;

/**
 * The small animated picture above each onboarding page, drawn from the app's own shapes in ink, line and accent colors:
 * the scattered chat, map and spreadsheet steps folding into STOG, and an Instagram-like post being shared to STOG inside the phone frame.
 */
public final class OnboardingArt extends View {
    public static final int STORY = 0, POST = 1;
    private static final long DURATION = 1600L;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int ink, accent, line, surface, muted;
    private int kind = STORY;
    private float progress = 1f;
    @Nullable private ValueAnimator animator;
    private String[] labels = {"", "", ""};
    @Nullable private android.graphics.Bitmap mark;
    private final Paint markPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    public OnboardingArt(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        ink = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface);
        accent = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary);
        line = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant);
        surface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface);
        muted = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainer);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    }

    void show(int kind, String[] labels) { this.kind = kind; this.labels = labels; progress = 1f; invalidate(); }

    /** Replays the picture from the start; with animations turned off in system settings it is shown finished. */
    void play() {
        if (animator != null) animator.cancel();
        if (!MainFragment.motionEnabled(getContext())) { progress = 1f; invalidate(); return; }
        animator = ValueAnimator.ofFloat(0f, 1f).setDuration(kind == STORY ? 5 * DURATION / 2 : 2 * DURATION);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(update -> { progress = (float) update.getAnimatedValue(); invalidate(); });
        animator.start();
    }

    @Override protected void onDetachedFromWindow() {
        if (animator != null) animator.cancel();
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        float density = getResources().getDisplayMetrics().density;
        stroke.setStrokeWidth(2f * density);
        text.setTextSize(13f * density);
        if (kind == STORY) drawStory(canvas, density); else drawPost(canvas, density);
    }

    /** Part of {@link #progress} between {@code start} and {@code end}, eased out, clamped to 0..1. */
    private float phase(float start, float end) {
        float t = Math.max(0f, Math.min(1f, (progress - start) / (end - start)));
        return 1f - (1f - t) * (1f - t) * (1f - t);
    }

    private void drawStory(Canvas canvas, float density) {
        float w = getWidth(), h = getHeight(), d = density;
        float card = Math.min(w * 0.24f, h * 0.34f), y = h * 0.42f;
        float[] xs = {w * 0.17f, w * 0.5f, w * 0.83f};
        float merge = phase(0.55f, 0.74f);
        for (int i = 0; i < 3; i++) {
            float t = phase(0.04f + i * 0.16f, 0.24f + i * 0.16f);
            if (t <= 0f) continue;
            float alpha = t * (1f - merge);
            if (i > 0 && merge < 1f) {
                stroke.setColor(line);
                stroke.setAlpha(Math.round(255 * alpha));
                stroke.setPathEffect(new android.graphics.DashPathEffect(new float[] {5 * d, 5 * d}, 0));
                float from = xs[i - 1] + card / 2f + 6 * d, to = xs[i] - card / 2f - 6 * d;
                canvas.drawLine(from, y, from + (to - from) * t, y, stroke);
                stroke.setPathEffect(null);
            }
            float cx = xs[i] + (w * 0.5f - xs[i]) * merge, cy = y - (1f - t) * 18 * d;
            RectF box = new RectF(cx - card / 2f, cy - card / 2f, cx + card / 2f, cy + card / 2f);
            fill.setColor(surface);
            fill.setAlpha(Math.round(255 * alpha));
            canvas.drawRoundRect(box, 16 * d, 16 * d, fill);
            stroke.setColor(ink);
            stroke.setAlpha(Math.round(255 * alpha));
            canvas.drawRoundRect(box, 16 * d, 16 * d, stroke);
            drawStoryIcon(canvas, i, box, d);
            text.setColor(ink);
            text.setAlpha(Math.round(255 * alpha));
            float labelWidth = text.measureText(labels[i]);
            canvas.drawText(labels[i], cx - labelWidth / 2f, box.bottom + 22 * d, text);
        }
        stroke.setAlpha(255); fill.setAlpha(255); text.setAlpha(255);
        if (merge > 0f) {
            float size = card * (0.7f + 0.45f * merge + (float) Math.sin(merge * Math.PI) * 0.1f);
            RectF tile = new RectF(w * 0.5f - size / 2f, y - size / 2f, w * 0.5f + size / 2f, y + size / 2f);
            fill.setColor(ink);
            fill.setAlpha(Math.round(255 * merge));
            canvas.drawRoundRect(tile, 22 * d, 22 * d, fill);
            drawMark(canvas, tile, merge);
            fill.setAlpha(255);
        }
        if (labels.length > 7) {
            text.setTextSize(12.5f * d);
            float pillH = 30 * d, gap = 22 * d, total = -gap;
            float[] widths = new float[4];
            for (int i = 0; i < 4; i++) { widths[i] = text.measureText(labels[4 + i]) + 24 * d; total += widths[i] + gap; }
            float x = w / 2f - total / 2f, top = y + card * 0.75f + 18 * d;
            for (int i = 0; i < 4; i++) {
                RectF pill = new RectF(x, top, x + widths[i], top + pillH);
                if (i > 0) {
                    float link = phase(0.74f + i * 0.06f, 0.8f + i * 0.06f);
                    if (link > 0f) {
                        float from = x - gap + 4 * d, to = x - 4 * d;
                        stroke.setColor(ink);
                        canvas.drawLine(from, pill.centerY(), from + (to - from) * link, pill.centerY(), stroke);
                        if (link >= 1f) {
                            canvas.drawLine(to, pill.centerY(), to - 4 * d, pill.centerY() - 4 * d, stroke);
                            canvas.drawLine(to, pill.centerY(), to - 4 * d, pill.centerY() + 4 * d, stroke);
                        }
                    }
                }
                float shown = phase(0.76f + i * 0.06f, 0.84f + i * 0.06f);
                if (shown > 0f) {
                    boolean lastStep = i == 3;
                    fill.setColor(lastStep ? ink : surface);
                    fill.setAlpha(Math.round(255 * shown));
                    canvas.drawRoundRect(pill, pillH / 2f, pillH / 2f, fill);
                    stroke.setColor(ink);
                    stroke.setAlpha(Math.round(255 * shown));
                    canvas.drawRoundRect(pill, pillH / 2f, pillH / 2f, stroke);
                    text.setColor(lastStep ? surface : ink);
                    text.setAlpha(Math.round(255 * shown));
                    canvas.drawText(labels[4 + i], x + 12 * d, pill.centerY() + text.getTextSize() * 0.35f + (1f - shown) * 6 * d, text);
                    stroke.setAlpha(255); fill.setAlpha(255); text.setAlpha(255);
                }
                x += widths[i] + gap;
            }
            text.setTextSize(13f * d);
        }
    }

    private void drawStoryIcon(Canvas canvas, int index, RectF box, float d) {
        float cx = box.centerX(), cy = box.centerY(), u = box.width() / 6f;
        if (index == 0) {
            RectF left = new RectF(cx - u * 2f, cy - u * 1.4f, cx + u * 0.6f, cy + u * 0.2f);
            canvas.drawRoundRect(left, u * 0.7f, u * 0.7f, stroke);
            fill.setColor(accent);
            fill.setAlpha(stroke.getAlpha());
            RectF right = new RectF(cx - u * 0.6f, cy + u * 0.4f, cx + u * 2f, cy + u * 1.8f);
            canvas.drawRoundRect(right, u * 0.7f, u * 0.7f, fill);
        } else if (index == 1) {
            Path pin = new Path();
            pin.addCircle(cx, cy - u * 0.5f, u * 1.1f, Path.Direction.CW);
            canvas.drawPath(pin, stroke);
            canvas.drawLine(cx - u * 0.75f, cy + u * 0.3f, cx, cy + u * 1.8f, stroke);
            canvas.drawLine(cx + u * 0.75f, cy + u * 0.3f, cx, cy + u * 1.8f, stroke);
            fill.setColor(accent);
            fill.setAlpha(stroke.getAlpha());
            canvas.drawCircle(cx, cy - u * 0.5f, u * 0.42f, fill);
        } else {
            RectF pad = new RectF(cx - u * 1.6f, cy - u * 1.9f, cx + u * 1.6f, cy + u * 1.9f);
            canvas.drawRoundRect(pad, u * 0.4f, u * 0.4f, stroke);
            for (int row = 0; row < 3; row++) {
                float ly = pad.top + u * (1.1f + row * 0.9f);
                canvas.drawLine(pad.left + u * 0.6f, ly, row == 2 ? cx : pad.right - u * 0.6f, ly, stroke);
            }
        }
    }

    private void drawMark(Canvas canvas, RectF box, float alpha) {
        if (mark == null) mark = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.stog_mark);
        if (mark == null) return;
        // stog_mark.png draws the hexagon in the middle 37% of a padded square (pixels 136..297 x 116..309 of 432).
        android.graphics.Rect source = new android.graphics.Rect(Math.round(mark.getWidth() * 0.315f), Math.round(mark.getHeight() * 0.268f),
            Math.round(mark.getWidth() * 0.688f), Math.round(mark.getHeight() * 0.716f));
        float height = Math.min(box.width(), box.height()) * 0.5f, width = height * source.width() / source.height();
        RectF target = new RectF(box.centerX() - width / 2f, box.centerY() - height / 2f, box.centerX() + width / 2f, box.centerY() + height / 2f);
        markPaint.setColorFilter(new android.graphics.PorterDuffColorFilter(surface, android.graphics.PorterDuff.Mode.SRC_IN));
        markPaint.setAlpha(Math.round(255 * alpha));
        canvas.drawBitmap(mark, source, target, markPaint);
    }

    private void drawPost(Canvas canvas, float density) {
        float w = getWidth(), h = getHeight(), d = density, inset = 12 * d;
        canvas.drawColor(surface);
        float barY = 22 * d;
        stroke.setColor(ink);
        stroke.setStrokeWidth(3.5f * d);
        canvas.drawLine(inset, barY, inset + w * 0.3f, barY, stroke);
        stroke.setStrokeWidth(1.8f * d);
        canvas.drawCircle(w - inset - 6 * d, barY, 6 * d, stroke);
        heart(canvas, w - inset - 30 * d, barY, 6 * d, false);

        float headY = barY + 34 * d;
        fill.setColor(accent);
        canvas.drawCircle(inset + 13 * d, headY, 13 * d, fill);
        fill.setColor(surface);
        canvas.drawCircle(inset + 13 * d, headY, 10.5f * d, fill);
        fill.setColor(muted);
        canvas.drawCircle(inset + 13 * d, headY, 9 * d, fill);
        text.setColor(ink);
        text.setTextSize(12f * d);
        canvas.drawText(labels[0], inset + 34 * d, headY - 1 * d, text);
        text.setColor(line);
        text.setTextSize(10f * d);
        canvas.drawText(labels[1], inset + 34 * d, headY + 12 * d, text);
        fill.setColor(ink);
        for (int dot = 0; dot < 3; dot++) canvas.drawCircle(w - inset - dot * 5 * d, headY, 1.5f * d, fill);

        RectF photo = new RectF(0, headY + 22 * d, w, headY + 22 * d + w);
        fill.setColor(muted);
        canvas.drawRect(photo, fill);
        fill.setColor(accent);
        canvas.drawCircle(photo.left + w * 0.7f, photo.top + w * 0.28f, w * 0.09f, fill);
        Path far = new Path();
        far.moveTo(photo.left, photo.bottom);
        far.lineTo(photo.left, photo.top + w * 0.62f);
        far.lineTo(photo.left + w * 0.3f, photo.top + w * 0.4f);
        far.lineTo(photo.left + w * 0.52f, photo.top + w * 0.58f);
        far.lineTo(photo.left + w * 0.74f, photo.top + w * 0.46f);
        far.lineTo(photo.right, photo.top + w * 0.66f);
        far.lineTo(photo.right, photo.bottom);
        far.close();
        fill.setColor(line);
        canvas.drawPath(far, fill);
        Path sea = new Path();
        sea.moveTo(photo.left, photo.bottom);
        sea.lineTo(photo.left, photo.top + w * 0.8f);
        sea.quadTo(photo.left + w * 0.5f, photo.top + w * 0.72f, photo.right, photo.top + w * 0.82f);
        sea.lineTo(photo.right, photo.bottom);
        sea.close();
        fill.setColor(ink);
        fill.setAlpha(40);
        canvas.drawPath(sea, fill);
        fill.setAlpha(255);

        float iconY = photo.bottom + 18 * d, icon = 8 * d;
        float heartX = inset + icon, bubbleX = heartX + 28 * d, planeX = bubbleX + 28 * d;
        heart(canvas, heartX, iconY, icon, progress >= 0.12f);
        stroke.setColor(ink);
        canvas.drawCircle(bubbleX, iconY, icon * 0.9f, stroke);
        float pulse = phase(0.22f, 0.4f);
        if (pulse > 0f && progress < 0.5f) {
            fill.setColor(accent);
            fill.setAlpha(Math.round(110 * (float) Math.sin(pulse * Math.PI)));
            canvas.drawCircle(planeX, iconY, icon * (1.1f + 1.3f * pulse), fill);
            fill.setAlpha(255);
        }
        Path plane = new Path();
        plane.moveTo(planeX - icon, iconY - icon * 0.1f);
        plane.lineTo(planeX + icon, iconY - icon);
        plane.lineTo(planeX + icon * 0.2f, iconY + icon);
        plane.close();
        stroke.setColor(progress >= 0.22f && progress < 0.5f ? accent : ink);
        canvas.drawPath(plane, stroke);
        text.setColor(ink);
        text.setTextSize(11.5f * d);
        canvas.drawText(labels[2], inset, iconY + 26 * d, text);
        stroke.setColor(line);
        canvas.drawLine(inset, iconY + 40 * d, w * 0.7f, iconY + 40 * d, stroke);

        float sheet = phase(0.42f, 0.58f);
        if (sheet > 0f) {
            fill.setColor(ink);
            fill.setAlpha(Math.round(70 * sheet));
            canvas.drawRect(0, 0, w, h, fill);
            fill.setAlpha(255);
            float sheetH = Math.min(h * 0.36f, 170 * d);
            RectF panel = new RectF(0, h - sheetH * sheet, w, h + 20 * d);
            fill.setColor(surface);
            canvas.drawRoundRect(panel, 18 * d, 18 * d, fill);
            fill.setColor(line);
            canvas.drawRoundRect(new RectF(w / 2f - 18 * d, panel.top + 8 * d, w / 2f + 18 * d, panel.top + 12 * d), 2 * d, 2 * d, fill);
            text.setColor(ink);
            text.setTextSize(12f * d);
            canvas.drawText(labels[3], inset, panel.top + 34 * d, text);
            float tile = 19 * d, tileY = panel.top + 70 * d;
            for (int app = 0; app < 4; app++) {
                float cx = w * (0.14f + 0.24f * app);
                RectF box = new RectF(cx - tile, tileY - tile, cx + tile, tileY + tile);
                if (app == 1) {
                    float chosen = phase(0.62f, 0.72f);
                    if (chosen > 0f) {
                        fill.setColor(accent);
                        fill.setAlpha(Math.round(120 * chosen));
                        canvas.drawRoundRect(new RectF(box.left - 6 * d, box.top - 6 * d, box.right + 6 * d, box.bottom + 6 * d), 14 * d, 14 * d, fill);
                        fill.setAlpha(255);
                    }
                    fill.setColor(ink);
                    canvas.drawRoundRect(box, 11 * d, 11 * d, fill);
                    drawMark(canvas, box, 1f);
                    text.setColor(ink);
                    text.setTextSize(10f * d);
                    float name = text.measureText(labels[4]);
                    canvas.drawText(labels[4], cx - name / 2f, box.bottom + 16 * d, text);
                } else {
                    fill.setColor(muted);
                    canvas.drawRoundRect(box, 11 * d, 11 * d, fill);
                    stroke.setColor(line);
                    canvas.drawLine(cx - tile * 0.7f, box.bottom + 12 * d, cx + tile * 0.7f, box.bottom + 12 * d, stroke);
                }
            }
            float tap = phase(0.64f, 0.8f);
            if (tap > 0f && tap < 1f) {
                fill.setColor(ink);
                fill.setAlpha(Math.round(60 * (1f - tap)));
                canvas.drawCircle(w * 0.38f, tileY, tile * (0.6f + 1.4f * tap), fill);
                fill.setAlpha(255);
            }
        }
        text.setTextSize(13f * d);
    }

    private void heart(Canvas canvas, float x, float y, float size, boolean liked) {
        Path heart = new Path();
        heart.moveTo(x, y + size * 0.9f);
        heart.cubicTo(x - size * 1.6f, y - size * 0.2f, x - size * 0.6f, y - size * 1.3f, x, y - size * 0.35f);
        heart.cubicTo(x + size * 0.6f, y - size * 1.3f, x + size * 1.6f, y - size * 0.2f, x, y + size * 0.9f);
        if (liked) { fill.setColor(accent); canvas.drawPath(heart, fill); }
        else { stroke.setColor(ink); canvas.drawPath(heart, stroke); }
    }

}
