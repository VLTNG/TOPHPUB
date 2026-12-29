package ru.vltng.deepseek;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

public class VoiceOrb extends View {
    public static final int IDLE = 0;
    public static final int LISTENING = 1;
    public static final int THINKING = 2;
    public static final int SPEAKING = 3;

    private int state = IDLE;
    private long stateStart = System.currentTimeMillis();
    private float level = 0f;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

    public VoiceOrb(Context c) {
        super(c);
        p.setStyle(Paint.Style.FILL);
    }

    public void setState(int s) {
        if (state != s) {
            state = s;
            stateStart = System.currentTimeMillis();
            invalidate();
        }
    }

    public int getState() { return state; }

    public void setLevel(float v) {
        if (v < 0f) v = 0f;
        if (v > 1f) v = 1f;
        level = level * 0.55f + v * 0.45f;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float baseR = Math.min(w, h) * 0.30f;
        long now = System.currentTimeMillis();
        float t = (now - stateStart) / 1000f;

        int core;
        int glow;
        if (state == LISTENING) {
            core = 0xFF10A37F;
            glow = 0xFF10A37F;
        } else if (state == THINKING) {
            core = 0xFF8E8E93;
            glow = 0xFFA5A5A5;
        } else if (state == SPEAKING) {
            core = 0xFFECECEC;
            glow = 0xFF10A37F;
        } else {
            core = 0xFF3D3D3D;
            glow = 0xFF3D3D3D;
        }

        // soft outer pulse rings
        float pulse = (float) (0.5 + 0.5 * Math.sin(t * 2.6));
        if (state == LISTENING || state == SPEAKING) {
            for (int i = 0; i < 3; i++) {
                float phase = (t * 0.9f + i / 3f) % 1f;
                float r = baseR * (1.0f + phase * 0.75f) + level * baseR * 0.25f;
                p.setColor(glow);
                p.setAlpha((int) (70 * (1f - phase) + 20));
                canvas.drawCircle(cx, cy, r, p);
            }
        } else if (state == THINKING) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(baseR * 0.08f);
            p.setColor(glow);
            p.setAlpha(180);
            float start = (t * 220f) % 360f;
            canvas.drawArc(cx - baseR * 1.25f, cy - baseR * 1.25f, cx + baseR * 1.25f, cy + baseR * 1.25f, start, 110f, false, p);
            canvas.drawArc(cx - baseR * 1.25f, cy - baseR * 1.25f, cx + baseR * 1.25f, cy + baseR * 1.25f, start + 180f, 70f, false, p);
            p.setStyle(Paint.Style.FILL);
        }

        // main orb
        p.setColor(core);
        p.setAlpha(255);
        float rMain = baseR * (1.0f + (state == LISTENING ? pulse * 0.06f + level * 0.10f : state == SPEAKING ? pulse * 0.07f : 0f));
        canvas.drawCircle(cx, cy, rMain, p);

        // inner highlight
        p.setColor(Color.WHITE);
        p.setAlpha(state == IDLE ? 28 : 70);
        canvas.drawCircle(cx - rMain * 0.24f, cy - rMain * 0.26f, rMain * 0.42f, p);

        // center dot
        p.setColor(state == IDLE ? 0xFF8E8E93 : Color.WHITE);
        p.setAlpha(state == IDLE ? 140 : 230);
        canvas.drawCircle(cx, cy, rMain * 0.12f, p);

        postInvalidateOnAnimation();
    }
}
