package com.xhhao.clawbotnotify.mcp;

import com.xhhao.clawbotnotify.assistant.runtime.AssistantRuntimeService;
import com.xhhao.clawbotnotify.binding.BindingService;
import com.xhhao.clawbotnotify.command.CommandRecordService;
import com.xhhao.clawbotnotify.cs.CsConsoleService;
import com.xhhao.clawbotnotify.delivery.TestDeliveryService;
import com.xhhao.clawbotnotify.model.InboundCommand;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.mcpserver.api.McpToolDefinition;
import run.halo.mcpserver.api.McpToolProvider;

import static com.xhhao.clawbotnotify.mcp.McpSchemas.choice;
import static com.xhhao.clawbotnotify.mcp.McpSchemas.fields;
import static com.xhhao.clawbotnotify.mcp.McpSchemas.object;
import static com.xhhao.clawbotnotify.mcp.McpSchemas.paged;
import static com.xhhao.clawbotnotify.mcp.McpSchemas.text;

/** 微信公众号通知插件 MCP 工具：绑定、投递、指令记录、客服会话与 AI 运行时。 */
public final class ClawBotMcpToolProvider implements McpToolProvider {
    private static final String MCP_USER = "mcp";

    private final McpToolSupport support;
    private final BindingService bindings;
    private final TestDeliveryService deliveries;
    private final CommandRecordService commands;
    private final CsConsoleService sessions;
    private final AssistantRuntimeService runtime;

    ClawBotMcpToolProvider(McpToolSupport support, BindingService bindings,
                           TestDeliveryService deliveries, CommandRecordService commands,
                           CsConsoleService sessions, AssistantRuntimeService runtime) {
        this.support = support;
        this.bindings = bindings;
        this.deliveries = deliveries;
        this.commands = commands;
        this.sessions = sessions;
        this.runtime = runtime;
    }

    @Override
    public Flux<McpToolDefinition> tools() {
        return Flux.just(
                support.tool("get_clawbot_binding", "查询微信公众号绑定", "Get the current WeChat official account binding: connection state, QR login session, credentials readiness. Read-only.", true, true,
                        object(fields()), McpOutputs.binding(),
                        args -> bindings.get().map(McpViews::binding)),
                support.tool("list_clawbot_deliveries", "查询通知投递记录", "Page through outbound notification deliveries kept for review. Read-only.", true, true,
                        paged(fields()), McpOutputs.pageOf(McpOutputs.delivery()),
                        args -> {
                            var q = McpToolSupport.queryArgs(args);
                            return deliveries.list(intArg(q, "page", 1), intArg(q, "size", 20))
                                    .map(McpViews::deliveries);
                        }),
                support.tool("list_clawbot_commands", "查询指令记录", "Page through captured inbound commands and assistant requests. Optional filters: type and result write state (NEEDS_REVIEW expands to UNKNOWN/PARTIAL/EXECUTING). Read-only.", true, true,
                        paged(fields("type", choice((Object[]) InboundCommand.Type.values()),
                                "result", choice("READY", "EXECUTING", "SUCCEEDED", "AWAITING_APPROVAL",
                                        "REJECTED", "UNKNOWN", "PARTIAL", "NEEDS_REVIEW"))),
                        McpOutputs.commandPage(),
                        args -> {
                            var q = McpToolSupport.queryArgs(args);
                            return commands.list(intArg(q, "page", 1), intArg(q, "size", 20),
                                            q.getFirst("type"), q.getFirst("result"))
                                    .map(McpViews::commandPage);
                        }),
                support.tool("get_clawbot_command", "查询指令详情", "Get an inbound command detail with decrypted markdown content and draft preview when available. Read-only.", true, true,
                        object(fields("id", text(120)), "id"), McpOutputs.commandDetail(),
                        args -> McpToolSupport.required(commands.detail(MCP_USER, (String) args.get("id")))
                                .map(McpViews::commandDetail)),
                support.tool("list_clawbot_sessions", "查询客服会话列表", "Page through customer service chat sessions. Optional state filter. Read-only.", true, true,
                        paged(fields("state", choice("OPEN", "AWAITING_AGENT", "AWAITING_VISITOR", "CLOSED"))),
                        McpOutputs.pageOf(McpOutputs.session()),
                        args -> {
                            var q = McpToolSupport.queryArgs(args);
                            return sessions.list(q.getFirst("state"), intArg(q, "page", 1), intArg(q, "size", 20))
                                    .map(McpViews::sessions);
                        }),
                support.tool("get_clawbot_session", "查询客服会话详情", "Get a chat session with its recent message transcript (up to 50 messages). Read-only.", true, true,
                        object(fields("name", text(120)), "name"), McpOutputs.sessionDetail(),
                        args -> McpToolSupport.required(sessions.detail((String) args.get("name")))
                                .map(McpViews::sessionDetail)),
                support.tool("reply_clawbot_session", "回复客服会话", "Append an agent reply to an open chat session. clientMessageId must match [A-Za-z0-9_-]{8,64} and is used for deduplication. Not idempotent.", false, false,
                        object(fields("name", text(120), "text", text(4000), "clientMessageId", text(64)),
                                "name", "text", "clientMessageId"),
                        McpOutputs.sessionDetail(),
                        args -> McpToolSupport.required(sessions.reply((String) args.get("name"),
                                        (String) args.get("text"), (String) args.get("clientMessageId"), MCP_USER))
                                .map(McpViews::sessionDetail)),
                support.tool("close_clawbot_session", "关闭客服会话", "Close a chat session; closing an already closed session is a no-op. Idempotent.", false, true,
                        object(fields("name", text(120)), "name"), McpOutputs.session(),
                        args -> McpToolSupport.required(sessions.close((String) args.get("name")))
                                .map(McpViews::session)),
                support.tool("get_clawbot_assistant_runtime", "查询 AI 助手运行时", "Get AI assistant runtime readiness: model and CLI availability, retention and cleanup state. Read-only.", true, true,
                        object(fields()), McpOutputs.runtime(),
                        args -> runtime.status().map(McpViews::runtime)),
                support.tool("retry_clawbot_cli_setup", "重试 CLI 运行环境安装", "Retry installing the managed CLI runtime required by the AI assistant. Not idempotent.", false, false,
                        object(fields()), McpOutputs.runtime(),
                        args -> runtime.retryCli().map(McpViews::runtime)),
                support.tool("test_clawbot_delivery", "发送测试通知", "Enqueue a test notification to the bound WeChat user; the binding must be enabled. Not idempotent.", false, false,
                        object(fields("idempotencyKey", text(200)), "idempotencyKey"), McpOutputs.delivery(),
                        args -> McpToolSupport.required(deliveries.enqueue(MCP_USER,
                                        (String) args.get("idempotencyKey")))
                                .map(McpViews::delivery)));
    }

    private static int intArg(org.springframework.util.MultiValueMap<String, String> q, String key, int fallback) {
        String value = q.getFirst(key);
        if (value == null || value.isBlank()) return fallback;
        return Integer.parseInt(value);
    }
}
