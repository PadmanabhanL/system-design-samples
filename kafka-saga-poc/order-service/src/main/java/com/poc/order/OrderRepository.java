package com.poc.order;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface OrderRepository extends JpaRepository<Order, Long> {

    /** Sagas that haven't moved for a while (used by SagaTimeoutWatcher). */
    List<Order> findByStatusInAndUpdatedAtBefore(Collection<OrderStatus> statuses, Instant cutoff);
}
