package com.leetcode.ratelimiter;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class RateLimiterClient {

    private static final ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(2);

    public static void main(String[] args) {

        //TokenBucket
       /* TokenBucketRateLimiter tokenBucketRateLimiter = new TokenBucketRateLimiter();
        tokenBucketRateLimiter.refill();



        scheduledExecutorService.scheduleAtFixedRate(() -> {
            for (int i = 0; i < 50; i++) {
                System.out.println( "Request State? " + tokenBucketRateLimiter.rateLimit("ServiceA", "Req"+i));
            }
        }, 0, 2, TimeUnit.SECONDS);*/

        //SlidingWindowLog

        SlidingWindowLogRateLimiter slidingWindowLogRateLimiter = new SlidingWindowLogRateLimiter(1000 * 10, 3);

        scheduledExecutorService.scheduleAtFixedRate(() ->
                        System.out.println(slidingWindowLogRateLimiter.rateLimit("S001")),
                0, 1, TimeUnit.SECONDS);


    }
}
