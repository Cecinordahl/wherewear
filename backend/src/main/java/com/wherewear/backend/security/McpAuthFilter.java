package com.wherewear.backend.security;

import com.wherewear.backend.mcp.McpUserContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;

/**
 * Guards /mcp, the Claude connector endpoint. The counterpart of
 * FirebaseAuthFilter (which only covers /api/**): Claude can't obtain a
 * Firebase ID token, so this delegates to an McpCredentialResolver instead.
 *
 * The resolved user id goes on a request attribute rather than
 * RequestUserContext: the MCP SDK runs tool handlers on its own scheduler
 * threads, where a ThreadLocal set here would be empty. McpServerConfig's
 * context extractor carries the attribute into the MCP transport context.
 */
@Component
public class McpAuthFilter extends OncePerRequestFilter {

    private final McpCredentialResolver credentialResolver;

    public McpAuthFilter(McpCredentialResolver credentialResolver) {
        this.credentialResolver = credentialResolver;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !(uri.equals(McpUserContext.ENDPOINT) || uri.startsWith(McpUserContext.ENDPOINT + "/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        Optional<String> userId = credentialResolver.resolveUserId(request);
        if (userId.isEmpty()) {
            response.setHeader("WWW-Authenticate", "Bearer");
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Missing or invalid MCP credential");
            return;
        }

        request.setAttribute(McpUserContext.USER_ID_ATTRIBUTE, userId.get());
        filterChain.doFilter(request, response);
    }
}
