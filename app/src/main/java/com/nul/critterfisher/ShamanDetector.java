package com.nul.critterfisher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.opencv.android.OpenCVLoader;
import org.opencv.android.Utils;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.InputStream;

/**
 * Finds the Shaman by shape (OpenCV template matching), three ways:
 *  - marker: its face inside the red pointer at the left/right screen edge. The pointer pulses,
 *    so it is tried at many sizes, but only along the edges;
 *  - sprite: its face while it walks across the arena, facing either way;
 *  - flash: its mask while it is being shot, when it turns solid red and its colours are useless.
 * Templates are at a 720-px-wide scale. Measured on recorded hunts: marker and sprite 0.69-0.96
 * (everything else <= 0.55), flash 0.71-0.96 (everything else <= 0.64).
 */
public class ShamanDetector {
    static final double WORK = 0.35;                      // 720-wide reference -> 252-wide work image (fast)
    static final double[] MARKER_SCALES = {0.68, 0.74, 0.80, 0.86, 0.92, 0.98, 1.04, 1.10, 1.16};
    static final double[] SPRITE_SCALES = {0.75, 0.9, 1.05, 1.2};
    /** Width of the strip at each side where pointers show up, in work pixels. */
    static final int EDGE = 70;
    static final int TOP = 170, BOTTOM = 1450;            // arena area at the 720-wide scale
    public static final float THRESHOLD = 0.60f;          // "decent" match
    public static final float STRONG = 0.66f;             // one of these is enough

    static final double FLASH_WORK = 0.4;                 // the flash needs a little more detail
    static final double[] FLASH_SCALES = {0.88, 1.0, 1.12};
    static final float FLASH_MIN = 0.70f, FLASH_STRONG = 0.76f;

    private final Mat[] marker, sprite, flash, ring;
    private byte[] flashRow = new byte[0];
    private final Mat rgba = new Mat(), rgb = new Mat(), small = new Mat(), result = new Mat();
    public volatile float lastScore = 0;
    public volatile long lastMs = 0;
    public volatile int lastX = -1, lastY = -1;          // reference coords of the best match
    private float best;
    private int bx, by;                                   // best match, at the 720-wide scale

    public static ShamanDetector create(Context c) {
        try {
            if (!OpenCVLoader.initLocal()) return null;
            return new ShamanDetector(c);
        } catch (Throwable t) {
            return null;
        }
    }

    private ShamanDetector(Context c) throws Exception {
        marker = load(c, "shaman_portrait.png", Imgproc.COLOR_RGBA2RGB, WORK, MARKER_SCALES, false);
        sprite = load(c, "shaman_sprite.png", Imgproc.COLOR_RGBA2RGB, WORK, SPRITE_SCALES, true);
        flash = load(c, "shaman_flash_face.png", Imgproc.COLOR_RGBA2GRAY, FLASH_WORK, FLASH_SCALES, true);
        ring = load(c, "lockon_ring.png", Imgproc.COLOR_RGBA2GRAY, RING_WORK, new double[]{1}, false);
    }

    /** The template at each scale, and mirrored as well if it can face both ways. */
    private static Mat[] load(Context c, String name, int color, double work, double[] scales, boolean mirror)
            throws Exception {
        Bitmap b;
        try (InputStream in = c.getAssets().open(name)) { b = BitmapFactory.decodeStream(in); }
        Mat t = new Mat();
        Utils.bitmapToMat(b, t);                              // RGBA
        Imgproc.cvtColor(t, t, color);
        int each = mirror ? 2 : 1;
        Mat[] out = new Mat[scales.length * each];
        for (int k = 0; k < scales.length; k++) {
            Mat s = new Mat();
            double f = work * scales[k];
            Imgproc.resize(t, s, new Size(Math.max(4, (int) (t.cols() * f)), Math.max(4, (int) (t.rows() * f))),
                    0, 0, Imgproc.INTER_AREA);
            out[k * each] = s;
            if (mirror) {
                Mat m = new Mat();
                Core.flip(s, m, 1);
                out[k * each + 1] = m;
            }
        }
        return out;
    }

    /** Best match score (0..1) for the Shaman in this frame's arena area. */
    public synchronized float score(Detect.Frame f) {
        long t0 = System.nanoTime();
        try { return scoreInner(f); } finally { lastMs = (System.nanoTime() - t0) / 1_000_000L; }
    }

    /** Brightness of the red hit-flash, black everywhere else, w x h pixels. */
    private Mat flashImage(Detect.Frame f, int w, int h) {
        if (flashRow.length != f.w * f.h) flashRow = new byte[f.w * f.h];
        for (int y = 0, i = 0; y < f.h; y++) {
            for (int x = 0; x < f.w; x++, i++) {
                int r = f.r(x, y), g = f.g(x, y), b = f.b(x, y);
                flashRow[i] = g < 70 && b < 70 && r > g + 15 ? (byte) r : 0;
            }
        }
        Mat full = new Mat(f.h, f.w, CvType.CV_8UC1), out = new Mat();
        full.put(0, 0, flashRow);
        Imgproc.resize(full, out, new Size(w, h), 0, 0, Imgproc.INTER_AREA);
        full.release();
        return out;
    }

    /** Best match of any template in this part of an image; keeps it if it beats the best so far. */
    private float match(Mat image, Rect area, Mat[] templates, double work, boolean keep) {
        Mat part = image.submat(area);
        float top = 0;
        for (Mat t : templates) {
            if (t.rows() >= part.rows() || t.cols() >= part.cols()) continue;
            Imgproc.matchTemplate(part, t, result, Imgproc.TM_CCOEFF_NORMED);
            Core.MinMaxLocResult mm = Core.minMaxLoc(result);
            if (mm.maxVal <= top) continue;
            top = (float) mm.maxVal;
            if (keep && top > best) {
                best = top;
                bx = (int) ((mm.maxLoc.x + area.x) / work);
                by = (int) ((mm.maxLoc.y + area.y) / work);
            }
        }
        part.release();
        return top;
    }

    static final double RING_WORK = 0.375;
    private byte[] ringRow = new byte[0];

    /**
     * The Lock On crosshair: {match score, x, y} of its centre at the 720-wide scale. It sits on the
     * target's chest and hides the Shaman's face. On recorded fights 0.36-0.71, else <= 0.39.
     */
    public synchronized float[] crosshair(Detect.Frame f) {
        int pad = f.w / 12, y0 = (int) (f.h * 0.1085), y1 = (int) (f.h * 0.93), w = f.w + 2 * pad, h = y1 - y0;
        if (ringRow.length != w * h) ringRow = new byte[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < f.w; x++) {
                int r = f.r(x, y + y0), g = f.g(x, y + y0), b = f.b(x, y + y0);
                ringRow[y * w + x + pad] = r > 235 && g > 215 && b > 185 && r - b >= 8 && r - b < 70
                        ? (byte) 255 : 0;         // its cream colour; padded so half a ring still fits
            }
        }
        double k = 720.0 / f.w * RING_WORK;
        Mat full = new Mat(h, w, CvType.CV_8UC1), s = new Mat();
        full.put(0, 0, ringRow);
        Imgproc.resize(full, s, new Size((int) (w * k), (int) (h * k)), 0, 0, Imgproc.INTER_AREA);
        full.release();
        Imgproc.matchTemplate(s, ring[0], result, Imgproc.TM_CCOEFF_NORMED);
        s.release();
        Core.MinMaxLocResult mm = Core.minMaxLoc(result);
        double toRef = 720.0 / f.w;
        return new float[]{(float) mm.maxVal,
                (float) ((mm.maxLoc.x + ring[0].cols() / 2.0) / RING_WORK - pad * toRef),
                (float) ((mm.maxLoc.y + ring[0].rows() / 2.0) / RING_WORK + y0 * toRef)};
    }

    /** Quick look for the edge pointer only: a fraction of the time of a full score. */
    public synchronized float edgeScore(Detect.Frame f) {
        shrink(f);
        best = 0;
        matchEdges();
        return best;
    }

    private void matchEdges() {
        int top = (int) (TOP * WORK), h = Math.min(small.rows(), (int) (BOTTOM * WORK)) - top;
        match(small, new Rect(0, top, EDGE, h), marker, WORK, true);
        if (best < STRONG) match(small, new Rect(small.cols() - EDGE, top, EDGE, h), marker, WORK, true);
    }

    /** Fills `small` with the frame's colours at the work scale. */
    private void shrink(Detect.Frame f) {
        if (rgba.rows() != f.h || rgba.cols() != f.stride / 4) {
            rgba.release();
            rgba.create(f.h, f.stride / 4, CvType.CV_8UC4);
        }
        rgba.put(0, 0, f.data);
        Mat view = rgba.submat(0, f.h, 0, f.w);
        Imgproc.cvtColor(view, rgb, Imgproc.COLOR_RGBA2RGB);
        view.release();
        // to the 720-wide reference scale, then to the work scale
        double toRef = 720.0 / f.w;
        Imgproc.resize(rgb, small, new Size((int) (f.w * toRef * WORK), (int) (f.h * toRef * WORK)),
                0, 0, Imgproc.INTER_AREA);
    }

    private float scoreInner(Detect.Frame f) {
        shrink(f);
        double toRef = 720.0 / f.w;
        best = 0;
        bx = by = -1;
        int w = small.cols(), top = (int) (TOP * WORK), h = Math.min(small.rows(), (int) (BOTTOM * WORK)) - top;
        matchEdges();
        if (best < STRONG) match(small, new Rect(0, top, w, h), sprite, WORK, true);
        if (best < STRONG) {
            Mat red = flashImage(f, (int) (f.w * toRef * FLASH_WORK), (int) (f.h * toRef * FLASH_WORK));
            int ft = (int) (TOP * FLASH_WORK), fh = Math.min(red.rows(), (int) (BOTTOM * FLASH_WORK)) - ft;
            float s = match(red, new Rect(0, ft, red.cols(), fh), flash, FLASH_WORK, false);
            // its own scale: clear flashes count as strong, the rest as a plain match (two needed)
            if (s >= FLASH_STRONG) best = Math.max(best, s);
            else if (s >= FLASH_MIN) best = Math.max(best, THRESHOLD);
            red.release();
        }
        lastScore = best;
        // to reference (923 x 1999) coordinates for display / logs
        lastX = bx < 0 ? -1 : (int) (bx * Detect.REF_W / 720.0);
        lastY = by < 0 ? -1 : (int) (by * Detect.REF_H / 1560.0);
        return best;
    }
}
