package com.nul.critterfisher;

import static org.junit.Assert.*;

import org.junit.Test;

public class TreasureSolverTest {
    @Test public void samplingAgreesWithExactCount() {
        int n = 5;
        int[] cells = new int[n * n];
        cells[7] = TreasureSolver.ITEM;
        cells[12] = TreasureSolver.EMPTY;
        int[][] g = {{2, 3, 1}, {2, 2, 1}, {1, 3, 2}};
        TreasureSolver.Result exact = TreasureSolver.solve(n, cells, g, 60000);
        assertTrue(exact.exact);

        long holes = 1L << 12, items = 1L << 7;
        long[][] pl = new long[g.length][];
        double[][] wt = new double[g.length][];
        int[] cnt = new int[g.length];
        for (int i = 0; i < g.length; i++) {
            pl[i] = TreasureSolver.placements(n, g[i][0], g[i][1], holes);
            wt[i] = TreasureSolver.weights(pl[i], n, items, null);
            cnt[i] = g[i][2];
        }
        double[] cover = new double[n * n], total = new double[1];
        TreasureSolver.monteCarlo(pl, wt, cnt, items, cover, total, System.nanoTime() + 20_000_000_000L);
        for (int i = 0; i < n * n; i++)
            if (cells[i] == TreasureSolver.TILE) assertEquals("cell " + i, exact.prob[i], cover[i] / total[0], 0.025);
    }
}
