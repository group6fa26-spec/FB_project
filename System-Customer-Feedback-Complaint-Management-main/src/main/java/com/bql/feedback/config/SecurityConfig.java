package com.bql.feedback.config;

import com.bql.feedback.exception.ErrorResponse;
import com.bql.feedback.security.JwtAuthenticationFilter;
import com.bql.feedback.security.JwtService;
import com.bql.feedback.security.RateLimitFilter;
import com.bql.feedback.security.SecurityMonitoringService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

// Chức năng cấu hình bảo mật Spring Security (JWT, phân quyền API, lọc rate limit)
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtService jwtService;
    private final SecurityMonitoringService securityMonitoringService;

    public SecurityConfig(
            JwtService jwtService,
            ObjectProvider<SecurityMonitoringService> securityMonitoringService
    ) {
        this.jwtService = jwtService;
        this.securityMonitoringService = securityMonitoringService.getIfAvailable();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecurityFilterChain filterChain(
            HttpSecurity http,
            @Value("${app.security.rate-limit.auth-per-minute:10}") int authPerMinute,
            @Value("${app.security.rate-limit.feedback-per-minute:20}") int feedbackPerMinute,
            @Value("${app.security.rate-limit.trust-forwarded-for:false}") boolean trustForwardedFor
    ) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        // Cho phép truy cập công khai các API đăng nhập, đăng ký, quên mật khẩu và kiểm tra sức khỏe hệ thống
                        .requestMatchers("/api/auth/login", "/api/auth/register").permitAll()
                        .requestMatchers("/api/auth/forgot-password", "/api/auth/reset-password").permitAll()
                        .requestMatchers("/actuator/health").permitAll()
                        .requestMatchers("/actuator/**").hasRole("CS_MANAGER")
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().permitAll())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, authEx) -> {
                            if (securityMonitoringService != null) {
                                securityMonitoringService.recordBlockedRequest(401, req.getMethod(), req.getRequestURI(), authEx.getMessage());
                            }
                            writeErrorResponse(res, HttpStatus.UNAUTHORIZED, "Vui lòng đăng nhập");
                        })
                        .accessDeniedHandler((req, res, deniedEx) -> {
                            if (securityMonitoringService != null) {
                                securityMonitoringService.recordBlockedRequest(403, req.getMethod(), req.getRequestURI(), deniedEx.getMessage());
                            }
                            writeErrorResponse(res, HttpStatus.FORBIDDEN,
                                    "Bạn không có quyền thực hiện thao tác này");
                        }))
                // Xác thực token JWT trước khi kiểm tra quyền truy cập
                .addFilterBefore(new JwtAuthenticationFilter(jwtService),
                        UsernamePasswordAuthenticationFilter.class)
                // Giới hạn tần suất request theo IP trước khi xác thực JWT
                .addFilterBefore(new RateLimitFilter(authPerMinute, feedbackPerMinute, trustForwardedFor, securityMonitoringService),
                        JwtAuthenticationFilter.class);
        return http.build();
    }

    private void writeErrorResponse(HttpServletResponse response, HttpStatus status, String message)
            throws IOException {
        ErrorResponse body = ErrorResponse.of(status, message);
        response.setStatus(status.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        String json = "{\"timestamp\":\"" + body.timestamp()
                + "\",\"status\":" + body.status()
                + ",\"error\":\"" + escapeJson(body.error())
                + "\",\"message\":\"" + escapeJson(body.message()) + "\"}";
        response.getWriter().write(json);
    }

    private String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}