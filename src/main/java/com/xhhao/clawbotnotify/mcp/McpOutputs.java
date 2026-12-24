package com.xhhao.clawbotnotify.mcp;

import java.util.Map;

import static com.xhhao.clawbotnotify.mcp.McpSchemas.fields;
import static com.xhhao.clawbotnotify.mcp.McpSchemas.object;

final class McpOutputs {
    private McpOutputs() {
    }

    static Map<String, Object> type(String type) {
        return Map.of("type", type);
    }

    static Map<String, Object> model(String strings, String integers, String numbers, String booleans) {
        var properties = fields();
        add(properties, strings, "string");
        add(properties, integers, "integer");
        add(properties, numbers, "number");
        add(properties, booleans, "boolean");
        return object(properties);
    }

    private static void add(Map<String, Object> properties, String names, String type) {
        if (!names.isBlank()) for (String name : names.split(" ")) properties.put(name, type(type));
    }

    static Map<String, Object> arrayOf(Map<String, Object> item) {
        return Map.of("type", "array", "items", item);
    }

    static Map<String, Object> pageOf(Map<String, Object> item) {
        return object(fields("page", type("integer"), "size", type("integer"), "total", type("integer"),
                "hasNext", type("boolean"), "hasPrevious", type("boolean"), "items", arrayOf(item)));
    }

    static Map<String, Object> binding() {
        return model("id haloUsername botIdentity ownerIdentity connectionState qrState qrContent qrExpiresAt "
                        + "lastPollAt lastAcceptedAt contextReceivedAt errorCode protocolVersion",
                "generation", "", "enabled credentialStorageReady haloCredentialConfigured");
    }

    static Map<String, Object> command() {
        return object(fields("id", type("string"), "generation", type("integer"), "type", type("string"),
                "state", type("string"), "writeState", type("string"), "commentName", type("string"),
                "targetReplyName", type("string"), "shortCode", type("string"),
                "commentState", type("string"), "replyName", type("string"),
                "receivedAt", type("string"), "recordedAt", type("string"),
                "errorCode", type("string"), "receiptState", type("string"),
                "receiptErrorCode", type("string"), "reviewRequired", type("boolean"),
                "startedAt", type("string"), "finishedAt", type("string"),
                "durationMs", type("integer"), "modelDurationMs", type("integer"),
                "cliDurationMs", type("integer"), "modelName", type("string"),
                "cleanedAt", type("string")));
    }

    static Map<String, Object> commandPage() {
        return object(fields("page", type("integer"), "size", type("integer"), "total", type("integer"),
                "items", arrayOf(command())));
    }

    static Map<String, Object> preview() {
        return object(fields("version", type("string"), "tool", type("string"), "title", type("string"),
                "characters", type("integer"), "parts", arrayOf(type("string")),
                "changes", arrayOf(object(fields("kind", type("string"), "text", type("string")))),
                "beforeTitle", type("string"), "confirmation", type("string")));
    }

    static Map<String, Object> commandDetail() {
        return object(fields("record", command(), "submittedMarkdown", type("string"),
                "commentMarkdown", type("string"), "targetReplyMarkdown", type("string"),
                "replyMarkdown", type("string"), "contentErrorCode", type("string"),
                "preview", preview()));
    }

    static Map<String, Object> delivery() {
        return model("id state kind shortCode attemptedAt finishedAt errorCode upstreamMessageId",
                "generation", "", "");
    }

    static Map<String, Object> session() {
        return model("name code state visitorType username displayName entryUrl lastMessageAt createdAt",
                "lastMessageSeq unreadForAgent", "", "hasEmail");
    }

    static Map<String, Object> message() {
        return model("role text createdAt state actor", "seq", "", "");
    }

    static Map<String, Object> sessionDetail() {
        return object(fields("session", session(),
                "messages", arrayOf(message()),
                "agentName", type("string")));
    }

    static Map<String, Object> dependency() {
        return model("name errorCode", "latencyMs", "", "available");
    }

    static Map<String, Object> runtime() {
        return object(fields("enabled", type("boolean"), "allowWrites", type("boolean"),
                "checkedAt", type("string"), "model", dependency(), "cli", dependency(),
                "retentionDays", type("integer"), "draftMinutes", type("integer"),
                "cleanupAt", type("string"), "cleanedBodies", type("integer"),
                "cleanupErrorCode", type("string"),
                "cliSetup", object(fields("mode", type("string"), "state", type("string"),
                        "cliVersion", type("string"), "nodeVersion", type("string"),
                        "errorCode", type("string")))));
    }
}
