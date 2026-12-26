package com.l7defense.manager;

import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class LoggingAndDiscordTest {

    @Test
    void logsViolationsToFileAndReloadsHistory(@TempDir Path tempDir) {
        Logger logger = Logger.getAnonymousLogger();
        try (var logManager = new ViolationLogManager(logger, tempDir, true)) {
            logManager.logViolation("HackerA", "uuid-1", "192.0.2.10", DefenseModule.ANTI_FLY, PenaltyAction.KICK, "Fly test");
            logManager.logViolation("HackerB", "uuid-2", "192.0.2.11", DefenseModule.ANTI_REACH, PenaltyAction.NOTIFY, "Reach test");
            logManager.logViolation("HackerA", "uuid-1", "192.0.2.10", DefenseModule.ANTI_SPEED, PenaltyAction.BAN, "Speed test");

            List<ViolationLogManager.LogEntry> all = logManager.getRecentLogs(null, 10);
            assertEquals(3, all.size());
            assertEquals("anti_speed", all.get(0).module()); // newest first

            List<ViolationLogManager.LogEntry> onlyA = logManager.getRecentLogs("hackera", 10);
            assertEquals(2, onlyA.size());
        }

        // Verify persisted JSONL file and reload in a fresh instance
        Path file = tempDir.resolve("logs").resolve("violations.jsonl");
        assertTrue(Files.exists(file), "violations.jsonl should be written on disk");

        try (var reloaded = new ViolationLogManager(logger, tempDir, true)) {
            List<ViolationLogManager.LogEntry> loaded = reloaded.getRecentLogs(null, 10);
            assertEquals(3, loaded.size());
            assertEquals("HackerA", loaded.get(0).player());
        }
    }

    @Test
    void validatesDiscordWebhookUrlsAndBuildsEmbedPayload() {
        assertNull(DiscordWebhookManager.parseValidWebhookUri(""));
        assertNull(DiscordWebhookManager.parseValidWebhookUri("http://insecure.example/webhook"));
        assertNotNull(DiscordWebhookManager.parseValidWebhookUri("https://discord.com/api/webhooks/12345/abcdef"));

        Logger logger = Logger.getAnonymousLogger();
        try (var disabled = new DiscordWebhookManager(logger, true, "http://invalid", 3, true, true, "TestSrv")) {
            assertFalse(disabled.isEnabled());
            assertFalse(disabled.sendTestMessage());
        }

        String json = DiscordWebhookManager.buildViolationPayload(
                "TestSrv", "Cheater", "192.0.2.1",
                DefenseModule.ANTI_KILLAURA, PenaltyAction.KICK,
                "WallHit 감지", 0xE67E22
        );
        assertTrue(json.contains("Cheater"));
        assertTrue(json.contains("ANTI_KILLAURA"));
        assertTrue(json.contains("WallHit 감지"));
        assertTrue(json.contains("TestSrv"));
    }

    @Test
    void usesSeparateRateLimitBucketsForViolationAndAttack() {
        Logger logger = Logger.getAnonymousLogger();
        try (var manager = new DiscordWebhookManager(logger, false, "", 60, true, true, "TestSrv")) {
            assertTrue(manager.tryAcquireViolationRateLimit());
            assertFalse(manager.tryAcquireViolationRateLimit(), "Second violation within interval must be throttled");
            assertTrue(manager.tryAcquireAttackRateLimit(), "Attack alert bucket must not be suppressed by violation alerts");
            assertFalse(manager.tryAcquireAttackRateLimit(), "Second attack alert within interval must be throttled");
        }
    }
}
