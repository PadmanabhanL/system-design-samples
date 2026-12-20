package com.dbbench.workload;

import com.dbbench.adapter.DbAdapter;
import com.dbbench.adapter.Session;
import com.dbbench.data.DataGenerator;
import com.dbbench.model.Rec;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import org.HdrHistogram.Histogram;

/**
 * Replication lag, measured from the client's point of view: write a probe record to the primary, and as soon as
 * the write is acknowledged, poll one replica until the record is readable there. lag = visible-on-replica - acked.
 * The floor is one replica round trip (~0.15 ms on Docker Desktop). Probes run alongside optional background load.
 */
public final class ReplicaLagWorkload {

    /** Probe ids live far above the background-load ids so the two never collide. */
    static final long PROBE_ID_BASE = 1_000_000_000L;
    private static final Duration GIVE_UP_AFTER = Duration.ofSeconds(10);

    public record Result(long probes, long neverSeen, Histogram ackLatency, Histogram lag) {

        public double ackMs(double percentile) {
            return ackLatency.getTotalCount() == 0 ? 0 : ackLatency.getValueAtPercentile(percentile) / 1e6;
        }

        public double lagMs(double percentile) {
            return lag.getTotalCount() == 0 ? 0 : lag.getValueAtPercentile(percentile) / 1e6;
        }

        public double maxLagMs() {
            return lag.getMaxValue() / 1e6;
        }
    }

    private ReplicaLagWorkload() {}

    public static Result probe(DbAdapter db, DataGenerator gen, Duration duration, Duration interval, BooleanSupplier stop)
            throws Exception {
        var ack = new Histogram(3);
        var lag = new Histogram(3);
        long probes = 0;
        long neverSeen = 0;
        long end = System.nanoTime() + duration.toNanos();
        try (Session writer = db.newSession(); Session reader = db.newReplicaSession()) {
            for (long i = PROBE_ID_BASE; System.nanoTime() < end && !stop.getAsBoolean(); i++) {
                Rec r = gen.record(i);
                long t0 = System.nanoTime();
                writer.insert(r);
                long acked = System.nanoTime();
                ack.recordValue(acked - t0);
                probes++;

                long giveUp = acked + GIVE_UP_AFTER.toNanos();
                boolean seen = false;
                while (System.nanoTime() < giveUp) {
                    if (reader.get(r.id()) != null) {
                        lag.recordValue(System.nanoTime() - acked);
                        seen = true;
                        break;
                    }
                }
                if (!seen) {
                    neverSeen++;
                }
                Thread.sleep(interval.toMillis());
            }
        }
        return new Result(probes, neverSeen, ack, lag);
    }
}
