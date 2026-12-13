// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.widget.TextView;

/** Frames received from iOS, sampled independently of Android's display refresh. */
final class FrameOverlay extends TextView {
    private static final String PREFS = "frame-overlay";
    private static final String SHOW = "show";
    private static final long SAMPLE_MS = 250;
    private static final int FPS_SAMPLES = 4;
    private static final long IDLE_NS = 1_000_000_000L;
    private final PanelView panel;
    private final long[] sample = new long[6];  // count, timestamp, interval for each route
    private final Runnable ticker = this::update;
    private final long[] timeHistory = new long[FPS_SAMPLES];
    private final long[] frameHistory = new long[FPS_SAMPLES];
    private int nextSample;

    FrameOverlay(Context context, PanelView panel) {
        super(context);
        this.panel = panel;
        setTextSize(12);
        setTextColor(Color.WHITE);
        setTypeface(Typeface.MONOSPACE);
        setPadding(dp(9), dp(4), dp(9), dp(4));
        setClickable(false);
        setFocusable(false);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xe01a1a1a);
        background.setCornerRadius(dp(7));
        setBackground(background);
        setVisibility(GONE);
    }

    static boolean enabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(SHOW, true);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(SHOW, enabled).apply();
    }

    void start() {
        if (!enabled(getContext()) || getVisibility() == VISIBLE) return;
        panel.trackFrameTiming(true);
        panel.frameTiming(sample);
        java.util.Arrays.fill(timeHistory, SystemClock.elapsedRealtimeNanos());
        java.util.Arrays.fill(frameHistory, sample[0] + sample[3]);
        nextSample = 0;
        setText(getResources().getString(R.string.frame_overlay_idle, 0));
        setVisibility(VISIBLE);
        postDelayed(ticker, SAMPLE_MS);
    }

    void stop() {
        if (getVisibility() != VISIBLE) return;
        removeCallbacks(ticker);
        panel.trackFrameTiming(false);
        setVisibility(GONE);
    }

    private void update() {
        panel.frameTiming(sample);
        long now = SystemClock.elapsedRealtimeNanos();
        long count = sample[0] + sample[3];
        int fps = (int) Math.round((count - frameHistory[nextSample]) * 1e9
                / Math.max(1, now - timeHistory[nextSample]));
        int latest = sample[1] > sample[4] ? 0 : 3;
        long interval = sample[latest + 2];
        boolean moving = fps > 0 && interval > 0 && interval < IDLE_NS && now - sample[latest + 1] < IDLE_NS;
        String text = moving
                ? getResources().getString(R.string.frame_overlay_readout, fps, interval / 1e6)
                : getResources().getString(R.string.frame_overlay_idle, fps);
        if (!text.contentEquals(getText())) setText(text);
        timeHistory[nextSample] = now;
        frameHistory[nextSample] = count;
        nextSample = (nextSample + 1) % FPS_SAMPLES;
        postDelayed(ticker, SAMPLE_MS);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
