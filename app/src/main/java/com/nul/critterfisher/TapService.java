package com.nul.critterfisher;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.view.accessibility.AccessibilityEvent;

/** Accessibility service used only to inject taps. */
public class TapService extends AccessibilityService {
    public static volatile TapService instance;

    @Override protected void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }
    @Override public void onDestroy() { release(); instance = null; super.onDestroy(); }

    // ---- press-and-hold, as back-to-back presses: each segment presses where the last one
    // ended, drags onto the new target and lifts just before the next segment starts.
    // (Continued strokes kept getting cancelled by the system on Android 17.)
    private static boolean holding;
    private static float heldX, heldY;
    private static long lastHoldEndNs;

    private static final GestureResultCallback HOLD_CB = new GestureResultCallback() {
        @Override public void onCancelled(GestureDescription g) {
            Log.d("tap", "hold segment cancelled by the system (a real touch or another gesture)");
        }
    };

    /** Presses for segMs, dragging from where the previous segment ended to (x, y). */
    public static synchronized boolean hold(float x, float y, long segMs) {
        TapService s = instance;
        if (s == null) return false;
        Path p = new Path();
        boolean chain = holding && System.nanoTime() - lastHoldEndNs < 400_000_000L;
        if (chain) { p.moveTo(heldX, heldY); p.lineTo(x, y); }
        else p.moveTo(x, y);
        boolean ok = s.dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(60, segMs))).build(), HOLD_CB, null);
        if (ok) {
            holding = true;
            heldX = x;
            heldY = y;
            lastHoldEndNs = System.nanoTime() + Math.max(60, segMs) * 1_000_000L;
        } else {
            holding = false;
            Log.d("tap", "hold dispatch refused");
        }
        return ok;
    }

    /** Stop holding: the current segment ends by itself within one segment. */
    public static synchronized void release() { holding = false; }

    public static synchronized boolean isHolding() { return holding; }

    /** Tap at absolute screen pixels. Returns false if the service is off. */
    public static boolean tap(float x, float y) {
        TapService s = instance;
        if (s == null) return false;
        synchronized (TapService.class) { holding = false; }   // a new gesture cancels any hold
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 30))
                .build();
        return s.dispatchGesture(g, null, null);
    }
}
