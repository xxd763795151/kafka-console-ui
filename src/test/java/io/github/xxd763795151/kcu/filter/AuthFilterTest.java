package io.github.xxd763795151.kcu.filter;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class AuthFilterTest {

    private AuthFilter enabledFilter() {
        AuthConfig config = new AuthConfig();
        config.setEnable(true);
        config.setSecret("test-secret");
        return new AuthFilter(config);
    }

    @Test
    void shouldAllowRootStaticAndAuthRequestsUnderCustomContextPath() throws Exception {
        AuthFilter filter = enabledFilter();

        for (String[] pair : new String[][]{
                {"/kc", "/kc/"},
                {"/kc", "/kc"},
                {"/kc", "/kc/index.html"},
                {"/kc", "/kc/assets/app.js"},
                {"/kc", "/kc/auth/enable"},
                {"/kc", "/kc/auth/login"},
                {"/ops/kc", "/ops/kc/"},
                {"/ops/kc", "/ops/kc/auth/enable"}
        }) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", pair[1]);
            request.setContextPath(pair[0]);
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilter(request, response, chain);

            assertThat(response.getStatus()).isEqualTo(HttpStatus.OK.value());
            verify(chain).doFilter(request, response);
        }
    }

    @Test
    void shouldRequireTokenForApiRequestsEvenWhenContextPathContainsDot() throws Exception {
        AuthFilter filter = enabledFilter();

        for (String[] pair : new String[][]{
                {"/kc", "/kc/topic/list"},
                {"/kc", "/kc/auth-other"},
                {"/kc.v1", "/kc.v1/topic/list"},
                {"/ops/kc", "/ops/kc/cluster"}
        }) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", pair[1]);
            request.setContextPath(pair[0]);
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilter(request, response, chain);

            assertThat(response.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
            verifyNoInteractions(chain);
        }
    }

    @Test
    void shouldAllowValidTokenUnderCustomContextPathAndClearThreadLocal() throws Exception {
        AuthFilter filter = enabledFilter();
        Credentials credentials = new Credentials();
        credentials.setUsername("admin");
        credentials.setRoleIdList(List.of(1L));
        credentials.setExpiration(System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1));
        String token = AuthUtil.generateToken("test-secret", credentials);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/kc/topic/list");
        request.setContextPath("/kc");
        request.addHeader("X-Auth-Token", token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {
            assertThat(CredentialsContext.get()).isNotNull();
            assertThat(CredentialsContext.get().getUsername()).isEqualTo("admin");
        };

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(HttpStatus.OK.value());
        assertThat(CredentialsContext.get()).isNull();
    }
}
