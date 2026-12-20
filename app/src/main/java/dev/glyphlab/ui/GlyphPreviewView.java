package dev.glyphlab.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import dev.glyphlab.core.GlyphLights;

/**
 * A live copy of the phone's Glyph lights: one rounded square per light, each a 3x3 grid of
 * dots like the Phone (4a)'s mini-LEDs. Drawn as a row so it fits the top of the screen.
 */
public class GlyphPreviewView extends View {

    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private int[] values = new int[6];
    private final float density;

    public GlyphPreviewView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(1.2f * density);
        frame.setColor(0xFF2A2A2A);
        dot.setColor(0xFFFFFFFF);
        glow.setColor(0xFFFFFFFF);
        setContentDescription("Live copy of the Glyph lights");
    }

    public void setFrame(int[] brightness) {
        if (brightness.length > 0) values = brightness;
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        int n = Math.max(1, values.length);
        float cell = Math.min(64 * density, width / (n + (n - 1) * 0.25f));
        setMeasuredDimension(width, Math.round(cell + 8 * density));
    }

    @Override
    protected void onDraw(Canvas c) {
        int n = values.length;
        if (n == 0) return;
        float gap = 0.25f;
        float cell = Math.min(getHeight() - 8 * density, getWidth() / (n + (n - 1) * gap));
        float total = cell * n + cell * gap * (n - 1);
        float x0 = (getWidth() - total) / 2f, y0 = (getHeight() - cell) / 2f;
        float r = cell * 0.2f;

        // The phone's index 0 is the top light (A1). Shown left to right: A1 ... A6.
        for (int i = 0; i < n; i++) {
            float v = Math.max(0f, Math.min(1f, values[i] / (float) GlyphLights.MAX));
            float x = x0 + i * cell * (1 + gap);
            box.set(x, y0, x + cell, y0 + cell);

            glow.setAlpha(Math.round(40 * v));
            c.drawRoundRect(box, r, r, glow);
            c.drawRoundRect(box, r, r, frame);

            float pad = cell * 0.2f, step = (cell - 2 * pad) / 2f, dr = cell * 0.085f;
            dot.setAlpha(Math.round(255 * (0.12f + 0.88f * v)));
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) {
                    c.drawCircle(x + pad + col * step, y0 + pad + row * step, dr, dot);
                }
            }
        }
    }
}
