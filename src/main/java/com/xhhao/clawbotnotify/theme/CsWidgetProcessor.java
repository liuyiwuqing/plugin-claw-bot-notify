package com.xhhao.clawbotnotify.theme;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xhhao.clawbotnotify.cs.CustomerServiceSettings;
import org.springframework.stereotype.Component;
import org.thymeleaf.context.ITemplateContext;
import org.thymeleaf.model.IModel;
import org.thymeleaf.model.IProcessableElementTag;
import org.thymeleaf.processor.element.IElementModelStructureHandler;
import org.thymeleaf.processor.element.IElementTagStructureHandler;
import reactor.core.publisher.Mono;
import run.halo.app.infra.ExternalUrlSupplier;
import run.halo.app.theme.dialect.TemplateFooterProcessor;
import run.halo.app.theme.dialect.TemplateHeadProcessor;

/**
 * Injects the customer-service widget into every theme page.
 *
 * <p>Normally appended where the theme renders {@code <halo:footer/>}. Themes that never emit that tag can switch to
 * the head injection through the compatibility setting, at the cost of possible double injection — hence it is off by
 * default.
 *
 * <p>Any configuration error renders the page without the widget instead of failing the request.
 */
@Component
public class CsWidgetProcessor implements TemplateFooterProcessor, TemplateHeadProcessor {
    private static final String API_GROUP = "cs.clawbot.xhhao.com/v1alpha1";

    private final CustomerServiceSettings settings;
    private final ExternalUrlSupplier externalUrl;
    private final ObjectMapper json = new ObjectMapper();

    public CsWidgetProcessor(CustomerServiceSettings settings, ExternalUrlSupplier externalUrl) {
        this.settings = settings;
        this.externalUrl = externalUrl;
    }

    @Override
    public Mono<Void> process(
            ITemplateContext context,
            IProcessableElementTag tag,
            IElementTagStructureHandler structureHandler,
            IModel model) {
        return settings.get()
                .filter(config -> config.isEnabled() && !config.isCompatibleTheme())
                .doOnNext(config -> model.add(context.getModelFactory().createText(snippet(config))))
                .then()
                .onErrorResume(error -> Mono.empty());
    }

    @Override
    public Mono<Void> process(ITemplateContext context, IModel model, IElementModelStructureHandler structureHandler) {
        return settings.get()
                .filter(config -> config.isEnabled() && config.isCompatibleTheme())
                .doOnNext(config -> model.add(context.getModelFactory().createText(snippet(config))))
                .then()
                .onErrorResume(error -> Mono.empty());
    }

    private String snippet(CustomerServiceSettings.Config config) {
        String base = basePath();
        return "\n<div id=\"clawbot-cs\" class=\"clawbot-cs clawbot-cs--" + side(config) + "\"></div>\n"
                + "<script>window.__clawbotCs=" + config(config, base) + ";</script>\n"
                + "<link rel=\"stylesheet\" href=\"" + base + "/apis/" + API_GROUP + "/csAssets/clawbot-cs.css\">\n"
                + "<script defer src=\"" + base + "/apis/" + API_GROUP + "/csAssets/clawbot-cs.js\"></script>\n";
    }

    private static String side(CustomerServiceSettings.Config config) {
        return "left".equals(config.getEntryPosition()) ? "left" : "right";
    }

    private String config(CustomerServiceSettings.Config config, String base) {
        ObjectNode node = json.createObjectNode();
        node.put("api", base + "/apis/" + API_GROUP);
        node.put("label", text(config.getEntryLabel(), "在线客服"));
        node.put("color", text(config.getAccentColor(), "#07C160"));
        node.put("welcome", text(config.getWelcomeMessage(), ""));
        node.put("offline", text(config.getOfflineMessage(), ""));
        node.put("maxChars", config.getMaxMessageChars());
        try {
            // A quote or "</script>" in the label must not break out of the inline script.
            return json.writeValueAsString(node).replace("</", "<\\/");
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return "{\"api\":\"" + base + "/apis/" + API_GROUP + "\"}";
        }
    }

    private static String text(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private String basePath() {
        try {
            var raw = externalUrl.getRaw();
            if (raw == null) return "";
            String path = raw.getPath();
            if (path == null || "/".equals(path) || path.isEmpty()) return "";
            return path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        } catch (RuntimeException e) {
            return "";
        }
    }
}
