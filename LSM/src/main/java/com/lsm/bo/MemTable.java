package main.java.com.lsm.bo;

import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;

public class MemTable {

    private final ConcurrentSkipListMap<String, String> kvPair;

    public MemTable() {
        this.kvPair = new ConcurrentSkipListMap<>();
    }

    private final AtomicLong putCount = new AtomicLong();

    public void put(String key, String value) {
        putCount.incrementAndGet();
        this.kvPair.put(key, value);
    }

    public long getPutCount() {
        return putCount.get();
    }

    public String get(String key) {
        return this.kvPair.get(key);
    }

    public int size() {
        return this.kvPair.size();
    }

    public boolean isEmpty() {
        return this.kvPair.isEmpty();
    }

    public ConcurrentSkipListMap<String, String> getEntries() {
        return this.kvPair;
    }
}
