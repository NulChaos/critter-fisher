package com.nul.critterfisher;

/**
 * Screen recognition. All coordinates are in a 923 x 1999 reference space
 * (measured from the user's screenshots) and scaled to the captured frame.
 * Ported 1:1 from fishbot.py v2, which was tested against real screenshots.
 */
public class Detect {
    public static final float REF_W = 923f, REF_H = 1999f;

    public static final float[] P_CAST_BTN = {461, 1700};
    public static final float[] P_BTN_SAMPLE = {380, 1640};
    public static final float[] P_REEL_PANEL = {300, 1378};
    public static final float[] P_BAG = {825, 1600};
    public static final float[] P_SCATTER = {730, 1350};    // centre of the green button
    public static final float[] P_SAFE = {460, 1050};
    public static final float[] P_DISMISS = {300, 1560};   // below the catch card
    public static final float[] P_CARD_L = {120, 950}, P_CARD_R = {800, 950};
    public static final float[] P_CLOVER = {95, 1600};         // opens the Luck Level popup
    public static final float[] P_LUCK_CLOSE = {461, 1910};    // X button of that popup
    public static final float[] P_LUCK_TITLE = {100, 520}, P_LUCK_WHITE1 = {460, 600},
            P_LUCK_WHITE2 = {460, 1500};
    public static final float BAR_Y = 1463, BAR_X0 = 245, BAR_X1 = 705;
    public static final float MARKER_Y0 = 1400, MARKER_Y1 = 1510;
    public static final float[] CLOVER_BOX = {62, 1565, 130, 1637};
    public static final float STRIP_Y = 1520;
    public static final float[] P_PUSH = {460, 1600};          // pinball PUSH button   // where the on-screen markers are drawn

    public enum State { IDLE, BAIT_POPUP, WAITING, REEL, HOOKED, MINIGAME, CATCH, LUCK_POPUP, UNKNOWN }

    /** A captured frame: RGBA bytes with row stride. */
    public static class Frame {
        public byte[] data;
        public int w, h, stride;
        public long timeNs;

        int sx(float x) { return (int) (x / REF_W * w); }
        int sy(float y) { return (int) (y / REF_H * h); }
        int r(int x, int y) { return data[y * stride + x * 4] & 0xff; }
        int g(int x, int y) { return data[y * stride + x * 4 + 1] & 0xff; }
        int b(int x, int y) { return data[y * stride + x * 4 + 2] & 0xff; }
    }

    /** Average colour of a small square around a reference point. */
    public static int[] patch(Frame f, float[] p) {
        int cx = f.sx(p[0]), cy = f.sy(p[1]);
        int rad = Math.max(2, f.w / 300);
        long r = 0, g = 0, b = 0, n = 0;
        for (int y = cy - rad; y <= cy + rad; y++) {
            for (int x = cx - rad; x <= cx + rad; x++) {
                if (x < 0 || y < 0 || x >= f.w || y >= f.h) continue;
                r += f.r(x, y); g += f.g(x, y); b += f.b(x, y); n++;
            }
        }
        if (n == 0) return new int[]{0, 0, 0};
        return new int[]{(int) (r / n), (int) (g / n), (int) (b / n)};
    }

    static boolean isGreen(int[] c) { return c[1] > 150 && c[0] < 150 && c[2] < 100; }
    static boolean isGrey(int[] c) {
        return Math.abs(c[0] - c[1]) < 15 && Math.abs(c[1] - c[2]) < 15 && c[0] > 60 && c[0] < 170;
    }
    static boolean isPurple(int[] c) { return c[2] > 180 && c[0] > 140 && c[1] < 120; }

    /** Result of reading the minigame bar, in reference coordinates. */
    public static class Bar {
        public float marker, zoneL, zoneR;
    }

    public static Bar findBar(Frame f) {
        float k = REF_W / f.w;
        int bx0 = f.sx(BAR_X0 - 30), bx1 = f.sx(BAR_X1 + 30);
        int y0 = f.sy(MARKER_Y0), y1 = f.sy(MARKER_Y1);
        // red bobber marker: median x of red pixels
        int[] hist = new int[bx1 - bx0 + 1];
        int count = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = bx0; x < bx1; x++) {
                if (f.r(x, y) > 190 && f.g(x, y) < 120 && f.b(x, y) < 120) {
                    hist[x - bx0]++;
                    count++;
                }
            }
        }
        int minRed = Math.max(6, (int) (20 * (f.w / 1189f) * (f.w / 1189f)));
        if (count < minRed) return null;
        int half = count / 2, acc = 0, medX = 0;
        for (int i = 0; i < hist.length; i++) {
            acc += hist[i];
            if (acc > half) { medX = i; break; }
        }
        float marker = (medX + bx0) * k;
        // yellow zone along the bar row, ignoring columns hidden by the marker
        int yy = f.sy(BAR_Y);
        float zl = Float.MAX_VALUE, zr = -1;
        int n = 0;
        for (int x = f.sx(BAR_X0); x < f.sx(BAR_X1); x++) {
            if (f.r(x, yy) > 220 && f.g(x, yy) > 200 && f.b(x, yy) < 120) {
                float rx = x * k;
                if (Math.abs(rx - marker) <= 32) continue;
                zl = Math.min(zl, rx);
                zr = Math.max(zr, rx);
                n++;
            }
        }
        if (n < 3) return null;
        Bar bar = new Bar();
        bar.marker = marker;
        bar.zoneL = zl;
        bar.zoneR = zr;
        return bar;
    }

    /** 24x24 mask of the pale-yellow luck number on the clover. */
    public static boolean[] cloverMask(Frame f) {
        int x0 = f.sx(CLOVER_BOX[0]), y0 = f.sy(CLOVER_BOX[1]);
        int x1 = f.sx(CLOVER_BOX[2]), y1 = f.sy(CLOVER_BOX[3]);
        boolean[] m = new boolean[24 * 24];
        for (int j = 0; j < 24; j++) {
            int y = y0 + (int) ((y1 - y0 - 1) * (j / 23f));
            for (int i = 0; i < 24; i++) {
                int x = x0 + (int) ((x1 - x0 - 1) * (i / 23f));
                m[j * 24 + i] = f.r(x, y) > 215 && f.g(x, y) > 225 && f.b(x, y) < 215;
            }
        }
        return m;
    }

    public static boolean sameMask(boolean[] a, boolean[] b) {
        int inter = 0, union = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i] || b[i]) union++;
            if (a[i] && b[i]) inter++;
        }
        return union == 0 || inter / (float) union > 0.85f;
    }

    static boolean isCardPurple(int[] c) { return c[0] > 100 && c[0] < 190 && c[1] < 40 && c[2] > 180; }

    /** Fraction of pixels in a reference-space box that match a colour test. */
    interface Px { boolean ok(int r, int g, int b); }

    static float coverage(Frame f, float x0, float y0, float x1, float y1, Px t) {
        int n = 0, hit = 0;
        for (int y = f.sy(y0); y < f.sy(y1); y++) {
            for (int x = f.sx(x0); x < f.sx(x1); x++) {
                n++;
                if (t.ok(f.r(x, y), f.g(x, y), f.b(x, y))) hit++;
            }
        }
        return n == 0 ? 0 : hit / (float) n;
    }

    /** Green "Scatter Bait" button coverage (high = bag popup open with bait available). */
    public static float scatterGreen(Frame f) {
        return coverage(f, 600, 1318, 860, 1382, (r, g, b) -> g > 150 && r < 170 && b < 100 && g - r > 40);
    }

    /** Yellow "Notify Team" button coverage (high = bag popup is open at all). */
    public static float notifyYellow(Frame f) {
        return coverage(f, 600, 1425, 860, 1480, (r, g, b) -> r > 220 && g > 170 && b < 90);
    }

    public static boolean bagPopupOpen(Frame f) { return notifyYellow(f) > 0.3f; }
    public static boolean scatterAvailable(Frame f) { return scatterGreen(f) > 0.3f; }

    /** Pinball Machine screen: yellow PUSH button, cyan ball counter, bottom tab bar. */
    public static boolean isPinballScreen(Frame f) {
        int[] a = patch(f, new float[]{400, 1575}), b = patch(f, new float[]{520, 1630});
        int[] bar = patch(f, new float[]{340, 1770}), tab = patch(f, new float[]{95, 1880});
        return a[0] > 230 && a[1] > 210 && a[2] < 130 && b[0] > 230 && b[1] > 210 && b[2] < 150
                && bar[2] > 220 && bar[1] > 190 && bar[0] < 110
                && tab[0] > 180 && tab[1] > 220 && tab[2] > 220;
    }

    // ------------------------------------------------------------ Goldrush map
    /** Faction colours on the Island Goldrush map: blue, yellow, red, purple. */
    public static final int[][] FACTION_RGB = {{40, 160, 252}, {243, 212, 37}, {215, 68, 84}, {218, 118, 248}};
    public static final String[] FACTION_NAMES = {"Blue", "Yellow", "Red", "Purple"};

    /** Share of each faction colour in the map area (index 4 = total coverage of the area). */
    public static float[] factionShares(Frame f) {
        int[] n = new int[4];
        int total = 0;
        int step = Math.max(1, f.w / 270);
        for (int y = f.sy(330); y < f.sy(1650); y += step) {
            for (int x = 0; x < f.w; x += step) {
                total++;
                int r = f.r(x, y), g = f.g(x, y), b = f.b(x, y), best = -1, bd = 55 * 55;
                for (int i = 0; i < 4; i++) {
                    int dr = r - FACTION_RGB[i][0], dg = g - FACTION_RGB[i][1], db = b - FACTION_RGB[i][2];
                    int d = dr * dr + dg * dg + db * db;
                    if (d < bd) { bd = d; best = i; }
                }
                if (best >= 0) n[best]++;
            }
        }
        int owned = n[0] + n[1] + n[2] + n[3];
        float[] out = new float[5];
        for (int i = 0; i < 4; i++) out[i] = owned == 0 ? 0 : n[i] / (float) owned;
        out[4] = total == 0 ? 0 : owned / (float) total;
        return out;
    }

    /** Island Goldrush map: dark top bar plus mostly faction-coloured territory. */
    public static boolean isGoldrushMap(Frame f) {
        int[] top = patch(f, new float[]{700, 60});
        if (top[0] > 90 || top[1] > 90 || top[2] > 110) return false;
        float[] s = factionShares(f);
        int present = 0;
        for (int i = 0; i < 4; i++) if (s[i] > 0.04f) present++;
        return s[4] > 0.30f && present >= 2;
    }

    // ------------------------------------------------------------- Zobo Shooter
    /**
     * Any Zobo Shooter arena, recognised from the Enrage and Lock On buttons at the bottom
     * right, which never move and which the overlay panel at the top can't hide.
     */
    /** {Enrage flame coverage, Lock On ring coverage} - for the debug log. */
    public static float[] zoboButtonScores(Frame f) {
        float flame = coverage(f, 790, 1495, 870, 1590,
                (r, g, b) -> r > 200 && g > 90 && g < 235 && b < 110);
        float ring = coverage(f, 785, 1700, 875, 1790,
                (r, g, b) -> b > 170 && b - g > 45 && r > 110);
        return new float[]{flame, ring};
    }

    public static boolean isZoboArena(Frame f) {
        // Orange/yellow flame of the Enrage icon and purple ring of the Lock On icon.
        float[] sc = zoboButtonScores(f);
        float flame = sc[0], ring = sc[1];
        // arenas measure ~0.21-0.26 flame and ~0.30 ring; full-screen transitions are 1.0 flame
        return flame > 0.12f && flame < 0.6f && ring > 0.15f && ring < 0.6f
                && !isGoldrushMap(f);              // its League button has similar colours
    }

    /** The yellow multiplier badge at the top is visible (i.e. not covered by the panel). */
    public static boolean badgeVisible(Frame f) {
        int[] a = patch(f, new float[]{530, 135}), b = patch(f, new float[]{640, 135});
        return a[0] > 200 && a[1] > 170 && b[0] > 200 && b[1] > 170;
    }

    /** White-text mask of the arena title, pooled to a coarse grid (TITLE_R x TITLE_C). */
    static final int TITLE_R = 6, TITLE_C = 36;

    public static boolean[] titleMask(Frame f) {
        int x0 = f.sx(160), x1 = f.sx(490), y0 = f.sy(110), y1 = f.sy(162);
        boolean[] m = new boolean[TITLE_R * TITLE_C];
        for (int r = 0; r < TITLE_R; r++) {
            for (int c = 0; c < TITLE_C; c++) {
                int ya = y0 + (y1 - y0) * r / TITLE_R, yb = y0 + (y1 - y0) * (r + 1) / TITLE_R;
                int xa = x0 + (x1 - x0) * c / TITLE_C, xb = x0 + (x1 - x0) * (c + 1) / TITLE_C;
                int n = 0, w = 0;
                for (int y = ya; y < Math.max(yb, ya + 1); y++) {
                    for (int x = xa; x < Math.max(xb, xa + 1); x++) {
                        n++;
                        if (f.r(x, y) > 215 && f.g(x, y) > 215 && f.b(x, y) > 215) w++;
                    }
                }
                m[r * TITLE_C + c] = w > n * 0.22f;
            }
        }
        return m;
    }

    /** Title mask of "Trozobo Arena" (filled in from the user's screenshot). */
    static final String TROZOBO_TITLE_STR =
            "...................................." +
            ".###...........#.......#............" +
            "..#.#######.##.##.##..#####.#######." +
            "..#.#.#.#.##########..#########.###." +
            "..#.#.########.##.##..#.#######.###." +
            "....................................";
    public static boolean[] TROZOBO_TITLE_ARR() { return TROZOBO_TITLE; }
    static final boolean[] TROZOBO_TITLE = new boolean[TITLE_R * TITLE_C];
    static {
        for (int i = 0; i < TROZOBO_TITLE.length; i++) TROZOBO_TITLE[i] = TROZOBO_TITLE_STR.charAt(i) == '#';
    }

    /** Title mask of "Vienzobo Arena" (from the user's Shaman recording). */
    static final String VIENZOBO_TITLE_STR =
            "...................................." +
            "#.##............#.......##.........." +
            "#.##.##########.######..##.#######.#" +
            "##########.#.####.##.#.###.#########" +
            "##.############.######.#.###.###.###" +
            "....................................";
    static final boolean[] VIENZOBO_TITLE = new boolean[TITLE_R * TITLE_C];
    static {
        for (int i = 0; i < VIENZOBO_TITLE.length; i++) VIENZOBO_TITLE[i] = VIENZOBO_TITLE_STR.charAt(i) == '#';
    }

    /** True when the title area shows readable white text (not covered by the panel). */
    public static boolean titleReadable(boolean[] mask) {
        int n = 0;
        for (boolean b : mask) if (b) n++;
        return n >= 25;
    }

    // Zobo Shooter controls (reference coordinates)
    public static final float[] P_ZOBO_EXIT = {461, 1940};     // X at the bottom of an arena
    public static final float[] P_ZOBO_START = {530, 1920};    // Start Now in the lobby
    public static final float[] P_LOCK_ON = {830, 1745};
    public static final float[] P_ENRAGE = {830, 1560};

    /** Boss portrait above the Enrage button: 0 = none, 1 = some other boss, 2 = Shaman. */
    public static int bossPortrait(Frame f) {
        float red = coverage(f, 775, 1320, 923, 1500, (r, g, b) -> r > 180 && g < 80 && b < 90);
        if (red < 0.06f) return 0;
        float orange = coverage(f, 800, 1350, 905, 1470,
                (r, g, b) -> r > 215 && g > 140 && g < 215 && b < 90);
        float green = coverage(f, 800, 1350, 905, 1470, (r, g, b) -> g > 110 && g > r + 15 && b < 130);
        if (orange >= 0.03f && green < 0.06f) return 2;     // orange tiki mask
        return 1;                                            // green face or anything else
    }

    public static float titleSimilarity(boolean[] a, boolean[] b) {
        int inter = 0, union = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i] || b[i]) union++;
            if (a[i] && b[i]) inter++;
        }
        return union == 0 ? 0 : inter / (float) union;
    }

    /** True only in Trozobo Arena (the 1x room). */
    public static boolean isTrozobo(Frame f) {
        return isZoboArena(f) && (!badgeVisible(f)
                || titleSimilarity(titleMask(f), TROZOBO_TITLE) > 0.75f);
    }

    /** Finds the best Zobo to shoot (densest dark outlines) inside the arena, avoiding pedestals. */
    public interface Skip { boolean skip(float refX, float refY); }

    public static float[] zoboTarget(Frame f) { return zoboTarget(f, null); }

    /** Darkest Zobo-sized spot in the play area, skipping cells under the app's panel. */
    public static float[] zoboTarget(Frame f, Skip skipCell) {
        final int cell = 46;
        float best = 0;
        float[] at = null;
        for (int gy = 600; gy + cell <= 1420; gy += cell) {
            for (int gx = 70; gx + cell <= 860; gx += cell) {
                float cx = gx + cell / 2f, cy = gy + cell / 2f;
                if (cx < 165 && cy > 830 && cy < 1130) continue;        // left player's pedestal
                if (cx > 760 && cy > 840 && cy < 1130) continue;        // right player's pedestal
                if (cx > 235 && cx < 705 && cy > 1285) continue;        // your own pedestal
                if (skipCell != null && (skipCell.skip(gx, gy) || skipCell.skip(gx + cell, gy)
                        || skipCell.skip(gx, gy + cell) || skipCell.skip(gx + cell, gy + cell))) continue;
                int x0 = f.sx(gx), x1 = f.sx(gx + cell), y0 = f.sy(gy), y1 = f.sy(gy + cell);
                int n = 0, dark = 0;
                for (int y = y0; y < y1; y += 2) {
                    for (int x = x0; x < x1; x += 2) {
                        n++;
                        if (f.r(x, y) < 75 && f.g(x, y) < 75 && f.b(x, y) < 75) dark++;
                    }
                }
                float d = n == 0 ? 0 : dark / (float) n;
                if (d > best) { best = d; at = new float[]{cx, cy}; }
            }
        }
        lastTargetDark = best;
        return best >= 0.15f ? at : null;
    }

    /** Darkness of the best spot zoboTarget found last time (needs >= 0.15) - for the log. */
    public static volatile float lastTargetDark;

    /**
     * Zobo Shooter lobby: returns the selected arena (0 = Trozobo, 7 = Vienzobo) from the
     * row of 8 dots, or -1 if this isn't the lobby.
     */
    public static int zoboLobbyArena(Frame f) {
        int[] s1 = patch(f, new float[]{530, 1920}), s2 = patch(f, new float[]{300, 1920});
        boolean startBtn = s1[0] > 200 && s1[1] > 160 && s1[2] < 70 && s2[0] > 200 && s2[1] > 160 && s2[2] < 70;
        if (!startBtn) return -1;
        int sel = -1;
        for (int i = 0; i < 8; i++) {
            int[] d = patch(f, new float[]{288 + 50.3f * i, 1440});
            boolean yellow = d[0] > 210 && d[1] > 180 && d[2] < 70;
            boolean purple = d[0] < 120 && d[1] < 80 && d[2] > 130;
            if (yellow) {
                if (sel >= 0) return -1;      // more than one lit: not the selector
                sel = i;
            } else if (!purple) return -1;
        }
        return sel;
    }

    // ------------------------------------------------------------ Treasure Hunt
    static boolean isDirt(int r, int g, int b) {
        return Math.abs(r - 102) + Math.abs(g - 69) + Math.abs(b - 79) < 42;
    }

    static boolean isTileColor(int r, int g, int b) {
        boolean blue = b > 170 && g > 140 && r < 170;
        boolean purple = b > 170 && r > 90 && r < 200 && g < 160 && b - g > 40;
        return blue || purple;
    }

    /**
     * Treasure Hunt board: the dig area is made only of blue/purple tiles, their dark outlines
     * and mauve dirt (plus whatever has been dug up). Works for 5x5, 6x6 and 7x7.
     */
    public static boolean isTreasureBoard(Frame f) {
        int tot = 0, dirt = 0, tile = 0, outline = 0;
        for (float y = 925; y < 1585; y += 22) {
            for (float x = 140; x < 790; x += 20) {
                int X = f.sx(x), Y = f.sy(y);
                int r = f.r(X, Y), g = f.g(X, Y), b = f.b(X, Y);
                tot++;
                if (isDirt(r, g, b)) dirt++;
                else if (isTileColor(r, g, b)) tile++;
                else if (r < 40 && g < 95 && b < 125) outline++;
            }
        }
        float d = dirt / (float) tot, t = tile / (float) tot, o = outline / (float) tot;
        return d > 0.04f && t > 0.08f && d + t + o > 0.72f;
    }

    public enum Screen { FISHING, PINBALL, GOLDRUSH, ZOBO, TREASURE, OTHER }

    /** Which game screen is showing (used for automatic mode switching). */
    public static Screen screenOf(Frame f) {
        if (isTreasureBoard(f)) return Screen.TREASURE;
        if (isPinballScreen(f)) return Screen.PINBALL;
        if (isGoldrushMap(f)) return Screen.GOLDRUSH;   // before fishing: map colours can fool it
        if (isZoboArena(f) || zoboLobbyArena(f) >= 0) return Screen.ZOBO;   // arena or its lobby
        State s = stateOf(f, null);
        if (s != State.UNKNOWN) return Screen.FISHING;
        return Screen.OTHER;
    }

    static boolean isWhite(int[] c) { return c[0] > 225 && c[1] > 225 && c[2] > 215; }

    public static boolean isLuckPopup(Frame f) {
        int[] t = patch(f, P_LUCK_TITLE);
        return isWhite(patch(f, P_LUCK_WHITE1)) && isWhite(patch(f, P_LUCK_WHITE2))
                && t[2] > 130 && t[2] - t[0] > 40 && t[1] < 120;
    }

    /**
     * Counts rows in the Luck Level popup that have a timer (clock icon) - i.e. active
     * scattered baits. Felicia's Rod has no timer, so it isn't counted.
     */
    public static int countBaitRows(Frame f) {
        int x0 = f.sx(700), x1 = f.sx(726);
        int y0 = f.sy(1000), y1 = f.sy(1800);
        int minRun = Math.max(2, f.sy(18) - f.sy(0));
        int rows = 0, run = 0;
        for (int y = y0; y < y1; y++) {
            boolean hit = false;
            for (int x = x0; x < x1 && !hit; x++) {
                int r = f.r(x, y), g = f.g(x, y), b = f.b(x, y);
                hit = b > 130 && b - r > 45 && r < 140 && g < 125;
            }
            if (hit) run++;
            else {
                if (run >= minRun) rows++;
                run = 0;
            }
        }
        if (run >= minRun) rows++;
        return rows;
    }

    public static State stateOf(Frame f, Bar[] barOut) {
        if (isLuckPopup(f)) return State.LUCK_POPUP;
        int[] btn = patch(f, P_BTN_SAMPLE);
        if (isCardPurple(patch(f, P_CARD_L)) && isCardPurple(patch(f, P_CARD_R))
                && btn[0] < 110 && btn[1] < 60) return State.CATCH;
        if (isGreen(btn) && (bagPopupOpen(f) || scatterAvailable(f))) return State.BAIT_POPUP;
        if (isGreen(btn)) return State.IDLE;
        if (isGrey(btn)) return State.WAITING;
        if (isPurple(btn)) {
            Bar bar = findBar(f);
            if (bar != null) {
                if (barOut != null) barOut[0] = bar;
                return State.MINIGAME;
            }
            int[] p = patch(f, P_REEL_PANEL);
            if (p[2] > 120 && p[1] < 110 && p[2] > p[0]) return State.REEL;
            return State.HOOKED;
        }
        return State.UNKNOWN;
    }
}
