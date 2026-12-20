package com.dbbench.data;

import com.dbbench.config.KeyOrder;
import com.dbbench.model.Rec;
import java.util.SplittableRandom;

/**
 * Deterministic record generator: record(i) is identical on every run and every database,
 * and can be computed by any thread without coordination or holding 1M records in memory.
 *
 * <p>Key order: with {@link KeyOrder#SEQUENTIAL} record i gets key i; with {@link KeyOrder#RANDOM} it gets a
 * pseudo-random but unique key (a keyed permutation of the 10-digit id space), so the same set of records
 * arrives in scattered key order. Keys have the same width either way, so index size is comparable.
 */
public final class DataGenerator {

    private static final char[] ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toCharArray();
    private static final int CATEGORIES = 20;
    private static final int POOL_CHARS = 1 << 20;
    /** 2026-01-01T00:00:00Z */
    private static final long BASE_TS = 1_767_225_600_000L;

    /** Ids are 10 decimal digits, so random keys are a permutation of [0, 10^10). */
    public static final long ID_SPACE = 10_000_000_000L;
    private static final int HALF_BITS = 17; // Feistel domain 2^34 > 10^10, narrowed by cycle-walking
    private static final long HALF_MASK = (1L << HALF_BITS) - 1;
    private static final int ROUNDS = 4;

    private final long seed;
    private final int users;
    private final int payloadBytes;
    private final char[] pool;
    private final String[] categories = new String[CATEGORIES];
    private final KeyOrder keyOrder;
    private final long[] roundKeys = new long[ROUNDS];

    public DataGenerator(long seed, int users, int payloadBytes) {
        this(seed, users, payloadBytes, KeyOrder.SEQUENTIAL);
    }

    public DataGenerator(long seed, int users, int payloadBytes, KeyOrder keyOrder) {
        if (users <= 0 || payloadBytes <= 0) {
            throw new IllegalArgumentException("users and payloadBytes must be > 0");
        }
        this.keyOrder = keyOrder;
        for (int i = 0; i < ROUNDS; i++) {
            roundKeys[i] = mix(seed + 0x5851F42D4C957F2DL * (i + 1));
        }
        this.seed = seed;
        this.users = users;
        this.payloadBytes = payloadBytes;
        // Payloads are slices of one random pool: cheap to produce, not trivially compressible.
        var rnd = new SplittableRandom(seed);
        this.pool = new char[POOL_CHARS + payloadBytes];
        for (int i = 0; i < pool.length; i++) {
            pool[i] = ALPHABET[rnd.nextInt(ALPHABET.length)];
        }
        for (int c = 0; c < CATEGORIES; c++) {
            categories[c] = "cat-" + c;
        }
    }

    public Rec record(long i) {
        var rnd = new SplittableRandom(seed * 0x9E3779B97F4A7C15L + i);
        int userId = rnd.nextInt(users);
        long ts = BASE_TS + i * 1000 + rnd.nextInt(1000); // monotonic-ish, like event time
        String category = categories[rnd.nextInt(CATEGORIES)];
        long amount = rnd.nextLong(1, 1_000_000);
        String payload = new String(pool, rnd.nextInt(POOL_CHARS), payloadBytes);
        return new Rec(keyOf(i), userId, ts, category, amount, payload);
    }

    /** Key of record i under this generator's key order. */
    public String keyOf(long i) {
        return keyOrder == KeyOrder.SEQUENTIAL ? id(i) : id(permute(i));
    }

    /** Recovers the record index from a generated record (ts encodes it), independent of key order. */
    public long indexOf(Rec r) {
        return (r.ts() - BASE_TS) / 1000;
    }

    public KeyOrder keyOrder() {
        return keyOrder;
    }

    /** Bijection on [0, 10^10): a 4-round Feistel network on 34 bits, cycle-walked until the value is in range. */
    long permute(long i) {
        if (i < 0 || i >= ID_SPACE) {
            throw new IllegalArgumentException("record index out of the 10-digit id space: " + i);
        }
        long x = i;
        do {
            x = feistel(x);
        } while (x >= ID_SPACE);
        return x;
    }

    private long feistel(long x) {
        long l = x >>> HALF_BITS;
        long r = x & HALF_MASK;
        for (int round = 0; round < ROUNDS; round++) {
            long f = mix(r ^ roundKeys[round]) & HALF_MASK;
            long next = r;
            r = l ^ f;
            l = next;
        }
        return (l << HALF_BITS) | r;
    }

    /** SplitMix64 finalizer. */
    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** Fixed-width id of index i, so lexicographic order equals numeric order (matters for range scans on the key). */
    public static String id(long i) {
        String n = Long.toString(i);
        return "rec-" + "0".repeat(Math.max(0, 10 - n.length())) + n;
    }
}
