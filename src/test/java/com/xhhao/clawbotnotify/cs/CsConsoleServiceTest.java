package com.xhhao.clawbotnotify.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.xhhao.clawbotnotify.assistant.AssistantFixture;
import com.xhhao.clawbotnotify.model.ChatMessage;
import com.xhhao.clawbotnotify.model.ChatSession;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;

class CsConsoleServiceTest {
    private static CustomerServiceSettings settings() {
        var settings = mock(CustomerServiceSettings.class);
        when(settings.get()).thenReturn(Mono.just(new CustomerServiceSettings.Config()));
        return settings;
    }

    private static ChatSession session(AssistantFixture f, String name, ChatSession.State state, String code) {
        var session = new ChatSession();
        var metadata = new Metadata();
        metadata.setName(name);
        metadata.setCreationTimestamp(Instant.now());
        session.setMetadata(metadata);
        var spec = new ChatSession.Spec();
        spec.setVisitorKey("user:" + name);
        spec.setVisitorType(ChatSession.VisitorType.USER);
        spec.setUsername(name);
        spec.setSessionCode(code);
        spec.setGeneration(3);
        spec.setState(state);
        spec.setLastMessageSeq(1);
        session.setSpec(spec);
        return f.resources.put(session, true);
    }

    private static void message(AssistantFixture f, String session, String name, long seq, String text) {
        var bodyRef = "body-" + name;
        f.secrets.create(bodyRef, Map.of("body", text)).block();
        var message = new ChatMessage();
        var metadata = new Metadata();
        metadata.setName(name);
        message.setMetadata(metadata);
        var spec = new ChatMessage.Spec();
        spec.setSessionName(session);
        spec.setSeq(seq);
        spec.setRole(ChatMessage.Role.VISITOR);
        spec.setBodyRef(bodyRef);
        message.setSpec(spec);
        f.resources.put(message, true);
    }

    private static CsConsoleService service(AssistantFixture f) {
        var settings = settings();
        var emails = mock(CsEmailNotifier.class);
        when(emails.notifyVisitor(any(), any())).thenReturn(Mono.just(false));
        return new CsConsoleService(
                f.resources.client, new CsMessageService(f.resources.client, f.secrets, settings), settings, emails);
    }

    @Test
    void theListFiltersByStateAndCountsTheWholeSet() throws Exception {
        var f = new AssistantFixture();
        session(f, "cs-open", ChatSession.State.AWAITING_AGENT, "K-OPEN01");
        session(f, "cs-closed", ChatSession.State.CLOSED, "K-CLOSED1");
        var service = service(f);

        var all = service.list(null, 1, 20).block();
        assertThat(all.total()).isEqualTo(2);
        assertThat(all.items())
                .extracting(CsConsoleService.SessionRow::code)
                .containsExactlyInAnyOrder("K-OPEN01", "K-CLOSED1");

        var waiting = service.list("AWAITING_AGENT", 1, 20).block();
        assertThat(waiting.total()).isEqualTo(1);
        assertThat(waiting.items().getFirst().name()).isEqualTo("cs-open");

        assertThatThrownBy(() -> service.list("WHATEVER", 1, 20).block())
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("CS_STATE_INVALID");
    }

    @Test
    void theDetailDecryptsTheTranscriptInOrder() throws Exception {
        var f = new AssistantFixture();
        session(f, "cs-open", ChatSession.State.AWAITING_AGENT, "K-OPEN01");
        message(f, "cs-open", "cs-msg-a", 1, "你好");
        message(f, "cs-open", "cs-msg-b", 2, "想问下主题");
        var service = service(f);

        var detail = service.detail("cs-open").block();
        assertThat(detail.messages())
                .extracting(CsConsoleService.MessageRow::text)
                .containsExactly("你好", "想问下主题");
        assertThat(detail.agentName()).isEqualTo("客服");
        assertThat(detail.session().code()).isEqualTo("K-OPEN01");
    }

    @Test
    void closingTwiceIsSafeAndRecordsTheReason() throws Exception {
        var f = new AssistantFixture();
        session(f, "cs-open", ChatSession.State.AWAITING_AGENT, "K-OPEN01");
        var service = service(f);

        var closed = service.close("cs-open").block();
        assertThat(closed.state()).isEqualTo("CLOSED");
        var stored = f.resources.get(ChatSession.class, "cs-open");
        assertThat(stored.getSpec().getClosedAt()).isNotNull();
        assertThat(stored.getSpec().getCloseReason()).isEqualTo("CONSOLE");

        int updates = f.resources.updates.get();
        service.close("cs-open").block();
        assertThat(f.resources.updates.get()).as("已关闭的会话不再重复写入").isEqualTo(updates);
    }

    @Test
    void aConsoleReplyIsAttributedAndWrittenOnce() throws Exception {
        var f = new AssistantFixture();
        session(f, "cs-open", ChatSession.State.AWAITING_AGENT, "K-OPEN01");
        var service = service(f);

        var detail =
                service.reply("cs-open", "这是控制台回复", "console-id-0001", "lywq").block();

        assertThat(detail.messages()).hasSize(1);
        var written = detail.messages().getFirst();
        assertThat(written.role()).isEqualTo("AGENT");
        assertThat(written.text()).isEqualTo("这是控制台回复");
        assertThat(written.actor()).isEqualTo("lywq");
        assertThat(detail.session().state()).isEqualTo("AWAITING_VISITOR");

        // Same client id must resolve to the same message instead of appending a second one.
        var again =
                service.reply("cs-open", "这是控制台回复", "console-id-0001", "lywq").block();
        assertThat(again.messages()).hasSize(1);
    }

    @Test
    void consoleReplyValidatesTheBody() throws Exception {
        var f = new AssistantFixture();
        session(f, "cs-open", ChatSession.State.AWAITING_AGENT, "K-OPEN01");
        var service = service(f);

        assertThatThrownBy(() -> service.reply("cs-open", "   ", "console-id-0002", "lywq")
                        .block())
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("CS_REPLY_INVALID");
        assertThatThrownBy(() -> service.reply("cs-open", "你好", "短", "lywq").block())
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("CS_CLIENT_ID_INVALID");
    }

    @Test
    void aClosedSessionCannotBeRepliedTo() throws Exception {
        var f = new AssistantFixture();
        session(f, "cs-closed", ChatSession.State.CLOSED, "K-CLOSED1");
        var service = service(f);

        assertThatThrownBy(() -> service.reply("cs-closed", "还在吗", "console-id-0003", "lywq")
                        .block())
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("CS_SESSION_CLOSED");
    }

    @Test
    void anUnknownSessionIsNotFound() throws Exception {
        var f = new AssistantFixture();
        var service = service(f);
        assertThatThrownBy(() -> service.detail("cs-missing").block())
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("CS_SESSION_MISSING");
    }
}
