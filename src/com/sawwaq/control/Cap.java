package com.sawwaq.control;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/** One screen grab, on demand, from the MediaProjection the user consented to. */
public class Cap {

    private final MediaProjection projection;
    private final ImageReader reader;
    private final VirtualDisplay display;
    private final HandlerThread thread;
    private final Handler handler;
    private final int w, h;
    private volatile boolean closed;

    public Cap(Context c, MediaProjection p) {
        this.projection = p;
        WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        this.w = m.widthPixels;
        this.h = m.heightPixels;
        this.thread = new HandlerThread("sawwaq-cap");
        this.thread.start();
        this.handler = new Handler(thread.getLooper());
        this.reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        this.display = projection.createVirtualDisplay("sawwaq", w, h, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
    }

    /** Latest frame as a base64 JPEG, longest side capped at maxDim. Null if nothing is available. */
    public String jpeg(int maxDim, int quality) {
        if (closed) return null;
        Image img = null;
        Bitmap bmp = null;
        try {
            img = reader.acquireLatestImage();
            if (img == null) return null;
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int rowStride = plane.getRowStride();
            int pixelStride = plane.getPixelStride();
            int rowPadding = rowStride - pixelStride * w;
            int bw = w + rowPadding / pixelStride;
            bmp = Bitmap.createBitmap(bw, h, Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(buf);
            if (bw != w) bmp = Bitmap.createBitmap(bmp, 0, 0, w, h);
            int longSide = Math.max(bmp.getWidth(), bmp.getHeight());
            if (longSide > maxDim) {
                float s = maxDim / (float) longSide;
                Bitmap small = Bitmap.createScaledBitmap(bmp,
                        Math.max(1, (int) (bmp.getWidth() * s)),
                        Math.max(1, (int) (bmp.getHeight() * s)), true);
                bmp.recycle();
                bmp = small;
            }
            if (isBlack(bmp)) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out);
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        } finally {
            if (img != null) img.close();
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        }
    }

    /** True when the frame is essentially black: the system blanks capture while it protects content. */
    private static boolean isBlack(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int lit = 0, sampled = 0;
        for (int y = 0; y < h; y += Math.max(1, h / 12)) {
            for (int x = 0; x < w; x += Math.max(1, w / 12)) {
                int c = b.getPixel(x, y);
                int lum = ((c >> 16) & 0xff) + ((c >> 8) & 0xff) + (c & 0xff);
                if (lum > 36) lit++;
                sampled++;
            }
        }
        return sampled > 0 && lit == 0;
    }

    public void stop() {
        closed = true;
        try { if (display != null) display.release(); } catch (Throwable ignored) { }
        try { if (reader != null) reader.close(); } catch (Throwable ignored) { }
        try { if (projection != null) projection.stop(); } catch (Throwable ignored) { }
        try { if (thread != null) thread.quitSafely(); } catch (Throwable ignored) { }
    }
}
