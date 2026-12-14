package com.stog.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The school AI gateway (OpenAI-compatible chat completions, free). Callers treat every answer as untrusted text and check it
 * against data they already hold; this class only sends one request and returns the reply text. A failed call is logged with the
 * model, HTTP status or failure type only, never the key, prompt or reply.
 */
@Component
final class AiGateway {
    record Message(String role, String content) {}

    private static final Logger logger = LoggerFactory.getLogger(AiGateway.class);

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final String fallbackModel;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = JsonMapper.builder().build();

    AiGateway(@Value("${stog.ai.base-url:}") String baseUrl, @Value("${stog.ai.api-key:}") String apiKey,
            @Value("${stog.ai.model:gpt-6-luna}") String model, @Value("${stog.ai.fallback-model:claude-haiku-5-5}") String fallbackModel) {
        this.baseUrl = baseUrl.strip(); this.apiKey = apiKey.strip(); this.model = model.strip(); this.fallbackModel = fallbackModel.strip();
        if (!enabled()) logger.warn("AI gateway is not configured (https base URL, key and model needed); recommendations answer AI_UNAVAILABLE");
    }

    boolean enabled() { return baseUrl.startsWith("https://") && !apiKey.isEmpty() && !model.isEmpty(); }

    /** The reply text, or null when disabled, interrupted, or the gateway fails or answers oversized. */
    String chat(String instruction, List<Message> conversation, int maxTokens, double temperature) {
        return send(model, instruction, conversation, maxTokens, temperature);
    }

    /** The same request to the backup model, for one retry when the main model's answer cannot be used; null without a backup. */
    String chatFallback(String instruction, List<Message> conversation, int maxTokens, double temperature) {
        return fallbackModel.isEmpty() ? null : send(fallbackModel, instruction, conversation, maxTokens, temperature);
    }

    private String send(String model, String instruction, List<Message> conversation, int maxTokens, double temperature) {
        if (!enabled()) return null;
        try {
            ObjectNode body = json.createObjectNode().put("model", model).put("max_tokens", maxTokens).put("temperature", temperature);
            ArrayNode messages = body.putArray("messages");
            messages.addObject().put("role", "system").put("content", instruction);
            for (Message message : conversation) messages.addObject().put("role", message.role()).put("content", message.content());
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl.replaceAll("/+$", "") + "/chat/completions/")).timeout(Duration.ofSeconds(40))
                .header("Authorization", "Bearer " + apiKey).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8)).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200 || response.body().length() > 200_000) {
                logger.warn("AI gateway call failed: model={} status={} bytes={}", model, response.statusCode(), response.body().length());
                return null;
            }
            var choice = json.readTree(response.body()).path("choices").path(0);
            String content = choice.path("message").path("content").asString("");
            if (content.isBlank()) logger.warn("AI gateway returned no text: model={} finish={}", model, choice.path("finish_reason").asString(""));
            return content;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception failure) {
            logger.warn("AI gateway call failed: model={} error={}", model, failure.getClass().getSimpleName());
            return null;
        }
    }
}
