package com.wherewear.backend.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Wires the MCP server for the Claude connector at /mcp.
 *
 * Stateless Streamable HTTP: every tool is a read-only lookup, so there are
 * no sessions to keep - survives restarts/redeploys without clients noticing.
 * Authentication happens in McpAuthFilter before the servlet is reached.
 */
@Configuration
public class McpServerConfig {

    static final String SERVER_NAME = "wherewear";
    static final String SERVER_VERSION = "0.4.0";

    @Bean
    public HttpServletStatelessServerTransport mcpTransport() {
        return HttpServletStatelessServerTransport.builder()
                .messageEndpoint(McpUserContext.ENDPOINT)
                .contextExtractor(McpServerConfig::extractUserContext)
                .build();
    }

    @Bean(destroyMethod = "close")
    public McpStatelessSyncServer mcpServer(HttpServletStatelessServerTransport mcpTransport,
                                            WardrobeMcpTools readTools, WardrobeEditMcpTools editTools,
                                            PackingMcpTools packingTools, ItemGridApp itemGridApp) {
        List<SyncToolSpecification> tools = new ArrayList<>(readTools.toolSpecifications());
        tools.addAll(editTools.toolSpecifications());
        tools.addAll(packingTools.toolSpecifications());
        tools.addAll(itemGridApp.toolSpecifications());
        return McpServer.sync(mcpTransport)
                .serverInfo(SERVER_NAME, SERVER_VERSION)
                .instructions("Wherewear tracks what clothes and gear the user keeps at each of their places. "
                        + "When making a packing list for a trip to one of those places, call list_locations, "
                        + "then list_items for the destination, and leave out what is already there. "
                        + "The user can also ask you to add, update, move or delete items; confirm before deleting. "
                        + "Packing lists are saved per location and season (Vinter, Vår, Sommer, Høst), e.g. "
                        + "'Hytto · Vinter', and show up in the web app. When you make a packing list: call "
                        + "list_items for the location, and only add what isn't already there. Use "
                        + "list_packing_lists first to reuse an existing list. Ids are internal: never show them "
                        + "to the user. Confirm with the user before deleting a packing list.")
                .capabilities(ServerCapabilities.builder()
                        .tools(false)
                        .resources(false, false)
                        .extensions(ItemGridApp.extensionCapability())
                        .build())
                .tools(tools)
                .resources(List.of(itemGridApp.resourceSpecification()))
                .build();
    }

    @Bean
    public ServletRegistrationBean<HttpServletStatelessServerTransport> mcpServlet(
            HttpServletStatelessServerTransport mcpTransport) {
        return new ServletRegistrationBean<>(mcpTransport, McpUserContext.ENDPOINT);
    }

    static McpTransportContext extractUserContext(HttpServletRequest request) {
        Object userId = request.getAttribute(McpUserContext.USER_ID_ATTRIBUTE);
        return userId == null
                ? McpTransportContext.EMPTY
                : McpTransportContext.create(Map.of(McpUserContext.USER_ID_ATTRIBUTE, userId));
    }
}
