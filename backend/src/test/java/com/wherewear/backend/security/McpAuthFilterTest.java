package com.wherewear.backend.security;

import com.wherewear.backend.mcp.McpUserContext;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class McpAuthFilterTest {

    @Test
    void rejectsUnauthenticatedMcpRequest() throws Exception {
        McpAuthFilter filter = new McpAuthFilter(request -> Optional.empty());
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(new MockHttpServletRequest("POST", "/mcp"), response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void passesAuthenticatedUserOnAsRequestAttribute() throws Exception {
        McpAuthFilter filter = new McpAuthFilter(request -> Optional.of("uid-1"));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isSameAs(request);
        assertThat(request.getAttribute(McpUserContext.USER_ID_ATTRIBUTE)).isEqualTo("uid-1");
    }

    @Test
    void ignoresNonMcpPaths() throws Exception {
        McpAuthFilter filter = new McpAuthFilter(request -> Optional.empty());
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(new MockHttpServletRequest("GET", "/mcpfoo"), new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
    }
}
