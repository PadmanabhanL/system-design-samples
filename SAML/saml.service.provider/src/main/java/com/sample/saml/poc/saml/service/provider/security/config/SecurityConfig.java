package com.sample.saml.poc.saml.service.provider.security.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.saml2.provider.service.authentication.OpenSaml5AuthenticationProvider;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
//@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    /*@Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http) throws Exception {

        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/public",
                                "/saml2/metadata/**",
                                "/saml2/service-provider-metadata/**"
                        ).permitAll()
                        .anyRequest().authenticated()
                )
                .saml2Login(Customizer.withDefaults())
                .saml2Metadata(Customizer.withDefaults());

        return http.build();
    }
*/

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http)
            throws Exception {

        OpenSaml5AuthenticationProvider provider =
                new OpenSaml5AuthenticationProvider();

        provider.setResponseAuthenticationConverter(
                new CustomSamlAuthenticationConverter()
        );

        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/public", "/saml2/metadata/**",
                                "/saml2/service-provider-metadata/**").permitAll()
                        .anyRequest().authenticated()
                )
                .saml2Login(saml -> saml
                        .authenticationManager(
                                new ProviderManager(provider)
                        )
                )
                .saml2Metadata(Customizer.withDefaults());

        return http.build();
    }

}
