package com.sample.saml.poc.saml.service.provider.controller;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticatedPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HomeController {

    @GetMapping("/public")
    public String publicEndpoint() {
        return "Public endpoint";
    }

    @GetMapping("/index")
    public String home(
            @AuthenticationPrincipal
            Saml2AuthenticatedPrincipal principal) {

        return "Welcome " + principal.getName();
    }

    @GetMapping("/")
    public String home() {
        return "Welcome! SAML authentication successful.";
    }

    @GetMapping("/user")
    public String user(@AuthenticationPrincipal Saml2AuthenticatedPrincipal principal,
                       Authentication authentication) {

        return """
                SAML Authentication Successful!
                
                Username: %s
                Authentication Type: %s
                Attributes: %s
                """.formatted(
                principal.getName(),
                authentication.getClass().getSimpleName(),
                principal.getAttributes()
        );
    }


    @GetMapping("/admin")
    @PreAuthorize("hasAuthority('app-admin')")
    public String admin(@AuthenticationPrincipal Saml2AuthenticatedPrincipal principal, Authentication authentication) {
        return """
                SAML Authentication for Admin Successful!
                
                Username: %s
                Authentication Type: %s
                Attributes: %s
                """.formatted(
                principal.getName(),
                authentication.getClass().getSimpleName(),
                principal.getAttributes()
        );
    }

    @GetMapping("/authorities")
    public String authorities(
            @AuthenticationPrincipal Saml2AuthenticatedPrincipal principal) {

        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        System.out.println("Principal: " + principal.getName());
        System.out.println("Attributes: " + principal.getAttributes());
        System.out.println("Authorities: " + authentication.getAuthorities());

        return authentication.getAuthorities().toString();
    }


}
