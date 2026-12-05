package com.ambutrack.api.config;

import com.ambutrack.api.domain.security.Role;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class SecurityConfiguration {
    @Bean
    SecretKey jwtSecretKey(@Value("${ambutrack.security.jwt-secret}") String secret) {
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < 32) {
            throw new IllegalArgumentException("AMBUTRACK_JWT_SECRET must be at least 32 bytes");
        }
        return new SecretKeySpec(key, "HmacSHA256");
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSecretKey) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtSecretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("ambutrack"));
        return decoder;
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtSecretKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSecretKey));
    }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            String role = jwt.getClaimAsString("role");
            if (role == null) {
                return List.of();
            }
            return List.of(new SimpleGrantedAuthority("ROLE_" + Role.valueOf(role).name()));
        });
        return converter;
    }

    @Bean
    Clock applicationClock() {
        return Clock.systemUTC();
    }

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAuthenticationConverter jwtAuthenticationConverter,
            Environment environment)
            throws Exception {
        boolean localProfile = environment.acceptsProfiles(Profiles.of("local"));
        boolean devProfile = environment.acceptsProfiles(Profiles.of("dev"));
        HttpSecurity security = http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(rules -> {
                    rules
                        .requestMatchers("/actuator/health").permitAll()
                        .requestMatchers("/demo", "/demo/**", "/app", "/app/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/dev/token").permitAll()
                        .requestMatchers(HttpMethod.POST, "/v1/auth/register", "/v1/auth/login")
                                .permitAll();
                    if (localProfile) {
                        rules.requestMatchers(HttpMethod.POST, "/v1/emergencies")
                                .hasRole("CALLER");
                    } else if (devProfile) {
                        rules.requestMatchers(HttpMethod.POST, "/v1/emergencies").permitAll();
                    } else {
                        rules.requestMatchers(HttpMethod.POST, "/v1/emergencies")
                                .hasRole("CALLER");
                    }
                    rules
                        .requestMatchers(HttpMethod.GET, "/v1/trips/*/stream").permitAll()
                        .requestMatchers(HttpMethod.GET, "/v1/fleet").hasRole("DISPATCHER")
                        .requestMatchers(HttpMethod.GET, "/v1/trips").hasRole("DISPATCHER")
                        .requestMatchers(HttpMethod.GET, "/v1/trips/*/timeline")
                                .hasRole("DISPATCHER")
                        .requestMatchers(HttpMethod.GET, "/v1/trips/*/track")
                                .hasRole("DISPATCHER")
                        .requestMatchers(HttpMethod.POST, "/v1/ambulances/*/pings").hasRole("DRIVER")
                        .requestMatchers("/v1/**").authenticated()
                        .anyRequest().permitAll();
                })
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt ->
                        jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)))
                ;
        return security.build();
    }
}
