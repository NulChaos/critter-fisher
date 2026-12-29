package com.nul.critterfisher;

import com.nul.critterfisher.Detect.Bar;
import com.nul.critterfisher.Detect.Frame;
import com.nul.critterfisher.Detect.State;

import java.util.concurrent.locks.LockSupport;

/** The fishing loop. Runs on its own thread. */
public class Bot implements Mode {

    public interface Host {
        /** Newest frame, waiting up to timeoutMs for one newer than the last returned. */
        Frame next(long timeoutMs);
        /** Tap at a reference-space point. Returns false if the tap service is off. */
        boolean tap(float[] refPoint);
        void onStatus(Status s);
        /** Save the current screen (and what the bot read from it) for debugging. */
        default void saveFrame(String tag) { }
        /** True if a reference-space point is under the app's own panel (taps there hit the panel). */
        default boolean coveredByOverlay(float refX, float refY) { return false; }
        /** True while a real finger is on the app's own panel: no taps may be sent then. */
        default boolean panelTouched() { return false; }
        /** Clear a tap that Android still thinks is pressed (see TapService.unstick). */
        default void unstick(float[] a, float[] b) { }
        /** One press of `ms` that moves in a straight line from one reference point to another. */
        default boolean hold(float[] from, float[] to, long ms) { return tap(from); }
        /** True while the last hold() press is still down. */
        default boolean holdBusy() { return false; }
        default boolean tapServiceOn() { return true; }
        /** Lift a held finger. */
        default void release() { }
        /** Shaman match score 0..1 (OpenCV shape match in the app; portrait fallback in tests). */
        default float shamanScore(Frame f) { return Detect.bossPortrait(f) == 2 ? 1f : 0f; }
        /** Quick version of shamanScore: only the pointer at the screen edges. */
        default float shamanEdgeScore(Frame f) { return shamanScore(f); }
        /** Lock On crosshair: {score, x, y}, or null if it can't be looked for. */
        default float[] lockOnCrosshair(Frame f) { return null; }
    }

    /** Snapshot for the overlay. */
    public static class Status {
        public State state = State.UNKNOWN;
        public boolean running;
        public String message = "", bait = "", phase = "";
        public int catches, fps;
        public float zoneL = -1, zoneR = -1, innerL, innerR, marker = -1, tapX = -1;
        public long tapAtMs;
    }

    private final Host host;
    public volatile boolean running = false;
    public volatile boolean alive = true;
    /** Set from the panel to try bait on the next idle screen. */
    public volatile boolean forceBait = false;

    private final Tracker tracker = new Tracker();
    private final Status st = new Status();
    private double lastTap = 0, baitPauseUntil = 0, frameDt = 0.03;
    // tap-timing check: the marker freezes where the game registered the tap
    private double calTapT = -1;
    private float calSpeed = 300, calPred, calZoneL, calZoneR, calLastX = -1;
    private int calDir, calStill, hits, misses;
    private long calLastFrameNs;
    // last zone seen: a narrow zone disappears completely while the marker is on top of it
    private double lastBarT = -10;
    private float lastZoneL, lastZoneR;
    private boolean fishOn = false;                  // a fish has been hooked and not counted yet
    private State stuckState = null;
    private double stuckSince = 0, noFrameSince = -1;
    /** Longest any single screen should last before the bot gives up and alerts. */
    static final double STUCK_SEC = 180;
    private double unknownSince = -1, lastStatus = 0, catchSince = -1, lastCatchTap = 0;
    private double lastKnownT = now();
    private int unknownTaps = 0, castsWithoutProgress = 0, frames = 0;
    private double fpsWindow = 0;
    private long lastFrameNs = 0;
    private State prev = null;

    public Bot(Host host) { this.host = host; }

    @Override public String name() { return "Fishing"; }
    @Override public String counterLabel() { return "catches"; }
    @Override public boolean isRunning() { return running; }
    @Override public void setRunning(boolean r) {
        if (r && !running) {
            lastKnownT = now();
            fresh = true;
        }
        running = r;
    }
    @Override public void kill() { alive = false; running = false; }
    /** Set on start: the bot thread clears what it remembers from the previous run. */
    private volatile boolean fresh = true;
    @Override public Status status() { return st; }

    static double now() { return System.nanoTime() / 1e9; }

    private void sleepMs(long ms) {
        long end = System.nanoTime() + ms * 1_000_000L;
        while (alive && System.nanoTime() < end) LockSupport.parkNanos(2_000_000L);
    }

    private void sleepUntil(double t) {
        while (true) {
            double left = t - now();
            if (left <= 0) return;
            LockSupport.parkNanos((long) Math.min(left * 1e9, 2_000_000L));
        }
    }

    private void msg(String m) { st.message = m; push(true); }

    private void push(boolean force) {
        double t = now();
        if (!force && t - lastStatus < 0.08) return;
        lastStatus = t;
        st.running = running;
        host.onStatus(st);
    }

    private boolean tap(float[] p) {
        if (!running || !alive) return false;        // paused in the middle of something: hands off
        if (host.panelTouched()) return false;
        if (host.coveredByOverlay(p[0], p[1])) {
            msg("The panel is covering a button - drag it away (hold \"≡ CF\")");
            return false;
        }
        boolean ok = host.tap(p);
        if (!ok) msg("Tap service is OFF - enable it in Accessibility settings");
        return ok;
    }

    @Override public void run() {
        while (alive) {
            if (!running) {
                prev = null;
                tracker.reset();
                push(false);
                sleepMs(150);
                continue;
            }
            if (fresh) {
                fresh = false;
                fishOn = false;
                castsWithoutProgress = 0;
                stuckState = null;
                unknownSince = catchSince = noFrameSince = calTapT = -1;
                unknownTaps = 0;
            }
            if (host.panelTouched()) {               // being dragged or pressed: wait for the finger to lift
                tracker.reset();
                calTapT = -1;
                stuckState = null;
                lastKnownT = now();
                sleepMs(20);
                continue;
            }
            Frame f = host.next(80);
            if (f == null) {
                if (noFrameSince < 0) noFrameSince = now();
                else if (now() - noFrameSince > 3) {
                    msg("Can't see the game - is it on screen?");
                    noFrameSince = now();
                }
                sleepMs(20);
                continue;
            }
            double t = now();
            if (noFrameSince >= 0) { noFrameSince = -1; lastKnownT = t; }   // give the game time to come back
            if (f.timeNs != lastFrameNs) {
                frames++;
                if (lastFrameNs != 0) {
                    double d = (f.timeNs - lastFrameNs) / 1e9;
                    if (d > 0 && d < 0.5) frameDt = 0.8 * frameDt + 0.2 * d;
                }
                lastFrameNs = f.timeNs;
            }
            if (t - fpsWindow >= 1) { st.fps = frames; frames = 0; fpsWindow = t; }

            Bar[] bo = new Bar[1];
            State s = Detect.stateOf(f, bo);
            if (s == State.MINIGAME) {
                lastBarT = t;
                lastZoneL = bo[0].zoneL;
                lastZoneR = bo[0].zoneR;
            } else if ((s == State.REEL || s == State.HOOKED) && t - lastBarT < 1.2) {
                bo[0] = zoneBehindMarker(f);
                if (bo[0] != null) s = State.MINIGAME;
                // bobber still on the bar but the zone isn't where it was (new round starting
                // on top of its zone): a "reel" tap now would be a wild cast at the bar
                else if (Detect.findMarker(f) >= 0) s = State.HOOKED;
            }
            st.state = s;
            st.phase = s.name().toLowerCase();
            if (s != State.UNKNOWN) { unknownSince = -1; unknownTaps = 0; lastKnownT = t; }
            if (s != State.CATCH) catchSince = -1;
            if (s == State.MINIGAME || s == State.REEL) fishOn = true;
            if (s != stuckState) { stuckState = s; stuckSince = t; }
            else if (t - stuckSince > STUCK_SEC) {
                running = false;
                msg("Nothing happened for 3 minutes (" + st.phase + ") - paused");
                continue;
            }
            updateBaitInfo(t);
            if (s != State.MINIGAME) { tracker.reset(); st.zoneL = -1; st.marker = -1; }

            switch (s) {
                case IDLE:
                    if (fishOn) {
                        fishOn = false;
                        st.catches++;
                        msg("Catch #" + st.catches);
                    }
                    handleIdle(f);
                    break;
                case BAIT_POPUP:
                    tap(Detect.P_SAFE);
                    sleepMs(500);
                    break;
                case WAITING:
                    castsWithoutProgress = 0;
                    break;
                case REEL:
                    castsWithoutProgress = 0;
                    tap(Detect.P_CAST_BTN);
                    sleepMs(Settings.reelTapMs);
                    break;
                case MINIGAME:
                    castsWithoutProgress = 0;
                    handleMinigame(f, bo[0]);
                    break;
                case HOOKED:
                    break;
                case LUCK_POPUP:
                    tap(Detect.P_LUCK_CLOSE);
                    sleepMs(600);
                    break;
                case CATCH:
                    if (catchSince < 0) catchSince = t;
                    if (t - catchSince > 0.7 && t - lastCatchTap > 0.8) {
                        tap(Detect.P_DISMISS);
                        lastCatchTap = t;
                    }
                    break;
                default:
                    if (t - lastKnownT > 6) {          // not a post-catch popup: we left the contest
                        running = false;
                        msg("Left the Fishing Contest - paused");
                        break;
                    }
                    if (unknownSince < 0) unknownSince = t;
                    else if (t - unknownSince > 1.5) {
                        if (unknownTaps >= 8) {
                            running = false;
                            msg("Stuck on an unknown screen - paused");
                        } else {
                            tap(Detect.P_DISMISS);    // dismiss whatever popup this is
                            unknownTaps++;
                            unknownSince = now();
                        }
                    }
            }
            prev = s;
            push(false);
        }
    }

    /** Two spots on open water: nothing there reacts to a tap on the idle screen. */
    static final float[] P_UNSTICK_A = {400, 1150}, P_UNSTICK_B = {520, 1150};

    private void handleIdle(Frame f) {
        double t = now();
        boolean cloverChanged = verifiedMask != null
                && !Detect.sameMask(verifiedMask, Detect.cloverMask(f));
        if (forceBait || (Settings.useBait && (t >= nextBaitCheck
                || (cloverChanged && t - lastBaitCheck > 20)))) {
            forceBait = false;
            baitRoutine();
            return;
        }
        if (!tap(Detect.P_CAST_BTN)) { sleepMs(1000); return; }
        castsWithoutProgress++;
        if (castsWithoutProgress == 3) {             // taps may be getting rejected: clear a stuck one
            sleepMs(1000);
            Log.d("fish", "3 cast taps, no cast - clearing a possible stuck tap");
            if (running && !host.panelTouched()) host.unstick(P_UNSTICK_A, P_UNSTICK_B);
            sleepMs(400);
            return;
        }
        if (castsWithoutProgress > 4) {
            running = false;
            castsWithoutProgress = 0;
            Log.d("fish", "5 cast taps, no cast - paused");
            msg("Cast isn't starting. Out of rods? If not, restart the phone or emulator.");
            return;
        }
        sleepMs(1000);
    }

    /** The minigame bar when the marker hides the whole zone, using where the zone was last seen. */
    private Bar zoneBehindMarker(Frame f) {
        float m = Detect.findMarker(f);
        if (m < 0 || lastZoneL < m - 48 || lastZoneR > m + 48) return null;
        Bar b = new Bar();
        b.marker = m;
        b.zoneL = lastZoneL;
        b.zoneR = lastZoneR;
        return b;
    }

    // ------------------------------------------------------------------ bait
    public static final int MAX_BAIT = 4;      // game's stack limit
    private double nextBaitCheck = 0, lastBaitCheck = 0;
    private boolean[] verifiedMask = null;
    private int activeBait = -1;
    private String baitNote = "";

    private void updateBaitInfo(double t) {
        if (!Settings.useBait) { st.bait = "bait: off"; return; }
        String a = activeBait < 0 ? "?" : (activeBait + "/" + MAX_BAIT);
        int left = (int) Math.max(0, nextBaitCheck - t);
        st.bait = String.format("bait active %s%s · check in %d:%02d", a,
                baitNote.isEmpty() ? "" : " (" + baitNote + ")", left / 60, left % 60);
    }

    /** Waits until the screen shows the given state. Returns that frame, or null. */
    private Frame waitFor(State want, long ms) {
        long end = System.nanoTime() + ms * 1_000_000L;
        while (alive && running && System.nanoTime() < end) {
            Frame f = host.next(60);
            if (f != null && Detect.stateOf(f, null) == want) return f;
        }
        return null;
    }

    /** Opens the Luck Level popup and counts active baits. -1 if it didn't open. */
    private int readActiveBait() {
        st.bait = "bait: reading Luck panel...";
        push(true);
        if (!tap(Detect.P_CLOVER)) return -1;
        Frame p = waitFor(State.LUCK_POPUP, 2500);
        if (p == null) return -1;
        sleepMs(350);                              // let the rows finish appearing
        p = host.next(100);
        if (p == null || !Detect.isLuckPopup(p)) return -1;   // game not visible: tap nothing
        int n = Detect.countBaitRows(p);
        tap(Detect.P_LUCK_CLOSE);                  // only tapped when the popup is confirmed open
        waitFor(State.IDLE, 2500);
        sleepMs(500);                              // closing animation
        return n;
    }

    /** Opens the bait bag popup, retrying. Returns the frame showing it, or null. */
    private Frame openBag() {
        for (int attempt = 0; attempt < 3 && alive && running; attempt++) {
            Frame cur = host.next(60);
            if (cur != null && Detect.bagPopupOpen(cur)) return cur;
            if (cur != null && Detect.stateOf(cur, null) != State.IDLE) {
                waitFor(State.IDLE, 1500);         // let the previous popup finish closing
            }
            sleepMs(400);
            if (!tap(Detect.P_BAG)) return null;
            long end = System.nanoTime() + 1_800_000_000L;
            while (alive && running && System.nanoTime() < end) {
                Frame f = host.next(60);
                if (f != null && Detect.bagPopupOpen(f)) {
                    sleepMs(250);                  // let the button finish animating in
                    return host.next(60);
                }
            }
        }
        return null;
    }

    /** 1 = scattered, 0 = out of bait, -1 = couldn't open the bag. */
    private int scatterOnce() {
        st.bait = "bait: opening bag...";
        push(true);
        Frame p = openBag();
        if (p == null) return -1;
        if (!Detect.scatterAvailable(p)) {
            sleepMs(300);
            Frame again = host.next(60);
            if (again != null) p = again;
        }
        if (!Detect.scatterAvailable(p)) {         // popup is open but no usable button
            tap(Detect.P_SAFE);
            sleepMs(600);
            return 0;
        }
        if (!tap(Detect.P_SCATTER)) return -1;
        sleepMs(1200);
        Frame q = host.next(100);
        if (q != null && Detect.bagPopupOpen(q)) {
            tap(Detect.P_SAFE);
            waitFor(State.IDLE, 1500);
        }
        return 1;
    }

    /** Reads how many baits are active and scatters until the stack limit is reached. */
    private void baitRoutine() {
        lastBaitCheck = now();
        baitNote = "";
        int n = readActiveBait();
        if (n < 0) { sleepMs(600); n = readActiveBait(); }
        boolean unreadable = n < 0;
        boolean outOfBait = false, bagFailed = false;
        for (int round = 0; round < 3 && alive && running; round++) {
            if (n >= MAX_BAIT) break;
            int need = n < 0 ? 1 : MAX_BAIT - n;   // unknown: try one, then re-read
            int done = 0;
            for (int i = 0; i < need && alive && running; i++) {
                int r = scatterOnce();
                if (r == 0) { outOfBait = true; break; }
                if (r < 0) { bagFailed = true; break; }
                done++;
            }
            int n2 = readActiveBait();
            msg(String.format("Scattered %d bait, active now %s", done, n2 < 0 ? "?" : n2 + "/" + MAX_BAIT));
            if (outOfBait || bagFailed) { n = n2; break; }
            if (n2 >= 0 && n >= 0 && n2 <= n) {    // nothing changed: game refused or lagging
                sleepMs(1500);
                n2 = readActiveBait();
                if (n2 <= n) { n = n2; baitNote = "game refused"; break; }
            }
            n = n2;
            if (unreadable && n < 0) break;        // counting blind: don't burn more bait
        }
        if (!running) {                            // paused half way: check again on resume
            nextBaitCheck = 0;
            baitNote = "interrupted";
            return;
        }
        activeBait = n;
        if (outOfBait) baitNote = "out of bait";
        if (bagFailed) baitNote = "bag didn't open, retrying";
        if (n < 0) baitNote = "couldn't read Luck panel";
        double t = now();
        if (outOfBait) nextBaitCheck = t + 300;
        else if (bagFailed) nextBaitCheck = t + 20;
        else if (n < 0 || n >= MAX_BAIT) nextBaitCheck = t + Settings.baitRecheckSec;
        else nextBaitCheck = t + 45;
        Frame f = waitFor(State.IDLE, 1500);
        verifiedMask = f != null ? Detect.cloverMask(f) : null;
        if (n >= MAX_BAIT) msg("Luck maxed: " + n + "/" + MAX_BAIT + " bait active");
    }

    /** After a tap, waits for the marker to freeze and compares where it stopped with the aim. */
    private void checkTap(Bar bar, long frameNs) {
        double t = now();
        if (calTapT < 0 || frameNs == calLastFrameNs) return;
        calLastFrameNs = frameNs;
        if (t - calTapT > 1.2) { calTapT = -1; return; }
        if (t - calTapT < 0.06) return;
        float x = bar.marker;
        calStill = calLastX >= 0 && Math.abs(x - calLastX) < 0.8f ? calStill + 1 : 0;
        calLastX = x;
        if (calStill < 2) return;
        calTapT = -1;
        boolean hit = x >= calZoneL - 2 && x <= calZoneR + 2;
        if (hit) hits++; else misses++;
        float err = (x - calPred) * calDir;                  // + = stopped later than aimed
        double errMs = err / calSpeed * 1000;
        // close to a bounce the marker may have turned round: early and late look the same
        boolean nearEnd = Math.min(x, calPred) - tracker.markerMin < 25
                || tracker.markerMax - Math.max(x, calPred) < 25;
        String line = String.format(java.util.Locale.US,
                "%s: zone %.0f-%.0f (%.0f wide) aimed %.0f stopped %.0f -> %+.0f px = %+.0f ms · speed %.0f · timing %d ms",
                hit ? "HIT" : "MISS", calZoneL, calZoneR, calZoneR - calZoneL, calPred, x, err, errMs,
                calSpeed, Settings.tapLatencyMs);
        Log.d("fish", line);
        if (Settings.autoLatency && calDir != 0 && !nearEnd && Math.abs(errMs) < 200) {
            int lat = (int) Math.round(Math.max(0, Math.min(250, Settings.tapLatencyMs + 0.5 * errMs)));
            if (lat != Settings.tapLatencyMs) {
                Log.d("fish", "tap timing " + Settings.tapLatencyMs + " -> " + lat + " ms");
                Settings.tapLatencyMs = lat;
            }
        }
        st.message = String.format(java.util.Locale.US, "%s (%+.0f ms) · %d hit / %d miss · timing %d ms",
                hit ? "Hit" : "Miss", errMs, hits, misses, Settings.tapLatencyMs);
        push(true);
    }

    private void handleMinigame(Frame f, Bar bar) {
        checkTap(bar, f.timeNs);
        double t = now();
        if (t - lastTap < 0.45) return;
        double ft = f.timeNs / 1e9;
        if (Math.abs(ft - t) > 1.0) ft = t;
        tracker.add(ft, bar.marker, bar.zoneL, bar.zoneR);
        int inset = Settings.aimInsetPct;
        st.zoneL = tracker.zoneL;
        st.zoneR = tracker.zoneR;
        st.innerL = tracker.innerL(inset);
        st.innerR = tracker.innerR(inset);
        st.marker = bar.marker;

        double lat = Settings.tapLatencyMs / 1000.0;
        double hit = tracker.nextHitTime(t + lat + 0.004, inset);
        if (hit < 0) return;
        double fireAt = hit - lat;
        // far enough away that another frame will sharpen the prediction first
        if (fireAt - t > frameDt * 1.6 + 0.02) return;
        calPred = tracker.positionAt(hit);
        calDir = tracker.directionAt(hit);
        calSpeed = tracker.speed;
        calZoneL = tracker.zoneL;
        calZoneR = tracker.zoneR;
        sleepUntil(fireAt);
        if (!tap(Detect.P_CAST_BTN)) return;
        calTapT = lastTap = now();
        calLastX = -1;
        calStill = 0;
        st.tapX = calPred;
        st.tapAtMs = System.currentTimeMillis();
        msg(String.format("Tap -> zone %.0f-%.0f", calZoneL, calZoneR));
        tracker.reset();
    }
}
