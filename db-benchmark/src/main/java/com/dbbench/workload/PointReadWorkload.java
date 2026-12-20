package com.dbbench.workload;

import com.dbbench.data.DataGenerator;
import com.dbbench.engine.LoadDriver.Op;
import com.dbbench.engine.LoadDriver.Worker;
import com.dbbench.model.Rec;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Point reads of uniformly random existing records. Every read is checked: a missing record or a record that
 * does not belong to the key asked for counts as an error, so an evicting cache (Memcached) or a DB that lost data
 * cannot quietly look fast.
 */
public final class PointReadWorkload {

    private PointReadWorkload() {}

    /** Workers run until the driver's deadline; each has its own seeded random stream. */
    public static Supplier<Worker> workers(DataGenerator gen, long records, long seed) {
        var thread = new AtomicInteger();
        return () -> {
            var rnd = new SplittableRandom(seed * 31 + thread.incrementAndGet());
            return () -> {
                long i = rnd.nextLong(records);
                String key = gen.keyOf(i);
                return (Op) s -> {
                    Rec r = s.get(key);
                    if (r == null) {
                        throw new IllegalStateException("missing record " + key);
                    }
                    if (!key.equals(r.id()) || gen.indexOf(r) != i) {
                        throw new IllegalStateException("wrong record for " + key + ": " + r.id());
                    }
                    return 1;
                };
            };
        };
    }
}
