package com.nul.critterfisher;

/**
 * Treasure Hunt stages: board size, pickaxes per dig and the possible treasure sets.
 * Data from github.com/ADJ-acent/ClashOfCritterTreasureHuntSolver (app.js presets).
 * Only dimensions matter to the solver; same-size items are interchangeable.
 * Each set is {w, h, count, w, h, count, ...}.
 */
public class TreasurePresets {
    public static final int[] SIZE = {5, 5, 5, 6, 6, 6, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7};
    public static final int[] PICK = {15, 15, 15, 20, 20, 20, 25, 25, 25, 35, 35, 35, 70, 70, 70,
            100, 100, 100, 150, 150, 150, 200, 200, 200};

    public static final int[][][] SETS = {
            /* 1 */ {{1, 3, 3}, {1, 2, 4}},
            /* 2 */ {{2, 2, 1, 1, 2, 3}, {1, 2, 4}, {1, 2, 2, 1, 3, 2}},
            /* 3 */ {{1, 3, 1, 2, 2, 1, 1, 2, 2}, {2, 2, 3}, {1, 3, 1, 1, 2, 4}},
            /* 4 */ {{1, 3, 1, 1, 2, 2, 2, 3, 1}, {1, 3, 3, 1, 2, 2}},
            /* 5 */ {{2, 2, 4}, {1, 4, 2, 2, 2, 2}, {1, 3, 4, 2, 2, 1}},
            /* 6 */ {{1, 3, 2, 2, 2, 1, 2, 3, 1}, {1, 2, 2, 2, 3, 2}},
            /* 7 */ {{2, 2, 1, 2, 3, 1, 1, 4, 2}, {1, 2, 4, 2, 4, 1}, {2, 2, 1, 2, 3, 1, 2, 4, 1}},
            /* 8 */ {{1, 2, 2, 1, 4, 1, 3, 3, 1}, {1, 3, 3, 3, 3, 1}},
            /* 9 */ {{1, 2, 2, 2, 2, 2, 2, 4, 1}, {1, 2, 2, 1, 4, 2, 2, 4, 1}},
            /* 10 */ {{1, 2, 2, 1, 4, 2, 3, 3, 1}},
            /* 11 */ {{1, 3, 3, 1, 2, 2, 2, 4, 1}},
            /* 12 */ {{1, 4, 2, 2, 3, 1, 1, 2, 2, 3, 3, 1}},
            /* 13 */ {{1, 2, 2, 2, 4, 2}},
            /* 14 */ {{2, 3, 1, 1, 4, 2, 3, 3, 1}},
            /* 15 */ {{1, 3, 2, 1, 2, 2, 2, 3, 1, 2, 4, 1}},
            /* 16 */ {{1, 2, 2, 2, 2, 2, 2, 4, 1}},
            /* 17 */ {{1, 2, 2, 1, 3, 2, 2, 3, 1, 3, 3, 1}},
            /* 18 */ {{1, 2, 2, 1, 4, 2, 2, 3, 1, 3, 3, 1}},
            /* 19 */ {{1, 2, 2, 2, 2, 2, 2, 4, 1}},
            /* 20 */ {{1, 2, 2, 1, 3, 2, 2, 3, 1, 3, 3, 1}},
            /* 21 */ {{1, 2, 2, 1, 4, 2, 2, 3, 1, 3, 3, 1}},
            /* 22 */ {{1, 2, 2, 2, 2, 2, 2, 4, 1}},
            /* 23 */ {{1, 2, 2, 1, 3, 2, 2, 3, 1, 3, 3, 1}},
            /* 24 */ {{1, 2, 2, 1, 4, 2, 2, 3, 1, 3, 3, 1}},
    };

    /** Names by dimension (same-size items share a slot). */
    public static String name(int w, int h) {
        int a = Math.min(w, h), b = Math.max(w, h);
        if (a == 1 && b == 2) return "Console/Syringe";
        if (a == 1 && b == 3) return "Cola/Trumpet";
        if (a == 1 && b == 4) return "Cyberlimb";
        if (a == 2 && b == 2) return "Zine/Magazine";
        if (a == 2 && b == 3) return "Radio/TV";
        if (a == 2 && b == 4) return "Statue";
        if (a == 3 && b == 3) return "Spaceship";
        return a + "x" + b;
    }

    /** Set as list of groups {w, h, count}. stage is 1-based. */
    public static int[][] groups(int stage, int set) {
        int[][] sets = SETS[Math.max(0, Math.min(23, stage - 1))];
        int[] s = sets[Math.max(0, Math.min(sets.length - 1, set))];
        int[][] g = new int[s.length / 3][];
        for (int i = 0; i < g.length; i++) g[i] = new int[]{s[i * 3], s[i * 3 + 1], s[i * 3 + 2]};
        return g;
    }

    public static int setCount(int stage) { return SETS[Math.max(0, Math.min(23, stage - 1))].length; }
}
