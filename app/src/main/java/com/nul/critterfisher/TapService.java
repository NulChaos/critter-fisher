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

    // ---- press-and-hold, as separate presses back to back: each goes down right on the target
    // and moves with it. (One continued stroke kept getting cancelled by the system on Android 17.)
    private static GestureDescription current;      // the press that is down now
    private static long busyUntilNs;

    private static final GestureResultCallback HOLD_CB = new GestureResultCallback() {
        @Override public void onCompleted(GestureDescription g) { ended(g); }
        @Override public void onCancelled(GestureDescription g) {
            ended(g);
            Log.d("tap", "press cancelled by the system (a real touch or another gesture)");
        }
    };

    private static synchronized void ended(GestureDescription g) { if (g == current) current = null; }

    /** Presses for ms, moving from (x0, y0) to (x1, y1). */
    public static synchronized boolean hold(float x0, float y0, float x1, float y1, long ms) {
        TapService s = instance;
        if (s == null) return false;
        Path p = new Path();
        p.moveTo(x0, y0);
        if (Math.hypot(x1 - x0, y1 - y0) >= 2) p.lineTo(x1, y1);
        ms = Math.max(60, ms);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, ms)).build();
        boolean ok = s.dispatchGesture(g, HOLD_CB, null);
        current = ok ? g : null;
        busyUntilNs = System.nanoTime() + (ms + 200) * 1_000_000L;   // in case no callback comes
        if (!ok) Log.d("tap", "press refused");
        return ok;
    }

    public static synchronized boolean isBusy() { return current != null && System.nanoTime() < busyUntilNs; }

    /** Stop holding: the press that is down ends by itself. */
    public static synchronized void release() { current = null; }

    /**
     * Clears a tap that Android still counts as pressed. If a tap overlaps a real finger it can go
     * down as finger 1, while its release is sent as finger 0 and rejected; from then on every tap is
     * rejected, even after a reinstall. Here two fingers go down and finger 1 lifts last, so
     * the final release matches the stuck one. With nothing stuck it is just a two-finger tap.
     */
    public static synchronized boolean unstick(float x0, float y0, float x1, float y1) {
        TapService s = instance;
        if (s == null) return false;
        release();
        Path a = new Path(), b = new Path();
        a.moveTo(x0, y0);
        b.moveTo(x1, y1);
        return s.dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(a, 0, 40))
                .addStroke(new GestureDescription.StrokeDescription(b, 0, 90))
                .build(), null, null);
    }

    /** Tap at absolute screen pixels. Returns false if the service is off. */
    public static boolean tap(float x, float y) {
        TapService s = instance;
        if (s == null) return false;
        release();                                  // a new gesture cancels any hold
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 30))
                .build();
        return s.dispatchGesture(g, null, null);
    }
}
