package com.l7defense.manager;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Discord Webhook 비동기 알림 매니저.
 * 핵 적발 및 L7 공격 감지 시 Discord 채널로 Embed 알림을 전송합니다.
 */
public final class DiscordWebhookManager implements AutoCloseable {

    private final Logger logger;
    private final boolean enabled;
    private final URI webhookUri;
    private final long minIntervalMs;
    private final boolean notifyViolations;
    private final boolean notifyAttack;
    private final String serverName;
    private final HttpClient httpClient;
    private final AtomicLong lastSentMs = new AtomicLong(0L);
    private volatile boolean closed = false;

    public DiscordWebhookManager(Logger logger, boolean enabled, String webhookUrl,
                                 int minIntervalSeconds, boolean notifyViolations,
                                 boolean notifyAttack, String serverName) {
        this.logger = logger;
        this.minIntervalMs = Math.max(1, minIntervalSeconds) * 1000L;
        this.notifyViolations = notifyViolations;
        this.notifyAttack = notifyAttack;
        this.serverName = (serverName != null && !serverName.isBlank()) ? serverName : "Aegis-L7 Server";

        URI parsed = parseValidWebhookUri(webhookUrl);
        this.webhookUri = parsed;
        this.enabled = enabled && parsed != null;

        if (enabled && parsed == null && logger != null) {
            logger.warning("[L7-Discord] Webhook URL이 비어있거나 유효한 https:// 주소가 아닙니다. Discord 알림을 비활성화합니다.");
        }

        this.httpClient = this.enabled
                ? HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
                : null;
    }

    static URI parseValidWebhookUri(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            URI uri = URI.create(url.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            return uri;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public boolean isEnabled() {
        return enabled && !closed;
    }

    public void notifyViolation(String playerName, String ip, DefenseModule module, PenaltyAction penalty, String reason) {
        if (!isEnabled() || !notifyViolations) return;
        if (!tryAcquireRateLimit()) return;

        int color = switch (penalty) {
            case BAN -> 0xE74C3C;    // Red
            case KICK -> 0xE67E22;   // Orange
            case NOTIFY -> 0xF1C40F; // Yellow
        };

        String payload = buildViolationPayload(serverName, playerName, ip, module, penalty, reason, color);
        sendAsync(payload);
    }

    public void notifyAttack(String title, String description) {
        if (!isEnabled() || !notifyAttack) return;
        if (!tryAcquireRateLimit()) return;

        JsonObject embed = new JsonObject();
        embed.addProperty("title", "🚨 " + title);
        embed.addProperty("description", description);
        embed.addProperty("color", 0xC0392B);
        embed.addProperty("timestamp", Instant.now().toString());

        JsonObject footer = new JsonObject();
        footer.addProperty("text", serverName + " • Aegis-L7");
        embed.add("footer", footer);

        JsonArray embeds = new JsonArray();
        embeds.add(embed);

        JsonObject root = new JsonObject();
        root.addProperty("username", "Aegis-L7 Security");
        root.add("embeds", embeds);
        sendAsync(root.toString());
    }

    public boolean sendTestMessage() {
        if (!isEnabled()) return false;
        String payload = buildViolationPayload(
                serverName, "AdminTest", "127.0.0.1",
                DefenseModule.ANTI_FLY, PenaltyAction.NOTIFY,
                "Discord Webhook 연동 테스트 메시지입니다.", 0x2ECC71
        );
        sendAsync(payload);
        return true;
    }

    static String buildViolationPayload(String serverName, String playerName, String ip,
                                        DefenseModule module, PenaltyAction penalty,
                                        String reason, int color) {
        JsonObject embed = new JsonObject();
        embed.addProperty("title", "🛡️ [" + penalty.name() + "] " + (module != null ? module.getId().toUpperCase(java.util.Locale.ROOT) : "UNKNOWN"));
        embed.addProperty("color", color);
        embed.addProperty("timestamp", Instant.now().toString());

        JsonArray fields = new JsonArray();
        fields.add(field("플레이어", playerName != null ? playerName : "unknown", true));
        fields.add(field("처벌 수위", penalty != null ? penalty.name() : "NOTIFY", true));
        fields.add(field("모듈", module != null ? module.getDescription() : "-", false));
        fields.add(field("상세 사유", reason != null ? reason : "-", false));
        if (ip != null && !ip.isBlank()) {
            fields.add(field("IP", "`" + ip + "`", true));
        }
        embed.add("fields", fields);

        JsonObject footer = new JsonObject();
        footer.addProperty("text", serverName + " • Aegis-L7 Anti-Cheat");
        embed.add("footer", footer);

        JsonArray embeds = new JsonArray();
        embeds.add(embed);

        JsonObject root = new JsonObject();
        root.addProperty("username", "Aegis-L7 Security");
        root.add("embeds", embeds);
        return root.toString();
    }

    private static JsonObject field(String name, String value, boolean inline) {
        JsonObject f = new JsonObject();
        f.addProperty("name", name);
        f.addProperty("value", value);
        f.addProperty("inline", inline);
        return f;
    }

    private boolean tryAcquireRateLimit() {
        long now = System.currentTimeMillis();
        long prev = lastSentMs.get();
        if (now - prev < minIntervalMs) return false;
        return lastSentMs.compareAndSet(prev, now);
    }

    private void sendAsync(String jsonBody) {
        if (httpClient == null || webhookUri == null || closed) return;
        try {
            HttpRequest request = HttpRequest.newBuilder(webhookUri)
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("User-Agent", "Aegis-L7-Plugin/1.0")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .whenComplete((resp, err) -> {
                        if (err != null && logger != null) {
                            logger.warning("[L7-Discord] Webhook 전송 실패: " + err.getMessage());
                        } else if (resp != null && resp.statusCode() >= 400 && logger != null) {
                            logger.warning("[L7-Discord] Webhook 응답 오류: HTTP " + resp.statusCode());
                        }
                    });
        } catch (Exception ex) {
            if (logger != null) {
                logger.warning("[L7-Discord] Webhook 요청 생성 실패: " + ex.getMessage());
            }
        }
    }

    @Override
    public void close() {
        closed = true;
    }
}
