package com.xhhao.clawbotnotify.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import lombok.Data;
import lombok.EqualsAndHashCode;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;

/**
 * One visitor conversation with the customer-service agent.
 *
 * <p>Durable references only: the visitor's contact address lives in an encrypted Secret referenced by
 * {@code emailRef}, and message bodies live in {@link ChatMessage#getSpec()}. Nothing here is derived from the client
 * beyond the token hash that identifies the anonymous visitor.
 */
@Data
@EqualsAndHashCode(callSuper = true)
@GVK(
        group = "clawbot.xhhao.com",
        version = "v1alpha1",
        kind = "ChatSession",
        plural = "chatsessions",
        singular = "chatsession")
public class ChatSession extends AbstractExtension {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private Spec spec;

    private Status status = new Status();

    public enum VisitorType {
        /** Identified by an opaque browser token; never by an account. */
        ANONYMOUS,
        /** Identified by the Halo account that opened the widget. */
        USER
    }

    public enum State {
        /** Created, no message yet. */
        OPEN,
        /** The visitor spoke; the agent owes an answer. */
        AWAITING_AGENT,
        /** The agent answered; the visitor has not replied since. */
        AWAITING_VISITOR,
        /** Ended by the visitor, the agent, idle expiry or rebind. */
        CLOSED
    }

    @Data
    @Schema(name = "ChatSessionSpec")
    public static class Spec {
        private VisitorType visitorType = VisitorType.ANONYMOUS;

        /**
         * Anonymous: {@code sha256(browser token)}. Signed-in: {@code user:<username>}.
         *
         * <p>The anonymous token is rotated when a new session starts, so a returning visitor gets a new key and this
         * field can stay unique.
         */
        private String visitorKey;

        /** Present only for {@link VisitorType#USER}. */
        private String username;

        private boolean hasEmail;

        /** Encrypted contact address, stored in a Halo Secret. */
        private String emailRef;

        private String displayName;

        /** Human-readable code used only inside WeChat notifications, never for authorization. */
        private String sessionCode;

        private State state = State.OPEN;

        /** Binding generation at creation; a rebind makes the session unreachable for new work. */
        private long generation;

        /** Next message sequence; allocated with optimistic concurrency. */
        private long nextSeq = 1;

        private long lastMessageSeq;

        /** Page path only, query and fragment stripped. */
        private String entryUrl;

        private Instant lastMessageAt;

        private Instant lastVisitorAt;

        private Instant lastAgentAt;

        private Instant closedAt;

        private Instant expiresAt;

        /** Last time the visitor was notified by email, to avoid repeated mail for one burst. */
        private Instant emailNotifiedAt;

        private String closeReason;

        /**
         * Uniqueness scope: one conversation per visitor per binding generation.
         *
         * <p>Including the generation keeps a rebind from resurrecting a thread that belonged to the previous owner,
         * and lets the resource name be derived from this key so concurrent first opens converge on one record.
         */
        @JsonIgnore
        public String getSessionScopeKey() {
            return generation + ":" + visitorKey;
        }
    }

    @Data
    @Schema(name = "ChatSessionStatus")
    public static class Status {
        private int unreadForAgent;
        private int unreadForVisitor;
        private Instant lastNotifiedAt;
        private String lastErrorCode;
    }
}
