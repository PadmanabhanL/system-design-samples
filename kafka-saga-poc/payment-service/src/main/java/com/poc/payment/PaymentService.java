package com.poc.payment;

import com.poc.common.MessagePublisher;
import com.poc.common.SagaMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static com.poc.common.MessageType.*;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    /** Fake rule so failures are easy to trigger: anything above 1000 is "declined". */
    static final BigDecimal LIMIT = BigDecimal.valueOf(1000);

    private final PaymentRepository payments;
    private final MessagePublisher publisher;

    public PaymentService(PaymentRepository payments, MessagePublisher publisher) {
        this.payments = payments;
        this.publisher = publisher;
    }

    @Transactional
    public void process(SagaMessage msg, String replyTopic) {
        // Idempotency: never charge the same order twice, even if the command arrives twice.
        Payment existing = payments.findById(msg.orderId()).orElse(null);
        if (existing != null && existing.getStatus() == Payment.Status.CANCELLED) {
            log.warn("[PAYMENT] order={} was cancelled before we got here -> NOT charging", msg.orderId());
            return;
        }
        if (existing != null) {
            log.warn("[IDEMPOTENCY] payment for order={} already exists -> DUPLICATE SKIPPED (customer NOT charged twice)",
                    msg.orderId());
            return;
        }

        SagaMessage reply;
        if (msg.amount().compareTo(LIMIT) > 0) {
            String reason = "payment declined: amount " + msg.amount() + " exceeds limit " + LIMIT;
            payments.save(new Payment(msg.orderId(), msg.customerId(), msg.amount(), Payment.Status.FAILED, reason));
            reply = msg.next(PAYMENT_FAILED, reason);
            log.warn("[PAYMENT] order={} FAILED: {}", msg.orderId(), reason);
        } else {
            payments.save(new Payment(msg.orderId(), msg.customerId(), msg.amount(), Payment.Status.COMPLETED, null));
            reply = msg.next(PAYMENT_COMPLETED, null);
            log.info("[PAYMENT] order={} charged {} to customer={}", msg.orderId(), msg.amount(), msg.customerId());
        }
        publisher.publish(replyTopic, reply);
    }

    /**
     * COMPENSATING ACTION for a cancelled saga. Safe in every situation:
     *   charged         -> refund
     *   not charged yet -> store a CANCELLED tombstone so a late PROCESS_PAYMENT won't charge
     *   failed/refunded -> nothing to do
     */
    @Transactional
    public void cancel(SagaMessage msg, String replyTopic) {
        Payment p = payments.findById(msg.orderId()).orElse(null);
        String outcome;
        if (p == null) {
            payments.save(new Payment(msg.orderId(), msg.customerId(), msg.amount(), Payment.Status.CANCELLED, msg.reason()));
            outcome = "cancelled before any charge";
        } else if (p.getStatus() == Payment.Status.COMPLETED) {
            p.refund("refunded: " + msg.reason());
            outcome = "REFUNDED " + p.getAmount();
        } else {
            outcome = "nothing to refund (" + p.getStatus() + ")";
        }
        log.info("[PAYMENT] COMPENSATION for order={}: {}", msg.orderId(), outcome);
        publisher.publish(replyTopic, msg.next(PAYMENT_CANCELLED, outcome));
    }
}
