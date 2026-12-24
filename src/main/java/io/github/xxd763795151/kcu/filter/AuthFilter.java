package io.github.xxd763795151.kcu.filter;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * @author: xuxd
 * @date: 2023/5/9 21:20
 **/
@Slf4j
@Component
public class AuthFilter implements Filter {

    private final AuthConfig authConfig;

    private final String TOKEN_HEADER = "X-Auth-Token";

    private final String AUTH_URI_PREFIX = "/auth";

    public AuthFilter(AuthConfig authConfig) {
        this.authConfig = authConfig;
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain filterChain) throws IOException, ServletException {
        if (!authConfig.isEnable()) {
            filterChain.doFilter(servletRequest, servletResponse);
            return;
        }
        HttpServletRequest request = (HttpServletRequest) servletRequest;
        HttpServletResponse response = (HttpServletResponse) servletResponse;
        String accessToken = request.getHeader(TOKEN_HEADER);

        String requestPath = RequestPathUtil.getPathWithinContext(request);
        if (isResourceRequest(requestPath)) {
            filterChain.doFilter(servletRequest, servletResponse);
            return;
        }
        if (isAuthRequest(requestPath)) {
            filterChain.doFilter(servletRequest, servletResponse);
            return;
        }
        if (StringUtils.isEmpty(accessToken)) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            return;
        }

        Credentials credentials = AuthUtil.parseToken(authConfig.getSecret(), accessToken);
        if (credentials.isInvalid()) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            return;
        }
        request.setAttribute("credentials", credentials);

        try {
            CredentialsContext.set(credentials);
            filterChain.doFilter(servletRequest, servletResponse);
        } finally {
            CredentialsContext.remove();
        }
    }

    private boolean isResourceRequest(String requestPath) {
        return requestPath.contains(".") || requestPath.equals("/");
    }

    private boolean isAuthRequest(String requestPath) {
        return requestPath.equals(AUTH_URI_PREFIX) || requestPath.startsWith(AUTH_URI_PREFIX + "/");
    }
}
