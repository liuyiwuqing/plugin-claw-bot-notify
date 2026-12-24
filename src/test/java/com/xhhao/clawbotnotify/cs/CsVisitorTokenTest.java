package com.xhhao.clawbotnotify.cs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CsVisitorTokenTest {
    @Test
    void issuedTokensAreUrlSafeAndNeverRepeat() {
        var seen = new HashSet<String>();
        for (int i = 0; i < 2_000; i++) {
            String token = CsVisitorToken.issue();
            assertThat(token).hasSize(CsVisitorToken.LENGTH).matches("[A-Za-z0-9_-]+");
            seen.add(token);
        }
        assertThat(seen).as("令牌必须不可预测且不重复").hasSize(2_000);
    }

    @Test
    void malformedTokensAreRejectedInsteadOfHashed() {
        for (String bad : new String[] {
            null,
            "",
            " ",
            "短",
            "a".repeat(CsVisitorToken.LENGTH - 1),
            "a".repeat(CsVisitorToken.LENGTH + 1),
            "a".repeat(CsVisitorToken.LENGTH - 1) + "=",
            "a".repeat(CsVisitorToken.LENGTH - 1) + "+",
            "a".repeat(CsVisitorToken.LENGTH - 1) + "/",
            "a".repeat(CsVisitorToken.LENGTH - 1) + " ",
            CsVisitorToken.issue() + "\n"
        }) {
            assertThat(CsVisitorToken.wellFormed(bad)).isFalse();
            assertThat(CsVisitorToken.anonymousKeyOf(bad)).isEmpty();
        }
        assertThat(CsVisitorToken.anonymousKeyOf(CsVisitorToken.issue())).isPresent();
    }

    @Test
    void theKeyIsAStableOpaqueHashThatLeaksNothing() {
        String token = CsVisitorToken.issue();
        String key = CsVisitorToken.anonymousKeyOf(token).orElseThrow();
        assertThat(key).startsWith("anon:").hasSize("anon:".length() + 64);
        assertThat(key.substring(5)).matches("[0-9a-f]{64}");
        assertThat(key).as("键不能包含原文，也不能等于原文").doesNotContain(token).isNotEqualTo(token);
        assertThat(CsVisitorToken.anonymousKeyOf(token)).contains(key);
    }

    @Test
    void differentTokensNeverShareAKey() {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            keys.add(CsVisitorToken.anonymousKeyOf(CsVisitorToken.issue()).orElseThrow());
        }
        assertThat(keys).hasSize(500);
    }

    @Test
    void accountKeysUseTheNameAndCannotCollideWithAnonymousKeys() {
        assertThat(CsVisitorToken.userKeyOf("lywq")).contains("user:lywq");
        assertThat(CsVisitorToken.userKeyOf("  lywq  ")).contains("user:lywq");
        for (String bad : new String[] {null, "", "   ", "li\nwyq", "x".repeat(254)}) {
            assertThat(CsVisitorToken.userKeyOf(bad)).isEmpty();
        }

        String anonymous = CsVisitorToken.anonymousKeyOf(CsVisitorToken.issue()).orElseThrow();
        assertThat(anonymous).doesNotStartWith(CsVisitorToken.USER_PREFIX);
    }
}
