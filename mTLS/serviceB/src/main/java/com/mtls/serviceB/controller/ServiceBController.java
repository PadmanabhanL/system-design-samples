package com.mtls.serviceB.controller;


import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.cert.X509Certificate;

@RestController
public class ServiceBController {

    @GetMapping("/api/hello")
    public String hello(HttpServletRequest request) {
       // return "Hello from Service B. mTLS connection successful!";

        X509Certificate[] certificates =
                (X509Certificate[]) request.getAttribute(
                        "jakarta.servlet.request.X509Certificate"
                );

        if (certificates == null || certificates.length == 0) {
            throw new IllegalStateException(
                    "No client certificate found"
            );
        }

        return "Authenticated client: "
                + certificates[0].getSubjectX500Principal();
    }
}
