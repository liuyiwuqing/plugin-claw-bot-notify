package com.xhhao.clawbotnotify.cs;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.Data;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.ReactiveSettingFetcher;

/**
 * Customer-service presentation and policy settings.
 *
 * <p>These values only shape the front-end widget and delivery hints. They never grant reply rights: an agent reply
 * still requires the bound WeChat owner, and console access still requires a super-admin role.
 */
@Component
public class CustomerServiceSettings {
    static final String FALLBACK_AGENT_NAME = "客服";
    static final String DEFAULT_AI_PROMPT = "你是网站的在线客服助手。请用简洁、友好的中文回答访客的问题，只依据对话内容与常识回答；"
            + "涉及订单、支付、隐私或你无法确定的问题时，请提示访客等待人工客服回复，不要编造。"
            + "回复保持在一个自然段内，不要使用 Markdown 格式。";
    private static final Pattern HEX_COLOR = Pattern.compile("#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})");
    private static final Pattern HOURS = Pattern.compile("([01]\\d|2[0-3]):([0-5]\\d)-([01]\\d|2[0-3]):([0-5]\\d)");

    private final ReactiveSettingFetcher settings;

    public CustomerServiceSettings(ReactiveSettingFetcher settings) {
        this.settings = settings;
    }

    public Mono<Config> get() {
        return settings.fetch("customerService", Config.class)
                .defaultIfEmpty(new Config())
                .map(config -> {
                    if (!valid(config)) throw new IllegalStateException("CS_SETTINGS_INVALID");
                    return config;
                })
                .onErrorMap(error -> new IllegalStateException("CS_SETTINGS_INVALID"));
    }

    public Mono<Boolean> enabled() {
        return settings.fetch("customerService", Config.class)
                .defaultIfEmpty(new Config())
                .map(Config::isEnabled)
                .onErrorReturn(false);
    }

    static boolean valid(Config config) {
        if (config.getMaxMessageChars() < 100
                || config.getMaxMessageChars() > 2000
                || config.getRateLimitPerMinute() < 1
                || config.getRateLimitPerMinute() > 60
                || config.getAggregateSeconds() < 10
                || config.getAggregateSeconds() > 300
                || config.getIdleCloseDays() < 1
                || config.getIdleCloseDays() > 90
                || config.getRetentionDays() < 1
                || config.getRetentionDays() > 365
                || config.getEmailCooldownMinutes() < 0
                || config.getEmailCooldownMinutes() > 1440
                || !tooLong(config.getAiAutoReplyModel(), 100)
                || !tooLong(config.getAiAutoReplyPrompt(), 2000)) return false;
        if (!Set.of("right", "left").contains(config.getEntryPosition())) return false;
        if (!Set.of("EVERY_MESSAGE", "AGGREGATE").contains(config.getNotifyMode())) return false;
        if (!text(config.getEntryLabel(), 20) || !tooLong(config.getAgentDisplayName(), 40)) return false;
        if (!tooLong(config.getWelcomeMessage(), 500) || !tooLong(config.getOfflineMessage(), 200)) return false;
        String accent = config.getAccentColor();
        if (accent != null
                && !accent.isBlank()
                && !HEX_COLOR.matcher(accent.strip()).matches()) return false;
        String hours =
                config.getWorkingHours() == null ? "" : config.getWorkingHours().strip();
        return hours.isEmpty() || HOURS.matcher(hours).matches();
    }

    private static boolean text(String value, int max) {
        return value != null
                && !value.isBlank()
                && value.codePointCount(0, value.length()) <= max
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    private static boolean tooLong(String value, int max) {
        return value == null || value.codePointCount(0, value.length()) <= max;
    }

    /** Service window; a start after the end means it crosses midnight. */
    public record Window(LocalTime start, LocalTime end) {
        static Optional<Window> parse(String value) {
            if (value == null || value.isBlank()) return Optional.empty();
            var matcher = HOURS.matcher(value.strip());
            if (!matcher.matches()) return Optional.empty();
            // The pattern already constrains hours to 00-23 and minutes to 00-59.
            return Optional.of(new Window(
                    LocalTime.of(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))),
                    LocalTime.of(Integer.parseInt(matcher.group(3)), Integer.parseInt(matcher.group(4)))));
        }

        public boolean contains(LocalTime time) {
            if (start.equals(end)) return true;
            return start.isBefore(end)
                    ? !time.isBefore(start) && time.isBefore(end)
                    : !time.isBefore(start) || time.isBefore(end);
        }
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Config {
        private boolean enabled;
        private String agentUser = "";
        private String agentDisplayName = FALLBACK_AGENT_NAME;
        private boolean allowGuest = true;
        private boolean allowGuestEmail = true;
        private boolean notifyVisitorByEmail = true;
        private int emailCooldownMinutes = 5;
        private String welcomeMessage = "你好，有什么可以帮你？留言后客服会尽快回复。";
        private String entryPosition = "right";
        private String entryLabel = "在线客服";
        private String accentColor = "#07C160";
        private String notifyMode = "EVERY_MESSAGE";
        private int aggregateSeconds = 30;
        private int maxMessageChars = 2000;
        private int rateLimitPerMinute = 10;
        private int idleCloseDays = 7;
        private int retentionDays = 90;
        private String workingHours = "";
        private String offlineMessage = "当前不在服务时间，留言后我们会在工作时间回复你。";
        private boolean collectEntryUrl = true;
        private boolean compatibleTheme;
        private boolean aiAutoReplyEnabled;
        private String aiAutoReplyModel = "";
        private String aiAutoReplyPrompt = DEFAULT_AI_PROMPT;

        /** AI auto-reply needs both the switch and a target model name in AI Foundation. */
        public boolean aiAutoReply() {
            return aiAutoReplyEnabled && aiAutoReplyModel != null && !aiAutoReplyModel.isBlank();
        }

        /** Display name for agent messages; blank user settings fall back to a neutral label. */
        public String agentName(String bindingOwner) {
            if (agentDisplayName != null && !agentDisplayName.isBlank()) return agentDisplayName.strip();
            if (agentUser != null && !agentUser.isBlank()) return agentUser.strip();
            return bindingOwner == null || bindingOwner.isBlank() ? FALLBACK_AGENT_NAME : bindingOwner;
        }

        /** Whether the visitor may start a conversation right now, ignoring business hours. */
        public boolean acceptsVisitors() {
            return enabled && allowGuest;
        }

        public boolean withinServiceHours(Instant now, ZoneId zone) {
            var window = Window.parse(workingHours);
            return window.isEmpty() || window.get().contains(LocalTime.ofInstant(now, zone));
        }

        public boolean emailEnabled() {
            return allowGuestEmail && notifyVisitorByEmail;
        }
    }
}
