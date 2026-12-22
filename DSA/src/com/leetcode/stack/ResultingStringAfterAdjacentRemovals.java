package com.leetcode.stack;

import java.util.Stack;

class ResultingStringAfterAdjacentRemovals {
    public String resultingString(String s) {

        StringBuilder actualString  = new StringBuilder(s);

        int start = 0;

        int top = -1;

        for (;start < actualString.length(); start++) {

            char currentChar = actualString.charAt(start);

            if (top >= 0 && areCharsConsecutive(actualString.charAt(top), currentChar)) {
                --top;
            } else {
                ++top;
                actualString.setCharAt(top, currentChar);
            }

        }

        return actualString.substring(0, top + 1);

    }

    private boolean areCharsConsecutive(char peekChar, char currentChar) {
        if ((peekChar == 'z' && currentChar == 'a')|| (peekChar == 'a' && currentChar == 'z')) {
            return true;
        }
        return Math.abs(peekChar - currentChar) == 1;
    }

    public static void main(String[] args) {
        ResultingStringAfterAdjacentRemovals obj = new ResultingStringAfterAdjacentRemovals();
        System.out.println(obj.resultingString("adcb"));
    }
}