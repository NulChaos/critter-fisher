package com.nul.critterfisher;

import com.nul.critterfisher.Detect.Frame;

import java.util.Random;
import java.util.concurrent.locks.LockSupport;

/**
 * Zobo Shooter power-up farm (Lock On / Enrage). Shoots Zobos ONLY in Trozobo Arena (1x),
 * where each shot costs 1 coin. Two independent checks must both pass before any tap:
 *  1. the last arena selected in the Zobo Shooter lobby was Trozobo (first dot), and
 *  2. the arena title matches "Trozobo Arena" (checked whenever the title is visible -
 *     with whole-screen sharing the overlay panel can cover it).
 * Anything else pauses the farm without tapping.
 */
public class ZoboFarmMode implements Mode {
    /** Last arena selected in the lobby (-1 = not seen yet). Updated by screen detection. */
    public static volatile int lobbyArena = -1;

    private final Bot.Host host;
    private volatile boolean running = false, alive = true;
    private final Bot.Status st = new Bot.Status();
    private final Random rnd = new Random();
    private int shots = 0;
    private double heldSec = 0, holdSince = -1;
    private double offSince = -1, lastStatus = 0;

    public ZoboFarmMode(Bot.Host host) { this.host = host; st.bait = "shots 0"; }

    @Override public String name() { return "Zobo farm"; }
    @Override public String counterLabel() { return "shots"; }
    @Override public boolean isRunning() { return running; }
    @Override public void kill() { alive = false; running = false; letGo(); }

    /** Lift the finger (hold mode) and bank the time it was down. */
    private void letGo() {
        if (holdSince >= 0) { heldSec += now() - holdSince; holdSince = -1; }
        host.release();
    }
    @Override public Bot.Status status() { return st; }

    @Override public void setRunning(boolean r) {
        int target = Settings.zoboShots;
        if (r && target > 0 && shots >= target) shots = 0;
        offSince = -1;
        resumable = false;
        running = r;
        if (!r) letGo();
    }

    static double now() { return System.nanoTime() / 1e9; }

    private void push(boolean force) {
        double t = now();
        if (!force && t - lastStatus < 0.1) return;
        lastStatus = t;
        st.running = running;
        st.catches = shots;
        host.onStatus(st);
    }

    private void stop(String why) {
        running = false;
        letGo();
        st.phase = "paused";
        st.message = why;
        push(true);
    }

    private void sleepMs(long ms) {
        long end = System.nanoTime() + ms * 1_000_000L;
        while (alive && running && System.nanoTime() < end) LockSupport.parkNanos(2_000_000L);
    }

    // ---- debug log: why it is (not) firing, logged when the reason changes
    private String reason = "";
    private double reasonSince = now(), lastFire = -1, arenaSeen = -1;
    private float[] lastTarget;

    private void note(String r, String detail) {
        if (r.equals(reason)) return;
        double t = now();
        Log.d("zobo", String.format(java.util.Locale.US, "%s -> %s (after %.1fs) %s",
                reason.isEmpty() ? "start" : reason, r, t - reasonSince, detail));
        reason = r;
        reasonSince = t;
    }

    private void fired(float[] t, String how, String detail) {
        double n = now();
        if (lastFire > 0 && n - lastFire > 1.0)
            Log.d("zobo", String.format(java.util.Locale.US, "GAP %.1fs without firing (was: %s)", n - lastFire, reason));
        lastFire = n;
        lastTarget = t;
        note(how, detail);
    }

    // ---- which room we're in
    private final ZoboTargeter targeter = new ZoboTargeter();
    private boolean confirmed = false;             // this visit has been verified as Trozobo
    private double mismatchSince = -1;
    private int refused = 0;
    /** Stopped only because the arena went away: start again by itself when it's back. */
    public volatile boolean resumable = false;

    /** Presses the current target and moves with it until the press ends, watching all the while. */
    private boolean pressAndFollow(long ms) {
        double t = now();
        float[] from = targeter.aimAt(t + LAG, host::coveredByOverlay);
        float[] to = targeter.aimAt(t + LAG + ms / 1000.0, host::coveredByOverlay);
        if (!host.hold(from, to, ms)) return false;
        lastTarget = from;
        double end = t + ms / 1000.0;
        // the next press goes out as soon as this one is really over: overlapping presses cancel
        while (alive && running && (now() < end || (host.holdBusy() && now() < end + 0.2))) {
            Frame f = host.next(15);
            if (f != null) targeter.update(f, now(), host::coveredByOverlay);
            // cut short by the system or a real touch: press again soon
            if (!host.holdBusy() && now() > t + 0.1) break;
        }
        return true;
    }

    /** Screen capture + gesture start-up time: aim this far ahead of the last frame. */
    private static final double LAG = 0.05;

    @Override public void run() {
        while (alive) {
            if (!running) {
                note("paused", "");
                st.phase = "paused";
                confirmed = false;
                refused = 0;
                arenaSeen = -1;
                mismatchSince = -1;
                targeter.reset();
                push(false);
                LockSupport.parkNanos(150_000_000L);
                continue;
            }
            Frame f = host.next(100);
            if (f == null) { note("no frame", "(screen capture not delivering)"); LockSupport.parkNanos(50_000_000L); continue; }
            double t = now();

            int lobby = Detect.zoboLobbyArena(f);
            if (lobby >= 0) lobbyArena = lobby;

            boolean[] title = Detect.titleMask(f);
            boolean titleVisible = Detect.titleReadable(title);
            float sim = titleVisible ? Detect.titleSimilarity(title, Detect.TROZOBO_TITLE) : 1f;
            float vien = titleVisible ? Detect.titleSimilarity(title, Detect.VIENZOBO_TITLE) : 0f;
            float[] btn = Detect.zoboButtonScores(f);
            boolean buttons = Detect.isZoboArena(f);
            boolean titleSure = titleVisible && sim >= 0.80f && sim > vien;
            String why = String.format(java.util.Locale.US, "[flame %.2f ring %.2f title %s %.2f lobby %d/%d]",
                    btn[0], btn[1], titleVisible ? "seen" : "hidden", sim, lobby, lobbyArena);

            // A different room can only be reached through the lobby, or after the arena was
            // gone for a while: then everything has to be verified again.
            if (lobby >= 0 || (arenaSeen >= 0 && t - arenaSeen > 1.0)) confirmed = false;
            // Once verified, one of the two buttons is enough (a power-up on cooldown changes colour)
            boolean oneButton = confirmed && !Detect.isGoldrushMap(f)
                    && ((btn[0] > 0.12f && btn[0] < 0.6f) || (btn[1] > 0.15f && btn[1] < 0.6f));

            if (lobby < 0 && (buttons || titleSure || oneButton)) {
                offSince = -1;
                arenaSeen = t;
                boolean mismatch = titleVisible && sim < 0.75f;
                if (!mismatch) mismatchSince = -1;
                else if (mismatchSince < 0) mismatchSince = t;

                if (titleSure || (!mismatch && lobbyArena == 0)) confirmed = true;
                // an explosion or the panel over the title can spoil it for a moment
                else if (mismatch && (t - mismatchSince > 1.5 || vien > 0.8f)) confirmed = false;

                if (!confirmed) {
                    // Never shoots here, but keeps looking: a real Trozobo title clears it up.
                    letGo();
                    boolean other = vien > 0.8f || (lobbyArena > 0 && !titleVisible) || mismatch;
                    note(other ? "not Trozobo - holding fire" : "can't confirm Trozobo", why);
                    st.phase = other ? "not Trozobo - holding fire" : "can't confirm Trozobo";
                    st.message = other
                            ? "Farming only runs in Trozobo (1x). If this IS Trozobo, move the panel off the arena title."
                            : "Move the panel off the arena title (top of the screen), or re-enter from the Zobo menu.";
                    push(false);
                    LockSupport.parkNanos(200_000_000L);
                    continue;
                }
                int target = Settings.zoboShots;
                if (target > 0 && shots >= target && !Settings.zoboHold) {
                    note("shot limit", "");
                    stop("Done - " + shots + " shots fired");
                    continue;
                }
                boolean found = targeter.update(f, t, host::coveredByOverlay);
                String tgt = String.format(java.util.Locale.US, "[darkest spot %.2f, needs %.2f]",
                        targeter.bestDark, ZoboTargeter.MIN_DARK);
                if (!found) {
                    letGo();
                    note("no Zobo found", tgt + " " + why);
                    st.phase = "waiting for Zobos";
                    push(false);
                    LockSupport.parkNanos(30_000_000L);
                    continue;
                }
                st.message = "";
                if (Settings.zoboHold) {
                    if (!pressAndFollow(Math.max(120, Settings.zoboAimMs))) { onRefused(); continue; }
                    refused = 0;
                    if (holdSince < 0) holdSince = t;
                    fired(lastTarget, "firing (hold)", tgt + String.format(java.util.Locale.US,
                            " at %.0f,%.0f moving %.0f,%.0f/s", targeter.x, targeter.y, targeter.vx, targeter.vy));
                    st.phase = titleVisible ? "firing (holding)" : "firing (holding, title hidden by panel)";
                    st.bait = String.format(java.util.Locale.US, "held %.0fs (1 coin per shot)", heldSec + now() - holdSince);
                    push(false);
                    continue;
                }
                float[] aim = targeter.aimAt(t + LAG, host::coveredByOverlay);
                if (!host.tap(aim)) { onRefused(); continue; }
                refused = 0;
                shots++;
                fired(aim, "firing (taps)", tgt);
                st.phase = titleVisible ? "farming" : "farming (title hidden by panel)";
                st.bait = target > 0 ? String.format("shots %d / %d (1 coin each)", shots, target)
                        : "shots " + shots + " (no limit)";
                push(false);
                // keep watching between taps so the next one can lead the Zobo
                double until = t + Settings.zoboIntervalMs / 1000.0 * (0.85 + 0.3 * rnd.nextDouble());
                while (alive && running && now() < until) {
                    Frame g = host.next(20);
                    if (g != null) targeter.update(g, now(), host::coveredByOverlay);
                    else LockSupport.parkNanos(10_000_000L);
                }
            } else if (lobby < 0 && lastTarget != null && arenaSeen > 0 && t - arenaSeen < 1.0 && confirmed
                    && Detect.screenOf(f) == Detect.Screen.OTHER) {
                // arena briefly unrecognisable (effects over the buttons): keep firing where we were
                note("arena unclear - grace", why);
                if (Settings.zoboHold) host.hold(lastTarget, lastTarget, 170);
                else host.tap(lastTarget);
                lastFire = now();
                sleepMs(250);
            } else {
                letGo();
                targeter.reset();
                note(lobby >= 0 ? "in lobby" : "arena not recognised", why);
                st.phase = lobby >= 0 ? "in lobby" : "waiting for the arena";
                // in the lobby: wait for Start Now. Elsewhere: give pop-ups/animations 20 s
                if (lobby >= 0) {
                    offSince = -1;
                    st.message = lobby == 0 ? "Trozobo selected - press Start Now"
                            : "Select Trozobo Arena (1x) - farming only runs there";
                } else if (offSince < 0) offSince = t;
                else if (t - offSince > 20) {
                    stop("Left the arena - paused");
                    resumable = true;
                }
                push(false);
                LockSupport.parkNanos(150_000_000L);
            }
        }
    }

    /** Android turns a gesture down now and then; only give up if it keeps happening. */
    private void onRefused() {
        if (!running) return;
        refused++;
        letGo();
        note("press refused", "(#" + refused + ", tap service " + (host.tapServiceOn() ? "on" : "OFF") + ")");
        if (!host.tapServiceOn()) stop("Tap service is OFF - enable it in Accessibility settings");
        else if (refused >= 15) stop("Android keeps refusing taps - turn the tap service off and on again");
        else sleepMs(120);
    }
}
