package com.leetcode.deque;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public class SlidingWindowMaximum {

    public static void main(String[] args) {

        int nums[] = {1, -1}; // {1,3,-1,-3,5,3,6,7};
        int  k = 1;

        int[] res = new SlidingWindowMaximum().maxSlidingWindow(nums, k);
        for (int num: res) {
            System.out.printf("" + num + " ");
        }

    }

    public int[] maxSlidingWindow(int[] nums, int k) {

        Deque<Integer> dequeue = new ArrayDeque<>();

        int length = nums.length;

        List<Integer> resultList = new ArrayList<>();

        for (int i = 0; i < length; i++) {

            while (!dequeue.isEmpty() && i - dequeue.getFirst() >= k) {
                dequeue.removeFirst();
            }

            while (!dequeue.isEmpty() && nums[i] > nums[dequeue.getLast()]) {
                dequeue.removeLast();
            }

            dequeue.addLast(i);

            if (i >= k-1) {
                resultList.add(nums[dequeue.getFirst()]);
            }
        }

        return resultList.stream().mapToInt(Integer::intValue).toArray();




    }
}
