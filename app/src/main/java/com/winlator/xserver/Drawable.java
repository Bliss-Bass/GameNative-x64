package com.winlator.xserver;

import android.graphics.Bitmap;

import com.winlator.core.Callback;
import com.winlator.math.Mathf;
import com.winlator.renderer.AHBImage;
import com.winlator.renderer.GPUImage;
import com.winlator.renderer.Texture;
import com.winlator.renderer.NativeTexture;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class Drawable extends XResource {
    private static boolean DRAWABLE_FOR_ASR = false;
    private ByteBuffer data;
    public short height;
    private boolean offscreenStorage;
    private Callback<Drawable> onDestroyListener;
    private Runnable onDrawListener;
    public final Object renderLock;
    private Texture texture;
    private boolean useSharedData;
    public final Visual visual;
    public short width;

    private static native void copyArea(short s, short s2, short s3, short s4, short s5, short s6, short s7, short s8, ByteBuffer byteBuffer, ByteBuffer byteBuffer2, boolean needsSwapRB);

    private static native void copyAreaOp(short s, short s2, short s3, short s4, short s5, short s6, short s7, short s8, ByteBuffer byteBuffer, ByteBuffer byteBuffer2, int i, boolean needsSwapRB);

    private static native void drawAlphaMaskedBitmap(byte b, byte b2, byte b3, byte b4, byte b5, byte b6, ByteBuffer byteBuffer, ByteBuffer byteBuffer2, ByteBuffer byteBuffer3);

    private static native void drawBitmap(short s, short s2, ByteBuffer byteBuffer, ByteBuffer byteBuffer2);

    private static native void drawLine(short s, short s2, short s3, short s4, int i, short s5, short s6, ByteBuffer byteBuffer, boolean needsSwapRB);

    private static native void fillRect(short s, short s2, short s3, short s4, int i, short s5, ByteBuffer byteBuffer, boolean needsSwapRB);

    private static native void fromBitmap(Bitmap bitmap, ByteBuffer byteBuffer);

    // The raster helpers store X11's BGRA byte order, while an AHardwareBuffer-backed
    // drawable holds RGBA. A copy therefore has to swap R and B exactly when the two
    // ends disagree; swapping on both ends, or on neither, would be a no-op done twice.
    private static boolean isRgbaBacked(Texture texture) {
        return texture instanceof AHBImage;
    }

    private boolean isRgbaBacked() {
        return isRgbaBacked(this.texture);
    }

    public static void DRAWABLE_ASR_MODE(boolean value) {
        DRAWABLE_FOR_ASR = value;
    }

    public static boolean IS_ASR() {
        return DRAWABLE_FOR_ASR;
    }

    static {
        try {
            System.loadLibrary("winlator_11");
        } catch (UnsatisfiedLinkError e) {
            // Host JVM / Robolectric unit tests do not ship Android NDK jniLibs on
            // java.library.path. Raster natives are unused by those tests; device
            // loads still require a real libwinlator_11.so in the APK.
        }
    }

    public Drawable(int id, int width, int height, Visual visual) {
        super(id);
        this.texture = new Texture();
        this.offscreenStorage = false;
        this.renderLock = new Object();
        this.width = (short)width;
        this.height = (short)height;
        this.visual = visual;

        if (Drawable.DRAWABLE_FOR_ASR) {
            AHBImage g = new AHBImage((short) width, (short) height);
            this.texture = g;
            this.data = g.getVirtualData();
        } else {
            this.data = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
        }
    }

    /**
     * A drawable whose pixels live in memory the client wrote and still owns, which is what
     * MIT-SHM's CreatePixmap asks for. Nothing is allocated here and the buffer has to outlive the
     * drawable, which a shared segment does until the client detaches it.
     *
     * The AHardwareBuffer path the other constructor can take is deliberately not taken: that
     * texture reads its own memory, so pointing this drawable at a segment would leave the texture
     * showing pixels nobody wrote.
     */
    public Drawable(int id, int width, int height, Visual visual, ByteBuffer sharedData) {
        super(id);
        this.texture = new Texture();
        this.offscreenStorage = false;
        this.renderLock = new Object();
        this.width = (short)width;
        this.height = (short)height;
        this.visual = visual;
        this.data = sharedData;
        this.useSharedData = true;
    }

    public static Drawable fromBitmap(Bitmap bitmap) {
        Drawable drawable = new Drawable(0, bitmap.getWidth(), bitmap.getHeight(), null);
        fromBitmap(bitmap, drawable.data);
        return drawable;
    }

    public boolean isOffscreenStorage() {
        return this.offscreenStorage;
    }

    public void setOffscreenStorage(boolean offscreenStorage) {
        this.offscreenStorage = offscreenStorage;
    }

    public Texture getTexture() {
        return texture;
    }

    public void setTexture(Texture texture) {
        if (texture instanceof NativeTexture) data = ((NativeTexture)texture).getVirtualData();
        this.texture = texture;
    }

    public ByteBuffer getData() {
        return data;
    }

    // Alias for {@link #getData()}. Added to mirror the API expected by
    // {@code com.winlator.renderer.VulkanRenderer} (ported from Winlator-Ludashi),
    // which uses {@code getBuffer()}. Keeping the alias avoids diverging from upstream.
    public ByteBuffer getBuffer() {
        return data;
    }

    public boolean isDirectScanout() {
        return directScanout;
    }

    public void setDirectScanout(boolean directScanout) {
        this.directScanout = directScanout;
    }

    private boolean directScanout = false;

    /**
     * When true, CPU uploads from this drawable force alpha to opaque (XRGB/LINEAR dma-buf).
     */
    private boolean forceOpaqueAlpha = false;

    public boolean isForceOpaqueAlpha() {
        return forceOpaqueAlpha;
    }

    public void setForceOpaqueAlpha(boolean forceOpaqueAlpha) {
        this.forceOpaqueAlpha = forceOpaqueAlpha;
    }

    public void setData(ByteBuffer data) {
        this.data = data;
    }

    /**
     * Grow/shrink the local pixel store without changing the X id or Java identity.
     * Used by Linux freeform resize so Vulkan keeps the same drawable key and the
     * client is not left talking to a replaced backing store.
     */
    public void reallocate(int newWidth, int newHeight) {
        if (newWidth <= 0 || newHeight <= 0) return;
        if (newWidth == width && newHeight == height) return;
        synchronized (renderLock) {
            if (useSharedData) {
                throw new IllegalStateException("cannot reallocate a shared-memory drawable");
            }
            ByteBuffer previous = this.data;
            int oldWidth = this.width;
            int oldHeight = this.height;
            width = (short) newWidth;
            height = (short) newHeight;
            if (Drawable.DRAWABLE_FOR_ASR) {
                AHBImage g = new AHBImage((short) newWidth, (short) newHeight);
                this.texture = g;
                this.data = g.getVirtualData();
                // Opaque white — zeroed buffers show as a black strip beside GTK content that
                // has not yet painted the full ConfigureNotify size (common after freeform resize).
                fillOpaqueWhite();
            } else {
                this.texture = new Texture();
                this.data = ByteBuffer.allocateDirect(newWidth * newHeight * 4).order(ByteOrder.LITTLE_ENDIAN);
                // Keep the last painted frame scaled to the new size so freeform resize
                // does not flash a blank/white buffer before the guest Expose redraw.
                if (previous != null && oldWidth > 0 && oldHeight > 0) {
                    scaleCopy(previous, oldWidth, oldHeight, this.data, newWidth, newHeight);
                    forceUpdate();
                } else {
                    fillOpaqueWhite();
                }
            }
        }
    }

    private static void scaleCopy(
            ByteBuffer src, int srcW, int srcH, ByteBuffer dst, int dstW, int dstH) {
        src.rewind();
        dst.clear();
        for (int y = 0; y < dstH; y++) {
            int sy = y * srcH / dstH;
            int srcRow = sy * srcW * 4;
            int dstRow = y * dstW * 4;
            for (int x = 0; x < dstW; x++) {
                int sx = x * srcW / dstW;
                int si = srcRow + sx * 4;
                int di = dstRow + x * 4;
                dst.put(di, src.get(si));
                dst.put(di + 1, src.get(si + 1));
                dst.put(di + 2, src.get(si + 2));
                dst.put(di + 3, src.get(si + 3));
            }
        }
        src.rewind();
        dst.rewind();
    }

    private void fillOpaqueWhite() {
        if (data == null) return;
        // X11 raster path stores BGRA; opaque white is FF FF FF FF either way.
        byte[] row = new byte[Math.min(data.capacity(), width * 4)];
        for (int i = 0; i + 3 < row.length; i += 4) {
            row[i] = (byte) 0xFF;
            row[i + 1] = (byte) 0xFF;
            row[i + 2] = (byte) 0xFF;
            row[i + 3] = (byte) 0xFF;
        }
        data.clear();
        while (data.hasRemaining()) {
            int n = Math.min(row.length, data.remaining());
            data.put(row, 0, n);
        }
        data.rewind();
        forceUpdate();
    }

    /**
     * Detach a flipped Present/DRI3 GPU texture and restore a local opaque-white
     * buffer at the current drawable size. Used when an undersized Present arrives
     * after freeform resize — stretching the stale pixmap shows ghost UI.
     */
    public void restoreLocalOpaqueWhite() {
        if (useSharedData) return;
        synchronized (renderLock) {
            directScanout = false;
            if (Drawable.DRAWABLE_FOR_ASR) {
                AHBImage g = new AHBImage(width, height);
                this.texture = g;
                this.data = g.getVirtualData();
            } else {
                this.texture = new Texture();
                this.data = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
            }
            fillOpaqueWhite();
        }
    }

    private short getStride() {
        return texture instanceof NativeTexture ? ((NativeTexture)texture).getStride() : width;
    }

    public Runnable getOnDrawListener() {
        return onDrawListener;
    }

    public void setOnDrawListener(Runnable onDrawListener) {
        this.onDrawListener = onDrawListener;
    }

    public Callback<Drawable> getOnDestroyListener() {
        return onDestroyListener;
    }

    public void setOnDestroyListener(Callback<Drawable> onDestroyListener) {
        this.onDestroyListener = onDestroyListener;
    }

    public void drawImage(short srcX, short srcY, short dstX, short dstY, short width, short height, byte depth, ByteBuffer data, short totalWidth, short totalHeight) {
        ByteBuffer byteBuffer = this.data;
        if (byteBuffer == null) {
            return;
        }
        if (depth == 1) {
            drawBitmap(width, height, data, byteBuffer);
        }
        else {
            if (depth == 24 || depth == 32) {
                dstX = (short)Mathf.clamp(dstX, 0, this.width-1);
                dstY = (short)Mathf.clamp(dstY, 0, this.height-1);
                if ((dstX + width) > this.width) width = (short)((this.width - dstX));
                if ((dstY + height) > this.height) height = (short)((this.height - dstY));

                // Incoming X11 image data is always BGRA.
                copyArea(srcX, srcY, dstX, dstY, width, height, totalWidth, this.getStride(), data, this.data, isRgbaBacked());
            }
        }
        this.data.rewind();
        data.rewind();
        forceUpdate();
    }

    public ByteBuffer getImage(short x, short y, short width, short height) {
        ByteBuffer dstData = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
        if (this.data == null) {
            return dstData;
        }
        x = (short)Mathf.clamp(x, 0, this.width-1);
        y = (short)Mathf.clamp(y, 0, this.height-1);
        if ((x + width) > this.width) width = (short)(this.width - x);
        if ((y + height) > this.height) height = (short)(this.height - y);

        // The reply buffer is handed back to an X client, so it has to end up BGRA.
        copyArea(x, y, (short)0, (short)0, width, height, this.getStride(), width, this.data, dstData, isRgbaBacked());

        this.data.rewind();
        dstData.rewind();
        return dstData;
    }

    public void copyArea(short srcX, short srcY, short dstX, short dstY, short width, short height, Drawable drawable) {
        copyArea(srcX, srcY, dstX, dstY, width, height, drawable, GraphicsContext.Function.COPY);
    }

    public void copyArea(short srcX, short srcY, short dstX, short dstY, short width, short height, Drawable drawable, GraphicsContext.Function gcFunction) {
        if (this.data != null && drawable.data != null) {
            dstX = (short)Mathf.clamp(dstX, 0, this.width-1);
            dstY = (short)Mathf.clamp(dstY, 0, this.height-1);
            if ((dstX + width) > this.width) width = (short)(this.width - dstX);
            if ((dstY + height) > this.height) height = (short)(this.height - dstY);

            boolean swapRB = drawable.isRgbaBacked() != this.isRgbaBacked();
            if (gcFunction == GraphicsContext.Function.COPY) {
                copyArea(srcX, srcY, dstX, dstY, width, height, drawable.getStride(), this.getStride(), drawable.data, this.data, swapRB);
            }
            else copyAreaOp(srcX, srcY, dstX, dstY, width, height, drawable.getStride(), this.getStride(), drawable.data, this.data, gcFunction.ordinal(), swapRB);

            this.data.rewind();
            drawable.data.rewind();
            forceUpdate();
        }
    }

    public void fillColor(int color) {
        fillRect(0, 0, width, height, color);
    }

    public void fillRect(int x, int y, int width, int height, int color) {
        if (this.data == null) {
            return;
        }
        x = (short)Mathf.clamp(x, 0, this.width-1);
        y = (short)Mathf.clamp(y, 0, this.height-1);
        if ((x + width) > this.width) width = (short)((this.width - x));
        if ((y + height) > this.height) height = (short)((this.height - y));

        // X11 pixel values arrive in the BGRA order of the drawable's visual.
        fillRect((short)x, (short)y, (short)width, (short)height, color, this.getStride(), this.data, isRgbaBacked());
        this.data.rewind();
        forceUpdate();
    }

    public void drawLines(int color, int lineWidth, short... points) {
        for (int i = 2; i < points.length; i += 2) {
            drawLine(points[i-2], points[i-1], points[i+0], points[i+1], color, (short)lineWidth);
        }
    }

    public void drawLine(int x0, int y0, int x1, int y1, int color, int lineWidth) {
        if (this.data == null) {
            return;
        }
        x0 = Mathf.clamp(x0, 0, width-lineWidth);
        y0 = Mathf.clamp(y0, 0, height-lineWidth);
        x1 = Mathf.clamp(x1, 0, width-lineWidth);
        y1 = Mathf.clamp(y1, 0, height-lineWidth);

        drawLine((short)x0, (short)y0, (short)x1, (short)y1, color, (short)lineWidth, this.getStride(), this.data, isRgbaBacked());

        this.data.rewind();
        forceUpdate();
    }

    /**
     * Core-font ImageText / PolyText: rasterise with Android's monospace onto this drawable.
     * {@code x,y} is the X11 baseline origin. When {@code opaque}, the character cells are
     * filled with {@code background} first (ImageText8); otherwise only the glyphs are drawn.
     */
    public void drawText(int x, int y, String text, int foreground, int background, boolean opaque, Font font) {
        if (this.data == null || text == null || text.isEmpty() || font == null) return;

        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(android.graphics.Typeface.MONOSPACE);
        paint.setTextSize(font.pixelSize);
        paint.setColor(0xff000000 | (foreground & 0xffffff));

        int textWidth = Math.max(1, Math.round(paint.measureText(text)));
        int cellHeight = Math.max(1, font.ascent + font.descent);
        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                textWidth, cellHeight, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
        if (opaque) {
            canvas.drawColor(0xff000000 | (background & 0xffffff));
        } else {
            canvas.drawColor(android.graphics.Color.TRANSPARENT);
        }
        canvas.drawText(text, 0, font.ascent, paint);

        int dstX = x;
        int dstY = y - font.ascent;
        int[] pixels = new int[textWidth * cellHeight];
        bitmap.getPixels(pixels, 0, textWidth, 0, 0, textWidth, cellHeight);
        bitmap.recycle();

        ByteBuffer src = ByteBuffer.allocateDirect(textWidth * cellHeight * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (int pixel : pixels) {
            int a = (pixel >>> 24) & 0xff;
            if (!opaque && a == 0) {
                src.putInt(0);
                continue;
            }
            // Android ARGB → X11 BGRA bytes.
            int r = (pixel >>> 16) & 0xff;
            int g = (pixel >>> 8) & 0xff;
            int b = pixel & 0xff;
            src.put((byte) b);
            src.put((byte) g);
            src.put((byte) r);
            src.put((byte) (opaque ? 0xff : a));
        }
        src.rewind();
        if (!opaque) {
            // Copy only non-transparent glyphs over existing pixels.
            blitGlyphs(dstX, dstY, textWidth, cellHeight, src);
        } else {
            drawImage((short) 0, (short) 0, (short) dstX, (short) dstY,
                    (short) textWidth, (short) cellHeight, (byte) 32, src,
                    (short) textWidth, (short) cellHeight);
        }
    }

    private void blitGlyphs(int dstX, int dstY, int srcW, int srcH, ByteBuffer src) {
        dstX = (short)Mathf.clamp(dstX, 0, this.width - 1);
        dstY = (short)Mathf.clamp(dstY, 0, this.height - 1);
        int copyW = srcW;
        int copyH = srcH;
        if ((dstX + copyW) > this.width) copyW = this.width - dstX;
        if ((dstY + copyH) > this.height) copyH = this.height - dstY;
        if (copyW <= 0 || copyH <= 0) return;

        ByteBuffer dst = this.data;
        int dstStride = this.getStride();
        boolean rgba = isRgbaBacked();
        for (int row = 0; row < copyH; row++) {
            for (int col = 0; col < copyW; col++) {
                int srcIndex = (row * srcW + col) * 4;
                int a = src.get(srcIndex + 3) & 0xff;
                if (a == 0) continue;
                int b = src.get(srcIndex) & 0xff;
                int g = src.get(srcIndex + 1) & 0xff;
                int r = src.get(srcIndex + 2) & 0xff;
                int dstIndex = ((dstY + row) * dstStride + (dstX + col)) * 4;
                if (rgba) {
                    dst.put(dstIndex, (byte) r);
                    dst.put(dstIndex + 1, (byte) g);
                    dst.put(dstIndex + 2, (byte) b);
                    dst.put(dstIndex + 3, (byte) 0xff);
                } else {
                    dst.put(dstIndex, (byte) b);
                    dst.put(dstIndex + 1, (byte) g);
                    dst.put(dstIndex + 2, (byte) r);
                    dst.put(dstIndex + 3, (byte) 0xff);
                }
            }
        }
        dst.rewind();
        forceUpdate();
    }

    public void drawAlphaMaskedBitmap(byte foreRed, byte foreGreen, byte foreBlue, byte backRed, byte backGreen, byte backBlue, Drawable srcDrawable, Drawable maskDrawable) {
        ByteBuffer byteBuffer;
        ByteBuffer byteBuffer2 = this.data;
        if (byteBuffer2 != null && (byteBuffer = srcDrawable.data) != null) {
            ByteBuffer byteBuffer3 = maskDrawable.data;
            if (byteBuffer3 == null) {
                return;
            }
            drawAlphaMaskedBitmap(foreRed, foreGreen, foreBlue, backRed, backGreen, backBlue, byteBuffer, byteBuffer3, byteBuffer2);
            this.data.rewind();
            forceUpdate();
        }
    }

    /**
     * Xlib splits a PutImage larger than the core request limit into back-to-back horizontal
     * bands. Notifying the renderer per band lets it show the top of a new frame over the
     * bottom of the old one (a horizontal tear), so draw notifications are held while a band
     * sequence is in flight and released once by {@link #endDeferredDraw()}.
     *
     * @return a generation number; a band that does not continue the previous one flushes it.
     */
    public int beginSplitBand(int x, int y, int bandWidth, int bandHeight) {
        if (deferDrawNotify && (x != deferNextX || y != deferNextY || bandWidth != deferWidth)) {
            endDeferredDraw();
        }
        deferDrawNotify = true;
        deferNextX = x;
        deferNextY = y + bandHeight;
        deferWidth = bandWidth;
        return ++deferGeneration;
    }

    public boolean isDeferredDrawGeneration(int generation) {
        return deferDrawNotify && deferGeneration == generation;
    }

    public void endDeferredDraw() {
        if (!deferDrawNotify) return;
        deferDrawNotify = false;
        if (drawNotifyPending) {
            drawNotifyPending = false;
            Runnable runnable = this.onDrawListener;
            if (runnable != null) runnable.run();
        }
    }

    private volatile boolean deferDrawNotify = false;
    private volatile boolean drawNotifyPending = false;
    private int deferGeneration = 0;
    private int deferNextX, deferNextY, deferWidth;

    public void forceUpdate() {
        if (!this.offscreenStorage) {
            this.texture.setNeedsUpdate(true);
            if (deferDrawNotify) {
                drawNotifyPending = true;
                return;
            }
            Runnable runnable = this.onDrawListener;
            if (runnable != null) {
                runnable.run();
            }
        }
    }

    public boolean isUseSharedData() {
        return this.useSharedData;
    }

    public void setUseSharedData(boolean useSharedData) {
        this.useSharedData = useSharedData;
    }

    /**
     * Optional dma-buf fd that backs {@link #data} for the DRI3 linear path. Kept open so Present
     * can {@code DMA_BUF_IOCTL_SYNC} before a CPU read; -1 when not applicable (MIT-SHM, etc.).
     */
    private int dmaBufFd = -1;

    public int getDmaBufFd() {
        return dmaBufFd;
    }

    public void setDmaBufFd(int dmaBufFd) {
        this.dmaBufFd = dmaBufFd;
    }

    /** Row pitch in bytes when {@link #data} is a shared/dma-buf mapping; 0 means tightly packed. */
    private int sharedStrideBytes = 0;

    public int getSharedStrideBytes() {
        return sharedStrideBytes;
    }

    public void setSharedStrideBytes(int sharedStrideBytes) {
        this.sharedStrideBytes = sharedStrideBytes;
    }
}
