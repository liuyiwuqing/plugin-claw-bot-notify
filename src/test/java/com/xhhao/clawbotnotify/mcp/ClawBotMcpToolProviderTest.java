package com.xhhao.clawbotnotify.mcp;

import com.xhhao.clawbotnotify.api.AssistantRuntimeView;
import com.xhhao.clawbotnotify.api.BindingView;
import com.xhhao.clawbotnotify.api.CommandDetail;
import com.xhhao.clawbotnotify.api.CommandView;
import com.xhhao.clawbotnotify.assistant.cli.ManagedCliRuntime;
import com.xhhao.clawbotnotify.assistant.runtime.AssistantRuntimeService;
import com.xhhao.clawbotnotify.binding.BindingService;
import com.xhhao.clawbotnotify.command.CommandRecordService;
import com.xhhao.clawbotnotify.cs.CsConsoleService;
import com.xhhao.clawbotnotify.delivery.TestDeliveryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import run.halo.mcpserver.api.McpToolDefinition;
import run.halo.mcpserver.api.McpToolInvocation;
import run.halo.mcpserver.api.McpToolResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ClawBotMcpToolProviderTest {
    private BindingService bindings;
    private TestDeliveryService deliveries;
    private CommandRecordService commands;
    private CsConsoleService sessions;
    private AssistantRuntimeService runtime;
    private List<McpToolDefinition> tools;

    @BeforeEach
    void setup() {
        bindings = mock(BindingService.class);
        deliveries = mock(TestDeliveryService.class);
        commands = mock(CommandRecordService.class);
        sessions = mock(CsConsoleService.class);
        runtime = mock(AssistantRuntimeService.class);
        tools = new ClawBotMcpToolProvider(new McpToolSupport(), bindings, deliveries, commands, sessions, runtime)
                .tools().collectList().block();
    }

    private McpToolResult invoke(String name, Map<String, Object> args) {
        return tools.stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow()
                .handler().execute(new McpToolInvocation(name, args)).block();
    }

    private static void assertError(McpToolResult result, String code) {
        assertTrue(result.error(), "expected error " + code);
        assertEquals(code, ((Map<?, ?>) result.structuredContent().get("error")).get("code"));
    }

    @Test
    void registersToolsWithExpectedAnnotations() {
        assertEquals(11, tools.size());
        long readOnly = tools.stream().filter(t -> t.annotations().readOnlyHint()).count();
        assertEquals(7, readOnly);
        assertTrue(tools.stream().anyMatch(t -> t.name().equals("reply_clawbot_session")
                && !t.annotations().readOnlyHint() && t.annotations().destructiveHint()));
        assertTrue(tools.stream().anyMatch(t -> t.name().equals("close_clawbot_session")
                && t.annotations().idempotentHint()));
        assertTrue(tools.stream().filter(t -> t.annotations().readOnlyHint()).map(McpToolDefinition::name).toList()
                .containsAll(List.of("get_clawbot_binding", "list_clawbot_commands", "get_clawbot_session")));
    }

    @Test
    void validationErrorsAreInvalidArgument() {
        assertError(invoke("get_clawbot_command", Map.of()), "INVALID_ARGUMENT");
        assertError(invoke("list_clawbot_commands", Map.of("type", "NOPE")), "INVALID_ARGUMENT");
        assertError(invoke("list_clawbot_sessions", Map.of("size", 500)), "INVALID_ARGUMENT");
    }

    @Test
    void bindingProjectionHidesNullsAndKeepsIdentity() {
        when(bindings.get()).thenReturn(Mono.just(new BindingView(
                "primary", 3, "admin", "bot-1", "owner-1", "CONNECTED", true, true, true,
                null, null, null, null, null, null, null, "v1")));
        var result = invoke("get_clawbot_binding", Map.of());
        assertFalse(result.error());
        assertEquals("CONNECTED", result.structuredContent().get("connectionState"));
        assertEquals(3, ((Number) result.structuredContent().get("generation")).intValue());
        assertFalse(result.structuredContent().containsKey("qrState"));
    }

    @Test
    void deliveriesUsePaginationDefaultsAndProjection() {
        when(deliveries.list(1, 20)).thenReturn(Mono.just(new com.xhhao.clawbotnotify.api.DeliveryView.Page(
                1, 20, 1, List.of(new com.xhhao.clawbotnotify.api.DeliveryView(
                "d1", 1, "DONE", "TEST", null, Instant.parse("2026-12-24T00:00:00Z"),
                Instant.parse("2026-12-24T00:01:00Z"), null, "up-1")))));
        var result = invoke("list_clawbot_deliveries", Map.of());
        assertFalse(result.error());
        assertEquals(1, ((Number) result.structuredContent().get("total")).intValue());
        var items = (List<?>) result.structuredContent().get("items");
        assertEquals("DONE", ((Map<?, ?>) items.get(0)).get("state"));
    }

    @Test
    void commandListDelegatesFilters() {
        when(commands.list(eq(2), eq(50), eq("AI"), eq("NEEDS_REVIEW")))
                .thenReturn(Mono.just(new CommandView.Page(2, 50, 0, List.of())));
        var result = invoke("list_clawbot_commands", Map.of("page", 2, "size", 50,
                "type", "AI", "result", "NEEDS_REVIEW"));
        assertFalse(result.error());
        assertEquals(0, ((Number) result.structuredContent().get("total")).intValue());
    }

    @Test
    void commandDetailMapsNotFoundAndContent() {
        var view = new CommandView("in-abc", 1, "AI", "RECORDED", "SUCCEEDED", null, null, null,
                null, null, Instant.now(), null, null, null, null, false, null, null, null, null, null,
                "gpt", null);
        when(commands.detail(eq("mcp"), eq("in-abc"))).thenReturn(Mono.just(new CommandDetail(
                view, "原文", null, null, null, null, null)));
        when(commands.detail(eq("mcp"), eq("in-missing")))
                .thenReturn(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "COMMAND_NOT_FOUND")));

        var found = invoke("get_clawbot_command", Map.of("id", "in-abc"));
        assertFalse(found.error());
        assertEquals("原文", found.structuredContent().get("submittedMarkdown"));
        assertEquals("AI", ((Map<?, ?>) found.structuredContent().get("record")).get("type"));
        assertError(invoke("get_clawbot_command", Map.of("id", "in-missing")), "NOT_FOUND");
    }

    @Test
    void sessionListPassesStateAndProjectsRows() {
        var row = new CsConsoleService.SessionRow("cs-1", "A1", "OPEN", "USER", "u1", "访客",
                false, null, Instant.now(), 4, 2, Instant.now());
        when(sessions.list(eq("OPEN"), eq(1), eq(20)))
                .thenReturn(Mono.just(new CsConsoleService.SessionPage(List.of(row), 1, 1, 20)));

        var result = invoke("list_clawbot_sessions", Map.of("state", "OPEN"));
        assertFalse(result.error());
        var items = (List<?>) result.structuredContent().get("items");
        assertEquals("OPEN", ((Map<?, ?>) items.get(0)).get("state"));
        assertEquals("A1", ((Map<?, ?>) items.get(0)).get("code"));
    }

    @Test
    void sessionDetailAndCloseMapStatusErrors() {
        var row = new CsConsoleService.SessionRow("cs-1", "A1", "CLOSED", "USER", "u1", "访客",
                true, null, Instant.now(), 4, 0, Instant.now());
        when(sessions.detail("cs-1")).thenReturn(Mono.just(new CsConsoleService.SessionDetail(
                row, List.of(new CsConsoleService.MessageRow(1, "visitor", "你好", Instant.now(), "SENT", null)),
                "agent")));
        when(sessions.close("cs-1")).thenReturn(Mono.just(row));
        when(sessions.detail("cs-missing"))
                .thenReturn(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "CS_SESSION_MISSING")));

        var detail = invoke("get_clawbot_session", Map.of("name", "cs-1"));
        assertFalse(detail.error());
        assertEquals("agent", detail.structuredContent().get("agentName"));
        var messages = (List<?>) detail.structuredContent().get("messages");
        assertEquals("你好", ((Map<?, ?>) messages.get(0)).get("text"));

        var closed = invoke("close_clawbot_session", Map.of("name", "cs-1"));
        assertFalse(closed.error());
        assertEquals("CLOSED", closed.structuredContent().get("state"));
        assertError(invoke("get_clawbot_session", Map.of("name", "cs-missing")), "NOT_FOUND");
    }

    @Test
    void replyRejectsInvalidTextAsInvalidArgument() {
        when(sessions.reply("cs-1", "", "client-0001", "mcp"))
                .thenReturn(Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "CS_REPLY_INVALID")));
        var result = invoke("reply_clawbot_session", Map.of("name", "cs-1", "text", "",
                "clientMessageId", "client-0001"));
        assertError(result, "INVALID_ARGUMENT");
    }

    @Test
    void runtimeToolsProjectDependencies() {
        var view = new AssistantRuntimeView(true, true, Instant.now(),
                new AssistantRuntimeView.Dependency("model", true, 120L, null),
                new AssistantRuntimeView.Dependency("cli", false, null, "CLI_MISSING"),
                30, 10, Instant.now(), 2, null,
                new ManagedCliRuntime.Status("managed", "INSTALLED", "1.0.0", "22", null, null, null));
        when(runtime.status()).thenReturn(Mono.just(view));
        when(runtime.retryCli()).thenReturn(Mono.just(view));

        var status = invoke("get_clawbot_assistant_runtime", Map.of());
        assertFalse(status.error());
        assertEquals(true, status.structuredContent().get("enabled"));
        assertEquals("CLI_MISSING", ((Map<?, ?>) status.structuredContent().get("cli")).get("errorCode"));
        assertEquals("1.0.0", ((Map<?, ?>) status.structuredContent().get("cliSetup")).get("cliVersion"));

        var retried = invoke("retry_clawbot_cli_setup", Map.of());
        assertFalse(retried.error());
        assertEquals(2, ((Number) retried.structuredContent().get("cleanedBodies")).intValue());
    }

    @Test
    void testDeliveryConflictMapsTo409() {
        when(deliveries.enqueue(eq("mcp"), any()))
                .thenReturn(Mono.error(new ResponseStatusException(HttpStatus.CONFLICT, "BINDING_DISABLED")));
        assertError(invoke("test_clawbot_delivery", Map.of("idempotencyKey", "k1")), "CONFLICT");
    }

    @Test
    void testDeliveryReturnsProjection() {
        when(deliveries.enqueue("mcp", "k2")).thenReturn(Mono.just(new com.xhhao.clawbotnotify.api.DeliveryView(
                "d2", 1, "PENDING", "TEST", null, null, null, null, null)));
        var result = invoke("test_clawbot_delivery", Map.of("idempotencyKey", "k2"));
        assertFalse(result.error());
        assertEquals("PENDING", result.structuredContent().get("state"));
        assertEquals(1, ((Number) result.structuredContent().get("generation")).intValue());
    }
}
