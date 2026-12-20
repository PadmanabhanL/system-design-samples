package com.poc.order;

import com.poc.common.SagaMode;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/orders")
public class OrderController {

    public record CreateOrderRequest(String customerId, String productId, Integer quantity,
                                     BigDecimal amount, SagaMode mode) {}

    private final OrderRepository orders;
    private final SagaLogRepository sagaLog;
    private final OrderSagaOrchestrator orchestrator;
    private final OrderChoreographyHandler choreography;

    public OrderController(OrderRepository orders, SagaLogRepository sagaLog,
                           OrderSagaOrchestrator orchestrator, OrderChoreographyHandler choreography) {
        this.orders = orders;
        this.sagaLog = sagaLog;
        this.orchestrator = orchestrator;
        this.choreography = choreography;
    }

    /**
     * Example:
     *   {"customerId":"alice","productId":"P1","quantity":2,"amount":200,"mode":"ORCHESTRATION"}
     * Failure triggers:
     *   quantity > stock          -> inventory fails  (P3 has 0 stock)
     *   amount > 1000             -> payment fails    -> compensation (release inventory)
     */
    @PostMapping
    @Transactional
    public Order create(@RequestBody CreateOrderRequest req) {
        SagaMode mode = req.mode() == null ? SagaMode.ORCHESTRATION : req.mode();
        Order order = orders.save(new Order(
                req.customerId() == null ? "alice" : req.customerId(),
                req.productId() == null ? "P1" : req.productId(),
                req.quantity() == null ? 1 : req.quantity(),
                req.amount() == null ? BigDecimal.valueOf(100) : req.amount(),
                mode));

        if (mode == SagaMode.ORCHESTRATION) orchestrator.start(order);
        else choreography.start(order);
        return order;
    }

    @GetMapping
    public List<Order> all() {
        return orders.findAll();
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> one(@PathVariable Long id) {
        return orders.findById(id)
                .map(o -> ResponseEntity.ok(Map.<String, Object>of(
                        "order", o,
                        "timeline", sagaLog.findByOrderIdOrderByIdAsc(id).stream()
                                .map(e -> e.getAt() + "  " + e.getStep()).toList())))
                .orElse(ResponseEntity.notFound().build());
    }
}
