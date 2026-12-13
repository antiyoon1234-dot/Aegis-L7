package com.l7defense;

import com.l7defense.anticheat.AntiCheatConfig;
import com.l7defense.util.IpUtils;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code config.yml}의 모든 설정을 검증하고 불변 타입 안전 객체로 파싱하는 설정 모델.
 */
public record L7Config(
        // Core Rate Limit / Blocking / Attack Detection
        int maxConnections,
        int connectionWindowSeconds,
        int maxPings,
        int pingWindowSeconds,
        int blockDurationMinutes,
        int maxCacheSize,
        int attackThreshold,
        int denialThreshold,
        int attackEvalIntervalSeconds,
        int attackWindowSeconds,
        int botSuspiciousThreshold,
        int alertIntervalSeconds,

        // Whitelist
        boolean nameBypassAll,
        Set<String> whitelistedPlayers,
        Set<String> whitelistedIps,

        // Pre-login Heuristics & GeoIP
        boolean pingOnlyUnderAttack,
        boolean rejoinVerificationEnabled,
        int rejoinMinDelaySeconds,
        int rejoinMaxDelaySeconds,
        boolean hostnameValidationEnabled,
        boolean hostnameBlockNumericIp,
        List<String> allowedDomains,
        boolean vpnOnlyUnderAttack,
        boolean blockForeignUnderAttack,
        List<String> allowedCountries,

        // Post-login & Infrastructure
        int packetSpamMaxActionsPerSec,
        boolean firewallEnabled,
        String firewallCommandBlock,
        String firewallCommandUnblock,
        boolean redisEnabled,
        String redisHost,
        int redisPort,
        String redisPassword,

        // Anti-Xray
        boolean xrayPacketEnabled,
        boolean xrayPaperAutoEngine2,
        boolean xrayClientMasking,
        boolean xrayDecoyTraps,
        int xrayMaxDecoysPerPlayer,
        int xrayDecoyMinDistance,
        int xrayDecoyMaxDistance,
        int xrayDecoyLifetimeSeconds,
        int xrayMinTotalBlocks,
        int xrayMinRareOres,
        double xrayRareOreRatio,

        // Anti-Cheat, Logging & Discord
        AntiCheatConfig antiCheat,
        boolean violationLoggingEnabled,
        boolean discordWebhookEnabled,
        String discordWebhookUrl,
        int discordMinIntervalSeconds,
        boolean discordNotifyAntiCheat,
        boolean discordNotifyAttack,
        String discordServerName
) {

    private static final String[] POSITIVE_INT_PATHS = {
            "rate-limit.max-connections",
            "rate-limit.window-seconds",
            "ping-flood.max-pings",
            "ping-flood.window-seconds",
            "blocking.duration-minutes",
            "blocking.max-cache-size",
            "attack-detection.threshold",
            "attack-detection.denial-threshold",
            "attack-detection.evaluation-interval-seconds",
            "attack-detection.window-seconds",
            "bot-filter.suspicious-threshold",
            "alert.interval-seconds",
            "post-login.packet-spam-filter.max-actions-per-sec",
            "anti_xray.heuristics.min-total-blocks",
            "anti_xray.heuristics.min-rare-ores",
            "anti_xray.packet-obfuscation.decoy-lifetime-seconds",
            "anti-cheat.vl-decay-seconds",
            "anti-cheat.movement.max-air-ticks",
            "anti-cheat.movement.max-move-packets-per-sec",
            "discord-webhook.min-interval-seconds"
    };

    public static void validate(FileConfiguration config) {
        if (config == null) throw new IllegalArgumentException("Configuration cannot be null");
        for (String path : POSITIVE_INT_PATHS) {
            if (config.contains(path) && config.getInt(path) < 1) {
                throw new IllegalArgumentException(path + " must be positive");
            }
        }
        if (config.contains("anti_xray.heuristics.rare-ore-ratio")) {
            double ratio = config.getDouble("anti_xray.heuristics.rare-ore-ratio");
            if (!Double.isFinite(ratio) || ratio <= 0.0 || ratio > 1.0) {
                throw new IllegalArgumentException("anti_xray.heuristics.rare-ore-ratio must be in (0.0, 1.0]");
            }
        }
        if (config.contains("anti-cheat.block.fast-break-tolerance")) {
            double tol = config.getDouble("anti-cheat.block.fast-break-tolerance");
            if (!Double.isFinite(tol) || tol <= 0.0 || tol > 1.0) {
                throw new IllegalArgumentException("anti-cheat.block.fast-break-tolerance must be in (0.0, 1.0]");
            }
        }
        if (config.contains("endgame-features.redis-sync.port")) {
            int port = config.getInt("endgame-features.redis-sync.port");
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("endgame-features.redis-sync.port must be in [1, 65535]");
            }
        }
        int min = config.getInt("advanced-heuristics.rejoin-verification.min-delay-seconds", 3);
        int max = config.getInt("advanced-heuristics.rejoin-verification.max-delay-seconds", 15);
        if (min < 0 || max < Math.max(1, min)) {
            throw new IllegalArgumentException("Invalid rejoin verification delay range");
        }
    }

    public static L7Config load(FileConfiguration config) {
        validate(config);
        return new L7Config(
                config.getInt("rate-limit.max-connections", 20),
                config.getInt("rate-limit.window-seconds", 30),
                config.getInt("ping-flood.max-pings", 15),
                config.getInt("ping-flood.window-seconds", 10),
                config.getInt("blocking.duration-minutes", 10),
                config.getInt("blocking.max-cache-size", 50000),
                config.getInt("attack-detection.threshold", 10),
                config.getInt("attack-detection.denial-threshold", 50),
                config.getInt("attack-detection.evaluation-interval-seconds", 30),
                config.getInt("attack-detection.window-seconds", 60),
                config.getInt("bot-filter.suspicious-threshold", 3),
                config.getInt("alert.interval-seconds", 5),

                config.getBoolean("whitelist.name-bypass-all", true),
                Collections.unmodifiableSet(new HashSet<>(config.getStringList("whitelist.players"))),
                Collections.unmodifiableSet(IpUtils.normalizeAll(new HashSet<>(config.getStringList("whitelist.ips")))),

                config.getBoolean("advanced-heuristics.ping-before-join.only-under-attack", true),
                config.getBoolean("advanced-heuristics.rejoin-verification.enabled", false),
                config.getInt("advanced-heuristics.rejoin-verification.min-delay-seconds", 3),
                config.getInt("advanced-heuristics.rejoin-verification.max-delay-seconds", 15),
                config.getBoolean("advanced-heuristics.hostname-validation.enabled", false),
                config.getBoolean("advanced-heuristics.hostname-validation.block-numeric-ip", false),
                List.copyOf(config.getStringList("advanced-heuristics.hostname-validation.allowed-domains")),
                config.getBoolean("anti-vpn.only-under-attack", true),
                config.getBoolean("geoip.block-foreign-under-attack", false),
                List.copyOf(config.getStringList("geoip.allowed-countries")),

                config.getInt("post-login.packet-spam-filter.max-actions-per-sec", 40),
                config.getBoolean("firewall.enabled", false),
                config.getString("firewall.command-block", ""),
                config.getString("firewall.command-unblock", ""),
                config.getBoolean("endgame-features.redis-sync.enabled", false),
                config.getString("endgame-features.redis-sync.host", "127.0.0.1"),
                config.getInt("endgame-features.redis-sync.port", 6379),
                config.getString("endgame-features.redis-sync.password", ""),

                config.getBoolean("anti_xray.packet-obfuscation.enabled", true),
                config.getBoolean("anti_xray.packet-obfuscation.auto-configure-paper-engine2", true),
                config.getBoolean("anti_xray.packet-obfuscation.client-packet-masking", true),
                config.getBoolean("anti_xray.packet-obfuscation.packet-decoy-traps", true),
                config.getInt("anti_xray.packet-obfuscation.max-decoys-per-player", 3),
                config.getInt("anti_xray.packet-obfuscation.decoy-min-distance", 4),
                config.getInt("anti_xray.packet-obfuscation.decoy-max-distance", 8),
                config.getInt("anti_xray.packet-obfuscation.decoy-lifetime-seconds", 45),
                config.getInt("anti_xray.heuristics.min-total-blocks", 60),
                config.getInt("anti_xray.heuristics.min-rare-ores", 10),
                config.getDouble("anti_xray.heuristics.rare-ore-ratio", 0.25),

                AntiCheatConfig.fromConfig(config),
                config.getBoolean("violation-logging.enabled", true),
                config.getBoolean("discord-webhook.enabled", false),
                config.getString("discord-webhook.url", ""),
                config.getInt("discord-webhook.min-interval-seconds", 3),
                config.getBoolean("discord-webhook.notify-anticheat", true),
                config.getBoolean("discord-webhook.notify-attack", true),
                config.getString("discord-webhook.server-name", "Aegis-L7 Server")
        );
    }
}
