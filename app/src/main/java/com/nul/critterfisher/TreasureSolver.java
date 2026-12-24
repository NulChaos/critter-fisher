package com.nul.critterfisher;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Battleship-style probability solver for Treasure Hunt.
 * Counts every non-overlapping way the remaining treasures can sit on the board,
 * consistent with what's been dug (holes = nothing left there, revealed pieces = part of a
 * remaining treasure). Exact search when small enough, Monte-Carlo sampling otherwise.
 */
public class TreasureSolver {
    public static final int TILE = 0, HOLE = 1, ITEM = 2, EMPTY = 3;   // HOLE = finished treasure, EMPTY = dug miss

    public static class Result {
        public double[] prob;       // per cell, chance it holds a treasure (TILE cells only)
        public long layouts;        // layouts counted (exact) or sampled
        public double weight;       // total layout weight (0 = nothing fits)
        public boolean exact;
        public int best = -1;       // best TILE cell to dig
        public int sureCount;       // cells that are 100% treasure (finish these)
    }

    public static Result solve(int n, int[] cells, int[][] groups, long budgetMs) {
        return solve(n, cells, null, groups, budgetMs);
    }

    /**
     * groups: {w, h, count} per treasure still in the ground. cells: N*N states, row-major.
     * edges (optional): per revealed piece, how much picture reaches each side (TreasureVision).
     * A placement through a piece is weighted by how well it matches those sides, so a piece
     * showing the middle of a horizontal trumpet makes its left and right neighbours ~certain.
     */
    public static Result solve(int n, int[] cells, float[][] edges, int[][] groups, long budgetMs) {
        long holes = 0, items = 0;
        for (int i = 0; i < n * n; i++) {
            if (cells[i] == HOLE || cells[i] == EMPTY) holes |= 1L << i;
            if (cells[i] == ITEM) items |= 1L << i;
        }
        List<long[]> perGroup = new ArrayList<>();
        List<double[]> perWeight = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        List<Integer> areas = new ArrayList<>();
        for (int[] g : groups) {
            if (g[2] <= 0) continue;
            long[] p = placements(n, g[0], g[1], holes);
            perGroup.add(p);
            perWeight.add(weights(p, n, items, edges));
            counts.add(g[2]);
            areas.add(g[0] * g[1]);
        }
        // biggest treasures first: fewer placements, prunes sooner
        Integer[] order = new Integer[perGroup.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> areas.get(b) - areas.get(a));
        long[][] pl = new long[order.length][];
        double[][] wt = new double[order.length][];
        int[] cnt = new int[order.length], area = new int[order.length];
        for (int i = 0; i < order.length; i++) {
            pl[i] = perGroup.get(order[i]); wt[i] = perWeight.get(order[i]);
            cnt[i] = counts.get(order[i]); area[i] = areas.get(order[i]);
        }
        Result r = new Result();
        double[] cover = new double[n * n];
        long deadline = System.nanoTime() + budgetMs * 1_000_000L / 2;   // half for exact
        Exact ex = new Exact(pl, wt, cnt, area, items, cover, deadline);
        double total;
        if (ex.run()) {
            total = ex.weight;
            r.layouts = ex.layouts;
            r.exact = true;
        } else {
            java.util.Arrays.fill(cover, 0);
            double[] tw = new double[1];
            r.layouts = monteCarlo(pl, wt, cnt, items, cover, tw, System.nanoTime() + budgetMs * 1_000_000L / 2);
            total = tw[0];
            r.exact = false;
        }
        r.weight = total;
        r.prob = new double[n * n];
        double bestP = -1;
        for (int i = 0; i < n * n; i++) {
            if (cells[i] != TILE || total <= 0) continue;
            r.prob[i] = cover[i] / total;
            if (r.prob[i] > 0.995) r.sureCount++;
            if (r.prob[i] > bestP) { bestP = r.prob[i]; r.best = i; }
        }
        return r;
    }

    /** Chance a piece's side looks like it does, if the treasure does / doesn't continue there. */
    static double sideLikelihood(float frac, boolean continues) {
        if (frac < 0) return 1;
        double p = 1 / (1 + Math.exp(-(frac - 0.5) * 12));
        p = Math.max(0.03, Math.min(0.97, p));
        return continues ? p : 1 - p;
    }

    static double[] weights(long[] pl, int n, long items, float[][] edges) {
        double[] w = new double[pl.length];
        int[] dx = {-1, 1, 0, 0}, dy = {0, 0, -1, 1};
        for (int k = 0; k < pl.length; k++) {
            long m = pl[k];
            double v = 1;
            if (edges != null) {
                for (long it = items & m; it != 0; it &= it - 1) {
                    int i = Long.numberOfTrailingZeros(it);
                    if (edges[i] == null) continue;
                    for (int d = 0; d < 4; d++) {
                        int x = i % n + dx[d], y = i / n + dy[d];
                        boolean nb = x >= 0 && y >= 0 && x < n && y < n && (m >> (y * n + x) & 1) != 0;
                        v *= sideLikelihood(edges[i][d], nb);
                    }
                }
            }
            w[k] = v;
        }
        return w;
    }

    /**
     * Splits the finished-treasure holes into the set's shapes. Returns how many of each group
     * were found, or null if the holes can't be made from this set.
     */
    public static int[] foundTreasures(int n, int[] cells, int[][] groups) {
        long h = 0;
        for (int i = 0; i < n * n; i++) if (cells[i] == HOLE) h |= 1L << i;
        int[] used = new int[groups.length];
        long[][] pl = new long[groups.length][];
        for (int g = 0; g < groups.length; g++) pl[g] = placements(n, groups[g][0], groups[g][1], ~h);
        return cover(h, pl, groups, used) ? used : null;
    }

    private static boolean cover(long h, long[][] pl, int[][] groups, int[] used) {
        if (h == 0) return true;
        long low = h & -h;
        for (int g = 0; g < groups.length; g++) {
            if (used[g] >= groups[g][2]) continue;
            for (long m : pl[g]) {
                if ((m & low) == 0 || (m & ~h) != 0) continue;
                used[g]++;
                if (cover(h & ~m, pl, groups, used)) return true;
                used[g]--;
            }
        }
        return false;
    }

    static long[] placements(int n, int w, int h, long holes) {
        List<Long> out = new ArrayList<>();
        int[][] shapes = w == h ? new int[][]{{w, h}} : new int[][]{{w, h}, {h, w}};
        for (int[] s : shapes) {
            for (int r = 0; r + s[1] <= n; r++) {
                for (int c = 0; c + s[0] <= n; c++) {
                    long m = 0;
                    for (int dr = 0; dr < s[1]; dr++)
                        for (int dc = 0; dc < s[0]; dc++) m |= 1L << ((r + dr) * n + c + dc);
                    if ((m & holes) == 0) out.add(m);
                }
            }
        }
        long[] a = new long[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }

    /** Exact depth-first count. Identical treasures are placed in increasing index order. */
    static class Exact {
        final long[][] pl; final double[][] wt; final int[] cnt, area; final long items;
        final double[] cover; final long deadline;
        long layouts = 0, nodes = 0;
        double weight = 0;
        boolean timedOut = false;
        final int[] areaLeftFrom;

        Exact(long[][] pl, double[][] wt, int[] cnt, int[] area, long items, double[] cover, long deadline) {
            this.pl = pl; this.wt = wt; this.cnt = cnt; this.area = area; this.items = items;
            this.cover = cover; this.deadline = deadline;
            areaLeftFrom = new int[pl.length + 1];
            for (int g = pl.length - 1; g >= 0; g--) areaLeftFrom[g] = areaLeftFrom[g + 1] + cnt[g] * area[g];
        }

        boolean run() { dfs(0, 0, 0, 0L, 1.0); return !timedOut; }

        void dfs(int g, int placedInGroup, int startIdx, long used, double w) {
            if (timedOut) return;
            if ((++nodes & 4095) == 0 && System.nanoTime() > deadline) { timedOut = true; return; }
            if (g == pl.length) {
                if ((items & ~used) != 0) return;            // every revealed piece must be covered
                layouts++;
                weight += w;
                for (long m = used; m != 0; m &= m - 1) cover[Long.numberOfTrailingZeros(m)] += w;
                return;
            }
            if (placedInGroup == cnt[g]) { dfs(g + 1, 0, 0, used, w); return; }
            // prune: remaining area can't cover the remaining revealed pieces
            int areaLeft = areaLeftFrom[g] - placedInGroup * area[g];
            if (Long.bitCount(items & ~used) > areaLeft) return;
            long[] p = pl[g];
            for (int i = startIdx; i < p.length; i++) {
                if ((p[i] & used) != 0) continue;
                dfs(g, placedInGroup + 1, i + 1, used | p[i], w * wt[g][i]);
                if (timedOut) return;
            }
        }
    }

    /**
     * Approximate: random layouts that first cover the revealed pieces, then place the rest.
     * Building layouts step by step reaches crowded ones more easily than roomy ones, so each is
     * weighted by the number of choices it was picked from - without that the odds are skewed.
     */
    static long monteCarlo(long[][] pl, double[][] wt, int[] cnt, long items, double[] cover,
                           double[] totalOut, long deadline) {
        Random rnd = new Random(1234);
        long accepted = 0;
        int nItems = 0;
        for (int c : cnt) nItems += c;
        int[] groupOf = new int[nItems];
        int k = 0;
        for (int g = 0; g < cnt.length; g++) for (int j = 0; j < cnt[g]; j++) groupOf[k++] = g;
        double total = 0;
        while (System.nanoTime() < deadline && accepted < 40000) {
            long used = 0;
            boolean[] placed = new boolean[nItems];
            boolean ok = true;
            double iw = 1;
            // 1) cover revealed pieces, choosing placements in proportion to their weight
            long need = items;
            while (need != 0) {
                long bit = need & -need;
                List<long[]> opts = new ArrayList<>();
                List<Double> ow = new ArrayList<>();
                double sum = 0;
                for (int it = 0; it < nItems; it++) {
                    if (placed[it]) continue;
                    int g = groupOf[it];
                    for (int q = 0; q < pl[g].length; q++) {
                        long m = pl[g][q];
                        if ((m & bit) != 0 && (m & used) == 0) {
                            opts.add(new long[]{it, m});
                            ow.add(wt[g][q]);
                            sum += wt[g][q];
                        }
                    }
                }
                if (opts.isEmpty() || sum <= 0) { ok = false; break; }
                iw *= sum;
                double pick = rnd.nextDouble() * sum;
                int c = 0;
                while (c < opts.size() - 1 && (pick -= ow.get(c)) > 0) c++;
                placed[(int) opts.get(c)[0]] = true;
                used |= opts.get(c)[1];
                need &= ~used;
            }
            // 2) the rest anywhere free
            for (int it = 0; it < nItems && ok; it++) {
                if (placed[it]) continue;
                long[] p = pl[groupOf[it]];
                int free = 0;
                for (long m : p) if ((m & used) == 0) free++;
                if (free == 0) { ok = false; break; }
                iw *= free;
                int pick = rnd.nextInt(free);
                long choice = 0;
                for (long m : p) if ((m & used) == 0 && pick-- == 0) { choice = m; break; }
                used |= choice;
            }
            if (!ok) continue;
            accepted++;
            total += iw;
            for (long m = used; m != 0; m &= m - 1) cover[Long.numberOfTrailingZeros(m)] += iw;
        }
        totalOut[0] = total;
        return accepted;
    }

    public static String cellName(int n, int i) {
        return "" + (char) ('A' + i % n) + (i / n + 1);
    }
}
