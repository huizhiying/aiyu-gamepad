package com.huiying.aiyugamepad;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

/**
 * 把截图缩小，并在上面画 0–1000 的坐标网格 + 刻度数字，
 * 让看图模型能直接读出"要点的位置"的归一化坐标。
 */
public class ImageAnnotator {

    public static class Frame {
        public Bitmap annotated;
        public int origW;
        public int origH;
        public boolean mostlyBlack;
        /** 亮度缩略图（约 96 列），用于判断"画面有没有变化" */
        public int[] thumb;
        public int thumbW, thumbH;
    }

    public static Frame annotate(Bitmap src, int maxSide) {
        Frame f = new Frame();
        final int ow = src.getWidth();
        final int oh = src.getHeight();
        f.origW = ow;
        f.origH = oh;
        if (ow <= 0 || oh <= 0) {
            f.annotated = src;
            return f;
        }

        float scale = Math.min(1f, maxSide / (float) Math.max(ow, oh));
        int w = Math.max(1, Math.round(ow * scale));
        int h = Math.max(1, Math.round(oh * scale));

        Bitmap scaled;
        if (w == ow && h == oh) {
            scaled = src.copy(Bitmap.Config.ARGB_8888, true);
        } else {
            scaled = Bitmap.createScaledBitmap(src, w, h, true);
        }
        if (scaled == null) {
            f.annotated = src;
            return f;
        }
        if (scaled.getConfig() != Bitmap.Config.ARGB_8888) {
            Bitmap tmp = scaled.copy(Bitmap.Config.ARGB_8888, true);
            if (tmp != null) {
                if (scaled != src) scaled.recycle();
                scaled = tmp;
            }
        }

        // 粗略判断是否全黑（游戏禁止截屏 / 锁屏时会出现）
        int dark = 0, total = 0;
        int stepX = Math.max(1, w / 24), stepY = Math.max(1, h / 24);
        for (int y = 0; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                int c = scaled.getPixel(x, y);
                int lum = ((c >> 16) & 0xFF) * 3 + ((c >> 8) & 0xFF) * 6 + (c & 0xFF);
                if (lum < 80) dark++;
                total++;
            }
        }
        f.mostlyBlack = total > 0 && (dark / (float) total) > 0.97f;

        // 亮度缩略图（在画网格之前算，免得网格线影响前后帧对比）
        int cols = 96;
        int rows = Math.max(8, Math.round(cols * (float) h / w));
        f.thumb = thumbOf(scaled);
        f.thumbW = cols;
        f.thumbH = rows;

        Bitmap bmp = scaled.copy(Bitmap.Config.ARGB_8888, true);
        if (bmp == null) bmp = scaled;
        else if (scaled != src && scaled != bmp) scaled.recycle();

        Canvas cv = new Canvas(bmp);

        // 网格线
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(Math.max(1f, w / 900f));
        line.setColor(0x8CFF4F98);
        for (int i = 1; i < 10; i++) {
            float x = w * i / 10f;
            cv.drawLine(x, 0, x, h, line);
            float y = h * i / 10f;
            cv.drawLine(0, y, w, y, line);
        }

        // 刻度数字（上边 + 左边）
        float ts = Math.max(13f, w / 58f);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTextSize(ts);
        tp.setTypeface(Typeface.DEFAULT_BOLD);
        tp.setColor(0xFFFFFFFF);

        Paint op = new Paint(tp);
        op.setStyle(Paint.Style.STROKE);
        op.setStrokeWidth(Math.max(2f, ts / 5f));
        op.setStrokeJoin(Paint.Join.ROUND);
        op.setColor(0xD9000000);

        Paint.FontMetrics fm = tp.getFontMetrics();
        float th = fm.descent - fm.ascent;

        for (int i = 0; i <= 10; i++) {
            String s = String.valueOf(i * 100);
            float tw = tp.measureText(s);
            float cx = w * i / 10f;
            float tx = Math.max(2f, Math.min(w - tw - 2f, cx - tw / 2f));
            float tyTop = 2f + th;
            cv.drawText(s, tx, tyTop, op);
            cv.drawText(s, tx, tyTop, tp);

            float cy = h * i / 10f;
            float tyLeft = Math.max(th + 2f, Math.min(h - 4f, cy + th / 3f));
            cv.drawText(s, 4f, tyLeft, op);
            cv.drawText(s, 4f, tyLeft, tp);
        }

        f.annotated = bmp;
        return f;
    }

    /** 快速生成 96 列亮度缩略图（不画网格、不压 JPEG），给「本地等画面变化」轮询用。 */
    public static int[] thumbOf(Bitmap src) {
        if (src == null) return new int[0];
        int w = src.getWidth(), h = src.getHeight();
        if (w <= 0 || h <= 0) return new int[0];
        int cols = 96;
        int rows = Math.max(8, Math.round(cols * (float) h / w));
        Bitmap small = null;
        try {
            small = Bitmap.createScaledBitmap(src, cols, rows, true);
            if (small == null) return new int[0];
            int[] thumb = new int[cols * rows];
            int[] row = new int[cols];
            for (int r = 0; r < rows; r++) {
                small.getPixels(row, 0, cols, 0, r, cols, 1);
                int off = r * cols;
                for (int c = 0; c < cols; c++) {
                    int px = row[c];
                    thumb[off + c] = (((px >> 16) & 0xFF) * 3 + ((px >> 8) & 0xFF) * 6 + (px & 0xFF)) / 10;
                }
            }
            return thumb;
        } catch (Throwable t) {
            return new int[0];
        } finally {
            if (small != null && small != src) {
                try { small.recycle(); } catch (Throwable ignore) { }
            }
        }
    }
}