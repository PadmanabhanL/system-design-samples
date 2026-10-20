package com.leetcode.ratelimiter;

import java.util.Map;
import java.util.concurrent.*;

public class TokenBucketRateLimiter {


    private final Map<String, Integer> serviceTokenCountMap;

    public TokenBucketRateLimiter() {
        this.serviceTokenCountMap = new ConcurrentHashMap<>();
    }

    public static void main(String[] args) {
        TokenBucketRateLimiter rateLimiter = new TokenBucketRateLimiter();
        rateLimiter.refill();

    }


    public void refill() {
        ScheduledExecutorService executorService = Executors.newScheduledThreadPool(1);
        executorService.scheduleAtFixedRate(this::refillTokens, 0, 5, TimeUnit.SECONDS);
    }

    private void refillTokens() {
        this.serviceTokenCountMap.put("ServiceA", Math.max(100, this.serviceTokenCountMap.getOrDefault("ServiceA", 0)));
        this.serviceTokenCountMap.put("ServiceB", Math.max(50, this.serviceTokenCountMap.getOrDefault("ServiceB", 0)));
    }

    public boolean canRequestPassThrough(String serviceName, String requestId) {
        return this.serviceTokenCountMap.getOrDefault(serviceName, 0) > 1;
    }

    public boolean rateLimit(String serviceName, String requestId) {
        if (canRequestPassThrough(serviceName, requestId)) {
            this.serviceTokenCountMap.put(serviceName, this.serviceTokenCountMap.get(serviceName) - 1);
            return true;
        }
        return false;
    }
}
