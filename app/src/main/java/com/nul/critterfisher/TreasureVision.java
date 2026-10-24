package com.nul.critterfisher;

import com.nul.critterfisher.Detect.Frame;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads the Treasure Hunt board: where the grid is, what each cell shows, and for revealed
 * treasure pieces which sides the picture continues past (= where the rest of that treasure is).
 */
public class TreasureVision {
    public static class Board {
        public int n;
        public float x0, y0, pitchX, pitchY;   // reference coords
        public int[] cells;                    // TreasureSolver states
        /** Revealed pieces: share of picture at the left/right/top/bottom edge (-1 = unknown). */
        public float[][] edges;
        public boolean calibrated;             // grid found from the tile outlines

        public float cx(int i) { return x0 + (i % n + 0.5f) * pitchX; }
        public float cy(int i) { return y0 + (i / n + 0.5f) * pitchY; }

        public String signature() {
            StringBuilder sb = new StringBuilder().append(n).append(':');
            for (int i = 0; i < cells.length; i++) {
                sb.append(cells[i]);
                if (edges[i] != null) for (float e : edges[i]) sb.append('.').append(Math.round(e * 5));
                sb.append(',');
            }
            return sb.toString();
        }
    }

    static boolean dark(int r, int g, int b) { return r < 40 && g < 95 && b < 125; }

    static boolean pit(int r, int g, int b) {        // dug-out hole background
        return r < 100 && r > 45 && g < 62 && g > 22 && b < 50 && r - b > 25;
    }

    /** Background inside a dug cell: board dirt, pit, tile outline or the next tile's blue. */
    static boolean background(int r, int g, int b) {
        return Detect.isDirt(r, g, b) || pit(r, g, b) || dark(r, g, b) || Detect.isTileColor(r, g, b);
    }

    /**
     * Finds the grid from the dark tile outlines. Several scan lines are combined so cells that
     * are already dug (no outline) don't break it. Returns null if no regular grid is found.
     */
    public static float[] findGrid(Frame f) {
        float[] xs = lines(f, true), ys = lines(f, false);
        if (xs == null || ys == null) return null;
        // xs/ys: {first line, pitch, count}
        int nx = (int) xs[2], ny = (int) ys[2];
        if (nx != ny || nx < 5 || nx > 7) return null;
        return new float[]{xs[0], ys[0], xs[1], ys[1], nx};
    }

    private static float[] lines(Frame f, boolean vertical) {
        int[] hist = new int[2000];
        int scans = 0;
        float s0 = vertical ? 935 : 140, s1 = vertical ? 1580 : 790, ds = vertical ? 18 : 12;
        float a0 = vertical ? 132 : 908, a1 = vertical ? 798 : 1597;
        float step = vertical ? Detect.REF_W / f.w : Detect.REF_H / f.h;   // one captured pixel
        for (float s = s0; s < s1; s += ds) {
            scans++;
            float runStart = -1;
            for (float a = a0; a <= a1; a += step) {
                int x = vertical ? f.sx(a) : f.sx(s), y = vertical ? f.sy(s) : f.sy(a);
                boolean d = dark(f.r(x, y), f.g(x, y), f.b(x, y));
                if (d && runStart < 0) runStart = a;
                if ((!d || a + step > a1) && runStart >= 0) {
                    float len = a - runStart;
                    if (len >= 2 && len <= 14) hist[Math.round((runStart + a) / 2)]++;
                    runStart = -1;
                }
            }
        }
        // cluster run centres into lines
        List<Float> peaks = new ArrayList<>();
        int need = Math.max(3, scans / 4);
        for (int i = 0; i < hist.length; i++) {
            if (hist[i] == 0) continue;
            int j = i, sum = 0, lastHit = i;
            double w = 0;
            while (j < hist.length && j - i < 12 && j - lastHit <= 3) {
                if (hist[j] > 0) { sum += hist[j]; w += (double) hist[j] * j; lastHit = j; }
                j++;
            }
            if (sum >= need) peaks.add((float) (w / sum));
            i = lastHit;
        }
        if (peaks.size() < 6) return null;
        // longest chain of evenly spaced lines (pitch 65-105 ref px). The bottom row has a
        // thicker tile base, so its outline sits a little low - allow some slack.
        List<Float> best = null;
        for (int a = 0; a < peaks.size(); a++) {
            for (int b = a + 1; b < peaks.size(); b++) {
                float pitch = peaks.get(b) - peaks.get(a);
                if (pitch < 65 || pitch > 105) continue;
                List<Float> chain = new ArrayList<>();
                chain.add(peaks.get(a));
                for (int c = b; c < peaks.size(); c++) {
                    float gap = peaks.get(c) - chain.get(chain.size() - 1);
                    if (Math.abs(gap - pitch) < 9) chain.add(peaks.get(c));
                    else if (gap > pitch + 9) break;
                }
                if (best == null || chain.size() > best.size()) best = chain;
            }
        }
        if (best == null || best.size() < 6) return null;
        float[] gaps = new float[best.size() - 1];
        for (int k = 0; k < gaps.length; k++) gaps[k] = best.get(k + 1) - best.get(k);
        java.util.Arrays.sort(gaps);
        return new float[]{best.get(0), gaps[gaps.length / 2], best.size() - 1};
    }

    /** Fallback grid when the outlines can't be found (measured for 5x5). */
    public static float[] defaultGrid(int n) {
        float pitchX = 89.3f, pitchY = 91.0f, cx = 463.5f, cy = 1249f;
        return new float[]{cx - pitchX * n / 2, cy - pitchY * n / 2, pitchX, pitchY, n};
    }

    public static Board read(Frame f, int expectN) {
        float[] g = findGrid(f);
        Board b = new Board();
        b.calibrated = g != null;
        if (g == null) g = defaultGrid(expectN);
        b.n = (int) g[4];
        b.x0 = g[0] + 2.5f;            // outline centre -> cell start
        b.y0 = g[1] + 2.5f;
        b.pitchX = g[2];
        b.pitchY = g[3];
        int n = b.n;
        b.cells = new int[n * n];
        b.edges = new float[n * n][];
        for (int i = 0; i < n * n; i++) {
            float x0 = b.x0 + (i % n) * b.pitchX, y0 = b.y0 + (i / n) * b.pitchY;
            int tot = 0, dirt = 0, tile = 0, hole = 0;
            for (int y = f.sy(y0 + b.pitchY * 0.25f); y < f.sy(y0 + b.pitchY * 0.72f); y++) {
                for (int x = f.sx(x0 + b.pitchX * 0.25f); x < f.sx(x0 + b.pitchX * 0.75f); x++) {
                    int R = f.r(x, y), G = f.g(x, y), B = f.b(x, y);
                    tot++;
                    if (Detect.isDirt(R, G, B)) dirt++;
                    else if (pit(R, G, B)) hole++;
                    else if (Detect.isTileColor(R, G, B)) tile++;
                }
            }
            if (tot == 0) continue;
            float d = dirt / (float) tot, h = hole / (float) tot, t = tile / (float) tot;
            if (d > 0.55f) b.cells[i] = TreasureSolver.HOLE;          // finished treasure: tile gone
            else if (h + d > 0.80f) b.cells[i] = TreasureSolver.EMPTY; // dug, nothing there
            else if (t > 0.25f) b.cells[i] = TreasureSolver.TILE;
            else {
                b.cells[i] = TreasureSolver.ITEM;
                b.edges[i] = pieceEdges(f, x0, y0, b.pitchX, b.pitchY);
            }
        }
        return b;
    }

    /**
     * How much of the piece's picture reaches each side (left, right, up, down). A treasure is
     * one picture cut into cells, so a piece whose picture runs off a side continues there.
     */
    static float[] pieceEdges(Frame f, float x0, float y0, float pw, float ph) {
        return new float[]{
                content(f, x0, y0, pw, ph, 0.07f, 0.14f, true),
                content(f, x0, y0, pw, ph, 0.86f, 0.93f, true),
                content(f, x0, y0, pw, ph, 0.08f, 0.15f, false),
                content(f, x0, y0, pw, ph, 0.82f, 0.89f, false),   // tile below has a thick rim
        };
    }

    /** Share of picture (non-background) pixels in a thin strip of the cell. */
    static float content(Frame f, float x0, float y0, float pw, float ph, float a, float b, boolean vertStrip) {
        int tot = 0, pic = 0;
        for (int t = 0; t < 24; t++) {
            float u = 0.18f + 0.64f * t / 23f;
            for (int k = 0; k < 3; k++) {
                float v = a + (b - a) * k / 2f;
                float x = vertStrip ? x0 + pw * v : x0 + pw * u;
                float y = vertStrip ? y0 + ph * u : y0 + ph * v;
                int X = f.sx(x), Y = f.sy(y);
                int R = f.r(X, Y), G = f.g(X, Y), B = f.b(X, Y);
                if (dark(R, G, B)) continue;               // outline: says nothing
                tot++;
                if (!background(R, G, B)) pic++;
            }
        }
        return tot < 20 ? -1 : pic / (float) tot;
    }
}
