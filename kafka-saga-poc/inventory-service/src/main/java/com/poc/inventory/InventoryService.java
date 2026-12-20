package com.poc.inventory;

import com.poc.common.MessagePublisher;
import com.poc.common.SagaMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.poc.common.MessageType.*;

/**
 * Business logic. Note that it does not care whether it was triggered by a COMMAND (orchestration)
 * or an EVENT (choreography): the caller just tells it which topic to answer on.
 *
 * IDEMPOTENT CONSUMER (database flavour):
 *   1. Has this messageId been processed?  -> yes: skip (it's a duplicate)
 *   2. Do the work (change stock)
 *   3. Insert messageId into processed_message
 *   All in ONE DB transaction. If we crash between 2 and 3, the transaction rolls back and the
 *   redelivered message is processed again from scratch, correctly.
 */
@Service
public class InventoryService {

    private static final Logger log = LoggerFactory.getLogger(InventoryService.class);

    private final ProductRepository productRepository;
    private final ReservationRepository reservationRepository;
    private final ProcessedMessageRepository processedMessageRepo;
    private final MessagePublisher publisher;

    public InventoryService(ProductRepository productRepository, ReservationRepository reservationRepository,
                            ProcessedMessageRepository processedMessageRepo, MessagePublisher publisher) {
        this.productRepository = productRepository;
        this.reservationRepository = reservationRepository;
        this.processedMessageRepo = processedMessageRepo;
        this.publisher = publisher;
    }

    @Transactional
    public void reserve(SagaMessage msg, String replyTopic) {
        if (isDuplicate(msg)) return;

        // Already released (compensated, e.g. after a saga timeout)? Then this RESERVE arrived too late,
        // maybe re-driven from the DLT. Reserving now would lock stock for a cancelled order forever.
        var existing = reservationRepository.findById(msg.orderId());
        if (existing.isPresent() && existing.get().getStatus() == Reservation.Status.RELEASED) {
            log.warn("[INVENTORY] order={} was already cancelled/released -> late RESERVE refused", msg.orderId());
            processedMessageRepo.save(new ProcessedMessage(msg.messageId()));
            publisher.publish(replyTopic, msg.next(INVENTORY_FAILED, "order already cancelled"));
            return;
        }
        if (msg.quantity() <= 0) {
            // Retrying can never fix this, so IllegalArgumentException goes straight to the DLT (see KafkaErrorHandlingConfig).
            throw new IllegalArgumentException("quantity must be > 0 but was " + msg.quantity());
        }

        Product product = productRepository.findById(msg.productId()).orElse(null);
        SagaMessage reply;
        if (product == null) {
            reply = msg.next(INVENTORY_FAILED, "unknown product " + msg.productId());
        } else if (product.getStock() < msg.quantity()) {
            reply = msg.next(INVENTORY_FAILED, "insufficient stock for " + msg.productId()
                    + " (have " + product.getStock() + ", need " + msg.quantity() + ")");
        } else {
            product.take(msg.quantity());
            reservationRepository.save(new Reservation(msg.orderId(), msg.productId(), msg.quantity()));
            reply = msg.next(INVENTORY_RESERVED, null);
            log.info("[INVENTORY] reserved {} x {} for order={} (stock left {})",
                    msg.quantity(), msg.productId(), msg.orderId(), product.getStock());
        }
        if (reply.type() == INVENTORY_FAILED) log.warn("[INVENTORY] order={} FAILED: {}", msg.orderId(), reply.reason());

        processedMessageRepo.save(new ProcessedMessage(msg.messageId()));
        publisher.publish(replyTopic, reply);     // sent after commit
    }

    /**
     * COMPENSATING ACTION: undo a reservation. Safe to call twice, and safe to call when nothing was
     * reserved: then we store a RELEASED "tombstone" so that a RESERVE arriving later is refused.
     */
    @Transactional
    public void release(SagaMessage msg, String replyTopic) {
        if (isDuplicate(msg)) return;

        String outcome;
        Reservation r = reservationRepository.findById(msg.orderId()).orElse(null);
        if (r == null) {
            Reservation tombstone = new Reservation(msg.orderId(), msg.productId(), 0);
            tombstone.release();
            reservationRepository.save(tombstone);
            outcome = "nothing was reserved; tombstone stored";
        } else if (r.getStatus() == Reservation.Status.RESERVED) {
            productRepository.findById(r.getProductId()).ifPresent(p -> p.putBack(r.getQuantity()));
            r.release();
            outcome = "released " + r.getQuantity() + " x " + r.getProductId();
        } else {
            outcome = "already released";
        }
        log.info("[INVENTORY] COMPENSATION for order={}: {}", msg.orderId(), outcome);

        processedMessageRepo.save(new ProcessedMessage(msg.messageId()));
        publisher.publish(replyTopic, msg.next(INVENTORY_RELEASED, outcome));
    }

    private boolean isDuplicate(SagaMessage msg) {
        if (processedMessageRepo.existsById(msg.messageId())) {
            log.warn("[IDEMPOTENCY] messageId={} already processed -> DUPLICATE SKIPPED", msg.messageId());
            return true;
        }
        return false;
    }
}
