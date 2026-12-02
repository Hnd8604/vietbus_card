package com.buscard.backend.security;

import com.buscard.backend.service.AuditService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/** Stateless bearer-token security. Anything not listed is reserved for ADMIN. */
@Configuration
public class SecurityConfig {

    private static final String ADMIN = "ADMIN";
    private static final String KIOSK = "KIOSK";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, AuthService authService, AuditService audit,
                                            ObjectMapper json) throws Exception {
        http
                // No cookies are used, so there is nothing for a cross-site request to ride on.
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .headers(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new BearerTokenFilter(authService), UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, resp, ex) ->
                                writeError(json, resp, 401, "Chưa đăng nhập hoặc phiên đã hết hạn"))
                        .accessDeniedHandler((req, resp, ex) -> {
                            audit.record("ACCESS_DENIED", req.getMethod() + " " + req.getRequestURI(), null, false);
                            writeError(json, resp, 403, "Không đủ quyền thực hiện thao tác này");
                        }))
                .authorizeHttpRequests(a -> a
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/logout").authenticated()

                        // KIOSK reaches one passenger at a time, with a holder session checked by the controllers
                        .requestMatchers(HttpMethod.GET, "/api/passengers/*", "/api/passengers/*/photo")
                        .hasAnyRole(ADMIN, KIOSK)
                        .requestMatchers(HttpMethod.PUT, "/api/passengers/*", "/api/passengers/*/photo")
                        .hasAnyRole(ADMIN, KIOSK)

                        .requestMatchers(HttpMethod.GET, "/api/cards/*", "/api/cards/*/challenge").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/cards/*/sync").hasAnyRole(ADMIN, KIOSK)
                        .requestMatchers(HttpMethod.POST, "/api/cards/*/holder-session").hasAnyRole(ADMIN, KIOSK)
                        .requestMatchers(HttpMethod.POST, "/api/cards/*/fraud-report").authenticated()

                        .requestMatchers(HttpMethod.GET, "/api/blacklist").authenticated()

                        .requestMatchers(HttpMethod.GET, "/api/issuer/public-key").hasAnyRole(ADMIN, KIOSK)
                        // per-command rules are enforced by IssuerService
                        .requestMatchers(HttpMethod.POST, "/api/issuer/sign").authenticated()

                        .requestMatchers(HttpMethod.POST, "/api/transactions").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/transactions/card/*").hasAnyRole(ADMIN, KIOSK)

                        .requestMatchers(HttpMethod.GET, "/api/trips").hasAnyRole(ADMIN, KIOSK)
                        .requestMatchers(HttpMethod.GET, "/api/routes", "/api/fares/quote", "/api/passes/pricing")
                        .authenticated()

                        .anyRequest().hasRole(ADMIN));
        return http.build();
    }

    private static void writeError(ObjectMapper json, HttpServletResponse resp, int status, String message)
            throws IOException {
        resp.setStatus(status);
        resp.setContentType(MediaType.APPLICATION_JSON_VALUE);
        resp.setCharacterEncoding(StandardCharsets.UTF_8.name());
        json.writeValue(resp.getOutputStream(), Map.of("error", message));
    }
}
