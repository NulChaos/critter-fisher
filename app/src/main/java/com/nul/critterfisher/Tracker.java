package com.nul.critterfisher;

/**
 * Tracks the minigame marker, which moves at constant speed and bounces between
 * fixed ends, and predicts when it will be inside the yellow zone.
 *
 * The bouncing path is "unfolded" into a straight line (one lap = there and back = 2 x span),
 * and a line is fitted through all recent sightings. That averages out pixel rounding and
 * keeps working straight through a bounce.
 * Times are System.nanoTime()-based seconds.
 */
public class Tracker {
    /** Ends of the marker's travel, measured from a recording. */
    static final float MIN0 = 267, MAX0 = 689;
    /** How far the ends may be re-learned from what's on screen (a stray red pixel must not move them). */
    static final float END_SLACK = 12;
    /** The marker hides the bar this far to each side (Detect.findBar skips these columns). */
    static final float HIDE = 32;

    private static final int CAP = 32;
    private static final double WINDOW = 0.5;      // seconds of history in the fit
    private static final double MIN_SPAN = 0.045;  // seconds of history needed before aiming

    public float markerMin = MIN0, markerMax = MAX0;
    /** Fitted speed, ref px per second (keeps the last good value between rounds). */
    public float speed = 300f;
    public float zoneL = -1, zoneR = -1;

    private final double[] ts = new double[CAP], us = new double[CAP];
    private final float[] xs = new float[CAP];
    private int n = 0, still = 0;
    private boolean locked = false;
    private double fitT, fitU;                     // the fitted line passes through (fitT, fitU)

    public void reset() { clearMotion(); zoneL = zoneR = -1; }

    private void clearMotion() { n = 0; still = 0; locked = false; }

    private double span() { return markerMax - markerMin; }

    /** Marker position for an unfolded coordinate. */
    private float fold(double u) {
        double s = span(), m = u % (2 * s);
        if (m < 0) m += 2 * s;
        return (float) (markerMin + (m <= s ? m : 2 * s - m));
    }

    /** The unfolded coordinate of position x that is closest to the expected one. */
    private double unfold(float x, double expected) {
        double p = 2 * span(), a = Math.max(0, Math.min(span(), x - markerMin));
        double u1 = a + p * Math.rint((expected - a) / p);
        double u2 = -a + p * Math.rint((expected + a) / p);
        return Math.abs(u1 - expected) <= Math.abs(u2 - expected) ? u1 : u2;
    }

    private double at(double t) { return fitU + speed * (t - fitT); }

    public void add(double t, float x, float zl, float zr) {
        if (n > 0 && t <= ts[n - 1]) return;                   // same frame again
        if (n > 0 && t - ts[n - 1] > 0.6) reset();
        if (n > 0 && Math.abs(x - xs[n - 1]) < 0.5f) {
            if (++still >= 3) reset();                         // frozen: the round is over
        } else still = 0;

        if (locked && Math.abs(fold(at(t)) - x) > 15) reset(); // jumped: a new round started
        learnEnds(x);
        updateZone(x, zl, zr);

        if (n == CAP) drop(1);
        ts[n] = t; xs[n] = x; us[n] = locked ? unfold(x, at(t)) : 0;
        n++;
        if (!locked) tryLock();
        if (locked) fit();
    }

    private void drop(int k) {
        System.arraycopy(ts, k, ts, 0, n - k);
        System.arraycopy(xs, k, xs, 0, n - k);
        System.arraycopy(us, k, us, 0, n - k);
        n -= k;
    }

    /** Two sightings in a row past an end move it, within reason. */
    private void learnEnds(float x) {
        if (n == 0) return;
        float lo = Math.max(x, xs[n - 1]), hi = Math.min(x, xs[n - 1]);
        if (lo < markerMin - 1) markerMin = Math.max(lo, MIN0 - END_SLACK);
        if (hi > markerMax + 1) markerMax = Math.min(hi, MAX0 + END_SLACK);
    }

    /** Uses the zone as seen now; an edge hidden behind the marker keeps its last known place. */
    private void updateZone(float x, float zl, float zr) {
        if (zoneL >= 0 && zl <= zoneR + 2 * HIDE && zr >= zoneL - 2 * HIDE) {
            boolean hidL = zl - (x + HIDE) >= -1 && zl - (x + HIDE) < 5;
            boolean hidR = (x - HIDE) - zr >= -1 && (x - HIDE) - zr < 5;
            if (hidL && zoneL < zl && zoneL >= x - HIDE - 5) zl = zoneL;
            if (hidR && zoneR > zr && zoneR <= x + HIDE + 5) zr = zoneR;
        }
        zoneL = zl;
        zoneR = zr;
    }

    /** Starts tracking once three sightings move the same way at a consistent speed. */
    private void tryLock() {
        if (n < 3) return;
        int a = n - 3;
        float d1 = xs[a + 1] - xs[a], d2 = xs[a + 2] - xs[a + 1];
        if (d1 * d2 <= 0 || Math.abs(d1 + d2) < 4) return;
        double v1 = Math.abs(d1) / (ts[a + 1] - ts[a]), v2 = Math.abs(d2) / (ts[a + 2] - ts[a + 1]);
        double slack = 3.5 / Math.min(ts[a + 1] - ts[a], ts[a + 2] - ts[a + 1]);   // pixel rounding
        if (Math.abs(v1 - v2) > slack + 0.2 * Math.max(v1, v2)) return;
        double v = Math.abs(d1 + d2) / (ts[a + 2] - ts[a]);
        if (v < 60 || v > 2500) return;
        drop(a);
        for (int i = 0; i < n; i++) us[i] = d2 > 0 ? xs[i] - markerMin : 2 * span() - (xs[i] - markerMin);
        speed = (float) v;
        locked = true;
    }

    private void fit() {
        while (n > 3 && ts[n - 1] - ts[0] > WINDOW) drop(1);
        double mt = 0, mu = 0;
        for (int i = 0; i < n; i++) { mt += ts[i] - ts[0]; mu += us[i]; }
        mt = ts[0] + mt / n;
        mu /= n;
        double num = 0, den = 0;
        for (int i = 0; i < n; i++) { num += (ts[i] - mt) * (us[i] - mu); den += (ts[i] - mt) * (ts[i] - mt); }
        double v = den > 0 ? num / den : 0;
        if (v < 40 || v > 3000) { clearMotion(); return; }
        speed = (float) v;
        fitT = mt;
        fitU = mu;
    }

    /** True once the motion is known well enough to aim. */
    public boolean ready() { return locked && n >= 4 && ts[n - 1] - ts[0] >= MIN_SPAN; }

    /** Where the marker will be at time t. */
    public float positionAt(double t) { return fold(at(t)); }

    /** +1 = moving right at time t, -1 = left, 0 = unknown. */
    public int directionAt(double t) {
        if (!locked) return 0;
        double p = 2 * span(), m = at(t) % p;
        if (m < 0) m += p;
        return m <= span() ? 1 : -1;
    }

    public float innerL(int insetPct) { return zoneL + (zoneR - zoneL) * insetPct / 100f; }
    public float innerR(int insetPct) { return zoneR - (zoneR - zoneL) * insetPct / 100f; }

    /**
     * Absolute time (s) of the best moment to be in the zone, not before `earliest`: right away
     * if the marker is inside the aim window then, else when it next crosses the zone's centre.
     */
    public double nextHitTime(double earliest, int insetPct) {
        if (!ready() || zoneL < 0) return -1;
        double s = span(), p = 2 * s;
        double c = Math.max(0, Math.min(s, (zoneL + zoneR) / 2 - markerMin));
        double u = at(earliest);
        double d1 = ((c - u) % p + p) % p, d2 = ((-c - u) % p + p) % p;
        float now = fold(u);
        if (now >= innerL(insetPct) && now <= innerR(insetPct)) {
            // still approaching the centre? then wait for it, otherwise take this moment
            boolean approaching = Math.min(d1, d2) <= Math.abs(now - markerMin - c) + 1;
            if (!approaching) return earliest;
        }
        return earliest + Math.min(d1, d2) / speed;
    }
}
