package misc;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

//App Based, IP Based or UserIdBased RateLimiter
//Limit based on the quota
// n number of requests per user per min
public class RateLimiter {

    //10, 30
    //1 -> U1 -> U1,1
    //2 -> U1 -> U1, 2
    //10 ->U1 -> U1, 10
    //11 -> U1 -> U1, 11


    private final Map<String, Integer> userIdTokenMap;

    private int nuberOfTokens;

    private final int window; //seconds

    public RateLimiter(int numberOfTokens, int window) {
        this.userIdTokenMap = new ConcurrentHashMap<>();
        this.nuberOfTokens  = numberOfTokens;
        this.window = window;
    }

    public synchronized boolean canPass(String userId) {
        if (userIdTokenMap.containsKey(userId) && userIdTokenMap.get(userId) < nuberOfTokens) {
            userIdTokenMap.put(userId, userIdTokenMap.get(userId) + 1);
            return true;
        } else if (!userIdTokenMap.containsKey(userId)){
            userIdTokenMap.put(userId, 1);
            return true;
        }
        return false;
    }

    public void refillTokens(int newTokenCount) {
        this.nuberOfTokens = Math.max(this.nuberOfTokens, newTokenCount);
        userIdTokenMap.entrySet().forEach(userIdTokenEntry -> {
            userIdTokenEntry.setValue(0);
        });
    }




}
