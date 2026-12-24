package com.xhhao.clawbotnotify.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xhhao.clawbotnotify.assistant.AssistantFixture;
import com.xhhao.clawbotnotify.model.ChatMessage;
import com.xhhao.clawbotnotify.model.ChatSession;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.aifoundation.chat.GenerateTextRequest;
import run.halo.aifoundation.chat.GenerateTextResult;
import run.halo.app.extension.Metadata;

class CsAiAutoReplierTest {
    private final AtomicReference<GenerateTextRequest> asked = new AtomicReference<>();

    private static CustomerServiceSettings settings(CustomerServiceSettings.Config config) {
        var settings = mock(CustomerServiceSettings.class);
        when(settings.get()).thenReturn(Mono.just(config));
        return settings;
    }

    private static ChatSession session(AssistantFixture f, String name, ChatSession.State state) {
        var session = new ChatSession();
        var metadata = new Metadata();
        metadata.setName(name);
        session.setMetadata(metadata);
        var spec = new ChatSession.Spec();
        spec.setVisitorKey("user:" + name);
        spec.setVisitorType(ChatSession.VisitorType.USER);
        spec.setUsername(name);
        spec.setSessionCode("K-AI0001");
        spec.setGeneration(3);
        spec.setState(state);
        spec.setLastMessageSeq(0);
        session.setSpec(spec);
        return f.resources.put(session, true);
    }

    private CsAiAutoReplier replier(
            AssistantFixture f, CsMessageService messages, CustomerServiceSettings.Config config) {
        var settings = settings(config);
        var emails = mock(CsEmailNotifier.class);
        when(emails.notifyVisitor(any(), any())).thenReturn(Mono.just(false));
        this.emails = emails;
        return new CsAiAutoReplier(messages, settings, f.model, emails);
    }

    private CsEmailNotifier emails;

    private void stubGeneration(AssistantFixture f, String answer) {
        when(f.model.generate(eq("test-model"), any())).thenAnswer(call -> {
            asked.set(call.getArgument(1));
            return Mono.just(GenerateTextResult.builder().text(answer).build());
        });
    }

    private CustomerServiceSettings.Config aiOn() {
        var config = new CustomerServiceSettings.Config();
        config.setEnabled(true);
        config.setAiAutoReplyEnabled(true);
        config.setAiAutoReplyModel("test-model");
        return config;
    }

    @Test
    void aVisitorMessageGetsAnAiReplyAndANotification() throws Exception {
        var f = new AssistantFixture();
        var config = aiOn();
        var settings = settings(config);
        var messages = new CsMessageService(f.resources.client, f.secrets, settings);
        var session = session(f, "cs-ai-open", ChatSession.State.OPEN);
        stubGeneration(f, "你好，可以到外观设置里修改主题。");
        var replier = replier(f, messages, config);

        var appended =
                messages.appendVisitor(session, "你好，主题怎么改？", "visitor-00001").block();
        replier.replyTo(session, appended).block();

        var agentReplies = f.resources.list(ChatMessage.class).stream()
                .filter(message -> message.getSpec().getRole() == ChatMessage.Role.AGENT)
                .toList();
        assertThat(agentReplies).hasSize(1);
        assertThat(agentReplies.getFirst().getSpec().getActorRef()).isEqualTo("ai");
        verify(emails).notifyVisitor(eq(session), eq("你好，可以到外观设置里修改主题。"));

        var request = asked.get();
        assertThat(request.getSystem()).contains("在线客服助手");
        assertThat(request.getMessages()).hasSize(1);
        String lastTurn = request.getMessages().getFirst().getContent().stream()
                .map(part -> part.getText() == null ? "" : part.getText())
                .collect(java.util.stream.Collectors.joining());
        assertThat(lastTurn).contains("主题怎么改");
    }

    @Test
    void theSwitchAndTheModelNameGuardGeneration() throws Exception {
        var f = new AssistantFixture();
        var settings = settings(new CustomerServiceSettings.Config());
        var messages = new CsMessageService(f.resources.client, f.secrets, settings);
        var session = session(f, "cs-ai-off", ChatSession.State.OPEN);
        var off = replier(f, messages, new CustomerServiceSettings.Config());

        var appended = messages.appendVisitor(session, "你好", "visitor-00002").block();
        off.replyTo(session, appended).block();
        verifyNoInteractions(f.model);

        var blankModel = new CustomerServiceSettings.Config();
        blankModel.setAiAutoReplyEnabled(true);
        blankModel.setAiAutoReplyModel("   ");
        var replier = replier(f, messages, blankModel);
        var second = messages.appendVisitor(session, "还在吗", "visitor-00003").block();
        replier.replyTo(session, second).block();
        verifyNoInteractions(f.model);
    }

    @Test
    void aClosedSessionNeverGetsAiReplies() throws Exception {
        var f = new AssistantFixture();
        var config = aiOn();
        var settings = settings(config);
        var messages = new CsMessageService(f.resources.client, f.secrets, settings);
        var session = session(f, "cs-ai-closed", ChatSession.State.CLOSED);
        var replier = replier(f, messages, config);

        var message = new ChatMessage();
        var metadata = new Metadata();
        metadata.setName("cs-msg-closed");
        message.setMetadata(metadata);
        message.setSpec(new ChatMessage.Spec());
        message.getSpec().setSessionName("cs-ai-closed");
        message.getSpec().setSeq(1);
        message.getSpec().setRole(ChatMessage.Role.VISITOR);

        replier.replyTo(session, new CsMessageService.Appended(message, false)).block();

        verifyNoInteractions(f.model);
        assertThat(f.resources.list(ChatMessage.class)).isEmpty();
    }

    @Test
    void aDuplicateVisitorMessageDoesNotTriggerTheModel() throws Exception {
        var f = new AssistantFixture();
        var config = aiOn();
        var settings = settings(config);
        var messages = new CsMessageService(f.resources.client, f.secrets, settings);
        var session = session(f, "cs-ai-dup", ChatSession.State.OPEN);
        var replier = replier(f, messages, config);

        var message = new ChatMessage();
        var metadata = new Metadata();
        metadata.setName("cs-msg-dup");
        message.setMetadata(metadata);
        message.setSpec(new ChatMessage.Spec());
        message.getSpec().setRole(ChatMessage.Role.VISITOR);
        var duplicated = new CsMessageService.Appended(message, true);

        replier.replyTo(session, duplicated).block();

        verifyNoInteractions(f.model);
        assertThat(f.resources.list(ChatMessage.class)).isEmpty();
    }

    @Test
    void modelFailuresStaySilentAndKeepTheVisitorSendWorking() throws Exception {
        var f = new AssistantFixture();
        var config = aiOn();
        var settings = settings(config);
        var messages = new CsMessageService(f.resources.client, f.secrets, settings);
        var session = session(f, "cs-ai-fail", ChatSession.State.OPEN);
        when(f.model.generate(eq("test-model"), any()))
                .thenReturn(Mono.error(new IllegalStateException("AI_MODEL_UNAVAILABLE")));
        var replier = replier(f, messages, config);

        var appended = messages.appendVisitor(session, "你好", "visitor-00004").block();

        assertThat(replier.replyTo(session, appended).block()).isNull();
        assertThat(f.resources.list(ChatMessage.class))
                .extracting(message -> message.getSpec().getRole())
                .containsOnly(ChatMessage.Role.VISITOR);
    }

    @Test
    void aReplayedTriggerResolvesToTheReplyItAlreadyWrote() throws Exception {
        var f = new AssistantFixture();
        var config = aiOn();
        var settings = settings(config);
        var messages = new CsMessageService(f.resources.client, f.secrets, settings);
        var session = session(f, "cs-ai-replay", ChatSession.State.OPEN);
        stubGeneration(f, "这是 AI 的回复。");
        var replier = replier(f, messages, config);

        var appended = messages.appendVisitor(session, "第一次提问", "visitor-00005").block();
        replier.replyTo(session, appended).block();
        replier.replyTo(session, appended).block();

        List<ChatMessage> agentReplies = f.resources.list(ChatMessage.class).stream()
                .filter(message -> message.getSpec().getRole() == ChatMessage.Role.AGENT)
                .toList();
        assertThat(agentReplies).hasSize(1);
        // The replay must not notify the visitor a second time either.
        verify(emails, org.mockito.Mockito.times(1)).notifyVisitor(any(), any());
    }
}
