package com.wherewear.backend.mcp;

import io.modelcontextprotocol.common.McpTransportContext;

/**
 * How the authenticated user id travels from McpAuthFilter (HTTP layer)
 * to the MCP tool handlers: request attribute -> MCP transport context.
 */
public final class McpUserContext {

    public static final String ENDPOINT = "/mcp";
    public static final String USER_ID_ATTRIBUTE = "wherewear.mcp.userId";

    private McpUserContext() {
    }

    public static String requireUserId(McpTransportContext context) {
        if (context.get(USER_ID_ATTRIBUTE) instanceof String userId) {
            return userId;
        }
        // McpAuthFilter rejects unauthenticated requests before they reach the
        // MCP server, so this means the filter/extractor wiring is broken.
        throw new IllegalStateException("No authenticated user in MCP transport context");
    }
}
