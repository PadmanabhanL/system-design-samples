package com.mtls.serviceA.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

@RestController
@RequestMapping("/api")
public class ServiceAController {

    private final RestClient restClient;

    public ServiceAController(RestClient serviceBRestClient) {
        this.restClient = serviceBRestClient;
    }

    @GetMapping("/call-service-b")
    public String callServiceB() {

        return restClient.get()
                .uri("/api/hello")
                .retrieve()
                .body(String.class);
    }
}