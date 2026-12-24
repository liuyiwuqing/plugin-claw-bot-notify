package com.xhhao.clawbotnotify.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import lombok.Data;
import lombok.EqualsAndHashCode;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;

/**
 * One message in a {@link ChatSession}.
 *
 * <p>The body is never stored here: it lives in an encrypted Secret referenced by {@code bodyRef} and is decrypted only
 * when rendering to the visitor, the console or WeChat. The resource name is derived from the session and the client
 * message id, so a repeated submission resolves to the same record instead of appending a second one.
 */
@Data
@EqualsAndHashCode(callSuper = true)
@GVK(
        group = "clawbot.xhhao.com",
        version = "v1alpha1",
        kind = "ChatMessage",
        plural = "chatmessages",
        singular = "chatmessage")
public class ChatMessage extends AbstractExtension {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private Spec spec;

    public enum Role {
        VISITOR,
        AGENT,
        SYSTEM
    }

    public enum Kind {
        TEXT
    }

    public enum State {
        /** Persisted. Agent and system messages stay here; they need no forwarding. */
        STORED,
        /** Accepted by the WeChat channel. */
        FORWARDED,
        /** Forwarding failed definitively; never replayed automatically. */
        FORWARD_FAILED
    }

    @Data
    @Schema(name = "ChatMessageSpec")
    public static class Spec {
        private String sessionName;

        /** Monotonic within one session; the polling cursor. */
        private long seq;

        private Role role = Role.VISITOR;

        private Kind kind = Kind.TEXT;

        private String bodyRef;

        /** Client-supplied idempotency key, absent for agent and system messages. */
        private String clientMessageId;

        /** Console user who wrote this reply; absent for replies sent from WeChat. */
        private String actorRef;

        private State state = State.STORED;

        private String forwardTaskName;

        private String inboundCommandName;

        /** Client clock, shown as a hint only; ordering always uses {@link #seq}. */
        private Instant clientSentAt;

        private Instant emailNotifiedAt;

        /** Set when the body has been erased by retention, keeping the record for audit. */
        private Instant cleanedAt;

        private String errorCode;

        /**
         * Composite key so the unique index guards sequence allocation per session, and so a prefix range scan returns
         * one session's messages in order.
         *
         * <p>Zero padded on purpose: as a plain string {@code "s:10"} sorts before {@code "s:9"}.
         */
        @JsonIgnore
        public String getSessionSeqKey() {
            return sessionName + ":" + String.format("%010d", seq);
        }
    }
}
