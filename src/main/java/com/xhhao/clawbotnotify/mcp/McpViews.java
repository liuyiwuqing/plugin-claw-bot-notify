package com.xhhao.clawbotnotify.mcp;

import com.xhhao.clawbotnotify.api.AssistantRuntimeView;
import com.xhhao.clawbotnotify.api.BindingView;
import com.xhhao.clawbotnotify.api.CommandDetail;
import com.xhhao.clawbotnotify.api.CommandView;
import com.xhhao.clawbotnotify.api.DeliveryView;
import com.xhhao.clawbotnotify.assistant.review.DraftReview;
import com.xhhao.clawbotnotify.cs.CsConsoleService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 输出白名单，不包含 token、游标、原始上游 ID 与 Secret 名称。 */
final class McpViews {
    private McpViews() {
    }

    static Map<String, Object> values(Object... pairs) {
        var result = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) {
            Object value = pairs[i + 1];
            if (value == null) continue;
            result.put((String) pairs[i], value instanceof Enum<?> e ? e.name() : value);
        }
        return result;
    }

    static Map<String, Object> binding(BindingView v) {
        return values("id", v.id(), "generation", v.generation(), "haloUsername", v.haloUsername(),
                "botIdentity", v.botIdentity(), "ownerIdentity", v.ownerIdentity(),
                "connectionState", v.connectionState(), "enabled", v.enabled(),
                "credentialStorageReady", v.credentialStorageReady(),
                "haloCredentialConfigured", v.haloCredentialConfigured(),
                "qrState", v.qrState(), "qrContent", v.qrContent(), "qrExpiresAt", v.qrExpiresAt(),
                "lastPollAt", v.lastPollAt(), "lastAcceptedAt", v.lastAcceptedAt(),
                "contextReceivedAt", v.contextReceivedAt(), "errorCode", v.errorCode(),
                "protocolVersion", v.protocolVersion());
    }

    static Map<String, Object> command(CommandView v) {
        return values("id", v.id(), "generation", v.generation(), "type", v.type(), "state", v.state(),
                "writeState", v.writeState(), "commentName", v.commentName(),
                "targetReplyName", v.targetReplyName(), "shortCode", v.shortCode(),
                "commentState", v.commentState(), "replyName", v.replyName(),
                "receivedAt", v.receivedAt(), "recordedAt", v.recordedAt(),
                "errorCode", v.errorCode(), "receiptState", v.receiptState(),
                "receiptErrorCode", v.receiptErrorCode(), "reviewRequired", v.reviewRequired(),
                "startedAt", v.startedAt(), "finishedAt", v.finishedAt(),
                "durationMs", v.durationMs(), "modelDurationMs", v.modelDurationMs(),
                "cliDurationMs", v.cliDurationMs(), "modelName", v.modelName(),
                "cleanedAt", v.cleanedAt());
    }

    static Map<String, Object> commandPage(CommandView.Page page) {
        return values("page", page.page(), "size", page.size(), "total", page.total(),
                "items", page.items() == null ? List.of()
                        : page.items().stream().map(McpViews::command).toList());
    }

    static Map<String, Object> preview(DraftReview.View p) {
        if (p == null) return null;
        return values("version", p.version(), "tool", p.tool(), "title", p.title(),
                "characters", p.characters(), "parts", p.parts(),
                "changes", p.changes() == null ? List.of()
                        : p.changes().stream().map(c -> values("kind", c.kind(), "text", c.text())).toList(),
                "beforeTitle", p.beforeTitle(), "confirmation", p.confirmation());
    }

    static Map<String, Object> commandDetail(CommandDetail d) {
        return values("record", command(d.record()), "submittedMarkdown", d.submittedMarkdown(),
                "commentMarkdown", d.commentMarkdown(), "targetReplyMarkdown", d.targetReplyMarkdown(),
                "replyMarkdown", d.replyMarkdown(), "contentErrorCode", d.contentErrorCode(),
                "preview", preview(d.preview()));
    }

    static Map<String, Object> delivery(DeliveryView v) {
        return values("id", v.id(), "generation", v.generation(), "state", v.state(),
                "kind", v.kind(), "shortCode", v.shortCode(), "attemptedAt", v.attemptedAt(),
                "finishedAt", v.finishedAt(), "errorCode", v.errorCode(),
                "upstreamMessageId", v.upstreamMessageId());
    }

    static Map<String, Object> deliveries(DeliveryView.Page page) {
        return values("page", page.page(), "size", page.size(), "total", page.total(),
                "items", page.items() == null ? List.of()
                        : page.items().stream().map(McpViews::delivery).toList());
    }

    static Map<String, Object> session(CsConsoleService.SessionRow s) {
        return values("name", s.name(), "code", s.code(), "state", s.state(),
                "visitorType", s.visitorType(), "username", s.username(),
                "displayName", s.displayName(), "hasEmail", s.hasEmail(), "entryUrl", s.entryUrl(),
                "lastMessageAt", s.lastMessageAt(), "lastMessageSeq", s.lastMessageSeq(),
                "unreadForAgent", s.unreadForAgent(), "createdAt", s.createdAt());
    }

    static Map<String, Object> message(CsConsoleService.MessageRow m) {
        return values("seq", m.seq(), "role", m.role(), "text", m.text(),
                "createdAt", m.createdAt(), "state", m.state(), "actor", m.actor());
    }

    static Map<String, Object> sessions(CsConsoleService.SessionPage page) {
        return values("page", page.page(), "size", page.size(), "total", page.total(),
                "items", page.items() == null ? List.of()
                        : page.items().stream().map(McpViews::session).toList());
    }

    static Map<String, Object> sessionDetail(CsConsoleService.SessionDetail d) {
        return values("session", session(d.session()), "messages", d.messages() == null ? List.of()
                        : d.messages().stream().map(McpViews::message).toList(),
                "agentName", d.agentName());
    }

    static Map<String, Object> dependency(AssistantRuntimeView.Dependency d) {
        if (d == null) return null;
        return values("name", d.name(), "available", d.available(), "latencyMs", d.latencyMs(),
                "errorCode", d.errorCode());
    }

    static Map<String, Object> runtime(AssistantRuntimeView v) {
        var setup = v.cliSetup();
        return values("enabled", v.enabled(), "allowWrites", v.allowWrites(), "checkedAt", v.checkedAt(),
                "model", dependency(v.model()), "cli", dependency(v.cli()),
                "retentionDays", v.retentionDays(), "draftMinutes", v.draftMinutes(),
                "cleanupAt", v.cleanupAt(), "cleanedBodies", v.cleanedBodies(),
                "cleanupErrorCode", v.cleanupErrorCode(),
                "cliSetup", setup == null ? null : values("mode", setup.mode(), "state", setup.state(),
                        "cliVersion", setup.cliVersion(), "nodeVersion", setup.nodeVersion(),
                        "errorCode", setup.errorCode()));
    }
}
