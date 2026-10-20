package com.leetcode.dynamicprogramming;

import java.util.ArrayList;
import java.util.List;

public class NQueen {
    public static void main(String[] args) {

        System.out.println(new NQueen().solveNQueens(4));

    }

    public List<List<String>> solveNQueens(int n) {

        char[][] board = new char[n][n];

        List<List<String>> result = new ArrayList<>();

        helper(n, 0, 0, n, n, result, board);

        return result;
    }

    private void helper(int n, int currentRow, int currentCol, int rows, int cols, List<List<String>> result, char[][] board) {

        if (currentCol >= cols || currentRow >= rows) {
            List<String> list = new ArrayList<>();
            for (int i = 0; i < rows; i++) {
                StringBuilder sb = new StringBuilder();
                for (int j = 0; j < cols; j++) {
                    if (board[i][j] == 'Q') {
                        sb.append("" + board[i][j]);
                    }
                }
                list.add(sb.toString());
            }
            result.add(new ArrayList<>(list));
        }

        for (int row = 0; row < rows; row++) {
            if (canPlaceQueen(row, currentCol, board, n)) {
                board[row][currentCol] = 'Q';
                helper(n, row, currentCol + 1, rows, cols, result, board);
                board[row][currentCol] = ' ';
            }
        }


    }

    private boolean canPlaceQueen(int row, int col, char[][] board, int n) {

        if (row >= n || col >= n) {
            return false;
        }

        int tempRow = row;
        int tempCol = col;

        while (tempRow >= 0 && col < board.length) {
            if (board[tempRow][col] == 'Q') {
                return false;
            }
            --tempRow;
        }

        System.out.println("row Value:"+ row);
        System.out.println("tempCol Value:"+ tempCol);

        while (tempCol >= 0 && row < board.length) {
            if (board[row][tempCol] == 'Q') {
                return false;
            }
            --tempCol;
        }

        tempRow = row;
        tempCol = col;

        while (tempRow >= 0 && tempCol >= 0 && row < board.length && col < board.length) {
            if (board[tempRow][tempCol] == 'Q') {
                return false;
            }
            --tempCol;
            --tempRow;
        }

        System.out.println("Can Place Queen? " + row + " " + col + " " + "true");
        return true;
    }
}
