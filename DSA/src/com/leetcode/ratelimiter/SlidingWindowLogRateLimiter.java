package com.leetcode.ratelimiter;

import java.util.ArrayDeque;
import java.util.Deque;

public class SlidingWindowLogRateLimiter {

    private final long windowTimeMillis;

    private final int requestLimit;

    private final Deque<Long> requestTimestamps;

    public SlidingWindowLogRateLimiter(long windowTimeMillis, int requestLimit) {
        this.windowTimeMillis = windowTimeMillis;
        this.requestLimit = requestLimit;
        this.requestTimestamps = new ArrayDeque<>(requestLimit);
    }

    public synchronized boolean rateLimit(String requestId) {

        long now = System.currentTimeMillis();
        if (requestTimestamps.isEmpty()) {
            requestTimestamps.addLast(now);
            return true;
        }

        while (!requestTimestamps.isEmpty() && ((now - requestTimestamps.peekFirst()) > windowTimeMillis)) {
            requestTimestamps.pollFirst();
        }

        if (requestTimestamps.size() < requestLimit) {
            requestTimestamps.addLast(now);
            return true;
        }

        return false;

    }
}
