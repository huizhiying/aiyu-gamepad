package com.huiying.aiyugamepad;

import java.util.ArrayList;
import java.util.List;

/**
 * 五子棋纯逻辑（15×15，无禁手）。
 * 游戏是我们自己的代码，所以可以直接把棋盘状态变成文字给 AI，不需要截屏识别。
 * 0=空 1=黑 2=白
 */
public class GomokuGame {
    public static final int SIZE = 15;
    public static final int EMPTY = 0, BLACK = 1, WHITE = 2, DRAW = 3;

    public final int[][] board = new int[SIZE][SIZE];
    public int current = BLACK;
    public int winner = 0;
    /** 落子记录：{col, row, color} */
    public final List<int[]> moves = new ArrayList<>();
    public int lastCol = -1, lastRow = -1;

    public GomokuGame() {
        reset(BLACK);
    }

    public void reset(int first) {
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) board[r][c] = EMPTY;
        }
        moves.clear();
        winner = 0;
        current = first;
        lastCol = lastRow = -1;
    }

    public boolean inBounds(int c, int r) {
        return c >= 0 && c < SIZE && r >= 0 && r < SIZE;
    }

    public boolean isEmpty(int c, int r) {
        return inBounds(c, r) && board[r][c] == EMPTY;
    }

    /** 落子；成功返回 true。颜色必须等于当前轮次。 */
    public boolean place(int c, int r, int color) {
        if (winner != 0 || !isEmpty(c, r) || color != current) return false;
        board[r][c] = color;
        moves.add(new int[]{c, r, color});
        lastCol = c;
        lastRow = r;
        if (checkWin(c, r, color)) winner = color;
        else if (moves.size() >= SIZE * SIZE) winner = DRAW;
        else current = (color == BLACK) ? WHITE : BLACK;
        return true;
    }

    private boolean checkWin(int c, int r, int color) {
        int[][] dirs = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};
        for (int[] d : dirs) {
            int cnt = 1;
            for (int s = 1; s <= 4; s++) {
                int nc = c + d[0] * s, nr = r + d[1] * s;
                if (inBounds(nc, nr) && board[nr][nc] == color) cnt++;
                else break;
            }
            for (int s = 1; s <= 4; s++) {
                int nc = c - d[0] * s, nr = r - d[1] * s;
                if (inBounds(nc, nr) && board[nr][nc] == color) cnt++;
                else break;
            }
            if (cnt >= 5) return true;
        }
        return false;
    }

    public static String colorShort(int c) {
        return c == BLACK ? "黑" : (c == WHITE ? "白" : "无");
    }

    /**
     * 生成给 AI 看的紧凑局面文本（这是「直读数据」的核心：直接读内存里的 board，
     * 不截屏、不 OCR，整段约 300–450 token）。
     */
    public String stateText(int aiColor) {
        int humanColor = (aiColor == BLACK) ? WHITE : BLACK;
        StringBuilder sb = new StringBuilder();
        sb.append("【五子棋局面】15×15，无禁手，黑棋先行。你执").append(colorShort(aiColor))
                .append("棋，用户执").append(colorShort(humanColor)).append("棋。\n");
        sb.append("棋盘（X=你的棋子，O=用户的棋子，·=空；行1在最上面，列1在最左边）：\n");

        // 列号表头（每列 3 个字符宽，和下面的格子对齐）
        sb.append("   ");
        for (int c = 1; c <= SIZE; c++) sb.append(String.format("%2d ", c));
        sb.append("\n");

        for (int r = 0; r < SIZE; r++) {
            sb.append(String.format("%2d ", r + 1));
            for (int c = 0; c < SIZE; c++) {
                int v = board[r][c];
                char ch;
                if (v == EMPTY) ch = '·';
                else if (v == aiColor) ch = 'X';
                else ch = 'O';
                sb.append(' ').append(ch).append(' ');
            }
            sb.append("\n");
        }

        // 最近落子
        if (!moves.isEmpty()) {
            sb.append("最近落子：");
            int from = Math.max(0, moves.size() - 8);
            for (int i = from; i < moves.size(); i++) {
                int[] m = moves.get(i);
                sb.append(m[2] == aiColor ? "你" : "用户").append("(").append(m[0] + 1).append(",").append(m[1] + 1).append(")");
                if (i < moves.size() - 1) sb.append(" → ");
            }
            sb.append("\n");
        }

        if (winner == aiColor) sb.append("结果：你已经赢了。\n");
        else if (winner == humanColor) sb.append("结果：用户赢了。\n");
        else if (winner == DRAW) sb.append("结果：棋盘满了，平局。\n");
        else if (current == aiColor) sb.append("现在轮到你落子。\n");
        else sb.append("现在轮到用户落子，还没轮到你。\n");
        return sb.toString();
    }

    /**
     * 极简复盘：只挑开局 2 手 + 收尾 2 手（总手数 ≤5 时全列），供主聊天系统便签使用；
     * 不把整局棋谱塞进去，避免上下文臃肿。
     */
    public String briefKeyMoves(int humanColor) {
        int n = moves.size();
        if (n == 0) return "";
        StringBuilder sb = new StringBuilder();
        boolean finished = winner != 0 && winner != DRAW;
        if (n <= 5) {
            for (int i = 0; i < n; i++) {
                if (i > 0) sb.append(" → ");
                appendMove(sb, moves.get(i), humanColor);
            }
            if (finished) sb.append("（最后一手制胜）");
            return sb.toString();
        }
        appendMove(sb, moves.get(0), humanColor);
        sb.append(" → ");
        appendMove(sb, moves.get(1), humanColor);
        sb.append(" … ");
        appendMove(sb, moves.get(n - 2), humanColor);
        sb.append(" → ");
        appendMove(sb, moves.get(n - 1), humanColor);
        if (finished) sb.append("（最后一手制胜）");
        return sb.toString();
    }

    private static void appendMove(StringBuilder sb, int[] m, int humanColor) {
        sb.append(m[2] == humanColor ? "用户" : "你").append("(").append(m[0] + 1).append(",").append(m[1] + 1).append(")");
    }
}