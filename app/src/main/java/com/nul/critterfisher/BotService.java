package com.nul.critterfisher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.provider.MediaStore;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import java.nio.ByteBuffer;
import java.util.Random;

/** Foreground service: screen capture + floating control panel + bot thread. */
public class BotService extends Service implements Bot.Host {
    public static final String ACTION_STOP = "stop";
    public static volatile boolean active = false;

    private WindowManager wm;
    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private HandlerThread capThread;
    private Bot bot;
    private Thread botThread;
    private final Handler main = new Handler(Looper.getMainLooper());

    private int realW, realH;
    private final Detect.Frame frame = new Detect.Frame();
    private boolean haveFrame = false;
    private volatile long lastNewFrameNs = 0;

    // overlay views
    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView statusTv, playBtn, modeBtn;
    private PinballBot pinball;
    private Mode[] modes;
    private volatile Mode current;
    private LinearLayout fishSettings, pinballSettings, goldrushSettings, zoboSettings, shamanSettings, treasureSettings;

    private static final String[] MODE_ICONS = {"🎣", "🎱", "🏝", "🧟", "🎯", "💎"};
    private TreasureHuntMode treasure;
    private BoardView boardView;
    private ShamanHunterMode shaman;
    private GoldrushMode goldrush;
    private ZoboFarmMode zobo;

    // ------------------------------------------------- automatic mode switching
    private volatile Detect.Screen lastScreen = Detect.Screen.OTHER;
    private volatile long lastDetectNs = 0;
    private Detect.Screen candidate = Detect.Screen.OTHER, manualOverrideScreen = null;
    private long candidateSince = 0;

    /**
     * Which modes are switched on: fishing, pinball, goldrush, zobo farm, shaman hunt, treasure.
     * Disabled modes stay in the code - flip a flag to bring one back.
     */
    static final boolean[] MODE_ENABLED = {true, false, false, true, true, true};

    private static int modeFor(Detect.Screen s) {
        int m = modeForRaw(s);
        return m >= 0 && MODE_ENABLED[m] ? m : -1;
    }

    private static int modeForRaw(Detect.Screen s) {
        switch (s) {
            case FISHING: return 0;
            case PINBALL: return 1;
            case GOLDRUSH: return 2;
            case ZOBO: return ZoboFarmMode.lobbyArena == 7 ? 4 : 3;   // Vienzobo -> hunter
            case TREASURE: return 5;
            default: return -1;
        }
    }

    private int currentIndex() {
        for (int k = 0; k < modes.length; k++) if (modes[k] == current) return k;
        return 0;
    }

    /** Runs on the main thread twice a second. */
    private final Runnable autoSwitchCheck = new Runnable() {
        @Override public void run() {
            main.postDelayed(this, 500);
            if (!Settings.autoSwitch || modes == null) return;
            Detect.Screen s = lastScreen;
            long now = System.currentTimeMillis();
            // the open settings cover most of the game, so it can look like another screen
            if (settingsBox != null && settingsBox.getVisibility() == View.VISIBLE) {
                candidateSince = now;
                return;
            }
            if (s != candidate) { candidate = s; candidateSince = now; return; }
            if (now - candidateSince < 1000) return;           // must be stable for 1 s
            if (manualOverrideScreen != null) {
                if (s == manualOverrideScreen) return;          // user picked a mode here
                manualOverrideScreen = null;
            }
            // a pop-up over the contest can look like another screen for a moment
            if (current == bot && bot.isRunning() && bot.status().state != Detect.State.UNKNOWN
                    && s != Detect.Screen.FISHING) return;
            int want = modeFor(s);
            if (want == 3 && current == zobo && !zobo.isRunning() && zobo.resumable && Settings.zoboAutoStart
                    && TapService.instance != null) {
                startSession();                                // back in the Zobo Shooter: carry on
                zobo.setRunning(true);
                shown.running = true;
                shown.message = "Back in the Zobo Shooter - farming again";
                refreshUi();
                return;
            }
            if (want < 0 || want == currentIndex()) return;
            boolean wasRunning = current.isRunning();
            selectMode(want);
            boolean farm = want == 3 && Settings.zoboAutoStart;   // the farm itself refuses outside Trozobo
            if (!modes[want].needsTaps() || farm || (Settings.autoStart && wasRunning)) {
                startSession();
                current.setRunning(true);
                shown.running = true;
            }
            shown.message = "Auto-switched to " + current.name();
            refreshUi();
        }
    };

    /** When no mode is reading the screen, this keeps screen detection going. */
    private void startWatcher() {
        Thread w = new Thread(() -> {
            while (active) {
                Mode m = current;
                if (m == null || !m.isRunning()) next(100);
                try { Thread.sleep(400); } catch (InterruptedException e) { return; }
            }
        }, "screen-watch");
        w.setDaemon(true);
        w.start();
    }

    private void selectMode(int i) {
        if (modes == null) return;
        i = Math.max(0, Math.min(modes.length - 1, i));
        if (!MODE_ENABLED[i]) i = 0;                      // disabled modes fall back to fishing
        userStopped = true;
        if (current != null) current.setRunning(false);
        current = modes[i];
        Settings.mode = i;
        Settings.save(this);
        shown.running = false;
        shown.phase = "paused";
        shown.bait = current.status().bait;
        shown.catches = current.status().catches;
        shown.zoneL = -1;
        shown.marker = -1;
        shown.message = i == 0 ? "Fishing: open the Fishing Contest, then press ▶"
                : i == 1 ? "Pinball: open the Goldrush tab, then press ▶"
                : i == 2 ? "Goldrush advisor: open the Island Goldrush map"
                : i == 3 ? "Zobo farm: pick Trozobo (1x) in the menu, Start Now, then press ▶"
                : i == 4 ? "Shaman hunt: select Vienzobo (200x) in the Zobo menu, then press ▶"
                : "Treasure Hunt: open the dig board - odds appear on the tiles";
        if (modeBtn != null) {
            modeBtn.setText(MODE_ICONS[i]);
            miniBar.setVisibility(i == 0 && !Settings.minimized ? View.VISIBLE : View.GONE);
            fishSettings.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            pinballSettings.setVisibility(i == 1 ? View.VISIBLE : View.GONE);
            goldrushSettings.setVisibility(i == 2 ? View.VISIBLE : View.GONE);
            zoboSettings.setVisibility(i == 3 ? View.VISIBLE : View.GONE);
            shamanSettings.setVisibility(i == 4 ? View.VISIBLE : View.GONE);
            treasureSettings.setVisibility(i == 5 ? View.VISIBLE : View.GONE);
        }
        refreshUi();
    }
    private BarView miniBar, strip;
    private LinearLayout settingsBox;
    private final Bot.Status shown = new Bot.Status();
    private String pendingApk;
    private int pendingBuild, myBuild;
    private final Runnable updateCheck = new Runnable() {
        @Override public void run() {
            Updater.check((latest, url, err) -> {
                if (err == null && latest > Updater.currentBuild(BotService.this)) {
                    pendingApk = url;
                    pendingBuild = latest;
                    maybeInstallUpdate();
                }
            });
            main.postDelayed(this, 20 * 60 * 1000L);
        }
    };

    /** Installs a waiting update, but never while the bot is running. */
    private void maybeInstallUpdate() {
        if (pendingApk == null) return;
        if (current != null && current.isRunning()) {
            shown.message = "Build " + pendingBuild + " ready - installs when you pause";
            refreshUi();
            return;
        }
        if (!getPackageManager().canRequestPackageInstalls()) {
            shown.message = "Update available - open the app to allow updates";
            refreshUi();
            return;
        }
        String url = pendingApk;
        pendingApk = null;
        Updater.install(this, url, msg -> { shown.message = msg; refreshUi(); });
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (projection != null || intent == null) return START_NOT_STICKY;

        startInForeground();
        Settings.load(this);
        myBuild = Updater.currentBuild(this);

        int code = intent.getIntExtra("code", 0);
        Intent data = intent.getParcelableExtra("data");
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(code, data);
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }

        capThread = new HandlerThread("capture");
        capThread.start();
        Handler capHandler = new Handler(capThread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(BotService.this::stopSelf); }
        }, capHandler);

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        realW = dm.widthPixels;
        realH = dm.heightPixels;
        int capW = realW / 2, capH = realH / 2;     // half resolution is plenty and faster
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3);
        vd = projection.createVirtualDisplay("critterfisher", capW, capH, dm.densityDpi / 2,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, capHandler);

        buildOverlay();
        active = true;
        bot = new Bot(this);
        botThread = guarded(bot, "bot");
        // normal priority: a max-priority thread can starve the system UI on some phones
        botThread.start();
        pinball = new PinballBot(this);
        guarded(pinball, "pinball").start();
        goldrush = new GoldrushMode(this);
        guarded(goldrush, "goldrush").start();
        zobo = new ZoboFarmMode(this);
        guarded(zobo, "zobo").start();
        shaman = new ShamanHunterMode(this);
        guarded(shaman, "shaman").start();
        treasure = new TreasureHuntMode(this);
        guarded(treasure, "treasure").start();
        modes = new Mode[]{bot, pinball, goldrush, zobo, shaman, treasure};
        selectMode(Settings.mode);
        applyMinimized();
        refreshUi();
        main.postDelayed(updateCheck, 3000);
        main.postDelayed(limitCheck, 2000);
        main.postDelayed(autoSwitchCheck, 1500);
        startWatcher();
        return START_NOT_STICKY;
    }

    /** A bug in one mode pauses that mode and lands in the log, instead of taking the app down. */
    private Thread guarded(Mode m, String name) {
        return new Thread(() -> {
            while (active) {
                try {
                    m.run();
                    return;                                // killed normally
                } catch (Throwable e) {
                    if (!active) return;
                    Log.d(name, "CRASH " + android.util.Log.getStackTraceString(e));
                    m.setRunning(false);
                    main.post(() -> {
                        shown.message = m.name() + " hit an error and paused - please save the log";
                        refreshUi();
                    });
                }
            }
        }, name);
    }

    private void startInForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("cf", "Critter Fisher",
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, BotService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 2,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "cf")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle("Critter Fisher is running")
                .setContentText("Use the floating panel to start/pause")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    @Override public void onDestroy() {
        active = false;
        main.removeCallbacks(updateCheck);
        main.removeCallbacks(limitCheck);
        main.removeCallbacks(autoSwitchCheck);
        if (modes != null) for (Mode m : modes) m.kill();
        try { if (panel != null) wm.removeView(panel); } catch (Exception ignored) { }
        try { if (strip != null) wm.removeView(strip); } catch (Exception ignored) { }
        try { if (boardView != null) wm.removeView(boardView); } catch (Exception ignored) { }
        if (vd != null) vd.release();
        if (projection != null) projection.stop();
        synchronized (this) { if (reader != null) reader.close(); }   // not while a frame is being copied
        if (capThread != null) capThread.quitSafely();
        Settings.save(this);
        super.onDestroy();
    }

    // ------------------------------------------------------------ Bot.Host
    @Override public synchronized Detect.Frame next(long timeoutMs) {
        long end = System.nanoTime() + timeoutMs * 1_000_000L;
        do {
            Image img = null;
            try { img = reader.acquireLatestImage(); } catch (Exception ignored) { }
            if (img != null) {
                try {
                    Image.Plane p = img.getPlanes()[0];
                    ByteBuffer buf = p.getBuffer();
                    int need = p.getRowStride() * img.getHeight();
                    if (frame.data == null || frame.data.length != need) frame.data = new byte[need];
                    buf.rewind();
                    buf.get(frame.data, 0, Math.min(buf.remaining(), need));
                    frame.w = img.getWidth();
                    frame.h = img.getHeight();
                    frame.stride = p.getRowStride();
                    frame.timeNs = img.getTimestamp();
                    haveFrame = true;
                    lastNewFrameNs = System.nanoTime();
                    long nowNs = System.nanoTime();
                    boolean inMinigame = current == bot && bot.isRunning()
                            && bot.status().state == Detect.State.MINIGAME;
                    if (!inMinigame && nowNs - lastDetectNs > 400_000_000L) {
                        lastDetectNs = nowNs;
                        lastScreen = Detect.screenOf(frame);
                        int lobby = Detect.zoboLobbyArena(frame);
                        if (lobby >= 0) ZoboFarmMode.lobbyArena = lobby;
                    }
                } finally {
                    img.close();
                }
                return frame;
            }
            try { Thread.sleep(2); } catch (InterruptedException e) { break; }
        } while (System.nanoTime() < end);
        // Only hand out the cached frame while it's fresh. With single-app sharing the
        // capture stops when the game is in the background, and acting on a stale frame
        // would tap whatever app is on screen.
        if (!haveFrame || System.nanoTime() - lastNewFrameNs > 2_500_000_000L) return null;
        return frame;
    }

    private final Random rnd = new Random();

    private long lastTapNs = 0;

    @Override public boolean coveredByOverlay(float rx, float ry) {
        View pv = panel;
        WindowManager.LayoutParams lp = panelLp;
        if (pv == null || lp == null || pv.getWidth() == 0) return false;
        float x = rx / Detect.REF_W * realW, y = ry / Detect.REF_H * realH;
        int m = dp(10);
        return x >= lp.x - m && x <= lp.x + pv.getWidth() + m && y >= lp.y - m && y <= lp.y + pv.getHeight() + m;
    }

    // A tap sent while a real finger is down can be left pressed for good (seen on Android 15 / MuMu:
    // the finger was dragging the panel), and Android then rejects every later tap.
    private volatile boolean panelFinger = false;
    private volatile long panelLiftNs = System.nanoTime() - 1_000_000_000L;

    @Override public boolean panelTouched() {
        return panelFinger || System.nanoTime() - panelLiftNs < 250_000_000L;
    }

    @Override public boolean hold(float[] a, float[] b, long ms) {
        if (panelTouched()) return true;
        if (coveredByOverlay(a[0], a[1])) return true;        // would press our own panel
        if (coveredByOverlay(b[0], b[1])) b = a;
        float kx = realW / Detect.REF_W, ky = realH / Detect.REF_H;
        return TapService.hold(a[0] * kx, a[1] * ky, b[0] * kx, b[1] * ky, ms);
    }

    @Override public void unstick(float[] a, float[] b) {
        if (panelTouched() || coveredByOverlay(a[0], a[1]) || coveredByOverlay(b[0], b[1])) return;
        float kx = realW / Detect.REF_W, ky = realH / Detect.REF_H;
        TapService.unstick(a[0] * kx, a[1] * ky, b[0] * kx, b[1] * ky);
    }

    @Override public boolean holdBusy() { return TapService.isBusy(); }
    @Override public boolean tapServiceOn() { return TapService.instance != null; }

    @Override public void release() { TapService.release(); }

    @Override public synchronized boolean tap(float[] p) {
        // A tap under our own panel lands on the panel, not the game: never send it.
        if (coveredByOverlay(p[0], p[1])) return true;
        // Hard safety limit: never send gestures faster than one per 60 ms, whatever a mode does.
        long now = System.nanoTime();
        long wait = 60_000_000L - (now - lastTapNs);
        if (wait > 0) {
            try { Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L)); }
            catch (InterruptedException e) { return false; }
        }
        if (panelTouched()) return true;        // checked last, right before the tap goes out
        lastTapNs = System.nanoTime();
        float x = p[0], y = p[1];
        if (Settings.tapJitter) {               // small random offset so taps aren't pixel-identical
            x += (rnd.nextFloat() - 0.5f) * 14;
            y += (rnd.nextFloat() - 0.5f) * 14;
        }
        return TapService.tap(x / Detect.REF_W * realW, y / Detect.REF_H * realH);
    }

    // ---------------------------------------------------- Shaman detection (OpenCV)
    private volatile ShamanDetector shamanDetector;
    private volatile boolean detectorTried = false;

    @Override public float shamanScore(Detect.Frame f) {
        if (!detectorTried) {
            detectorTried = true;
            shamanDetector = ShamanDetector.create(this);
            if (shamanDetector == null) {
                main.post(() -> { shown.message = "OpenCV failed to load - using the portrait check only"; refreshUi(); });
            }
        }
        ShamanDetector d = shamanDetector;
        if (d == null) return Detect.bossPortrait(f) == 2 ? 1f : 0f;
        return d.score(f);
    }

    @Override public float[] lockOnCrosshair(Detect.Frame f) {
        ShamanDetector d = shamanDetector;
        return d == null ? null : d.crosshair(f);
    }

    @Override public float shamanEdgeScore(Detect.Frame f) {
        ShamanDetector d = shamanDetector;
        return d == null ? shamanScore(f) : d.edgeScore(f);
    }

    // ---------------------------------------------------- frame saving (debug)
    private int savedFrames = 0;

    /** Saves the newest captured screen as a PNG in Pictures/CritterFisher, plus what the bot read. */
    /** Writes the debug log to Download/CritterFisher so it can be shared. */
    private void saveLog() {
        String text = "Critter Fisher build " + myBuild + " · " + Build.MODEL + " · Android " + Build.VERSION.RELEASE
                + " · screen " + realW + "x" + realH + "\n\n" + Log.all();
        String name = "cf_log_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".txt";
        try {
            OutputStream out;
            String where;
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/CritterFisher");
                android.net.Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                out = getContentResolver().openOutputStream(uri);
                where = "Download/CritterFisher/" + name;
            } else {
                File f = new File(getExternalFilesDir("logs"), name);
                out = new FileOutputStream(f);
                where = f.getPath();
            }
            out.write(text.getBytes("UTF-8"));
            out.close();
            shown.message = "💾 Log saved to " + where;
        } catch (Exception e) {
            shown.message = "Couldn't save log: " + e.getMessage();
        }
        refreshUi();
    }

    @Override public void saveFrame(String tag) {
        new Thread(() -> {
            byte[] copy;
            int w, h, stride;
            String readings;
            synchronized (this) {                 // same lock as next(): the frame can't change mid-copy
                Detect.Frame f = next(300);
                if (f == null) { main.post(() -> { shown.message = "Nothing to save (game not visible)"; refreshUi(); }); return; }
                copy = f.data.clone();
                w = f.w; h = f.h; stride = f.stride;
                boolean[] title = Detect.titleMask(f);
                float sh = shamanScore(f);
                readings = String.format(Locale.US, "%s_%s_shaman%.2f_portrait%d_arena%d_lobby%d_tz%.2f_vz%.2f",
                        tag, Detect.screenOf(f), sh, Detect.bossPortrait(f), Detect.isZoboArena(f) ? 1 : 0,
                        Detect.zoboLobbyArena(f), Detect.titleSimilarity(title, Detect.TROZOBO_TITLE),
                        Detect.titleSimilarity(title, Detect.VIENZOBO_TITLE));
            }
            try {
                Bitmap full = Bitmap.createBitmap(stride / 4, h, Bitmap.Config.ARGB_8888);
                full.copyPixelsFromBuffer(ByteBuffer.wrap(copy, 0, Math.min(copy.length, stride * h)));
                Bitmap bmp = Bitmap.createBitmap(full, 0, 0, w, h);
                String name = "cf_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date())
                        + "_" + readings.replace('.', 'p') + ".png";
                OutputStream out;
                String where;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                    cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                    cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CritterFisher");
                    android.net.Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                    out = getContentResolver().openOutputStream(uri);
                    where = "Pictures/CritterFisher";
                } else {
                    File dir = getExternalFilesDir("frames");
                    out = new FileOutputStream(new File(dir, name));
                    where = dir.getPath();
                }
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
                out.close();
                savedFrames++;
                final String m = "📷 Saved frame #" + savedFrames + " to " + where;
                main.post(() -> { shown.message = m; refreshUi(); });
            } catch (Exception e) {
                final String m = "Couldn't save frame: " + e.getMessage();
                main.post(() -> { shown.message = m; refreshUi(); });
            }
        }, "save-frame").start();
    }

    // ---------------------------------------------------- session / alerts
    private long sessionStartMs = 0, sessionEndMs = 0;      // end: 0 while running
    private int sessionStartCount = 0;
    private boolean wasRunning = false, userStopped = true;

    private void startSession() {
        sessionStartMs = System.currentTimeMillis();
        sessionEndMs = 0;
        sessionStartCount = current.status().catches;
        userStopped = false;
    }

    /** Called on the main thread when the active mode stops without the user pressing pause. */
    private void onAutoStop(String why) {
        userStopped = true;
        if (!Settings.alertOnPause) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel("cf_alert", "Bot paused alerts",
                NotificationManager.IMPORTANCE_HIGH);
        ch.enableVibration(true);
        nm.createNotificationChannel(ch);
        Notification n = new Notification.Builder(this, "cf_alert")
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Critter Fisher paused")
                .setContentText(why)
                .setAutoCancel(true)
                .build();
        nm.notify(2, n);
    }

    private int savedLatency = -1;

    private final Runnable limitCheck = new Runnable() {
        @Override public void run() {
            Mode m = current;
            if (m != null && m.isRunning() && sessionStartMs > 0) {
                long mins = (System.currentTimeMillis() - sessionStartMs) / 60000;
                int done = m.status().catches - sessionStartCount;
                String why = null;
                if (Settings.stopAfterMin > 0 && mins >= Settings.stopAfterMin) {
                    why = "Time limit reached (" + Settings.stopAfterMin + " min)";
                } else if (m == bot && Settings.stopAfterCatches > 0 && done >= Settings.stopAfterCatches) {
                    why = "Catch limit reached (" + done + ")";
                }
                if (why != null) {
                    m.setRunning(false);
                    shown.running = false;
                    shown.message = why;
                    onAutoStop(why);
                    refreshUi();
                }
            }
            if (Settings.tapLatencyMs != savedLatency) {        // learned timing survives a crash
                savedLatency = Settings.tapLatencyMs;
                Settings.save(BotService.this);
            }
            refreshUi();     // keeps the session clock ticking
            main.postDelayed(this, 2000);
        }
    };

    @Override public void onStatus(Bot.Status s) {
        Mode cur = current;
        if (cur == null || s != cur.status()) return;      // only the active mode drives the UI
        final Bot.Status c = new Bot.Status();
        c.phase = s.phase;
        c.state = s.state; c.running = s.running; c.message = s.message; c.bait = s.bait;
        c.catches = s.catches; c.fps = s.fps; c.zoneL = s.zoneL; c.zoneR = s.zoneR;
        c.innerL = s.innerL; c.innerR = s.innerR; c.marker = s.marker; c.tapX = s.tapX;
        c.tapAtMs = s.tapAtMs;
        main.post(() -> {
            shown.state = c.state; shown.running = c.running; shown.message = c.message;
            shown.bait = c.bait;
            shown.phase = c.phase;
            shown.catches = c.catches; shown.fps = c.fps; shown.zoneL = c.zoneL;
            shown.zoneR = c.zoneR; shown.innerL = c.innerL; shown.innerR = c.innerR;
            shown.marker = c.marker; shown.tapX = c.tapX; shown.tapAtMs = c.tapAtMs;
            if (cur == treasure) updateTreasureLabels();
            if (wasRunning && !c.running && !userStopped) onAutoStop(c.message);
            wasRunning = c.running;
            refreshUi();
        });
    }

    // ------------------------------------------------------------- overlay
    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView button(String s, int bg) {
        TextView b = text(s, 15, Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(8));
        b.setBackground(d);
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private int overlayType() {
        return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    }

    private void buildOverlay() {
        // ---- control panel
        panelFinger = false;
        panel = new LinearLayout(this) {
            @Override public boolean dispatchTouchEvent(MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) panelFinger = true;
                else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    panelLiftNs = System.nanoTime();
                    panelFinger = false;
                }
                return super.dispatchTouchEvent(e);
            }
        };
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6182030);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x6688AAFF);
        panel.setBackground(bg);
        panel.setPadding(dp(10), dp(8), dp(10), dp(8));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("≡ CF", 14, 0xFFBFD4FF);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(4), dp(4), dp(4));
        playBtn = button("▶", 0xFF2E9E4F);
        modeBtn = button("🎣", 0xFF3A4660);
        TextView gear = button("⚙", 0xFF3A4660);
        TextView close = button("✕", 0xFF8A2D3A);
        TextView mini = button("–", 0xFF3A4660);
        TextView snap = button("📷", 0xFF3A4660);
        header.addView(title);
        header.addView(modeBtn);
        int enabledCount = 0;
        for (boolean on : MODE_ENABLED) if (on) enabledCount++;
        if (enabledCount < 2) modeBtn.setVisibility(View.GONE);
        header.addView(playBtn);
        header.addView(gear);
        header.addView(snap);
        header.addView(mini);
        header.addView(close);
        panel.addView(header);

        statusTv = text("", 12, Color.WHITE);
        statusTv.setTypeface(Typeface.MONOSPACE);
        statusTv.setPadding(0, dp(4), 0, dp(4));
        panel.addView(statusTv);

        miniBar = new BarView(this, true);
        panel.addView(miniBar, new LinearLayout.LayoutParams(dp(250), dp(26)));

        settingsBox = new LinearLayout(this);
        settingsBox.setOrientation(LinearLayout.VERTICAL);
        settingsBox.setVisibility(View.GONE);
        fishSettings = new LinearLayout(this);
        fishSettings.setOrientation(LinearLayout.VERTICAL);
        pinballSettings = new LinearLayout(this);
        pinballSettings.setOrientation(LinearLayout.VERTICAL);
        goldrushSettings = new LinearLayout(this);
        goldrushSettings.setOrientation(LinearLayout.VERTICAL);
        settingsBox.addView(fishSettings);
        settingsBox.addView(pinballSettings);
        settingsBox.addView(goldrushSettings);
        zoboSettings = new LinearLayout(this);
        zoboSettings.setOrientation(LinearLayout.VERTICAL);
        settingsBox.addView(zoboSettings);
        shamanSettings = new LinearLayout(this);
        shamanSettings.setOrientation(LinearLayout.VERTICAL);
        settingsBox.addView(shamanSettings);
        treasureSettings = new LinearLayout(this);
        treasureSettings.setOrientation(LinearLayout.VERTICAL);
        settingsBox.addView(treasureSettings);
        StringBuilder gtips = new StringBuilder("Goldrush advisor (read-only, never taps)\n");
        for (String tipText : GoldrushMode.TIPS) gtips.append("• ").append(tipText).append('\n');
        goldrushSettings.addView(text(gtips.toString(), 11, 0xFFDDE6FF));
        target = fishSettings;
        addSlider("Tap timing (latency)", "ms", 0, 300, Settings.tapLatencyMs,
                v -> Settings.tapLatencyMs = v);
        addSlider("Aim: stay off zone edges", "%", 0, 45, Settings.aimInsetPct,
                v -> Settings.aimInsetPct = v);
        addCheck("Auto-tune tap timing (learns from where the bobber stops)", Settings.autoLatency,
                v -> Settings.autoLatency = v);
        addSlider("Reel-in tap interval", "ms", 40, 400, Settings.reelTapMs,
                v -> Settings.reelTapMs = v);
        addCheck("Use bait (keep 4 active)", Settings.useBait, v -> Settings.useBait = v);
        addSlider("Re-check bait when maxed every", "s", 30, 600, Settings.baitRecheckSec,
                v -> Settings.baitRecheckSec = v);
        addCheck("Show markers on the game", Settings.showMarkers, v -> {
            Settings.showMarkers = v;
            strip.invalidate();
        });
        TextView baitNow = button("Check bait now", 0xFF5B4BB0);
        baitNow.setOnClickListener(v -> {
            bot.forceBait = true;
            shown.message = "Will check bait on the next idle screen";
            refreshUi();
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bl.topMargin = dp(8);
        fishSettings.addView(baitNow, bl);

        target = pinballSettings;
        addSlider("Launches per batch (0 = no limit)", "", 0, 2000, Settings.pinballLaunches,
                v -> { Settings.pinballLaunches = v; });
        addSlider("Time between launches", "ms", 300, 4000, Settings.pinballIntervalMs,
                v -> Settings.pinballIntervalMs = v);
        addSlider("Pause if off the pinball screen for", "s", 2, 60, Settings.pinballPopupWaitSec,
                v -> Settings.pinballPopupWaitSec = v);
        pinballSettings.addView(text("Set the multiplier (x1/x5/...) in the game first. "
                + "Popups and jackpot minigames pause the bot.", 11, 0xFF8FA0BD));
        TextView calcOut = text("", 11, 0xFFDDE6FF);
        TextView calcCur = button("Goal: " + PinballMath.NAMES[Settings.calcCurrency], 0xFF5B4BB0);
        Runnable updCalc = () -> calcOut.setText(
                PinballMath.describe(Settings.calcCurrency, Math.max(1, Settings.calcTarget)));
        calcCur.setOnClickListener(v -> {
            Settings.calcCurrency = (Settings.calcCurrency + 1) % PinballMath.NAMES.length;
            calcCur.setText("Goal: " + PinballMath.NAMES[Settings.calcCurrency]);
            Settings.save(this);
            updCalc.run();
        });
        TextView calcHead = text("Pinball goal calculator", 12, 0xFFBFD4FF);
        calcHead.setTypeface(Typeface.DEFAULT_BOLD);
        calcHead.setPadding(0, dp(10), 0, 0);
        pinballSettings.addView(calcHead);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cl.topMargin = dp(4);
        pinballSettings.addView(calcCur, cl);
        addSlider("Target amount", "", 1, 3000, Settings.calcTarget, v -> {
            Settings.calcTarget = v;
            updCalc.run();
        });
        pinballSettings.addView(calcOut);
        updCalc.run();

        target = zoboSettings;
        addSlider("Shots per batch (0 = no limit)", "", 0, 5000, Settings.zoboShots,
                v -> Settings.zoboShots = v);
        addSlider("Hold: re-aim every", "ms", 120, 800, Settings.zoboAimMs, v -> Settings.zoboAimMs = v);
        addSlider("Tap mode: time between shots", "ms", 250, 3000, Settings.zoboIntervalMs,
                v -> Settings.zoboIntervalMs = v);
        addCheck("Start shooting as soon as I enter Trozobo", Settings.zoboAutoStart,
                v -> Settings.zoboAutoStart = v);
        addCheck("Hold to fire (finger stays down and follows the Zobos)", Settings.zoboHold, v -> {
            Settings.zoboHold = v;
            if (!v) TapService.release();
        });
        zoboSettings.addView(text("Farms Lock On / Enrage in Trozobo Arena only (1 coin per shot). "
                + "It checks the arena title (and the menu selection when it saw it) and "
                + "holds fire anywhere else. The shot limit only applies to tap mode. "
                + "If the hold fires too slowly, raise \"re-aim every\"; if shots trail behind the Zobos, lower it.",
                11, 0xFF8FA0BD));

        target = shamanSettings;
        addSlider("Stop after Shaman hunts (0 = no limit)", "", 0, 50, Settings.shamanHunts,
                v -> Settings.shamanHunts = v);
        addSlider("Stop after checking rooms (0 = no limit)", "", 0, 1000, Settings.shamanMaxRooms,
                v -> Settings.shamanMaxRooms = v);
        addSlider("Look for a Shaman in each room for", "ms", 1000, 6000, Settings.shamanScanMs,
                v -> Settings.shamanScanMs = v);
        addCheck("Auto-fight (experimental) - off = just find and alert", Settings.shamanAutoFight,
                v -> Settings.shamanAutoFight = v);
        addSlider("Re-use power-ups every (while Shaman alive)", "s", 15, 60, Settings.shamanReuseSec,
                v -> Settings.shamanReuseSec = v);
        addSlider("Give up on a Shaman after", "s", 20, 180, Settings.shamanMaxFightSec,
                v -> Settings.shamanMaxFightSec = v);
        shamanSettings.addView(text("Vienzobo only. Finder (default): hops rooms and stops + buzzes "
                + "when it sees a Shaman - you fight it, then press ▶ to keep searching. Nothing it "
                + "does costs coins. Tap 📷 whenever you see a Shaman (or a mistake) to save the "
                + "screen to Pictures/CritterFisher, and send those files over.", 11, 0xFF8FA0BD));

        buildTreasureSettings();

        target = settingsBox;
        TextView gen = text("All modes", 12, 0xFFBFD4FF);
        gen.setTypeface(Typeface.DEFAULT_BOLD);
        gen.setPadding(0, dp(10), 0, 0);
        settingsBox.addView(gen);
        addSlider("Stop after (0 = never)", " min", 0, 480, Settings.stopAfterMin,
                v -> Settings.stopAfterMin = v);
        target = fishSettings;
        addSlider("Fishing: stop after catches (0 = never)", "", 0, 1000, Settings.stopAfterCatches,
                v -> Settings.stopAfterCatches = v);
        target = settingsBox;
        addCheck("Alert me when the bot pauses itself", Settings.alertOnPause,
                v -> Settings.alertOnPause = v);
        addCheck("Vary tap positions slightly", Settings.tapJitter, v -> Settings.tapJitter = v);
        addCheck("Switch mode automatically by screen", Settings.autoSwitch,
                v -> Settings.autoSwitch = v);
        addCheck("Keep running after an auto-switch", Settings.autoStart,
                v -> Settings.autoStart = v);
        addCheck("Show debug log on the panel", Settings.showLog, v -> { Settings.showLog = v; refreshUi(); });
        LinearLayout logRow = new LinearLayout(this);
        logRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView saveLog = button("💾 Save log", 0xFF3A4660), clearLog = button("Clear log", 0xFF3A4660);
        logRow.addView(saveLog);
        logRow.addView(clearLog);
        settingsBox.addView(logRow);
        saveLog.setOnClickListener(v -> saveLog());
        clearLog.setOnClickListener(v -> { Log.clear(); Log.d("app", "log cleared"); refreshUi(); });
        // the list can be taller than the space under the panel's top: scroll it, so the last
        // buttons (Save log) stay reachable
        ScrollView settingsScroll = new ScrollView(this) {
            @Override protected void onMeasure(int wSpec, int hSpec) {
                int above = 0;
                for (int k = 0; k < panel.indexOfChild(this); k++) {
                    View c = panel.getChildAt(k);
                    if (c.getVisibility() != View.GONE) above += c.getMeasuredHeight();
                }
                int room = realH - Math.max(0, panelLp.y) - above - dp(40);
                if (MeasureSpec.getMode(hSpec) != MeasureSpec.UNSPECIFIED)
                    room = Math.min(room, MeasureSpec.getSize(hSpec));
                super.onMeasure(wSpec, MeasureSpec.makeMeasureSpec(Math.max(dp(80), room), MeasureSpec.AT_MOST));
            }
        };
        settingsScroll.addView(settingsBox);
        panel.addView(settingsScroll);

        playBtn.setOnClickListener(v -> {
            Mode m = current;
            if (TapService.instance == null && m.needsTaps()) {
                shown.message = "Tap service is OFF - enable it in Accessibility";
                refreshUi();
                return;
            }
            if (!m.isRunning()) startSession(); else userStopped = true;
            m.setRunning(!m.isRunning());
            shown.running = m.isRunning();
            shown.message = m.isRunning() ? m.name() + " running" : "Paused";
            refreshUi();
            if (!m.isRunning()) maybeInstallUpdate();
        });
        gear.setOnClickListener(v -> {
            if (Settings.minimized) { Settings.minimized = false; applyMinimized(); }
            boolean open = settingsBox.getVisibility() != View.VISIBLE;
            settingsBox.setVisibility(open ? View.VISIBLE : View.GONE);
            if (!open) Settings.save(this);
        });
        close.setOnClickListener(v -> stopSelf());
        snap.setOnClickListener(v -> saveFrame("manual"));
        mini.setOnClickListener(v -> {
            Settings.minimized = !Settings.minimized;
            Settings.save(this);
            applyMinimized();
        });
        modeBtn.setOnClickListener(v -> {
            manualOverrideScreen = lastScreen;
            int next = currentIndex();
            for (int k = 0; k < modes.length; k++) {      // next enabled mode
                next = (next + 1) % modes.length;
                if (MODE_ENABLED[next]) break;
            }
            selectMode(next);
        });

        panelLp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = dp(8);
        panelLp.y = (int) (realH * 0.11f);    // top area: nothing the bot reads is there
        title.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX(); sy = e.getRawY(); ox = panelLp.x; oy = panelLp.y;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        panelLp.x = ox + (int) (e.getRawX() - sx);
                        panelLp.y = oy + (int) (e.getRawY() - sy);
                        wm.updateViewLayout(panel, panelLp);
                        return true;
                }
                return false;
            }
        });
        wm.addView(panel, panelLp);

        // ---- thin marker strip just under the game's timing bar (not touchable)
        strip = new BarView(this, false);
        WindowManager.LayoutParams sl = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(dp(10), realH / 160),
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        sl.gravity = Gravity.TOP | Gravity.START;
        sl.y = (int) (Detect.STRIP_Y / Detect.REF_H * realH);
        sl.alpha = 0.8f;   // keeps Android from blocking touches that pass through
        if (Build.VERSION.SDK_INT >= 28) {
            sl.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= 30) sl.setFitInsetsTypes(0);
        wm.addView(strip, sl);

        // ---- Treasure Hunt odds layer: covers the whole screen, never takes touches
        boardView = new BoardView(this);
        WindowManager.LayoutParams bl2 = new WindowManager.LayoutParams(realW, realH, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        bl2.gravity = Gravity.TOP | Gravity.START;
        bl2.alpha = 0.8f;   // Android only lets touches pass through overlays at <= 80% opacity
        if (Build.VERSION.SDK_INT >= 28) {
            bl2.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= 30) bl2.setFitInsetsTypes(0);
        wm.addView(boardView, bl2);
        // keep the panel above the odds layer
        wm.removeView(panel);
        wm.addView(panel, panelLp);
    }

    private LinearLayout target;     // where addSlider/addCheck put their views

    interface IntSetter { void set(int v); }
    interface BoolSetter { void set(boolean v); }

    private void addSlider(String label, String unit, int min, int max, int value, IntSetter s) {
        TextView tv = text(label + ": " + value + unit, 12, 0xFFDDE6FF);
        tv.setPadding(0, dp(6), 0, 0);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(value - min);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                s.set(p + min);
                tv.setText(label + ": " + (p + min) + unit);
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { Settings.save(BotService.this); }
        });
        target.addView(tv);
        target.addView(sb, new LinearLayout.LayoutParams(dp(250), dp(32)));
    }

    private void addCheck(String label, boolean value, BoolSetter s) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setTextColor(0xFFDDE6FF);
        cb.setTextSize(12);
        cb.setChecked(value);
        cb.setOnCheckedChangeListener((b, v) -> { s.set(v); Settings.save(this); });
        target.addView(cb);
    }

    private void applyMinimized() {
        boolean mini = Settings.minimized;
        statusTv.setVisibility(mini ? View.GONE : View.VISIBLE);
        if (mini) settingsBox.setVisibility(View.GONE);
        boolean fishing = current == bot;
        miniBar.setVisibility(!mini && fishing ? View.VISIBLE : View.GONE);
    }

    private void refreshUi() {
        if (statusTv == null) return;
        playBtn.setText(shown.running ? "❚❚" : "▶");
        String tapState = TapService.instance == null ? "  [taps OFF]" : "";
        Mode m = current;
        String label = m == null ? "" : m.counterLabel();
        String session = "";
        if (sessionStartMs > 0 && m != null) {
            if (shown.running) sessionEndMs = 0;
            else if (sessionEndMs == 0) sessionEndMs = System.currentTimeMillis();
            long secs = ((sessionEndMs > 0 ? sessionEndMs : System.currentTimeMillis()) - sessionStartMs) / 1000;
            // a mode that reached its limit starts counting from 0 again
            if (shown.catches < sessionStartCount) sessionStartCount = 0;
            int done = shown.catches - sessionStartCount;
            double perHour = secs > 30 ? done * 3600.0 / secs : 0;
            session = String.format("\n⏱ %d:%02d:%02d · this run %d (%.0f/h)",
                    secs / 3600, secs / 60 % 60, secs % 60, done, perHour);
            if (!shown.running) session += " · stopped";
        }
        String status = String.format("b%d %s · %s · %s %d%s%s\n%s\n%s",
                myBuild, m == null ? "" : m.name(),
                shown.running ? shown.phase : "paused",
                label, shown.catches, tapState, session, shown.bait, shown.message);
        if (Settings.showLog) status += "\n— log —\n" + Log.tail(6).trim();
        statusTv.setText(status);
        miniBar.invalidate();
        strip.invalidate();
        if (boardView != null) boardView.invalidate();
    }

    // ------------------------------------------------------------ Treasure Hunt
    private TextView thStageBtn, thSetBtn;

    private void buildTreasureSettings() {
        target = treasureSettings;
        treasureSettings.addView(text("Treasure Hunt advisor (read-only, never digs)", 12, 0xFFBFD4FF));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView minus = button("−", 0xFF3A4660), plus = button("+", 0xFF3A4660);
        thStageBtn = text("", 13, Color.WHITE);
        thStageBtn.setPadding(dp(8), 0, dp(8), 0);
        thSetBtn = button("", 0xFF5B4BB0);
        row.addView(text("Stage", 12, 0xFFDDE6FF));
        row.addView(minus);
        row.addView(thStageBtn);
        row.addView(plus);
        row.addView(thSetBtn);
        treasureSettings.addView(row);
        minus.setOnClickListener(v -> changeStage(-1));
        plus.setOnClickListener(v -> changeStage(1));
        thSetBtn.setOnClickListener(v -> {
            int sets = TreasurePresets.setCount(Settings.thStage);
            Settings.thSet = Settings.thSet + 1 >= sets ? -1 : Settings.thSet + 1;
            Settings.save(this);
            treasure.dirty = true;
            updateTreasureLabels();
        });
        addCheck("Follow the stage automatically", Settings.thAutoStage, v -> Settings.thAutoStage = v);
        treasureSettings.addView(text("Set = which treasures this stage hides. Auto works it out from "
                + "what you dig; if you can see them in the panel above the board, pick it here. "
                + "Green box = best tile to dig, gold = certainly treasure. A revealed piece shows "
                + "which way its treasure runs, and the odds use that.", 11, 0xFF8FA0BD));
        updateTreasureLabels();
    }

    private void changeStage(int d) {
        Settings.thStage = Math.max(1, Math.min(24, Settings.thStage + d));
        Settings.thSet = -1;
        Settings.save(this);
        treasure.dirty = true;
        updateTreasureLabels();
    }

    private void updateTreasureLabels() {
        if (thStageBtn == null) return;
        int st = Settings.thStage;
        thStageBtn.setText(st + "  (" + TreasurePresets.SIZE[st - 1] + "x" + TreasurePresets.SIZE[st - 1] + ")");
        int sets = TreasurePresets.setCount(st);
        thSetBtn.setText(Settings.thSet < 0 ? "Set: auto" : "Set " + TreasureAnalysis.setLabel(Settings.thSet));
        thSetBtn.setVisibility(sets > 1 ? View.VISIBLE : View.GONE);
        StringBuilder sb = new StringBuilder();
        for (int s = 0; s < sets; s++) {
            if (s > 0) sb.append('\n');
            if (sets > 1) sb.append(TreasureAnalysis.setLabel(s)).append(": ");
            int[][] g = TreasurePresets.groups(st, s);
            for (int k = 0; k < g.length; k++) {
                if (k > 0) sb.append(", ");
                sb.append(g[k][2]).append("× ").append(TreasurePresets.name(g[k][0], g[k][1]));
            }
        }
        if (thSetsTv == null) {
            thSetsTv = text("", 11, 0xFFDDE6FF);
            treasureSettings.addView(thSetsTv, 2);
        }
        thSetsTv.setText(sb.toString());
    }

    private TextView thSetsTv;

    /** Full-screen, untouchable layer that draws the odds on the Treasure Hunt tiles. */
    class BoardView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        BoardView(Context c) { super(c); }

        @Override protected void onDraw(Canvas c) {
            TreasureHuntMode t = treasure;
            if (t == null || current != t || !t.isRunning() || !Settings.showMarkers) return;
            TreasureVision.Board b = t.board;
            TreasureAnalysis a = t.analysis;
            if (b == null || a == null || a.n != b.n || a.prob == null || lastScreen != Detect.Screen.TREASURE) return;
            float kx = getWidth() / Detect.REF_W, ky = getHeight() / Detect.REF_H;
            float cw = b.pitchX * kx, ch = b.pitchY * ky;
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(ch * 0.18f);
            for (int i = 0; i < b.n * b.n; i++) {
                if (b.cells[i] != TreasureSolver.TILE) continue;
                float x0 = (b.x0 + (i % b.n) * b.pitchX) * kx, y0 = (b.y0 + (i / b.n) * b.pitchY) * ky;
                double pr = a.prob[i];
                boolean sure = pr > 0.995, best = i == a.best;
                // white on bright pills: nothing dark, which the reader could mistake for tile outlines
                int col = sure ? 0xFFE8A200 : best ? 0xFF16B84A : pr >= 0.5 ? 0xFFE8382E
                        : pr >= 0.25 ? 0xFFF07F12 : 0xFF8C6CF0;
                if (sure || best) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(dp(2.5f));
                    p.setColor(col);
                    float in = cw * 0.03f;
                    c.drawRoundRect(x0 + in, y0 + in, x0 + cw - in, y0 + ch * 0.92f - in, cw * 0.12f, cw * 0.12f, p);
                }
                String label = sure ? "✓ 100" : pr < 0.005 ? "0" : String.format(Locale.US, "%.0f%%", Math.max(1, pr * 100));
                if (best && !sure) label = "DIG " + label;
                float tw = p.measureText(label) + cw * 0.12f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(col);
                c.drawRoundRect(x0 + cw / 2 - tw / 2, y0 + ch * 0.03f, x0 + cw / 2 + tw / 2, y0 + ch * 0.25f, ch * 0.1f, ch * 0.1f, p);
                p.setColor(Color.WHITE);
                c.drawText(label, x0 + cw / 2, y0 + ch * 0.205f, p);
            }
        }
    }

    /** Draws the bar: yellow zone, white aim window, cyan marker, magenta last tap. */
    class BarView extends View {
        final boolean inPanel;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        BarView(Context c, boolean inPanel) { super(c); this.inPanel = inPanel; }

        float map(float refX) {
            if (inPanel) {
                return (refX - Detect.BAR_X0) / (Detect.BAR_X1 - Detect.BAR_X0) * getWidth();
            }
            return refX / Detect.REF_W * getWidth();
        }

        @Override protected void onDraw(Canvas c) {
            int h = getHeight();
            boolean recentTap = System.currentTimeMillis() - shown.tapAtMs < 700 && shown.tapX >= 0;
            if (inPanel) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFF263248);
                c.drawRoundRect(0, h * 0.2f, getWidth(), h * 0.8f, h * 0.3f, h * 0.3f, p);
            } else if (!Settings.showMarkers || (shown.zoneL < 0 && !recentTap)) {
                return;
            }
            if (shown.zoneL >= 0) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(inPanel ? 0xFFE8C431 : 0x5539FF6A);
                c.drawRect(map(shown.zoneL), h * 0.2f, map(shown.zoneR), h * 0.8f, p);
                p.setColor(inPanel ? 0xFFFFFFFF : 0xCCFFFFFF);
                c.drawRect(map(shown.innerL), h * 0.35f, map(shown.innerR), h * 0.65f, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(2));
                p.setColor(0xFF39FF6A);
                c.drawRect(map(shown.zoneL), h * 0.15f, map(shown.zoneR), h * 0.85f, p);
            }
            if (shown.marker >= 0) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFF2BD9FF);
                float x = map(shown.marker);
                c.drawRect(x - dp(2), 0, x + dp(2), h, p);
            }
            if (recentTap) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFFF3BD5);
                float x = map(shown.tapX);
                c.drawCircle(x, h / 2f, h * 0.45f, p);
            }
        }
    }
}
