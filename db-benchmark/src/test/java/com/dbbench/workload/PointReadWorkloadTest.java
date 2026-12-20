package com.dbbench.workload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.dbbench.adapter.Session;
import com.dbbench.config.KeyOrder;
import com.dbbench.data.DataGenerator;
import com.dbbench.model.Rec;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PointReadWorkloadTest {

    private static final long N = 500;

    private static Session session(Map<String, Rec> store) {
        return new Session() {
            @Override
            public void insert(Rec r) {}

            @Override
            public void insertBatch(List<Rec> batch) {}

            @Override
            public Rec get(String id) {
                return store.get(id);
            }

            @Override
            public void close() {}
        };
    }

    private static Map<String, Rec> load(DataGenerator gen) {
        var store = new HashMap<String, Rec>();
        for (long i = 0; i < N; i++) {
            Rec r = gen.record(i);
            store.put(r.id(), r);
        }
        return store;
    }

    @Test
    void readsOfStoredRecordsSucceedForBothKeyOrders() throws Exception {
        for (KeyOrder order : KeyOrder.values()) {
            var gen = new DataGenerator(42, 100, 32, order);
            var worker = PointReadWorkload.workers(gen, N, 1).get();
            try (var s = session(load(gen))) {
                for (int k = 0; k < 2000; k++) {
                    assertEquals(1, worker.next().run(s));
                }
            }
        }
    }

    @Test
    void aMissingRecordIsAnError() throws Exception {
        var gen = new DataGenerator(42, 100, 32);
        var store = load(gen);
        store.clear(); // e.g. a cache that evicted everything
        var worker = PointReadWorkload.workers(gen, N, 1).get();
        try (var s = session(store)) {
            assertThrows(IllegalStateException.class, () -> worker.next().run(s));
        }
    }

    @Test
    void aRecordStoredUnderTheWrongKeyIsAnError() throws Exception {
        var gen = new DataGenerator(42, 100, 32);
        var store = new HashMap<String, Rec>();
        for (long i = 0; i < N; i++) {
            store.put(gen.keyOf(i), gen.record((i + 1) % N)); // every key points at its neighbour's data
        }
        var worker = PointReadWorkload.workers(gen, N, 1).get();
        try (var s = session(store)) {
            assertThrows(IllegalStateException.class, () -> worker.next().run(s));
        }
    }
}
