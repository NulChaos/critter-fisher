package com.nul.critterfisher;

import android.content.Context;
import android.content.SharedPreferences;

/** Live-tunable settings, shared between the overlay UI and the bot thread. */
public class Settings {
    public static volatile int tapLatencyMs = 50;   // tap -> game reaction
    public static volatile int aimInsetPct = 22;    // % of zone kept clear on each side
    public static volatile boolean autoLatency = true;   // learn tap timing from where the marker stops
    public static volatile boolean useBait = true;
    public static volatile int baitRecheckSec = 90;
    public static volatile boolean showMarkers = true;
    public static volatile int reelTapMs = 100;
    public static volatile int pinballLaunches = 100;     // 0 = no limit
    public static volatile int pinballIntervalMs = 1200;
    public static volatile int pinballPopupWaitSec = 8;
    public static volatile int mode = 0;
    public static volatile int stopAfterMin = 0;          // 0 = never
    public static volatile int stopAfterCatches = 0;      // fishing, 0 = never
    public static volatile boolean alertOnPause = true;
    public static volatile boolean tapJitter = true;
    public static volatile boolean minimized = false;
    public static volatile boolean autoSwitch = true;
    public static volatile int zoboShots = 1000;          // 0 = no limit
    public static volatile int zoboIntervalMs = 500;      // tap mode
    public static volatile int zoboAimMs = 250;           // hold mode: length of one press
    public static volatile boolean zoboAutoStart = true, zoboHold = true, showLog = false;
    public static volatile int shamanHunts = 3;           // 0 = no limit
    public static volatile int shamanMaxRooms = 150;      // 0 = no limit
    public static volatile int shamanScanMs = 4000;        // most Shamans show up 2.5-3.5 s after joining
    public static volatile int shamanReuseSec = 21;
    public static volatile int shamanMaxFightSec = 60;
    /** Off = finder only: stop and alert when a Shaman is found, you fight it. */
    public static volatile boolean shamanAutoFight = false;
    public static volatile boolean autoStart = false;
    /** Experimental: Android 14+ "share a single app". Off by default - froze a Samsung phone. */
    public static volatile boolean shareSingleApp = false;
    public static volatile int thStage = 1, thSet = -1;     // Treasure Hunt; set -1 = work it out
    public static volatile boolean thAutoStage = true;
    public static volatile int calcCurrency = 2, calcTarget = 100;                  // 0 fishing, 1 pinball

    public static void load(Context c) {
        SharedPreferences p = c.getSharedPreferences("cf", Context.MODE_PRIVATE);
        tapLatencyMs = p.getInt("lat", tapLatencyMs);
        aimInsetPct = p.getInt("inset", aimInsetPct);
        autoLatency = p.getBoolean("autoLat", autoLatency);
        useBait = p.getBoolean("bait", useBait);
        baitRecheckSec = p.getInt("recheck", baitRecheckSec);
        showMarkers = p.getBoolean("markers", showMarkers);
        reelTapMs = p.getInt("reel", reelTapMs);
        pinballLaunches = p.getInt("pbN", pinballLaunches);
        pinballIntervalMs = p.getInt("pbMs", pinballIntervalMs);
        pinballPopupWaitSec = p.getInt("pbWait", pinballPopupWaitSec);
        mode = p.getInt("mode", mode);
        stopAfterMin = p.getInt("stopMin", stopAfterMin);
        stopAfterCatches = p.getInt("stopN", stopAfterCatches);
        alertOnPause = p.getBoolean("alert", alertOnPause);
        tapJitter = p.getBoolean("jitter", tapJitter);
        minimized = p.getBoolean("mini", minimized);
        autoSwitch = p.getBoolean("autoSw", autoSwitch);
        zoboShots = p.getInt("zN", zoboShots);
        zoboIntervalMs = p.getInt("zMs", zoboIntervalMs);
        zoboAimMs = p.getInt("zAim", zoboAimMs);
        zoboAutoStart = p.getBoolean("zAuto", zoboAutoStart);
        zoboHold = p.getBoolean("zHold", zoboHold);
        showLog = p.getBoolean("showLog", showLog);
        shamanHunts = p.getInt("shN", shamanHunts);
        shamanMaxRooms = p.getInt("shRooms", shamanMaxRooms);
        shamanScanMs = p.getInt("shScan3", shamanScanMs);
        shamanReuseSec = p.getInt("shReuse", shamanReuseSec);
        shamanMaxFightSec = p.getInt("shFight", shamanMaxFightSec);
        shamanAutoFight = p.getBoolean("shAuto", shamanAutoFight);
        autoStart = p.getBoolean("autoSt", autoStart);
        shareSingleApp = p.getBoolean("single", shareSingleApp);
        calcCurrency = p.getInt("calcCur", calcCurrency);
        calcTarget = p.getInt("calcN", calcTarget);
        thStage = p.getInt("thStage", thStage);
        thSet = p.getInt("thSet", thSet);
        thAutoStage = p.getBoolean("thAuto", thAutoStage);
    }

    public static void save(Context c) {
        c.getSharedPreferences("cf", Context.MODE_PRIVATE).edit()
                .putInt("lat", tapLatencyMs).putInt("inset", aimInsetPct).putBoolean("autoLat", autoLatency)
                .putBoolean("bait", useBait).putInt("recheck", baitRecheckSec)
                .putBoolean("markers", showMarkers).putInt("reel", reelTapMs)
                .putInt("pbN", pinballLaunches).putInt("pbMs", pinballIntervalMs)
                .putInt("pbWait", pinballPopupWaitSec).putInt("mode", mode)
                .putInt("stopMin", stopAfterMin).putInt("stopN", stopAfterCatches)
                .putBoolean("alert", alertOnPause).putBoolean("jitter", tapJitter)
                .putBoolean("mini", minimized).putBoolean("autoSw", autoSwitch)
                .putBoolean("autoSt", autoStart).putBoolean("single", shareSingleApp).putInt("zN", zoboShots)
                .putInt("zMs", zoboIntervalMs).putInt("zAim", zoboAimMs).putBoolean("zAuto", zoboAutoStart).putBoolean("zHold", zoboHold).putBoolean("showLog", showLog).putInt("shN", shamanHunts)
                .putInt("shRooms", shamanMaxRooms).putInt("shScan3", shamanScanMs)
                .putInt("shReuse", shamanReuseSec).putInt("shFight", shamanMaxFightSec)
                .putBoolean("shAuto", shamanAutoFight).putInt("calcCur", calcCurrency)
                .putInt("calcN", calcTarget).putInt("thStage", thStage).putInt("thSet", thSet)
                .putBoolean("thAuto", thAutoStage).apply();
    }
}
