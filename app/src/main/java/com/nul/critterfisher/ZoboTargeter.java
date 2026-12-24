package com.nul.critterfisher;

import com.nul.critterfisher.Detect.Frame;

import java.util.ArrayList;
import java.util.List;

/**
 * Picks a Zobo to shoot and follows it. Zobos are found by their dense dark outlines.
 * Compared with "the darkest spot in this frame" it
 *  - aims at the middle of the dark shape instead of the middle of a grid cell,
 *  - sticks with one Zobo until it is gone instead of jumping between two similar ones,
 *  - learns which dark pixels never change (scenery) and ignores them unless there's nothing else,
 *  - measures how the Zobo moves, so the finger can lead it.
 */
public class ZoboTargeter {
    // Play area, reference coords. The sides are left out: the round "boss incoming" warnings
    // sit there (dark ring + dark face), and Zobos walk in from there anyway.
    static final float X0 = 150, X1 = 775, Y0 = 600, Y1 = 1420;
    /** Measured from a recording: shots fly from the pedestal at about this speed. */
    static final float GUN_X = 461, GUN_Y = 1300, SHOT_SPEED = 1400;
    private static final float MAX_WALK = 160;                    // Zobos walk at ~80-100 px/s
    static final float WIN = 46;                                  // Zobo-sized window
    static final float MIN_DARK = 0.15f;
    private static final int STEP = 12;                           // search step
    private static final float SAME = 75;                         // how far a Zobo may move between looks
    private static final double SCENERY_SEC = 4;                  // dark for this long = scenery

    /** The Zobo being followed, reference coords. */
    public float x, y, vx, vy;
    public boolean tracking = false;
    /** Darkness of the best spot in the last frame (needs MIN_DARK) - for the log. */
    public float bestDark = 0;

    private double lastT = -1, seenT = -1, bornT = -1;
    private long lastFrameNs = -1;

    // The play area, sampled at every second captured pixel (w x h)
    private int w, h, px0, py0;
    private float kx, ky;                                         // reference -> sample
    /** How long each sample has been dark (seconds; drains away quickly when it isn't). */
    private float[] darkFor = new float[0];
    private boolean[] dark = new boolean[0];
    private int[] sum = new int[0];

    public void reset() {
        tracking = false;
        lastT = seenT = -1;
        java.util.Arrays.fill(darkFor, 0);
    }

    /** Spots that must never be touched: the players' pedestals. */
    static boolean blocked(float cx, float cy) {
        return (cx < 165 && cy > 830 && cy < 1130)                // left player's pedestal
                || (cx > 760 && cy > 840 && cy < 1130)            // right player's pedestal
                || (cx > 235 && cx < 705 && cy > 1285);           // your own pedestal
    }

    static boolean allowed(float cx, float cy, Detect.Skip skip) {
        return cx >= X0 && cx <= X1 && cy >= Y0 && cy <= Y1 && !blocked(cx, cy)
                && (skip == null || !skip.skip(cx, cy));
    }

    /** Outlines and dark clothes, or the dark red a Zobo flashes in when it's hit. */
    static boolean isDark(int r, int g, int b) {
        return (r < 75 && g < 75 && b < 75) || (r < 150 && g < 30 && b < 35);
    }

    private static class Spot { float x, y, dark; }

    /** Reads a frame taken at time t (seconds). Returns true if there is something to shoot. */
    public boolean update(Frame f, double t, Detect.Skip skip) {
        if (f.timeNs == lastFrameNs && lastT >= 0) return tracking;
        lastFrameNs = f.timeNs;
        double dt = lastT < 0 ? 0 : Math.min(0.5, Math.max(0, t - lastT));
        lastT = t;

        px0 = f.sx(X0);
        py0 = f.sy(Y0);
        w = (f.sx(X1) - px0) / 2;
        h = (f.sy(Y1) - py0) / 2;
        kx = w / (X1 - X0);
        ky = h / (Y1 - Y0);
        if (darkFor.length != w * h) {
            darkFor = new float[w * h];
            dark = new boolean[w * h];
            sum = new int[(w + 1) * (h + 1)];
        }
        float add = (float) dt, max = (float) (SCENERY_SEC * 1.5);
        for (int j = 0, k = 0; j < h; j++) {
            for (int i = 0; i < w; i++, k++) {
                int X = px0 + i * 2, Y = py0 + j * 2;
                dark[k] = isDark(f.r(X, Y), f.g(X, Y), f.b(X, Y));
                darkFor[k] = dark[k] ? Math.min(max, darkFor[k] + add) : Math.max(0, darkFor[k] - 3 * add);
            }
        }
        // first look without the scenery; a Zobo that stands still for long is found by the second
        List<Spot> spots = findSpots(true, skip);
        if (spots.isEmpty()) spots = findSpots(false, skip);

        // keep following the same Zobo while it's still about where it should be
        Spot pick = null;
        if (tracking) {
            float ex = x + vx * (float) dt, ey = y + vy * (float) dt;
            float best = 0;
            for (Spot s : spots) {
                float dist = (float) Math.hypot(s.x - ex, s.y - ey);
                if (dist > SAME) continue;
                float v = s.dark * (1 - 0.7f * dist / SAME);
                if (v > best) { best = v; pick = s; }
            }
        }
        boolean same = pick != null;
        if (pick == null) {
            for (Spot s : spots) if (pick == null || s.dark > pick.dark) pick = s;
        }
        if (pick == null) {
            // lost for a moment (muzzle flash, coin pop-up): keep the last idea briefly
            if (tracking && t - seenT < 0.25) return true;
            tracking = false;
            return false;
        }

        // Middle of the dark shape around the spot. Two rounds: the first look may be off-centre.
        float[] c = {pick.x, pick.y};
        for (int round = 0; round < 2; round++) c = centroid(c[0], c[1], 38);
        if (!allowed(c[0], c[1], skip)) { c[0] = pick.x; c[1] = pick.y; }

        if (same && t > seenT) {
            float d = (float) (t - seenT);
            // alpha-beta filter: smooths the outline flicker, keeps the real movement
            float ex = x + vx * d, ey = y + vy * d, rx = c[0] - ex, ry = c[1] - ey;
            x = ex + 0.4f * rx;
            y = ey + 0.4f * ry;
            float g = Math.min(1.2f, 0.04f / Math.max(d, 0.016f));
            vx = clamp(vx + g * rx, MAX_WALK);
            vy = clamp(vy + g * ry, MAX_WALK);
        } else if (!same) {
            x = c[0]; y = c[1];
            vx = vy = 0;
            bornT = t;
        }
        seenT = t;
        tracking = true;
        return true;
    }

    /** Where to press at time t so the shot meets the Zobo (reference coords). */
    public float[] aimAt(double t, Detect.Skip skip) {
        // trust the speed only after watching for a moment
        if (seenT - bornT < 0.2) return new float[]{x, y};
        double flight = Math.hypot(x - GUN_X, y - GUN_Y) / SHOT_SPEED;
        float lead = (float) Math.max(0, Math.min(1.0, t - seenT + flight));
        float[] p = {x + vx * lead, y + vy * lead};
        return allowed(p[0], p[1], skip) ? p : new float[]{x, y};
    }

    private static float clamp(float v, float m) { return Math.max(-m, Math.min(m, v)); }

    private static boolean nearSkip(float cx, float cy, Detect.Skip skip) {
        if (skip == null) return false;
        float h = WIN / 2;
        return skip.skip(cx - h, cy - h) || skip.skip(cx + h, cy - h)
                || skip.skip(cx - h, cy + h) || skip.skip(cx + h, cy + h);
    }

    /** All spots dark enough to be a Zobo, best density in bestDark. */
    private List<Spot> findSpots(boolean ignoreScenery, Detect.Skip skip) {
        int sw = w + 1;
        for (int j = 0, k = 0; j < h; j++) {
            int row = 0;
            for (int i = 0; i < w; i++, k++) {
                if (ignoreScenery && darkFor[k] >= SCENERY_SEC) dark[k] = false;
                else if (!ignoreScenery && darkFor[k] >= SCENERY_SEC) dark[k] = true;
                if (dark[k]) row++;
                sum[(j + 1) * sw + i + 1] = sum[j * sw + i + 1] + row;
            }
        }
        List<Spot> spots = new ArrayList<>();
        bestDark = 0;
        for (float cy = Y0 + WIN / 2; cy <= Y1 - WIN / 2; cy += STEP) {
            for (float cx = X0 + WIN / 2; cx <= X1 - WIN / 2; cx += STEP) {
                float d = density(cx, cy, WIN / 2);
                if (d < MIN_DARK || !allowed(cx, cy, skip) || nearSkip(cx, cy, skip)) continue;
                bestDark = Math.max(bestDark, d);
                Spot s = new Spot();
                s.x = cx; s.y = cy; s.dark = d;
                spots.add(s);
            }
        }
        return spots;
    }

    private float density(float cx, float cy, float half) {
        int x0 = Math.max(0, Math.round((cx - half - X0) * kx)), x1 = Math.min(w, Math.round((cx + half - X0) * kx));
        int y0 = Math.max(0, Math.round((cy - half - Y0) * ky)), y1 = Math.min(h, Math.round((cy + half - Y0) * ky));
        int n = (x1 - x0) * (y1 - y0), sw = w + 1;
        if (n <= 0) return 0;
        return (sum[y1 * sw + x1] - sum[y0 * sw + x1] - sum[y1 * sw + x0] + sum[y0 * sw + x0]) / (float) n;
    }

    /** Middle of the dark samples within `half` of a point. */
    private float[] centroid(float cx, float cy, float half) {
        int x0 = Math.max(0, (int) ((cx - half - X0) * kx)), x1 = Math.min(w, (int) ((cx + half - X0) * kx));
        int y0 = Math.max(0, (int) ((cy - half - Y0) * ky)), y1 = Math.min(h, (int) ((cy + half - Y0) * ky));
        long sx = 0, sy = 0, n = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) if (dark[y * w + x]) { sx += x; sy += y; n++; }
        }
        if (n == 0) return new float[]{cx, cy};
        return new float[]{X0 + (sx / (float) n + 0.5f) / kx, Y0 + (sy / (float) n + 0.5f) / ky};
    }
}
