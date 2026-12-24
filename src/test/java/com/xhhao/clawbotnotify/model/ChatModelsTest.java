package com.xhhao.clawbotnotify.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import run.halo.app.extension.Scheme;

class ChatModelsTest {
    @Test
    void schemesExposeStableResourceNames() {
        var session = Scheme.buildFromType(ChatSession.class);
        assertThat(session.groupVersionKind().group()).isEqualTo("clawbot.xhhao.com");
        assertThat(session.groupVersionKind().version()).isEqualTo("v1alpha1");
        assertThat(session.groupVersionKind().kind()).isEqualTo("ChatSession");
        assertThat(session.plural()).isEqualTo("chatsessions");
        assertThat(session.singular()).isEqualTo("chatsession");

        var message = Scheme.buildFromType(ChatMessage.class);
        assertThat(message.groupVersionKind().kind()).isEqualTo("ChatMessage");
        assertThat(message.plural()).isEqualTo("chatmessages");
    }

    @Test
    void aNewSessionStartsOpenWithTheFirstSequenceFree() {
        var spec = new ChatSession.Spec();
        assertThat(spec.getState()).isEqualTo(ChatSession.State.OPEN);
        assertThat(spec.getVisitorType()).isEqualTo(ChatSession.VisitorType.ANONYMOUS);
        assertThat(spec.getNextSeq()).isEqualTo(1);
        assertThat(spec.isHasEmail()).isFalse();
        assertThat(spec.getUsername()).isNull();
    }

    @Test
    void aNewMessageIsStoredVisitorText() {
        var spec = new ChatMessage.Spec();
        assertThat(spec.getRole()).isEqualTo(ChatMessage.Role.VISITOR);
        assertThat(spec.getKind()).isEqualTo(ChatMessage.Kind.TEXT);
        assertThat(spec.getState()).isEqualTo(ChatMessage.State.STORED);
        assertThat(spec.getSeq()).isZero();
    }

    @Test
    void theSessionSequenceKeyIsDerivedPaddedAndNeverPersisted() throws Exception {
        var spec = new ChatMessage.Spec();
        spec.setSessionName("cs-9f2c");
        spec.setSeq(7);
        assertThat(spec.getSessionSeqKey()).isEqualTo("cs-9f2c:0000000007");

        // Padding keeps lexicographic order equal to numeric order.
        var ninth = new ChatMessage.Spec();
        ninth.setSessionName("cs-9f2c");
        ninth.setSeq(9);
        var tenth = new ChatMessage.Spec();
        tenth.setSessionName("cs-9f2c");
        tenth.setSeq(10);
        assertThat(ninth.getSessionSeqKey()).isLessThan(tenth.getSessionSeqKey());

        var json = new ObjectMapper().writeValueAsString(spec);
        assertThat(json).doesNotContain("sessionSeqKey").contains("\"role\":\"VISITOR\"");
    }
}
