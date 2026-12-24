package com.xhhao.clawbotnotify.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xhhao.clawbotnotify.assistant.AssistantFixture;
import com.xhhao.clawbotnotify.model.ChatMessage;
import com.xhhao.clawbotnotify.model.ChatSession;
import com.xhhao.clawbotnotify.model.InboundCommand;
import com.xhhao.clawbotnotify.model.OutboundTask;
import com.xhhao.clawbotnotify.support.CommandServices;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;

class CsReplyFlowTest {
    private final ObjectMapper json = new ObjectMapper();

    private static ChatSession session(AssistantFixture f) {
        var session = new ChatSession();
        var metadata = new Metadata();
        metadata.setName("cs-flow");
        session.setMetadata(metadata);
        var spec = new ChatSession.Spec();
        spec.setVisitorKey("user:admin");
        spec.setVisitorType(ChatSession.VisitorType.USER);
        spec.setUsername("admin");
        spec.setDisplayName("admin");
        spec.setSessionCode("K-AAAAAA");
        spec.setGeneration(3);
        spec.setState(ChatSession.State.AWAITING_AGENT);
        spec.setNextSeq(2);
        spec.setLastMessageSeq(1);
        session.setSpec(spec);
        return f.resources.put(session, true);
    }

    private static OutboundTask notice(AssistantFixture f) {
        var task = new OutboundTask();
        var metadata = new Metadata();
        metadata.setName("out-cs-1");
        task.setMetadata(metadata);
        var spec = new OutboundTask.Spec();
        spec.setGeneration(3);
        spec.setTargetUserId("owner");
        spec.setKind(CsForwardNotifier.KIND);
        spec.setState(OutboundTask.State.ACCEPTED);
        spec.setUpstreamMessageId("wechat-1");
        spec.setSessionName("cs-flow");
        spec.setSessionCode("K-AAAAAA");
        spec.setCsMessageName("cs-msg-1");
        task.setSpec(spec);
        return f.resources.put(task, true);
    }

    private ObjectNode quoted(String id, String text) {
        var message = json.createObjectNode();
        message.put("message_id", "m-" + id);
        message.put("from_user_id", "owner");
        message.put("message_type", 1);
        message.put("message_state", 2);
        message.put("create_time_ms", Instant.now().toEpochMilli());
        var item = message.putArray("item_list").addObject();
        item.put("type", 1);
        item.putObject("text_item").put("text", text);
        item.putObject("ref_msg").put("svr_id", id);
        return message;
    }

    @Test
    void quotingANoticeAnswersThatConversation() throws Exception {
        var f = new AssistantFixture();
        session(f);
        notice(f);
        var router = CommandServices.reads(f.resources, f.secrets);

        router.capture(f.binding, quoted("wechat-1", "请问有什么问题")).block();

        var command = f.resources.list(InboundCommand.class).stream()
                .filter(c -> c.getSpec().getType() == InboundCommand.Type.CS_REPLY)
                .findFirst()
                .orElseThrow();
        assertThat(command.getSpec().getSessionName()).isEqualTo("cs-flow");
        assertThat(command.getSpec().getShortCode()).isEqualTo("K-AAAAAA");
        assertThat(command.getSpec().getWriteState()).isEqualTo(InboundCommand.WriteState.READY);
        assertThat(f.secrets.read(command.getSpec().getBodyRef()).block().get("body"))
                .isEqualTo("请问有什么问题");
        assertThat(command.getSpec().getCommentName()).isNull();
    }

    @Test
    void viewingASessionUsesTheShortCodeWithoutWriting() throws Exception {
        var f = new AssistantFixture();
        session(f);
        notice(f);
        var router = CommandServices.reads(f.resources, f.secrets);

        router.capture(f.binding, quoted("wechat-1", "查看")).block();

        var command = f.resources.list(InboundCommand.class).stream()
                .filter(c -> c.getSpec().getType() == InboundCommand.Type.CS_VIEW)
                .findFirst()
                .orElseThrow();
        assertThat(command.getSpec().getShortCode()).isEqualTo("K-AAAAAA");
        assertThat(command.getSpec().getBodyRef()).isNull();
        assertThat(command.getSpec().getWriteState()).isNull();
    }

    @Test
    void theReplyIsWrittenOnceEvenIfTheCommandIsHandledTwice() throws Exception {
        var f = new AssistantFixture();
        session(f);
        var config = new CustomerServiceSettings.Config();
        var settings = mock(CustomerServiceSettings.class);
        when(settings.get()).thenReturn(Mono.just(config));
        var messages = new CsMessageService(f.resources.client, f.secrets, settings);
        var emails = mock(CsEmailNotifier.class);
        when(emails.notifyVisitor(any(), any())).thenReturn(Mono.just(false));
        var executor = new CsReplyExecutor(f.resources.client, f.secrets, messages, settings, emails);

        var command = new InboundCommand();
        var metadata = new Metadata();
        metadata.setName("in-cs-1");
        command.setMetadata(metadata);
        var spec = new InboundCommand.Spec();
        spec.setGeneration(3);
        spec.setType(InboundCommand.Type.CS_REPLY);
        spec.setSessionName("cs-flow");
        spec.setReceivedAt(Instant.now());
        spec.setWriteState(InboundCommand.WriteState.READY);
        spec.setBodyRef("cs-body-1");
        command.setSpec(spec);
        f.secrets.create("cs-body-1", Map.of("body", "请问有什么问题")).block();
        var saved = f.resources.put(command, true);

        executor.process(f.binding, saved).block();

        var stored = f.resources.get(InboundCommand.class, "in-cs-1");
        assertThat(stored.getSpec().getWriteState()).isEqualTo(InboundCommand.WriteState.SUCCEEDED);

        var agent = f.resources.list(ChatMessage.class).stream()
                .filter(m -> m.getSpec().getRole() == ChatMessage.Role.AGENT)
                .toList();
        assertThat(agent).hasSize(1);
        assertThat(agent.getFirst().getSpec().getSessionName()).isEqualTo("cs-flow");
        assertThat(agent.getFirst().getSpec().getSeq()).isEqualTo(2);
        assertThat(f.secrets
                        .read(agent.getFirst().getSpec().getBodyRef())
                        .block()
                        .get("body"))
                .isEqualTo("请问有什么问题");

        var afterFirst = f.resources.get(ChatSession.class, "cs-flow");
        assertThat(afterFirst.getSpec().getState()).isEqualTo(ChatSession.State.AWAITING_VISITOR);
        assertThat(afterFirst.getStatus().getUnreadForVisitor()).isEqualTo(1);

        // A replay finds a non-READY command and must not append a second message.
        executor.process(f.binding, stored).block();
        assertThat(f.resources.list(ChatMessage.class).stream()
                        .filter(m -> m.getSpec().getRole() == ChatMessage.Role.AGENT)
                        .count())
                .isEqualTo(1);
    }

    @Test
    void viewingRendersTheRecentTranscript() throws Exception {
        var f = new AssistantFixture();
        session(f);
        var settings = mock(CustomerServiceSettings.class);
        when(settings.get()).thenReturn(Mono.just(new CustomerServiceSettings.Config()));
        var messages = new CsMessageService(f.resources.client, f.secrets, settings);

        var first = new ChatMessage();
        var firstMeta = new Metadata();
        firstMeta.setName("cs-msg-1");
        first.setMetadata(firstMeta);
        var firstSpec = new ChatMessage.Spec();
        firstSpec.setSessionName("cs-flow");
        firstSpec.setSeq(1);
        firstSpec.setRole(ChatMessage.Role.VISITOR);
        firstSpec.setBodyRef("cs-body-1");
        first.setSpec(firstSpec);
        f.secrets.create("cs-body-1", Map.of("body", "你好")).block();
        f.resources.put(first, true);

        var command = new InboundCommand();
        var meta = new Metadata();
        meta.setName("in-cs-view");
        command.setMetadata(meta);
        var spec = new InboundCommand.Spec();
        spec.setGeneration(3);
        spec.setType(InboundCommand.Type.CS_VIEW);
        spec.setShortCode("K-AAAAAA");
        command.setSpec(spec);
        f.resources.put(command, true);

        var task = new OutboundTask();
        var taskMeta = new Metadata();
        taskMeta.setName("out-cs-view");
        task.setMetadata(taskMeta);
        var taskSpec = new OutboundTask.Spec();
        taskSpec.setGeneration(3);
        taskSpec.setKind("COMMAND");
        taskSpec.setCommandName("in-cs-view");
        task.setSpec(taskSpec);

        var composer = new com.xhhao.clawbotnotify.delivery.MessageComposer(
                f.resources.client,
                new com.xhhao.clawbotnotify.comment.CommentLinkRepository(f.resources.client),
                mock(com.xhhao.clawbotnotify.halo.HaloCommentReader.class),
                mock(com.xhhao.clawbotnotify.comment.CommentAuthors.class),
                f.secrets,
                new CsSessionService(
                        f.resources.client,
                        mock(com.xhhao.clawbotnotify.binding.BindingRepository.class),
                        settings,
                        f.secrets),
                messages);

        var text = composer.compose(f.binding, f.resources.put(task, true), Map.of())
                .block();
        assertThat(text).contains("对话 K-AAAAAA", "访客：你好", "引用本消息可直接回复");
    }

    @Test
    void anEmptyReplyIsRejected() throws Exception {
        var f = new AssistantFixture();
        session(f);
        var settings = mock(CustomerServiceSettings.class);
        when(settings.get()).thenReturn(Mono.just(new CustomerServiceSettings.Config()));
        var messages = new CsMessageService(f.resources.client, f.secrets, settings);
        var emails = mock(CsEmailNotifier.class);
        when(emails.notifyVisitor(any(), any())).thenReturn(Mono.just(false));
        var executor = new CsReplyExecutor(f.resources.client, f.secrets, messages, settings, emails);

        var command = new InboundCommand();
        var metadata = new Metadata();
        metadata.setName("in-cs-empty");
        command.setMetadata(metadata);
        var spec = new InboundCommand.Spec();
        spec.setGeneration(3);
        spec.setType(InboundCommand.Type.CS_REPLY);
        spec.setSessionName("cs-flow");
        spec.setReceivedAt(Instant.now());
        spec.setWriteState(InboundCommand.WriteState.READY);
        spec.setBodyRef("cs-body-empty");
        command.setSpec(spec);
        f.secrets.create("cs-body-empty", Map.of("body", "   ")).block();

        executor.process(f.binding, f.resources.put(command, true)).block();

        var stored = f.resources.get(InboundCommand.class, "in-cs-empty");
        assertThat(stored.getSpec().getWriteState()).isEqualTo(InboundCommand.WriteState.REJECTED);
        assertThat(stored.getSpec().getErrorCode()).isEqualTo("CS_REPLY_INVALID");
        assertThat(f.resources.list(ChatMessage.class)).isEmpty();
    }
}
