package com.nul.critterfisher;

import com.nul.critterfisher.Detect.Frame;

import java.util.concurrent.locks.LockSupport;

/**
 * Shaman hunter for Vienzobo Arena (200x). Loop:
 *   lobby (Vienzobo selected) -> Start Now -> scan the boss portrait for a few seconds ->
 *   no Shaman: leave with the bottom X and rejoin;
 *   Shaman: tap Lock On (auto-aims at the highest-value Zobo and fires) + Enrage, re-use them
 *   when they run out while the Shaman is still there, and leave once it is gone.
 * Never shoots manually - all shots come from Lock On. Refuses to run outside Vienzobo.
 */
public class ShamanHunterMode implements Mode {
    private final Bot.Host host;
    private volatile boolean running = false, alive = true;
    private final Bot.Status st = new Bot.Status();
    private int hunts = 0, hops = 0;
    /** The finder already stopped for a Shaman in this room: ▶ moves on instead of counting it again. */
    private boolean foundHere = false;
    private double lastStatus = 0;

    public ShamanHunterMode(Bot.Host host) { this.host = host; st.bait = "Shamans 0 · rooms 0"; }

    @Override public String name() { return "Shaman hunt"; }
    @Override public String counterLabel() { return "Shamans"; }
    @Override public boolean isRunning() { return running; }
    @Override public void kill() { alive = false; running = false; }
    @Override public Bot.Status status() { return st; }

    @Override public void setRunning(boolean r) {
        if (r && Settings.shamanHunts > 0 && hunts >= Settings.shamanHunts) { hunts = 0; hops = 0; }
        if (r && Settings.shamanMaxRooms > 0 && hops >= Settings.shamanMaxRooms) hops = 0;
        running = r;
    }

    static double now() { return System.nanoTime() / 1e9; }

    private void push(boolean force) {
        double t = now();
        if (!force && t - lastStatus < 0.1) return;
        lastStatus = t;
        st.running = running;
        st.catches = hunts;
        st.bait = String.format("Shamans %d%s · rooms %d%s", hunts,
                Settings.shamanHunts > 0 ? "/" + Settings.shamanHunts : "", hops,
                Settings.shamanMaxRooms > 0 ? "/" + Settings.shamanMaxRooms : "");
        host.onStatus(st);
    }

    private void phase(String p) { st.phase = p; push(false); }
    private void msg(String m) { st.message = m; push(true); }

    private void stop(String why) {
        running = false;
        st.phase = "paused";
        msg(why);
    }

    private void sleepMs(long ms) {
        long end = System.nanoTime() + ms * 1_000_000L;
        while (alive && running && System.nanoTime() < end) LockSupport.parkNanos(5_000_000L);
    }

    private boolean tap(float[] p) {
        if (host.coveredByOverlay(p[0], p[1])) {
            stop("The panel is covering a button - drag it away, then press ▶");
            return false;
        }
        for (int i = 0; i < 5 && running; i++) {
            if (host.tap(p)) return true;
            if (!host.tapServiceOn()) break;
            sleepMs(150);                      // Android turns a tap down now and then
        }
        if (running) stop(host.tapServiceOn() ? "Android keeps refusing taps - turn the tap service off and on again"
                : "Tap service is OFF - enable it in Accessibility settings");
        return false;
    }

    /** In an arena: by its buttons, or by the title while used power-ups are greyed out. */
    private static boolean inArena(Frame f) {
        return Detect.isZoboArena(f) || (Detect.zoboLobbyArena(f) < 0
                && Detect.titleSimilarity(Detect.titleMask(f), Detect.VIENZOBO_TITLE) >= 0.80f);
    }

    /** Vienzobo check: lobby selection must be Vienzobo, and the title must match if readable. */
    private String arenaProblem(Frame f) {
        if (ZoboFarmMode.lobbyArena < 0) return "Open the Zobo Shooter menu and select Vienzobo first.";
        if (ZoboFarmMode.lobbyArena != 7) return "Select Vienzobo Arena (200x) in the menu - the hunter only runs there.";
        boolean[] title = Detect.titleMask(f);
        if (Detect.titleReadable(title)
                && Detect.titleSimilarity(title, Detect.VIENZOBO_TITLE) < 0.75f) {
            return "This isn't Vienzobo Arena - stopped.";
        }
        return null;
    }

    @Override public void run() {
        double screenUnknownSince = -1;
        int problems = 0;
        while (alive) {
            if (!running) {
                st.phase = "paused";
                push(false);
                LockSupport.parkNanos(150_000_000L);
                continue;
            }
            Frame f = host.next(150);
            if (f == null) { LockSupport.parkNanos(50_000_000L); continue; }

            int lobby = Detect.zoboLobbyArena(f);
            if (lobby >= 0) {
                ZoboFarmMode.lobbyArena = lobby;
                screenUnknownSince = -1;
                foundHere = false;
                if (lobby != 7) { stop("Select Vienzobo Arena (200x) in the menu, then press ▶."); continue; }
                if (Settings.shamanHunts > 0 && hunts >= Settings.shamanHunts) {
                    stop("Done - " + hunts + " Shaman hunts"); continue;
                }
                if (Settings.shamanMaxRooms > 0 && hops >= Settings.shamanMaxRooms) {
                    stop("Checked " + hops + " rooms - room limit reached"); continue;
                }
                joinRoom();
                continue;
            }
            if (inArena(f)) {
                screenUnknownSince = -1;
                String problem = arenaProblem(f);
                if (problem != null) {
                    // an explosion over the title can spoil one look: only believe it if it lasts
                    if (++problems >= 6) { problems = 0; stop(problem); }
                    else LockSupport.parkNanos(200_000_000L);
                    continue;
                }
                problems = 0;
                if (foundHere) leaveRoom(false);
                else handleRoom();
                continue;
            }
            // transition, popup or something else
            phase("waiting");
            if (screenUnknownSince < 0) screenUnknownSince = now();
            else if (now() - screenUnknownSince > 12) stop("Unknown screen for 12 s - paused");
            LockSupport.parkNanos(100_000_000L);
        }
    }

    /** Time between presses of the same button when the game didn't react to the last one. */
    private static final double RETRY_SEC = 0.5;
    private double joinSec = 0;

    /** Presses Start Now until the menu goes away (it ignores taps while it slides in), then waits. */
    private void joinRoom() {
        phase("joining a room");
        double start = now(), lastTap = start - RETRY_SEC + 0.12;    // a moment for the menu to settle
        boolean pressed = false;
        while (alive && running && now() - start < 10) {
            Frame f = host.next(60);
            if (f == null) continue;
            int lobby = Detect.zoboLobbyArena(f);
            if (lobby >= 0 && lobby != 7) return;                    // selection moved: main loop decides
            if (lobby == 7) {
                if (now() - lastTap < RETRY_SEC) continue;
                if (!tap(Detect.P_ZOBO_START)) return;
                lastTap = now();
                pressed = true;
            } else if (inArena(f)) break;
        }
        if (pressed) hops++;
        joinSec = now() - start;
    }

    /** In an arena: scan for a Shaman; finder mode stops and alerts, auto-fight fights it. */
    private void handleRoom() {
        phase("scanning for Shaman");
        double scanStart = now();
        double scanEnd = scanStart + Settings.shamanScanMs / 1000.0;
        int hits = 0, checks = 0;
        boolean strong = false;
        float bestScore = 0, last = 0;
        // look for the full scan time AND at least 5 checks (slow phones get extra time), and a
        // little longer while something half matches: the pointer grows into view
        while (alive && running && (now() < scanEnd || checks < 5 || (last >= HALF_MATCH && now() < scanEnd + 1.5))
                && now() < scanEnd + 6) {
            Frame f = host.next(150);
            if (f == null) continue;
            float s = host.shamanScore(f);
            checks++;
            last = s;
            bestScore = Math.max(bestScore, s);
            if (s >= ShamanDetector.THRESHOLD) hits++;
            if (s >= ShamanDetector.STRONG) strong = true;
            phase(String.format("scanning %d (match %.2f)", checks, s));
            if (strong || hits >= 2) break;
        }
        if (!running) return;
        double scanSec = now() - scanStart;
        st.message = String.format("room %d: best Shaman match %.2f over %d checks", hops, bestScore, checks);
        Log.d("shaman", String.format(java.util.Locale.US, "room %d: join %.1fs, looked %.1fs (%d checks, %.0f ms each), best %.2f",
                hops, joinSec, scanSec, checks, scanSec * 1000 / Math.max(1, checks), bestScore));
        boolean found = strong || hits >= 2;
        if (!found && bestScore >= HALF_MATCH) host.saveFrame("near-miss");   // evidence for tuning
        if (found) {
            host.saveFrame("shaman-found");
            if (!Settings.shamanAutoFight) {
                hunts++;
                foundHere = true;
                stop("Shaman found! It's your turn - use Lock On + Enrage. Press ▶ to keep searching after.");
                return;                        // stay in the room
            }
            fight();
        }
        leaveRoom(!found);
    }

    private static final float RING_MIN = 0.36f, RING_SURE = 0.50f;

    private void fight() {
        msg("Shaman found! Using Lock On + Enrage");
        double start = now(), lastUse = -100, goneSince = -1;
        // The crosshair covers the Shaman's face. While it stays on the same moving target the Shaman
        // is alive; when that dies it vanishes, then jumps to another one.
        double ringSeen = -1, shamanSeen = start;
        float ringX = 0, ringY = 0;
        boolean jumped = false;
        int followed = 0;                 // frames in a row on the same moving target
        while (alive && running) {
            double t = now();
            if (t - lastUse > Settings.shamanReuseSec) {          // (re)activate power-ups
                if (!tap(Detect.P_LOCK_ON)) return;
                sleepMs(350);
                if (!tap(Detect.P_ENRAGE)) return;
                lastUse = now();
            }
            phase(String.format("fighting Shaman (%.0fs)", t - start));
            Frame f = host.next(150);
            if (f != null) {
                if (Detect.zoboLobbyArena(f) >= 0) return;          // we got kicked to the lobby
                boolean face = host.shamanScore(f) >= ShamanDetector.THRESHOLD;
                float[] ring = host.lockOnCrosshair(f);
                boolean onTarget = false;
                if (ring != null && ring[0] >= RING_MIN) {
                    double moved = Math.hypot(ring[1] - ringX, ring[2] - ringY);
                    // a Zobo walks ~50 px/s; the crosshair moving faster has changed target
                    double walk = 45 * (t - ringSeen);
                    boolean follows = !jumped && ringSeen >= 0 && t - ringSeen < 1.5 && moved < 35 + walk;
                    // on to another Zobo - but only if it was really being followed, not one false match
                    boolean hop = followed >= 2 && ring[0] >= RING_SURE && moved > 60 + walk;
                    if (follows || face || (t - shamanSeen < 2.2 && !hop && !jumped)) {
                        followed = follows ? followed + 1 : 0;
                        onTarget = true;
                        jumped = false;
                        ringSeen = t; ringX = ring[1]; ringY = ring[2];
                    } else if (hop) jumped = true;
                }
                if (face) {
                    shamanSeen = t;
                    goneSince = -1;
                    jumped = false;
                } else if (onTarget) goneSince = -1;
                else if (goneSince < 0) goneSince = t;
                else if (t - goneSince > (jumped ? 1.5 : ringSeen > shamanSeen ? 2.5 : 4)) {           // Shaman gone: killed or left
                    hunts++;
                    msg("Shaman down (or gone) after " + (int) (t - start) + "s - next room");
                    sleepMs(300);      // no longer: Lock On keeps spending 200 coins a shot
                    return;
                }
            }
            if (t - start > Settings.shamanMaxFightSec) {
                msg("Fight time limit reached - moving on");
                return;
            }
            LockSupport.parkNanos(80_000_000L);
        }
    }

    /** Above anything that isn't a Shaman, but not enough to call it one. */
    private static final float HALF_MATCH = 0.56f;

    /**
     * Presses the X until the room is gone, and returns as soon as the menu shows. With lastLook,
     * the picture it is about to leave on is checked first: a Shaman walking in right at the end
     * of the scan means staying (the main loop then scans this room again).
     */
    private void leaveRoom(boolean lastLook) {
        if (!running) return;
        phase("leaving room");
        double start = now(), lastTap = -1, seen = -1;
        while (alive && running && now() - start < 10) {
            Frame f = host.next(60);
            if (f == null) continue;
            if (Detect.zoboLobbyArena(f) >= 0) return;
            // The X sits where the menu's Start Now is: only press it while the room is on screen
            if (inArena(f)) {
                seen = now();
                if (lastTap >= 0 && now() - lastTap < RETRY_SEC + 0.2) continue;
                if (lastLook && lastTap < 0) {
                    if (host.shamanScore(f) >= ShamanDetector.THRESHOLD) return;
                    // that took a few tenths of a second: a quick look at the edges right before the tap
                    Frame g = host.next(60);
                    if (g != null && inArena(g) && host.shamanEdgeScore(g) >= ShamanDetector.THRESHOLD) return;
                }
                if (!tap(Detect.P_ZOBO_EXIT)) return;
                lastTap = now();
            } else if (seen >= 0 && now() - seen > 3) return;        // some other screen: main loop decides
        }
    }
}
