package com.poc.order;

import com.poc.common.SagaMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * SAGA TIMEOUTS. A saga must never wait forever: a participant may be down for hours, or its
 * message may be parked in a DLT (try an order with "quantity": 0).
 *
 * Every 5 s, look for orders still waiting in a non-final state and older than poc.saga.timeout
 * (default 30 s), and let the right saga style compensate them.
 *
 * Choosing the timeout is a business decision: too short and you cancel orders that were only
 * slow; too long and stock stays reserved for nothing.
 */
@Component
public class SagaTimeoutWatcher {

    private static final Logger log = LoggerFactory.getLogger(SagaTimeoutWatcher.class);

    /** status -> which reply we were waiting for */
    private static final Map<OrderStatus, String> WAITING_FOR = Map.of(
            OrderStatus.PENDING, "inventory",
            OrderStatus.PAYMENT_PENDING, "payment",        // orchestration
            OrderStatus.INVENTORY_RESERVED, "payment");    // choreography

    private final OrderRepository orders;
    private final OrderSagaOrchestrator orchestrator;
    private final OrderChoreographyHandler choreography;
    private final Duration timeout;

    public SagaTimeoutWatcher(OrderRepository orders, OrderSagaOrchestrator orchestrator,
                              OrderChoreographyHandler choreography,
                              @Value("${poc.saga.timeout:30s}") Duration timeout) {
        this.orders = orders;
        this.orchestrator = orchestrator;
        this.choreography = choreography;
        this.timeout = timeout;
    }

    @Scheduled(fixedDelay = 5000)
    public void checkStuckSagas() {
        List<Order> stuck = orders.findByStatusInAndUpdatedAtBefore(WAITING_FOR.keySet(), Instant.now().minus(timeout));
        for (Order order : stuck) {
            MDC.put("orderId", String.valueOf(order.getId()));
            try {
                String waitedFor = WAITING_FOR.get(order.getStatus()) + " for more than " + timeout.toSeconds() + "s";
                log.warn("[SAGA-TIMEOUT] order={} stuck in {} -> compensating", order.getId(), order.getStatus());
                if (order.getMode() == SagaMode.ORCHESTRATION) orchestrator.timeout(order.getId(), waitedFor);
                else choreography.timeout(order.getId(), waitedFor);
            } catch (Exception e) {
                // e.g. optimistic lock: a reply arrived at the same moment. Next run re-checks the fresh state.
                log.warn("[SAGA-TIMEOUT] order={} not timed out this round: {}", order.getId(), e.getMessage());
            } finally {
                MDC.remove("orderId");
            }
        }
    }
}
