package com.leetcode.slidingwindow;

import java.util.HashMap;
import java.util.Map;

public class LongestSubstringWithEqual0sAnd1s {


    public static void main(String[] args) {
        String str = "0111010101011110010111";

        LongestSubstringWithEqual0sAnd1s obj = new LongestSubstringWithEqual0sAnd1s();
        System.out.println(obj.longestSubstringWithEqual0sAnd1sPrefixSum(str));
    }

    private int longestSubstringWithEqual0sAnd1sPrefixSum(String str) {
        int[] prefixSum = new int[str.length()];

        int maxLength = 0;

       // prefixSum[0] = str.charAt(0) == '1' ? 1 : -1;

        Map<Integer, Integer> charPosMap = new HashMap<>();
        charPosMap.put(0, -1);

        for (int i = 0; i < str.length(); i++) {
            if (str.charAt(i) == '1') {
                prefixSum[i] = i > 0 ? prefixSum[i - 1] + 1 : 1;
            } else {
                prefixSum[i] = i > 0 ? prefixSum[i - 1] - 1 : -1;
            }

            if (charPosMap.containsKey(prefixSum[i])) {
                maxLength = Math.max(maxLength, i - charPosMap.get(prefixSum[i]));
            } else {
                charPosMap.put(prefixSum[i], i);
            }
        }

        return maxLength;

    }

    private int longestSubstringWithEqual0sAnd1s(String str) {

        int maxLength = 0;

        char[] ch = str.toCharArray();

        for (int i = 0; i < ch.length; i++) {
            for (int j = i; j < ch.length; j++) {
                if (isValid(i, j, str)) {
                    maxLength = Math.max(maxLength, j - i + 1);
                }
            }
        }



        return maxLength;

    }

    private boolean isValid(int i, int j, String str) {
        String s = str.substring(i, j + 1);

        int[] res = new int[2];

        for (int k = 0; k < s.length(); k++) {
            if (s.charAt(k) == '0') {
                ++res[0];
            } else {
                ++res[1];
            }
        }

        return res[0] == res[1];
    }
}
