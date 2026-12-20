package com.poc.notification;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/notifications")
public class NotificationController {
    private final FakeNotificationProvider provider;
    private final DlqMonitor dlq;

    public NotificationController(FakeNotificationProvider provider, DlqMonitor dlq) {
        this.provider = provider;
        this.dlq = dlq;
    }

    @GetMapping
    public List<String> sent() {
        return provider.sent();
    }

    @GetMapping("/dlq")
    public List<Map<String, Object>> deadLetters() {
        return dlq.deadLetters();
    }
}
