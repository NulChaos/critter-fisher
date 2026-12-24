package com.nul.critterfisher;

import static org.junit.Assert.*;

import org.junit.Test;

/** The bobber bounces between 267 and 689; readings are rounded to captured pixels. */
public class TrackerTest {
    static final float PX = 923f / 540;

    static float pos(double start, double v, double t) {
        double span = 689 - 267, s = (start + v * t) % (2 * span);
        return (float) (s <= span ? 267 + s : 267 + 2 * span - s);
    }

    static float seen(float x) { return Math.round(x / PX) * PX; }

    @Test public void aimsInsideTheZoneAtAnySpeedAndPlace() {
        java.util.Random r = new java.util.Random(5);
        for (int k = 0; k < 500; k++) {
            double start = r.nextDouble() * 844, v = 150 + r.nextDouble() * 500;
            float w = 45 + r.nextFloat() * 80, zl = 262 + r.nextFloat() * (432 - w);
            Tracker t = new Tracker();
            boolean fired = false;
            for (double now = 10; now < 20 && !fired; now += 1 / 60.0) {
                t.add(now, seen(pos(start, v, now - 10)), zl, zl + w);
                double hit = t.nextHitTime(now + 0.06, 22);
                if (hit < 0 || hit - now > 0.1) continue;
                fired = true;
                float x = pos(start, v, hit - 10);
                assertTrue("case " + k + ": stopped at " + x + ", zone " + zl + "-" + (zl + w), x > zl && x < zl + w);
            }
            assertTrue("case " + k + " never fired", fired);
        }
    }

    @Test public void strayReadingDoesNotMoveTheEnds() {
        Tracker t = new Tracker();
        t.add(1, 220, 400, 450);
        t.add(1.02, 300, 400, 450);
        assertEquals(267, t.markerMin, 0.01);
    }

    @Test public void zoneEdgeBehindTheMarkerIsRemembered() {
        Tracker t = new Tracker();
        t.add(1, 300, 400, 480);
        t.add(1.02, 390, 422, 480);        // marker covers 358-422
        assertEquals(400, t.zoneL, 0.01);
        t.add(1.04, 600, 420, 500);        // zone really moved
        assertEquals(420, t.zoneL, 0.01);
    }
}
