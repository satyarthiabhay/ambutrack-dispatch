package com.ambutrack.api.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
@Profile("local")
public class LocalProfileConfiguration {
    @Bean
    PasswordEncoder localPasswordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
