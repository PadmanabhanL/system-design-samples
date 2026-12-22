package com.sample.saml.poc.saml.service.provider.security.config;


import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.saml2.provider.service.authentication.OpenSaml5AuthenticationProvider;
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticatedPrincipal;
import org.springframework.security.saml2.provider.service.authentication.Saml2Authentication;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public class CustomSamlAuthenticationConverter
        implements Converter<OpenSaml5AuthenticationProvider.ResponseToken,
        Saml2Authentication> {

    private final OpenSaml5AuthenticationProvider
            .ResponseAuthenticationConverter delegate =
            new OpenSaml5AuthenticationProvider
                    .ResponseAuthenticationConverter();

    @Override
    public Saml2Authentication convert(
            OpenSaml5AuthenticationProvider.ResponseToken responseToken) {

        Saml2Authentication authentication =
                delegate.convert(responseToken);

        Saml2AuthenticatedPrincipal principal =
                (Saml2AuthenticatedPrincipal)
                        authentication.getPrincipal();

        Collection<GrantedAuthority> authorities =
                new ArrayList<>(authentication.getAuthorities());

        List<Object> roles =
                principal.getAttribute("Role");

        if (roles != null) {
            for (Object role : roles) {
                authorities.add(
                        new SimpleGrantedAuthority(role.toString())
                );
            }
        }

        return new Saml2Authentication(
                principal,
                authentication.getSaml2Response(),
                authorities
        );
    }
}
