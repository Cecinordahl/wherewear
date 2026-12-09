package com.wherewear.backend.security;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Optional;

/**
 * Resolves which user an incoming MCP (Claude connector) request belongs to.
 *
 * The seam between "how the caller proves who they are" and everything
 * downstream: McpAuthFilter and the MCP tools only ever see a user id.
 * Today this is ApiKeyCredentialResolver (personal API key). Moving to
 * OAuth 2.1 later means adding a token-verifying implementation of this
 * interface - nothing else changes.
 */
public interface McpCredentialResolver {

    /**
     * @return the user id the request is authenticated as, or empty if the
     *         request carries no valid credential.
     */
    Optional<String> resolveUserId(HttpServletRequest request);
}
