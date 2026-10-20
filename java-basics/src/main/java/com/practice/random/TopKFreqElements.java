package com.practice.random;

import java.util.*;
import java.util.stream.Collectors;

public class TopKFreqElements {

    public static void main(String[] args) {

        TopKFreqElements obj = new TopKFreqElements();
        int[] nums = {1, 1, 1, 3, 3, 3, 2, 2, 4, 4};
        int[] result = obj.topKFrequent(nums,2 );

        for (int num: result) {
            System.out.print(num + " -> ");
        }
    }

    public int[] topKFrequent(int[] nums, int k) {

        System.out.println(UUID.randomUUID().toString());

        Map<Integer, Integer> numFrequencyMap = new HashMap<>();

        for (int num: nums) {
            numFrequencyMap.put(num, numFrequencyMap.getOrDefault(num, 0) + 1);
        }

        return numFrequencyMap.entrySet().stream().sorted(Map.Entry.<Integer, Integer>comparingByValue().reversed())
                .limit(k).map(Map.Entry::getKey).mapToInt(Integer::intValue).toArray();
    }
}
