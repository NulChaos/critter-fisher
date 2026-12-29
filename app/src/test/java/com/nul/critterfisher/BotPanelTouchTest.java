package com.nul.critterfisher;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

public class BotPanelTouchTest {
    /** Idle fishing screen (green cast button), as far as Detect.stateOf is concerned. */
    static Detect.Frame idle() {
        Detect.Frame f = new Detect.Frame();
        f.w = 540; f.h = 1170; f.stride = f.w * 4;
        f.data = new byte[f.stride * f.h];
        for (int i = 0; i < f.data.length; i += 4) {
            f.data[i] = (byte) 140; f.data[i + 1] = (byte) 175; f.data[i + 2] = 50;
        }
        return f;
    }

    @Test public void clearsAStuckTapOnceBeforeGivingUp() throws Exception {
        final Detect.Frame f = idle();
        final AtomicInteger taps = new AtomicInteger(), clears = new AtomicInteger(), tapsBefore = new AtomicInteger();
        Bot bot = new Bot(new Bot.Host() {
            @Override public Detect.Frame next(long timeoutMs) { f.timeNs = System.nanoTime(); return f; }
            @Override public boolean tap(float[] p) { taps.incrementAndGet(); return true; }
            @Override public void onStatus(Bot.Status s) { }
            @Override public void unstick(float[] a, float[] b) { clears.incrementAndGet(); tapsBefore.set(taps.get()); }
        });
        boolean bait = Settings.useBait;
        Settings.useBait = false;
        Thread t = new Thread(bot);
        try {
            bot.setRunning(true);
            t.start();
            for (int i = 0; i < 100 && bot.isRunning(); i++) Thread.sleep(100);
            assertFalse("still running", bot.isRunning());
            assertEquals(1, clears.get());
            assertEquals(3, tapsBefore.get());
            assertEquals(5, taps.get());
        } finally {
            bot.kill();
            t.join(2000);
            Settings.useBait = bait;
        }
    }

    @Test public void noTapsWhileTheFingerIsOnThePanel() throws Exception {
        final Detect.Frame f = idle();
        assertEquals(Detect.State.IDLE, Detect.stateOf(f, null));
        final AtomicInteger taps = new AtomicInteger();
        final boolean[] finger = {true};
        Bot bot = new Bot(new Bot.Host() {
            @Override public Detect.Frame next(long timeoutMs) { f.timeNs = System.nanoTime(); return f; }
            @Override public boolean tap(float[] p) { taps.incrementAndGet(); return true; }
            @Override public void onStatus(Bot.Status s) { }
            @Override public boolean panelTouched() { synchronized (finger) { return finger[0]; } }
        });
        boolean bait = Settings.useBait;
        Settings.useBait = false;
        Thread t = new Thread(bot);
        try {
            bot.setRunning(true);
            t.start();
            Thread.sleep(600);
            assertEquals(0, taps.get());
            synchronized (finger) { finger[0] = false; }
            Thread.sleep(600);
            assertTrue(taps.get() > 0);
        } finally {
            bot.kill();
            t.join(2000);
            Settings.useBait = bait;
        }
    }
}
