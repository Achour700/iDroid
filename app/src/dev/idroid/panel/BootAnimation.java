// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.graphics.Canvas;
import android.graphics.Paint;

/** The chip icon fades in while the guest starts. */
final class BootAnimation {
    static final float INTRO = 0.6f;
    static final float WIDTH = 46, TOP = -23, BOTTOM = 23;

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);

    BootAnimation() {
        stroke.setColor(0xFF74CBFF);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(3);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
    }

    void draw(Canvas canvas, float x, float y, float unit, float time) {
        canvas.save();
        canvas.translate(x, y);
        canvas.scale(unit, unit);
        stroke.setAlpha(Math.round(255 * Math.min(1, Math.max(0, time / INTRO))));
        canvas.drawRect(-16, -16, 16, 16, stroke);
        canvas.drawRect(-8, -8, 8, 8, stroke);
        for (int pin = -8; pin <= 8; pin += 8) {
            canvas.drawLine(pin, TOP, pin, -16, stroke);
            canvas.drawLine(pin, 16, pin, BOTTOM, stroke);
            canvas.drawLine(-23, pin, -16, pin, stroke);
            canvas.drawLine(16, pin, 23, pin, stroke);
        }
        canvas.restore();
    }
}
