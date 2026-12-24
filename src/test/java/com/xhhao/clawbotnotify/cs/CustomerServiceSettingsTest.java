package com.xhhao.clawbotnotify.cs;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.ReactiveSettingFetcher;

class CustomerServiceSettingsTest {
    private final ReactiveSettingFetcher fetcher = mock(ReactiveSettingFetcher.class);
    private final CustomerServiceSettings settings = new CustomerServiceSettings(fetcher);

    private CustomerServiceSettings.Config use(CustomerServiceSettings.Config config) {
        when(fetcher.fetch("customerService", CustomerServiceSettings.Config.class))
                .thenReturn(Mono.just(config));
        return settings.get().block();
    }

    @Test
    void partialSettingsKeepSafeDefaults() throws Exception {
        var config = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue("{\"enabled\":true}", CustomerServiceSettings.Config.class);
        var loaded = use(config);
        assertThat(loaded.isEnabled()).isTrue();
        assertThat(loaded.isAllowGuest()).isTrue();
        assertThat(loaded.isAllowGuestEmail()).isTrue();
        assertThat(loaded.getEntryPosition()).isEqualTo("right");
        assertThat(loaded.getNotifyMode()).isEqualTo("EVERY_MESSAGE");
        assertThat(loaded.getMaxMessageChars()).isEqualTo(2000);
        assertThat(loaded.getWorkingHours()).isEmpty();
        assertThat(loaded.withinServiceHours(Instant.now(), ZoneId.of("Asia/Shanghai")))
                .as("没有设置服务时间时全天可咨询")
                .isTrue();
    }

    @Test
    void outOfRangeValuesAreRejected() {
        for (var invalid : new CustomerServiceSettings.Config[] {
            with(config -> config.setEntryPosition("top")),
            with(config -> config.setNotifyMode("WHEN_IDLE")),
            with(config -> config.setMaxMessageChars(5000)),
            with(config -> config.setRateLimitPerMinute(0)),
            with(config -> config.setAggregateSeconds(5)),
            with(config -> config.setIdleCloseDays(0)),
            with(config -> config.setRetentionDays(366)),
            with(config -> config.setEntryLabel(" ")),
            with(config -> config.setAccentColor("green")),
            with(config -> config.setWorkingHours("9:00-21:00"))
        }) {
            when(fetcher.fetch("customerService", CustomerServiceSettings.Config.class))
                    .thenReturn(Mono.just(invalid));
            assertThatThrownBy(() -> settings.get().block()).hasMessage("CS_SETTINGS_INVALID");
        }
    }

    @Test
    void serviceWindowSupportsOvernightRanges() {
        var day = CustomerServiceSettings.Window.parse("09:00-21:00").orElseThrow();
        assertThat(day.contains(LocalTime.of(10, 0))).isTrue();
        assertThat(day.contains(LocalTime.of(9, 0))).isTrue();
        assertThat(day.contains(LocalTime.of(21, 0))).isFalse();
        assertThat(day.contains(LocalTime.of(22, 30))).isFalse();

        var night = CustomerServiceSettings.Window.parse("21:00-09:00").orElseThrow();
        assertThat(night.contains(LocalTime.of(23, 0))).isTrue();
        assertThat(night.contains(LocalTime.of(8, 59))).isTrue();
        assertThat(night.contains(LocalTime.of(12, 0))).isFalse();

        assertThat(CustomerServiceSettings.Window.parse("")).isEmpty();
        assertThat(CustomerServiceSettings.Window.parse("09:00~21:00")).isEmpty();
        assertThat(CustomerServiceSettings.Window.parse("24:00-01:00")).isEmpty();
    }

    @Test
    void agentNameFallsBackFromDisplayNameToUserToBindingOwner() {
        var config = new CustomerServiceSettings.Config();
        assertThat(config.agentName("handsome")).isEqualTo("客服");

        config.setAgentDisplayName(" ");
        config.setAgentUser("lywq");
        assertThat(config.agentName("handsome")).isEqualTo("lywq");

        config.setAgentUser("");
        assertThat(config.agentName("handsome")).isEqualTo("handsome");
        assertThat(config.agentName(null)).isEqualTo("客服");

        config.setAgentDisplayName("小王");
        assertThat(config.agentName("handsome")).isEqualTo("小王");
    }

    @Test
    void emailNeedsBothGuestAddressesAndVisitorNotification() {
        var config = new CustomerServiceSettings.Config();
        assertThat(config.emailEnabled()).isTrue();
        config.setNotifyVisitorByEmail(false);
        assertThat(config.emailEnabled()).isFalse();
        config.setNotifyVisitorByEmail(true);
        config.setAllowGuestEmail(false);
        assertThat(config.emailEnabled()).isFalse();
    }

    @Test
    void enabledToleratesBrokenSettings() {
        when(fetcher.fetch("customerService", CustomerServiceSettings.Config.class))
                .thenReturn(Mono.error(new IllegalStateException("boom")));
        assertThat(settings.enabled().block()).isFalse();
        when(fetcher.fetch("customerService", CustomerServiceSettings.Config.class))
                .thenReturn(Mono.empty());
        assertThat(settings.enabled().block()).isFalse();
    }

    private static CustomerServiceSettings.Config with(
            java.util.function.Consumer<CustomerServiceSettings.Config> change) {
        var config = new CustomerServiceSettings.Config();
        change.accept(config);
        return config;
    }
}
