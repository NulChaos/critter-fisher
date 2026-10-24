package com.nul.critterfisher;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Turns a board reading into advice: which treasure set the stage is using, what's still in the
 * ground, the chance each tile hides treasure, and the best tile to dig next.
 */
public class TreasureAnalysis {
    public int stage, n, chosenSet;        // chosenSet = most likely set
    public double[] prob;                  // mixed over the possible sets
    public double[] setChance;             // per set
    public int best = -1;
    public int[] sure = new int[0];        // tiles that are certainly treasure
    public int[][] groups;                 // of the most likely set: {w, h, count}
    public int[] found;                    // per group of that set
    public int digsLeftMin;                // treasure cells still under tiles
    public boolean exact, holesUnexplained, edgesIgnored;
    public long layouts;

    private static final Map<String, Double> FRESH = new HashMap<>();

    /** Layout weight of an untouched board for this set (cached), or -1 if too big to count. */
    static double freshWeight(int stage, int set) {
        String k = stage + "/" + set;
        synchronized (FRESH) {
            Double v = FRESH.get(k);
            if (v != null) return v;
        }
        int n = TreasurePresets.SIZE[stage - 1];
        TreasureSolver.Result r = TreasureSolver.solve(n, new int[n * n], TreasurePresets.groups(stage, set), 300);
        double w = r.exact ? r.weight : -1;
        synchronized (FRESH) { FRESH.put(k, w); }
        return w;
    }

    public static TreasureAnalysis run(TreasureVision.Board b, int stage, int setPref, long budgetMs) {
        TreasureAnalysis a = new TreasureAnalysis();
        a.stage = stage;
        a.n = b.n;
        int sets = TreasurePresets.setCount(stage);
        int s0 = setPref >= 0 && setPref < sets ? setPref : 0, s1 = setPref >= 0 && setPref < sets ? setPref + 1 : sets;
        TreasureSolver.Result[] res = new TreasureSolver.Result[sets];
        int[][] foundPer = new int[sets][];
        double[] like = new double[sets];
        boolean allExact = true;
        long each = Math.max(150, budgetMs / (s1 - s0));

        // first pass: treat finished-treasure holes as made of this set's shapes
        for (int pass = 0; pass < 2; pass++) {
            boolean any = false;
            for (int s = s0; s < s1; s++) {
                int[][] g = TreasurePresets.groups(stage, s);
                int[] cells = b.cells.clone();
                int[] found = TreasureSolver.foundTreasures(b.n, cells, g);
                if (found == null) {
                    if (pass == 0) continue;               // this set can't explain the holes
                    found = new int[g.length];
                    for (int i = 0; i < cells.length; i++) if (cells[i] == TreasureSolver.HOLE) cells[i] = TreasureSolver.EMPTY;
                    a.holesUnexplained = true;
                }
                int[][] rem = new int[g.length][];
                for (int k = 0; k < g.length; k++) rem[k] = new int[]{g[k][0], g[k][1], g[k][2] - found[k]};
                TreasureSolver.Result r = TreasureSolver.solve(b.n, cells, b.edges, rem, each);
                if (r.weight <= 0) {                        // edge reading contradicts: drop it
                    r = TreasureSolver.solve(b.n, cells, null, rem, each);
                    if (r.weight > 0) a.edgesIgnored = true;
                }
                if (r.weight <= 0) continue;
                res[s] = r;
                foundPer[s] = found;
                allExact &= r.exact;
                any = true;
            }
            if (any) break;
        }

        // how likely is each set, given what's on the board
        double sum = 0;
        for (int s = s0; s < s1; s++) {
            if (res[s] == null) continue;
            double fw = allExact && s1 - s0 > 1 ? freshWeight(stage, s) : -1;
            like[s] = fw > 0 ? res[s].weight / fw : 1;
            sum += like[s];
        }
        a.setChance = new double[sets];
        a.prob = new double[b.n * b.n];
        if (sum <= 0) { a.chosenSet = s0; a.groups = TreasurePresets.groups(stage, s0); a.found = new int[a.groups.length]; return a; }
        int top = -1;
        for (int s = s0; s < s1; s++) {
            if (res[s] == null) continue;
            a.setChance[s] = like[s] / sum;
            for (int i = 0; i < a.prob.length; i++) a.prob[i] += a.setChance[s] * res[s].prob[i];
            if (top < 0 || a.setChance[s] > a.setChance[top]) top = s;
        }
        a.chosenSet = top;
        a.groups = TreasurePresets.groups(stage, top);
        a.found = foundPer[top];
        a.exact = allExact;
        a.layouts = res[top].layouts;
        int area = 0, items = 0, sureN = 0;
        for (int k = 0; k < a.groups.length; k++) area += a.groups[k][0] * a.groups[k][1] * (a.groups[k][2] - a.found[k]);
        for (int c : b.cells) if (c == TreasureSolver.ITEM) items++;
        a.digsLeftMin = Math.max(0, area - items);
        double bestP = -1;
        for (int i = 0; i < a.prob.length; i++) {
            if (b.cells[i] != TreasureSolver.TILE) continue;
            if (a.prob[i] > 0.995) sureN++;
            if (a.prob[i] > bestP) { bestP = a.prob[i]; a.best = i; }
        }
        a.sure = new int[sureN];
        int j = 0;
        for (int i = 0; i < a.prob.length; i++) if (b.cells[i] == TreasureSolver.TILE && a.prob[i] > 0.995) a.sure[j++] = i;
        return a;
    }

    public static String setLabel(int s) { return String.valueOf((char) ('A' + s)); }

    /** One line per treasure type: name, size, found/total. */
    public String itemsText() {
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < groups.length; k++) {
            int[] g = groups[k];
            if (sb.length() > 0) sb.append('\n');
            sb.append(String.format(Locale.US, "%s %dx%d: %d/%d found", TreasurePresets.name(g[0], g[1]),
                    Math.min(g[0], g[1]), Math.max(g[0], g[1]), found[k], g[2]));
        }
        return sb.toString();
    }

    public String adviceText() {
        if (best < 0) return digsLeftMin == 0 ? "Stage clear!" : "No tiles left to dig";
        StringBuilder sb = new StringBuilder();
        if (sure.length > 0) {
            sb.append("Certain: ");
            for (int k = 0; k < sure.length; k++) sb.append(k == 0 ? "" : " ").append(TreasureSolver.cellName(n, sure[k]));
            sb.append(" · ");
        }
        sb.append(String.format(Locale.US, "Dig %s (%.0f%%)", TreasureSolver.cellName(n, best), prob[best] * 100));
        int pick = TreasurePresets.PICK[stage - 1];
        sb.append(String.format(Locale.US, "\nAt least %d more hits needed (%d ⛏ each)", digsLeftMin, pick));
        return sb.toString();
    }

    public String setText() {
        int sets = setChance.length;
        if (sets <= 1) return "1 possible set";
        StringBuilder sb = new StringBuilder("Set ");
        for (int s = 0; s < sets; s++) {
            if (s > 0) sb.append(" · ");
            sb.append(setLabel(s)).append(String.format(Locale.US, " %.0f%%", setChance[s] * 100));
        }
        return sb.toString();
    }
}
