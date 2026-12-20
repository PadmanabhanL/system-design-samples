package com.poc.order;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SagaLogRepository extends JpaRepository<SagaLogEntry, Long> {
    List<SagaLogEntry> findByOrderIdOrderByIdAsc(Long orderId);
}
