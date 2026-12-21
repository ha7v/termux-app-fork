package com.termux.shared.termux.terminal.io;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;

import com.termux.shared.logger.Logger;

public class BellHandler {
    private static volatile BellHandler instance = null;
    private static final Object lock = new Object();

    private static final String LOG_TAG = "BellHandler";

    public static BellHandler getInstance(Context context) {
        if (instance == null) {
            synchronized (lock) {
                if (instance == null) {
                    instance = new BellHandler((Vibrator) context.getApplicationContext().getSystemService(Context.VIBRATOR_SERVICE));
                }
            }
        }

        return instance;
    }

    private static final long DURATION = 50;
    private static final long MIN_PAUSE = 3 * DURATION;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Vibrator vibrator;
    private long lastBell = -MIN_PAUSE;
    private long generation;
    private Runnable bellRunnable;

    private BellHandler(final Vibrator vibrator) {
        this.vibrator = vibrator;
    }

    public synchronized void doBell() {
        if (bellRunnable != null) return;
        long delay = MIN_PAUSE - (SystemClock.uptimeMillis() - lastBell);
        if (delay <= 0) {
            ring();
            return;
        }

        final long scheduledGeneration = generation;
        bellRunnable = () -> {
            synchronized (BellHandler.this) {
                // removeCallbacks cannot retract a message already dequeued by the looper.
                if (scheduledGeneration != generation) return;
                bellRunnable = null;
                ring();
            }
        };
        handler.postDelayed(bellRunnable, delay);
    }

    /** Session changes need not acquire the vibrator service if no bell has ever rung. */
    public static void cancelPendingBell() {
        final BellHandler current = instance;
        if (current == null) return;
        synchronized (current) {
            current.generation++;
            if (current.bellRunnable != null) {
                current.handler.removeCallbacks(current.bellRunnable);
                current.bellRunnable = null;
            }
        }
    }

    private void ring() {
        lastBell = SystemClock.uptimeMillis();
        if (vibrator == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(DURATION, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(DURATION);
            }
        } catch (Exception e) {
            // Some Samsung Android 8 devices throw inside VibratorService.
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to run vibrator", e);
        }
    }
}
