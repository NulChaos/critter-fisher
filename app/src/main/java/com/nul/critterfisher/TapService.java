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

    // ---- press-and-hold: one finger kept down, moved between targets, lifted on release()
    private static GestureDescription.StrokeDescription held;
    private static float heldX, heldY;

    private static final GestureResultCallback HOLD_CB = new GestureResultCallback() {
        @Override public void onCancelled(GestureDescription g) {
            synchronized (TapService.class) {
                // only the stroke we're still holding matters; an older segment being
                // superseded by its own continuation is normal
                if (held == null || g.getStrokeCount() == 0 || g.getStroke(0) != held) return;
                held = null;
            }
            Log.d("tap", "hold cancelled by the system (a real touch or another gesture)");
        }
    };

    /**
     * Puts a finger down at (x, y), or slides the held finger there, and keeps it down for at
     * least segMs (it stays down after that until the next hold() or release()).
     */
    public static synchronized boolean hold(float x, float y, long segMs) {
        TapService s = instance;
        if (s == null) return false;
        Path p = new Path();
        GestureDescription.StrokeDescription st;
        if (held == null) {
            p.moveTo(x, y);
            st = new GestureDescription.StrokeDescription(p, 0, segMs, true);
        } else {
            p.moveTo(heldX, heldY);
            p.lineTo(x, y);
            st = held.continueStroke(p, 0, segMs, true);
        }
        boolean ok = s.dispatchGesture(new GestureDescription.Builder().addStroke(st).build(), HOLD_CB, null);
        if (ok) { held = st; heldX = x; heldY = y; } else { held = null; Log.d("tap", "hold dispatch refused"); }
        return ok;
    }

    /** Lifts the held finger, if any. */
    public static synchronized void release() {
        TapService s = instance;
        GestureDescription.StrokeDescription h = held;
        held = null;
        if (s == null || h == null) return;
        Path p = new Path();
        p.moveTo(heldX, heldY);
        try {
            s.dispatchGesture(new GestureDescription.Builder()
                    .addStroke(h.continueStroke(p, 0, 20, false)).build(), null, null);
        } catch (Exception ignored) { }
    }

    public static synchronized boolean isHolding() { return held != null; }

    /** Tap at absolute screen pixels. Returns false if the service is off. */
    public static boolean tap(float x, float y) {
        TapService s = instance;
        if (s == null) return false;
        synchronized (TapService.class) { held = null; }      // a new gesture cancels any hold
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 30))
                .build();
        return s.dispatchGesture(g, null, null);
    }
}
