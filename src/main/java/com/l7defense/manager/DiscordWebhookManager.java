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
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Discord Webhook 비동기 알림 매니저.
 * 핵 적발 및 L7 공격 감지 시 Discord 채널로 Embed 알림을 전송하며,
 * 리로드/종료 시 전용 스레드 풀을 확실히 정리하여 스레드 누수를 방지합니다.
 */
public final class DiscordWebhookManager implements AutoCloseable {

    private static final int MAX_FIELD_VALUE_LEN = 1000;

    private final Logger logger;
    private final boolean enabled;
    private final URI webhookUri;
    private final long minIntervalMs;
    private final boolean notifyViolations;
    private final boolean notifyAttack;
    private final String serverName;
    private final ExecutorService httpExecutor;
    private final HttpClient httpClient;
    private final AtomicLong lastViolationSentMs = new AtomicLong(0L);
    private final AtomicLong lastAttackSentMs = new AtomicLong(0L);
    private volatile boolean closed = false;

    public DiscordWebhookManager(Logger logger, boolean enabled, String webhookUrl,
                                 int minIntervalSeconds, boolean notifyViolations,
                                 boolean notifyAttack, String serverName) {
        this(logger, enabled, webhookUrl, minIntervalSeconds, notifyViolations, notifyAttack, serverName, false);
    }

    public DiscordWebhookManager(Logger logger, boolean enabled, String webhookUrl,
                                 int minIntervalSeconds, boolean notifyViolations,
                                 boolean notifyAttack, String serverName, boolean allowInsecureLoopback) {
        this.logger = logger;
        this.minIntervalMs = Math.max(1, minIntervalSeconds) * 1000L;
        this.notifyViolations = notifyViolations;
        this.notifyAttack = notifyAttack;
        this.serverName = (serverName != null && !serverName.isBlank()) ? serverName : "Aegis-L7 Server";

        URI parsed = parseValidWebhookUri(webhookUrl, allowInsecureLoopback);
        this.webhookUri = parsed;
        this.enabled = enabled && parsed != null;

        if (enabled && parsed == null && logger != null) {
            logger.warning("[L7-Discord] Webhook URL이 비어있거나 유효한 https:// 주소가 아닙니다. Discord 알림을 비활성화합니다.");
        }

        if (this.enabled) {
            this.httpExecutor = new ThreadPoolExecutor(
                    0, 2, 30L, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(64),
                    r -> {
                        Thread t = new Thread(r, "Aegis-L7-DiscordWebhook");
                        t.setDaemon(true);
                        return t;
                    },
                    new ThreadPoolExecutor.DiscardPolicy());
            this.httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .executor(this.httpExecutor)
                    .build();
        } else {
            this.httpExecutor = null;
            this.httpClient = null;
        }
    }

    static URI parseValidWebhookUri(String url) {
        return parseValidWebhookUri(url, false);
    }

    static URI parseValidWebhookUri(String url, boolean allowInsecureLoopback) {
        if (url == null || url.isBlank()) return null;
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isBlank()) return null;
            if ("https".equalsIgnoreCase(scheme)) return uri;
            if (allowInsecureLoopback && "http".equalsIgnoreCase(scheme)
                    && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "::1".equals(host))) {
                return uri;
            }
            return null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public boolean isEnabled() {
        return enabled && !closed;
    }

    public void notifyViolation(String playerName, String ip, DefenseModule module, PenaltyAction penalty, String reason) {
        if (!isEnabled() || !notifyViolations) return;
        if (!tryAcquireRateLimit(lastViolationSentMs)) return;

        PenaltyAction effectivePenalty = penalty != null ? penalty : PenaltyAction.NOTIFY;
        int color = switch (effectivePenalty) {
            case BAN -> 0xE74C3C;    // Red
            case KICK -> 0xE67E22;   // Orange
            case NOTIFY -> 0xF1C40F; // Yellow
        };

        String payload = buildViolationPayload(serverName, playerName, ip, module, effectivePenalty, reason, color);
        sendAsync(payload);
    }

    public void notifyAttack(String title, String description) {
        if (!isEnabled() || !notifyAttack) return;
        if (!tryAcquireRateLimit(lastAttackSentMs)) return;

        JsonObject embed = new JsonObject();
        embed.addProperty("title", "🚨 " + clamp(title, 200));
        embed.addProperty("description", clamp(description, 1500));
        embed.addProperty("color", 0xC0392B);
        embed.addProperty("timestamp", Instant.now().toString());

        JsonObject footer = new JsonObject();
        footer.addProperty("text", clamp(serverName + " • Aegis-L7", 200));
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
        if (!tryAcquireRateLimit(lastViolationSentMs)) return false;
        String payload = buildViolationPayload(
                serverName, "AdminTest", "127.0.0.1",
                DefenseModule.ANTI_FLY, PenaltyAction.NOTIFY,
                "Discord Webhook 연동 테스트 메시지입니다.", 0x2ECC71
        );
        sendAsync(payload);
        return true;
    }

    public static String buildViolationPayload(String serverName, String playerName, String ip,
                                        DefenseModule module, PenaltyAction penalty,
                                        String reason, int color) {
        PenaltyAction effectivePenalty = penalty != null ? penalty : PenaltyAction.NOTIFY;
        JsonObject embed = new JsonObject();
        embed.addProperty("title", clamp("🛡️ [" + effectivePenalty.name() + "] "
                + (module != null ? module.getId().toUpperCase(Locale.ROOT) : "UNKNOWN"), 250));
        embed.addProperty("color", color);
        embed.addProperty("timestamp", Instant.now().toString());

        JsonArray fields = new JsonArray();
        fields.add(field("플레이어", clamp(playerName, 100), true));
        fields.add(field("처벌 수위", effectivePenalty.name(), true));
        fields.add(field("모듈", clamp(module != null ? module.getDescription() : "-", 256), false));
        fields.add(field("상세 사유", clamp(reason, MAX_FIELD_VALUE_LEN), false));
        if (ip != null && !ip.isBlank()) {
            fields.add(field("IP", "`" + clamp(ip, 100) + "`", true));
        }
        embed.add("fields", fields);

        JsonObject footer = new JsonObject();
        footer.addProperty("text", clamp(serverName + " • Aegis-L7 Anti-Cheat", 200));
        embed.add("footer", footer);

        JsonArray embeds = new JsonArray();
        embeds.add(embed);

        JsonObject root = new JsonObject();
        root.addProperty("username", "Aegis-L7 Security");
        root.add("embeds", embeds);
        return root.toString();
    }

    static String clamp(String value, int maxLen) {
        if (value == null || value.isBlank()) return "-";
        String trimmed = value.trim();
        if (trimmed.length() <= maxLen) return trimmed;
        return trimmed.substring(0, Math.max(1, maxLen - 3)) + "...";
    }

    private static JsonObject field(String name, String value, boolean inline) {
        JsonObject f = new JsonObject();
        f.addProperty("name", name);
        f.addProperty("value", clamp(value, MAX_FIELD_VALUE_LEN));
        f.addProperty("inline", inline);
        return f;
    }

    private boolean tryAcquireRateLimit(AtomicLong bucket) {
        long now = System.currentTimeMillis();
        long prev = bucket.get();
        if (now - prev < minIntervalMs) return false;
        return bucket.compareAndSet(prev, now);
    }

    boolean tryAcquireViolationRateLimit() {
        return tryAcquireRateLimit(lastViolationSentMs);
    }

    boolean tryAcquireAttackRateLimit() {
        return tryAcquireRateLimit(lastAttackSentMs);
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
        } catch (RejectedExecutionException ignored) {
            // 종료 또는 대기열 포화 시 안전하게 드롭
        } catch (Exception ex) {
            if (logger != null) {
                logger.warning("[L7-Discord] Webhook 요청 생성 실패: " + ex.getMessage());
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        if (httpExecutor != null) {
            httpExecutor.shutdownNow();
        }
    }
}
