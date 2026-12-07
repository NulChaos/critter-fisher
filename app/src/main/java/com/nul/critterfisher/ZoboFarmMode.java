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

    @Override public void run() {
        while (alive) {
            if (!running) {
                note("paused", "");
                st.phase = "paused";
                push(false);
                LockSupport.parkNanos(150_000_000L);
                continue;
            }
            Frame f = host.next(100);
            if (f == null) { note("no frame", "(screen capture not delivering)"); LockSupport.parkNanos(50_000_000L); continue; }

            int lobby = Detect.zoboLobbyArena(f);
            if (lobby >= 0) lobbyArena = lobby;

            boolean[] title = Detect.titleMask(f);
            boolean titleVisible = Detect.titleReadable(title);
            float sim = titleVisible ? Detect.titleSimilarity(title, Detect.TROZOBO_TITLE) : 1f;
            float[] btn = Detect.zoboButtonScores(f);
            boolean buttons = Detect.isZoboArena(f);
            String why = String.format(java.util.Locale.US, "[flame %.2f ring %.2f title %s %.2f lobby %d/%d]",
                    btn[0], btn[1], titleVisible ? "seen" : "hidden", sim, lobby, lobbyArena);
            // In the arena if the Enrage/Lock On buttons are there OR the Trozobo title is
            // (Zobos, stars and pop-ups walking over the buttons used to read as "left")
            if (lobby < 0 && (buttons || (titleVisible && sim >= 0.85f))) {
                offSince = -1;
                arenaSeen = now();
                // Lobby not seen (app started inside the arena): a clearly readable Trozobo
                // title is enough on its own. Vienzobo's title scores ~0.5 against it.
                boolean titleSure = titleVisible && sim >= 0.85f;
                if (lobbyArena < 0 && !titleSure) {
                    letGo();
                    note("can't confirm Trozobo", why);
                    st.phase = "can't confirm Trozobo";
                    st.message = "Move the panel off the arena title (top of the screen), or re-enter from the Zobo menu.";
                    push(false);
                    LockSupport.parkNanos(300_000_000L);
                    continue;
                }
                if ((lobbyArena >= 0 && lobbyArena != 0 && !titleSure) || sim < 0.75f) {
                    note("not Trozobo - stopped", why);
                    stop("Not Trozobo Arena - power-up farming only runs in the 1x room.");
                    continue;
                }
                int target = Settings.zoboShots;
                if (target > 0 && shots >= target && !Settings.zoboHold) {
                    note("shot limit", "");
                    stop("Done - " + shots + " shots fired");
                    continue;
                }
                float[] t = Detect.zoboTarget(f, host::coveredByOverlay);
                String tgt = String.format(java.util.Locale.US, "[darkest spot %.2f, needs 0.15]", Detect.lastTargetDark);
                if (t == null) {
                    letGo();
                    note("no Zobo found", tgt + " " + why);
                    st.phase = "waiting for Zobos";
                    push(false);
                    LockSupport.parkNanos(150_000_000L);
                    continue;
                }
                if (Settings.zoboHold) {
                    // hold to fire: keep the finger down and slide it onto the darkest Zobo
                    long seg = Math.max(250, Settings.zoboIntervalMs);
                    if (!host.hold(t, Math.max(60, seg - 80))) {   // segment ends before the next: finger stays down, nothing overlaps
                        note("hold rejected", "(tap service off or gesture refused)");
                        stop("Tap service is OFF - enable it in Accessibility settings");
                        continue;
                    }
                    if (holdSince < 0) holdSince = now();
                    fired(t, "firing (hold)", tgt);
                    double secs = heldSec + now() - holdSince;
                    st.phase = titleVisible ? "firing (holding)" : "firing (holding, title hidden by panel)";
                    st.bait = String.format(java.util.Locale.US, "held %.0fs (1 coin per shot)", secs);
                    push(false);
                    sleepMs(seg);
                    continue;
                }
                if (!host.tap(t)) { note("tap rejected", ""); stop("Tap service is OFF - enable it in Accessibility settings"); continue; }
                shots++;
                fired(t, "firing (taps)", tgt);
                st.phase = titleVisible ? "farming" : "farming (title hidden by panel)";
                st.bait = target > 0 ? String.format("shots %d / %d (1 coin each)", shots, target)
                        : "shots " + shots + " (no limit)";
                push(false);
                sleepMs((long) (Settings.zoboIntervalMs * (0.85 + 0.3 * rnd.nextDouble())));
            } else if (lobby < 0 && lastTarget != null && arenaSeen > 0 && now() - arenaSeen < 3
                    && Detect.screenOf(f) == Detect.Screen.OTHER) {
                // arena briefly unrecognisable (effects over the buttons): keep firing where we were
                note("arena unclear - grace", why);
                if (Settings.zoboHold) host.hold(lastTarget, 170);
                else host.tap(lastTarget);
                lastFire = now();
                sleepMs(250);
            } else {
                letGo();
                note(lobby >= 0 ? "in lobby" : "arena not recognised", why);
                st.phase = lobby >= 0 ? "in lobby" : "waiting for the arena";
                // in the lobby: wait for Start Now. Elsewhere: give pop-ups/animations 20 s
                if (lobby >= 0) {
                    offSince = -1;
                    st.message = lobby == 0 ? "Trozobo selected - press Start Now"
                            : "Select Trozobo Arena (1x) - farming only runs there";
                } else if (offSince < 0) offSince = now();
                else if (now() - offSince > 20) stop("Left the arena - paused");
                push(false);
                LockSupport.parkNanos(150_000_000L);
            }
        }
    }
}
