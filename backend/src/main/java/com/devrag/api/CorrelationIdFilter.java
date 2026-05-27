package com.devrag.api;

import static com.devrag.common.Mdc.CORRELATION_ID;
import static com.devrag.common.Mdc.CORRELATION_ID_HEADER;
import static org.apache.commons.lang3.StringUtils.isBlank;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.jspecify.annotations.NonNull;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class CorrelationIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        var id = request.getHeader(CORRELATION_ID_HEADER);
        if (isBlank(id)) {
            id = UUID.randomUUID().toString();
        }

        MDC.put(CORRELATION_ID, id);
        response.setHeader(CORRELATION_ID_HEADER, id);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(CORRELATION_ID);
        }
    }
}
