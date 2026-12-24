package com.example.faas;

import java.util.Optional;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Finds out who is calling. Controllers require the owner this sets, so a path that somehow
 * skipped this check would be refused, not served.
 */
@Configuration
class ApiKeyCheck implements WebMvcConfigurer, HandlerInterceptor {

    static final String OWNER = "faas.owner";
    private static final String SCHEME = "Bearer ";

    private final ApiKeys keys;

    ApiKeyCheck(ApiKeys keys) {
        this.keys = keys;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/**").excludePathPatterns("/api/v1/health", "/error");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        Optional<String> owner = header == null || !header.startsWith(SCHEME)
                ? Optional.empty() : keys.ownerOf(header.substring(SCHEME.length()));
        if (owner.isPresent()) {
            request.setAttribute(OWNER, owner.get());
            return true;
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"Send a valid API key in the header Authorization: Bearer <key>\"}");
        return false;
    }
}
