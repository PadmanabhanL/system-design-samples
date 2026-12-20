package com.dbbench.adapter;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.dbbench.config.BenchProperties.Endpoint;
import com.dbbench.config.ReplicationAck;
import org.junit.jupiter.api.Test;

class ReplicationTest {

    private static Endpoint endpoint(Integer nodes) {
        return new Endpoint("url", null, null, "c", "/d", null, nodes);
    }

    @Test
    void singleNodeOnlyAcceptsNone() {
        assertDoesNotThrow(() -> Replication.check(endpoint(null), ReplicationAck.NONE));
        assertThrows(UnsupportedOperationException.class, () -> Replication.check(endpoint(1), ReplicationAck.QUORUM));
    }

    @Test
    void clusterRequiresAnAckLevel() {
        assertThrows(UnsupportedOperationException.class, () -> Replication.check(endpoint(3), ReplicationAck.NONE));
        for (ReplicationAck ack : new ReplicationAck[] {ReplicationAck.LEADER, ReplicationAck.QUORUM, ReplicationAck.ALL}) {
            assertDoesNotThrow(() -> Replication.check(endpoint(3), ack));
        }
    }
}
