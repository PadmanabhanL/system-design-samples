package com.poc.common;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling   // used by the outbox relay and the saga timeout watcher
public class CommonConfig {

    /**
     * CORRELATION ID in every log line. Before each record reaches a @KafkaListener, the record key
     * (= orderId) is put into the logging MDC. The log pattern (logging.pattern.correlation) prints it,
     * so ONE grep follows an order through all five services:
     *     grep "order=42" logs/*.log
     * Spring Boot hands this bean to the default listener container factory automatically.
     */
    @Bean
    public RecordInterceptor<Object, Object> correlationIdInterceptor() {
        return new RecordInterceptor<>() {
            @Override
            public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record,
                                                            Consumer<Object, Object> consumer) {
                MDC.put("orderId", String.valueOf(record.key()));
                return record;
            }

            @Override
            public void afterRecord(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
                MDC.remove("orderId");
            }
        };
    }
}
