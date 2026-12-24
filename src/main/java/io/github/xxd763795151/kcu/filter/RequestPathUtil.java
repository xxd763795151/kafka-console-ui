package io.github.xxd763795151.kcu.filter;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.StringUtils;

/**
 * Strip the configured servlet context path from the incoming request URI so
 * filter path checks work consistently under both "/" and custom prefixes.
 */
final class RequestPathUtil {

    private RequestPathUtil() {
    }

    static String getPathWithinContext(HttpServletRequest request) {
        String requestUri = request.getRequestURI();
        if (StringUtils.isEmpty(requestUri)) {
            return "/";
        }
        String contextPath = request.getContextPath();
        if (StringUtils.isNotEmpty(contextPath) && !"/".equals(contextPath)) {
            String normalizedContext = contextPath.endsWith("/")
                    ? contextPath.substring(0, contextPath.length() - 1)
                    : contextPath;
            if (requestUri.equals(normalizedContext)) {
                return "/";
            }
            if (requestUri.startsWith(normalizedContext + "/")) {
                return requestUri.substring(normalizedContext.length());
            }
        }
        return requestUri;
    }
}
