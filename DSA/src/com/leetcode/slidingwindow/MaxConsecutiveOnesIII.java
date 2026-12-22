package com.leetcode.slidingwindow;

import java.util.LinkedList;
import java.util.Queue;

public class MaxConsecutiveOnesIII {

    public static void main(String[] args) {

        int[] nums = {1,1,1,0,0,0,1,1,1,1,0};

        System.out.println(new MaxConsecutiveOnesIII().longestOnes(nums, 2));
    }

    public int longestOnes(int[] nums, int k) {

        int length = nums.length;

        Queue<Integer> zeroPositionsQueue = new LinkedList<>();

        int start = 0;
        int end = 0;

        int maxLength = Integer.MIN_VALUE;

        while (end < length) {

            if (nums[end] == 0) {
                --k;
                zeroPositionsQueue.offer(end);

                if (k < 0) {
                    ++k;
                    start = zeroPositionsQueue.remove() + 1;

                }
            }

            maxLength = Math.max(maxLength, end - start + 1);

            ++end;
        }

        return maxLength;


    }
}
