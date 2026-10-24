package com.nul.critterfisher;

import com.nul.critterfisher.Detect.Frame;

import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

/**
 * Treasure Hunt advisor. Never taps: it reads the board, works out where the remaining
 * treasures can be, and the overlay shows the odds on every tile plus the best one to dig.
 */
public class TreasureHuntMode implements Mode {
    private final Bot.Host host;
    private volatile boolean running = false, alive = true;
    private final Bot.Status st = new Bot.Status();
    private int reads = 0;

    /** Newest reading + advice, for the board overlay. */
    public volatile TreasureVision.Board board;
    public volatile TreasureAnalysis analysis;
    public volatile long analysedAtMs = 0;
    /** Set from the panel when stage/set is changed by hand. */
    public volatile boolean dirty = true;

    private String lastSig = "", pendingSig = "";
    private boolean sawProgress = false;

    public TreasureHuntMode(Bot.Host host) { this.host = host; st.bait = "open a Treasure Hunt board"; }

    @Override public String name() { return "Treasure"; }
    @Override public String counterLabel() { return "reads"; }
    @Override public boolean isRunning() { return running; }
    @Override public void setRunning(boolean r) { running = r; dirty = true; }
    @Override public void kill() { alive = false; running = false; }
    @Override public Bot.Status status() { return st; }
    @Override public boolean needsTaps() { return false; }

    @Override public void run() {
        while (alive) {
            if (!running) {
                st.running = false;
                st.phase = "paused";
                host.onStatus(st);
                LockSupport.parkNanos(300_000_000L);
                continue;
            }
            st.running = true;
            Frame f = host.next(200);
            if (f == null || !Detect.isTreasureBoard(f)) {
                st.phase = "not on the board";
                board = null;
                host.onStatus(st);
                LockSupport.parkNanos(500_000_000L);
                continue;
            }
            TreasureVision.Board b = TreasureVision.read(f, TreasurePresets.SIZE[Settings.thStage - 1]);
            String sig = b.signature();
            // only act on a reading seen twice in a row (dig animations, popups)
            if (!sig.equals(pendingSig)) {
                pendingSig = sig;
                LockSupport.parkNanos(250_000_000L);
                continue;
            }
            if (sig.equals(lastSig) && !dirty) {
                LockSupport.parkNanos(400_000_000L);
                continue;
            }
            lastSig = sig;
            dirty = false;
            autoStage(b);
            st.phase = "thinking";
            host.onStatus(st);
            TreasureAnalysis a = TreasureAnalysis.run(b, Settings.thStage, Settings.thSet, 700);
            reads++;
            board = b;
            analysis = a;
            analysedAtMs = System.currentTimeMillis();
            st.catches = reads;
            st.phase = "on the board";
            st.bait = String.format(Locale.US, "Stage %d%s · %dx%d · %s", Settings.thStage,
                    Settings.thAutoStage ? " (auto)" : "", b.n, b.n,
                    Settings.thSet >= 0 ? "Set " + TreasureAnalysis.setLabel(Settings.thSet) + " (fixed)" : a.setText());
            StringBuilder m = new StringBuilder(a.adviceText()).append('\n').append(a.itemsText());
            if (a.holesUnexplained) m.append("\n⚠ Holes don't match this stage's treasures - check the stage");
            if (a.edgesIgnored) m.append("\n(couldn't read a piece's direction - odds use position only)");
            if (!b.calibrated) m.append("\n(grid not found - using the default position)");
            st.message = m.toString();
            host.onStatus(st);
        }
    }

    /** Follows the stage: board size changes and a fresh board after a dug one = next stage. */
    private void autoStage(TreasureVision.Board b) {
        boolean fresh = true;
        for (int c : b.cells) if (c != TreasureSolver.TILE) { fresh = false; break; }
        if (Settings.thAutoStage) {
            int stage = Settings.thStage;
            if (b.calibrated && TreasurePresets.SIZE[stage - 1] != b.n) {
                for (int s = 1; s <= 24; s++) {
                    if (TreasurePresets.SIZE[s - 1] == b.n && (s > stage || b.n < TreasurePresets.SIZE[stage - 1])) {
                        stage = s;
                        break;
                    }
                }
            } else if (fresh && sawProgress && stage < 24) {
                stage++;
            }
            if (stage != Settings.thStage) {
                Settings.thStage = stage;
                Settings.thSet = -1;
            }
        }
        if (fresh) sawProgress = false;
        else sawProgress = true;
    }
}
