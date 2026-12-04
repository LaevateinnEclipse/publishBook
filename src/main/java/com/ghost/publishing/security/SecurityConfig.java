package com.ghost.publishing.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@Configuration
@EnableMethodSecurity                                              // вторая линия защиты: @PreAuthorize в контроллерах
@EnableTransactionManagement(order = 100, proxyTargetClass = true) // транзакция — снаружи AuditContextAspect (order 200)
public class SecurityConfig {

    /** Пароли — только bcrypt (cost 12). */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, AuthHandlers h) throws Exception {
        http
            .authorizeHttpRequests(a -> a
                .requestMatchers("/css/**", "/js/**", "/img/**", "/favicon.ico", "/login", "/register", "/register/**", "/error").permitAll()
                .requestMatchers("/admin/**", "/api/admin/**").hasRole("ADMIN")
                .requestMatchers("/author/**").hasRole("AUTHOR")
                .requestMatchers("/artist/**").hasRole("ARTIST")
                .requestMatchers("/editor/**").hasRole("EDITOR")
                .requestMatchers("/literary/**").hasRole("LIT_EDITOR")
                .requestMatchers("/production/**").hasRole("PRODUCTION")
                .requestMatchers("/analyst/**").hasRole("ANALYST")
                .requestMatchers("/accountant/**").hasRole("ACCOUNTANT")
                .requestMatchers("/reports/**").hasAnyRole("ANALYST", "ACCOUNTANT")
                .requestMatchers("/api/**").authenticated()
                .anyRequest().authenticated())
            .formLogin(f -> f.loginPage("/login").successHandler(h).failureHandler(h).permitAll())
            .logout(l -> l.logoutSuccessUrl("/login?logout").invalidateHttpSession(true).deleteCookies("JSESSIONID"))
            .exceptionHandling(e -> e.accessDeniedHandler(h).authenticationEntryPoint(h))
            .headers(hd -> hd.contentSecurityPolicy(c -> c.policyDirectives(
                "default-src 'self'; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; "
                + "font-src https://fonts.gstatic.com; img-src 'self' data:; script-src 'self'; "
                + "frame-ancestors 'none'; base-uri 'self'; form-action 'self'")));
        return http.build();
    }
}
