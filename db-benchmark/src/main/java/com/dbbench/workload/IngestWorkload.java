package com.dbbench.workload;

import com.dbbench.data.DataGenerator;
import com.dbbench.engine.LoadDriver.Op;
import com.dbbench.engine.LoadDriver.Worker;
import com.dbbench.model.Rec;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** Writes records 0..records-1 exactly once, shared across all threads in chunks of batchSize. */
public final class IngestWorkload {

    private IngestWorkload() {}

    public static Supplier<Worker> workers(DataGenerator gen, long records, int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be >= 1");
        }
        var cursor = new AtomicLong();
        return () -> () -> {
            long start = cursor.getAndAdd(batchSize);
            if (start >= records) {
                return null;
            }
            if (batchSize == 1) {
                Rec r = gen.record(start);
                return (Op) s -> {
                    s.insert(r);
                    return 1;
                };
            }
            int n = (int) Math.min(batchSize, records - start);
            List<Rec> batch = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                batch.add(gen.record(start + i));
            }
            return (Op) s -> {
                s.insertBatch(batch);
                return batch.size();
            };
        };
    }
}
