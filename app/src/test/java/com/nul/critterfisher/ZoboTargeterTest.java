package com.nul.critterfisher;

import static org.junit.Assert.*;

import org.junit.Before;
import org.junit.Test;

public class ZoboTargeterTest {
    final Detect.Frame f = new Detect.Frame();
    final ZoboTargeter z = new ZoboTargeter();
    int n = 0;

    @Before public void setUp() {
        f.w = 540; f.h = 1170; f.stride = f.w * 4;
        f.data = new byte[f.stride * f.h];
    }

    void blob(float cx, float cy, float rad) {
        for (int y = f.sy(cy - rad); y <= f.sy(cy + rad); y++)
            for (int x = f.sx(cx - rad); x <= f.sx(cx + rad); x++)
                if (x >= 0 && x < f.w) for (int c = 0; c < 3; c++) f.data[y * f.stride + x * 4 + c] = 20;
    }

    double t() { return n / 30.0; }

    /** One 30 fps frame with the given dark blobs {x, y, radius}. */
    boolean look(float[]... blobs) {
        java.util.Arrays.fill(f.data, (byte) 170);
        for (float[] b : blobs) blob(b[0], b[1], b[2]);
        f.timeNs = ++n * 33_333_333L;
        return z.update(f, t(), null);
    }

    @Test public void leadsAWalkingZobo() {
        float x = 250;
        for (int i = 0; i < 45; i++) { x += 90 / 30f; assertTrue(look(new float[]{x, 800, 25})); }
        assertEquals(x, z.x, 8);
        assertEquals(90, z.vx, 25);
        float[] aim = z.aimAt(t(), null);
        assertTrue("aims ahead", aim[0] > z.x + 15 && aim[0] < z.x + 60);
    }

    @Test public void staysOnOneZobo() {
        look(new float[]{300, 800, 26});
        for (int i = 0; i < 30; i++) look(new float[]{300, 800, 22}, new float[]{600, 900, 30});
        assertEquals(300, z.x, 10);
    }

    @Test public void prefersAZoboOverDarkerScenery() {
        for (int i = 0; i < 150; i++) look(new float[]{672, 1197, 30});          // the dirt patch
        for (int i = 0; i < 60; i++) look(new float[]{672, 1197, 30}, new float[]{250 + i * 3, 800, 18});
        assertEquals(800, z.y, 15);
    }

    @Test public void ignoresEdgeWarningsAndPedestals() {
        assertFalse(look(new float[]{60, 660, 50}, new float[]{880, 640, 50},
                new float[]{461, 1400, 40}, new float[]{850, 950, 40}));
    }
}
