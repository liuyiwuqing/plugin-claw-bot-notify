package com.xhhao.clawbotnotify.cs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.StringTemplateResolver;

/**
 * Renders the shipped mail template through the same engine stack Halo uses for notification templates —
 * {@code SpringTemplateEngine} over a {@link StringTemplateResolver}, SpEL expressions included. The site name is
 * expected to come from {@code site.title} (Halo injects a {@code site} map), with {@code 本站} as the fallback, and the
 * jump link is expected to be a styled button that disappears when the link cannot be resolved.
 */
class CsNotificationTemplateTest {

    private static String block(String key) throws Exception {
        try (InputStream in =
                CsNotificationTemplateTest.class.getResourceAsStream("/extensions/cs-notification.yaml")) {
            assertThat(in).isNotNull();
            var lines = List.of(new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\n"));
            var body = new ArrayList<String>();
            int index = 0;
            while (index < lines.size() && !lines.get(index).contains(key + ": |")) index++;
            assertThat(index).as(key + " block found").isLessThan(lines.size());
            index++;
            while (index < lines.size() && lines.get(index).isBlank()) index++;
            assertThat(index).as(key + " content found").isLessThan(lines.size());
            int indent = indentOf(lines.get(index));
            while (index < lines.size()) {
                String line = lines.get(index);
                if (line.isBlank()) {
                    body.add("");
                    index++;
                    continue;
                }
                if (indentOf(line) < indent) break;
                body.add(line.substring(Math.min(indent, line.length())));
                index++;
            }
            while (!body.isEmpty() && body.getLast().isBlank()) body.removeLast();
            return String.join("\n", body);
        }
    }

    private static int indentOf(String line) {
        int count = 0;
        while (count < line.length() && line.charAt(count) == ' ') count++;
        return count;
    }

    /** Same engine construction as Halo's {@code DefaultNotificationTemplateRender}. */
    private static String render(String template, Map<String, Object> model) {
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(new StringTemplateResolver());
        return engine.process(template, new Context(Locale.getDefault(), model));
    }

    private static Map<String, Object> model(String siteTitle, String jumpUrl) {
        var model = new HashMap<String, Object>();
        if (siteTitle != null) {
            var site = new HashMap<String, Object>();
            site.put("title", siteTitle);
            model.put("site", site);
        }
        model.put("title", "客服已回复你的咨询（K-E2MTW4）");
        model.put("sessionCode", "K-E2MTW4");
        model.put("excerpt", "了解了a");
        model.put("jumpUrl", jumpUrl);
        return model;
    }

    private static Map<String, Object> fullModel() {
        return model("我的博客", "https://blog.example.com/");
    }

    @Test
    void theHtmlBodyNamesTheSiteAndRendersTheJumpButton() throws Exception {
        String html = render(block("htmlBody"), fullModel());

        assertThat(html)
                .doesNotContain("[[$")
                .doesNotContain("th:href")
                .doesNotContain("th:if")
                .contains("我的博客的客服回复了你的咨询（会话 <strong>K-E2MTW4</strong>）")
                .contains("了解了a")
                .contains(">前往站点查看对话</a>");
        assertThat(html).contains("href=\"https://blog.example.com/\"");
    }

    @Test
    void aMissingSiteFallsBackTo本站InBothBodies() throws Exception {
        // Halo skips the site variable entirely when basic settings cannot be read; nothing may throw.
        var noSite = model(null, "https://blog.example.com/");
        var noTitle = model("", "https://blog.example.com/");

        String html = render(block("htmlBody"), noSite);
        String raw = render(block("rawBody"), noTitle);

        assertThat(html).contains("本站的客服回复了你的咨询").doesNotContain("[[$").doesNotContain("th:if");
        assertThat(raw).startsWith("本站的客服回复了你的咨询");
    }

    @Test
    void anUnresolvableLinkOmitsTheButtonInsteadOfShowingABareSlash() throws Exception {
        String html = render(block("htmlBody"), model("我的博客", ""));

        assertThat(html)
                .doesNotContain("[[$")
                .doesNotContain("th:href")
                .doesNotContain("前往站点查看对话")
                .doesNotContain("href=\"\"")
                .doesNotContain("href=\"/\"")
                .contains("请回到站点页面查看完整对话");
    }

    @Test
    void theRawBodyStaysReadablePlainText() throws Exception {
        String raw = render(block("rawBody"), fullModel());

        assertThat(raw)
                .doesNotContain("[[$")
                .contains("我的博客的客服回复了你的咨询（会话 K-E2MTW4）")
                .contains("了解了a")
                .contains("https://blog.example.com/");
    }
}
