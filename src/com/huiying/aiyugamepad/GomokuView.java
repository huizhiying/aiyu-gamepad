package com.huiying.aiyugamepad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

/** 五子棋棋盘视图：绘制 + 触摸落子（纯本地控件，不涉及无障碍）。 */
public class GomokuView extends View {

    public interface Listener {
        void onCellTap(int col, int row);
    }

    private GomokuGame game;
    private int humanColor = GomokuGame.BLACK;
    private int aiColor = GomokuGame.WHITE;
    private Listener listener;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float originX, originY, cell;

    public GomokuView(Context c) {
        super(c);
        setBackgroundColor(0xFFF7F4F8);
    }

    public void setListener(Listener l) { this.listener = l; }

    public void update(GomokuGame g, int humanColor) {
        this.game = g;
        this.humanColor = humanColor;
        this.aiColor = (humanColor == GomokuGame.BLACK) ? GomokuGame.WHITE : GomokuGame.BLACK;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        setMeasuredDimension(w, w); // 正方形棋盘
    }

    private void computeMetrics() {
        int w = getWidth();
        float pad = w * 0.075f;
        cell = (w - 2 * pad) / (GomokuGame.SIZE - 1);
        originX = pad;
        originY = pad;
    }

    @Override
    protected void onDraw(Canvas cv) {
        if (game == null) return;
        computeMetrics();
        final int n = GomokuGame.SIZE;

        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);

        // 木质棋盘底
        paint.setColor(0xFFEBCF9E);
        float corner = cell * 0.7f;
        float inset = cell * 0.22f;
        cv.drawRoundRect(inset, inset, getWidth() - inset, getHeight() - inset, corner, corner, paint);

        // 网格线
        paint.setColor(0xFF7A5B2E);
        paint.setStrokeWidth(Math.max(1.5f, cell * 0.035f));
        paint.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < n; i++) {
            float x = originX + cell * i;
            float y = originY + cell * i;
            cv.drawLine(x, originY, x, originY + cell * (n - 1), paint);
            cv.drawLine(originX, y, originX + cell * (n - 1), y, paint);
        }

        // 星位
        paint.setStyle(Paint.Style.FILL);
        int[][] stars = {{3, 3}, {11, 3}, {3, 11}, {11, 11}, {7, 7}};
        for (int[] s : stars) {
            cv.drawCircle(originX + cell * s[0], originY + cell * s[1], cell * 0.11f, paint);
        }

        // 棋子
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                int v = game.board[r][c];
                if (v == GomokuGame.EMPTY) continue;
                drawPiece(cv, originX + cell * c, originY + cell * r, v);
            }
        }

        // 最后一手标记
        if (game.lastCol >= 0) {
            float x = originX + cell * game.lastCol;
            float y = originY + cell * game.lastRow;
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(2f, cell * 0.06f));
            paint.setColor(0xFFE86A92);
            cv.drawCircle(x, y, cell * 0.2f, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    private void drawPiece(Canvas cv, float x, float y, int color) {
        float rad = cell * 0.44f;
        paint.setStyle(Paint.Style.FILL);
        if (color == GomokuGame.BLACK) {
            RadialGradient g = new RadialGradient(x - rad * 0.3f, y - rad * 0.35f, rad * 1.25f,
                    0xFF6A6A74, 0xFF101014, Shader.TileMode.CLAMP);
            paint.setShader(g);
            cv.drawCircle(x, y, rad, paint);
            paint.setShader(null);
        } else {
            RadialGradient g = new RadialGradient(x - rad * 0.3f, y - rad * 0.35f, rad * 1.25f,
                    0xFFFFFFFF, 0xFFD6D6DE, Shader.TileMode.CLAMP);
            paint.setShader(g);
            cv.drawCircle(x, y, rad, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1.2f, cell * 0.03f));
            paint.setColor(0xFF9A9AA6);
            cv.drawCircle(x, y, rad, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            if (game != null) {
                computeMetrics();
                int col = Math.round((e.getX() - originX) / cell);
                int row = Math.round((e.getY() - originY) / cell);
                if (col >= 0 && col < GomokuGame.SIZE && row >= 0 && row < GomokuGame.SIZE) {
                    float px = originX + cell * col;
                    float py = originY + cell * row;
                    float dist = (float) Math.hypot(e.getX() - px, e.getY() - py);
                    if (dist <= cell * 0.58f && listener != null) {
                        listener.onCellTap(col, row);
                        performClick();
                    }
                }
            }
            return true;
        }
        return true;
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }
}