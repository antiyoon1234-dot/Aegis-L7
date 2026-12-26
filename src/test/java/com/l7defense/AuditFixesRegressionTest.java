package com.l7defense;

import com.l7defense.anticheat.AntiCheatConfig;
import com.l7defense.anticheat.MovementAntiCheatListener;
import com.l7defense.anticheat.ViolationTracker;
import com.l7defense.listener.ConnectionListener;
import com.l7defense.listener.ResourcePackVerifier;
import com.l7defense.manager.DiscordWebhookManager;
import com.l7defense.manager.PacketAntiXrayManager;
import com.l7defense.manager.SecurityManager;
import com.l7defense.manager.ViolationLogManager;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class AuditFixesRegressionTest {

    @Test
    void antiCheatConfigSanitizesNaNAndInfinity() {
        var cfg = new AntiCheatConfig(
                true, 60, 5000L, 14, 6,
                Double.NaN, 6, 26,
                Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN,
                Double.NaN, Double.POSITIVE_INFINITY, Double.NaN, 150L, 3,
                Double.NaN, Double.POSITIVE_INFINITY, 14, Float.NaN, 10,
                1050L, 600L, 5, null
        );
        assertTrue(Double.isFinite(cfg.getBaseMaxHorizontalSpeed()));
        assertTrue(Double.isFinite(cfg.getMaxReach()));
        assertTrue(Double.isFinite(cfg.getFastBreakTolerance()));
        assertTrue(Float.isFinite(cfg.getScaffoldMaxPitch()));
    }

    @Test
    void violationTrackerDecaysIndependentlyPerModuleAndDoesNotRefreshOnRead() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(any())).thenReturn(true);
            when(env.modules.getPenalty(any())).thenReturn(PenaltyAction.NOTIFY);

            AtomicLong now = new AtomicLong(100_000L);
            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults(), now::get);
            var player = env.player(UUID.randomUUID());

            tracker.recordViolation(player, DefenseModule.ANTI_FLY, 2, "Fly");
            now.addAndGet(30_000L); // +30s
            // Violating ANTI_SPEED must NOT refresh ANTI_FLY's decay timer
            tracker.recordViolation(player, DefenseModule.ANTI_SPEED, 2, "Speed");
            // Reading ANTI_FLY must NOT refresh its decay timer
            assertEquals(2, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_FLY));

            now.addAndGet(35_000L); // +65s since ANTI_FLY (past 60s), +35s since ANTI_SPEED
            assertEquals(0, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_FLY));
            assertEquals(2, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_SPEED));

            tracker.close();
        }
    }

    @Test
    void violationLogManagerRotatesSafelyAndIgnoresPostCloseCalls(@TempDir Path tempDir) throws Exception {
        Logger logger = Logger.getAnonymousLogger();
        var logManager = new ViolationLogManager(logger, tempDir, true, 1024L);
        for (int i = 0; i < 30; i++) {
            logManager.logViolation("Cheater" + i, "u-" + i, "192.0.2.1",
                    DefenseModule.ANTI_FLY, PenaltyAction.NOTIFY, "A long detail payload for rotation test #" + i);
        }
        logManager.close();

        // Calling logViolation after close() must never throw RejectedExecutionException
        assertDoesNotThrow(() -> logManager.logViolation("Late", "u-late", "192.0.2.2",
                DefenseModule.ANTI_SPEED, PenaltyAction.KICK, "After close"));

        Path rotated = tempDir.resolve("logs").resolve("violations.jsonl.old");
        assertTrue(Files.exists(rotated), "Log file should rotate once maxFileBytes is exceeded");
    }

    @Test
    void discordWebhookClampsLongFieldsAndRateLimitsTestMessage() {
        String longReason = "X".repeat(2000);
        String payload = DiscordWebhookManager.buildViolationPayload(
                "Srv", "Player", "192.0.2.1", DefenseModule.ANTI_FLY, PenaltyAction.BAN, longReason, 0xE74C3C);
        assertFalse(payload.contains("X".repeat(1200)), "Embed field values must be clamped");

        try (var manager = new DiscordWebhookManager(
                Logger.getAnonymousLogger(), true, "http://127.0.0.1:9/hook", 60, true, true, "Srv", true)) {
            assertTrue(manager.isEnabled());
            assertTrue(manager.sendTestMessage());
            assertFalse(manager.sendTestMessage(), "Immediate second test message should be rate-limited");
        }
    }

    @Test
    void pingCheckDoesNotShortCircuitEntropyCheck() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.PING)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.PING)).thenReturn(PenaltyAction.NOTIFY);
            when(env.modules.isEnabled(DefenseModule.ENTROPY)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ENTROPY)).thenReturn(PenaltyAction.KICK);
            when(env.modules.isEnabled(DefenseModule.GEYSER_BLOCK)).thenReturn(false);
            when(env.modules.isEnabled(DefenseModule.VPN)).thenReturn(false);

            var listener = new ConnectionListener(
                    env.security, Logger.getAnonymousLogger(),
                    true, true, Set.of(), Set.of(),
                    true, false, false, false, false, List.of(), false, true
            );

            // Random high-entropy bot name without prior ping
            var event = new AsyncPlayerPreLoginEvent("x9k2m7q4z1p8", InetAddress.getByName("198.51.100.5"), UUID.randomUUID());
            listener.onAsyncPreLogin(event);

            assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, event.getLoginResult(),
                    "ENTROPY KICK must still run even when PING check ran first");
        }
    }

    @Test
    void resourcePackDownloadFailureDoesNotIpBanPlayer() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.RP_CAPTCHA)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.RP_CAPTCHA)).thenReturn(PenaltyAction.BAN);

            var player = env.player(UUID.randomUUID());
            env.security.flagForResourcePackCaptcha(player.getUniqueId());
            env.security.getCaptchas().join(player.getUniqueId());

            var verifier = new ResourcePackVerifier(env.plugin, env.security, true);
            verifier.startVerification(player);

            var status = new PlayerResourcePackStatusEvent(player, null, PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD);
            verifier.onResourcePackStatus(status);

            assertFalse(env.security.isBlocked("192.0.2.1"), "Download failure must NOT permanently IP-ban player");
            verifier.close();
        }
    }

    @Test
    void poisonDamageDoesNotGrantFlyGrace() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_FLY)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_FLY)).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            UUID worldId = UUID.randomUUID();
            when(world.getUID()).thenReturn(worldId);
            when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
            when(env.server.getWorld(worldId)).thenReturn(world);

            Block stone = mock(Block.class);
            when(stone.getType()).thenReturn(Material.STONE);
            Block air = mock(Block.class);
            when(air.getType()).thenReturn(Material.AIR);
            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int y = inv.getArgument(1);
                return y <= 63 ? stone : air;
            });

            Player player = env.player(UUID.randomUUID());
            when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(player.getWorld()).thenReturn(world);

            AtomicLong now = new AtomicLong(10_000L);
            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults(), now::get);
            var listener = new MovementAntiCheatListener(env.security, tracker, now::get);

            // Establish ground
            listener.onMove(new PlayerMoveEvent(player, new Location(world, 0, 64, 0), new Location(world, 0.2, 64, 0)));

            // Apply POISON damage (non-knockback cause) and attempt to fly
            EntityDamageEvent poison = mock(EntityDamageEvent.class);
            when(poison.getCause()).thenReturn(EntityDamageEvent.DamageCause.POISON);
            when(poison.getEntity()).thenReturn(player);
            listener.onDamage(poison);

            for (int i = 0; i < 11; i++) {
                now.addAndGet(50L);
                listener.onMove(new PlayerMoveEvent(player,
                        new Location(world, 0.2, 65.0 + i * 0.4, 0),
                        new Location(world, 0.2, 65.4 + i * 0.4, 0)));
            }
            assertTrue(tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_FLY) >= 1,
                    "POISON damage must NOT grant Fly bypass grace");

            listener.close();
            tracker.close();
        }
    }

    @Test
    void securitySnapshotPreservesBansAcrossReloadAndPacketAntiXrayRestoresOnDisable() throws Exception {
        try (var env = new TestServer()) {
            env.security.blockIp("203.0.113.42", "Test ban");
            assertEquals(1, env.security.getBlockedCount());
            SecurityManager.RuntimeSnapshot snap = env.security.exportSnapshot();

            var fresh = new SecurityManager(20, 30, 15, 10, 10, 1000, 10, 50, 60, 3, 3, 15);
            fresh.importSnapshot(snap);
            assertTrue(fresh.isBlocked("203.0.113.42"), "Active bans must survive reload snapshot");
            fresh.shutdown();

            // PacketAntiXrayManager world unload & restoreAllBlocksAndDecoys
            World world = mock(World.class);
            when(world.getName()).thenReturn("mining_world");
            Player miner = env.player(UUID.randomUUID());
            when(miner.getWorld()).thenReturn(world);
            var px = new PacketAntiXrayManager(env.plugin, env.security, true, false, true, true);
            px.injectDecoy(miner, new Location(world, 10, -20, 10), Material.DEEPSLATE_DIAMOND_ORE);
            assertEquals(1, px.getActiveDecoyCount(miner.getUniqueId()));
            px.restoreAllBlocksAndDecoys();
            assertEquals(0, px.getActiveDecoyCount(miner.getUniqueId()));
            px.close();
        }
    }

    @Test
    void moduleConfigPersistsToRuntimeStateWithoutTouchingConfigYml(@TempDir Path tempDir) throws Exception {
        var plugin = mock(org.bukkit.plugin.Plugin.class);
        var baseConfig = new org.bukkit.configuration.file.YamlConfiguration();
        when(plugin.getConfig()).thenReturn(baseConfig);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.isEnabled()).thenReturn(false); // force sync flush in unit test
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());

        Path stateFile = tempDir.resolve("runtime-state.yml");
        var toggleEvents = new java.util.ArrayList<String>();

        try (var manager = new com.l7defense.module.ModuleConfigManager(plugin, stateFile)) {
            assertFalse(manager.isEnabled(DefenseModule.PING));
            assertTrue(manager.isEnabled(DefenseModule.ANTI_FLY));

            manager.setToggleListener((mod, en) -> toggleEvents.add(mod.getId() + "=" + en));
            manager.setEnabled(DefenseModule.PING, true);
            manager.setPenalty(DefenseModule.ANTI_FLY, PenaltyAction.KICK);
        }

        verify(plugin, never()).saveConfig();
        assertTrue(Files.exists(stateFile), "runtime-state.yml must be created");
        assertEquals(List.of("ping=true"), toggleEvents);

        // Reload in a fresh ModuleConfigManager instance — overrides from runtime-state.yml must win
        try (var reloaded = new com.l7defense.module.ModuleConfigManager(plugin, stateFile)) {
            assertTrue(reloaded.isEnabled(DefenseModule.PING));
            assertEquals(PenaltyAction.KICK, reloaded.getPenalty(DefenseModule.ANTI_FLY));
        }
    }

    @Test
    void l7ConfigValidatesRangesAndRejectsInvalidValues() {
        var valid = new org.bukkit.configuration.file.YamlConfiguration();
        L7Config loaded = L7Config.load(valid);
        assertEquals(50, loaded.maxConnections());
        assertEquals(6379, loaded.redisPort());

        var badPort = new org.bukkit.configuration.file.YamlConfiguration();
        badPort.set("endgame-features.redis-sync.port", 70000);
        assertThrows(IllegalArgumentException.class, () -> L7Config.validate(badPort));

        var badTol = new org.bukkit.configuration.file.YamlConfiguration();
        badTol.set("anti-cheat.block.fast-break-tolerance", 1.5);
        assertThrows(IllegalArgumentException.class, () -> L7Config.validate(badTol));
    }

    @Test
    void legitimateMiningAndRepeatedRightClickEatingDoNotFalsePositive() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(any())).thenReturn(true);
            when(env.modules.getPenalty(any())).thenReturn(PenaltyAction.NOTIFY);

            // 1. Mining 10 stone + 6-diamond vein must NOT trigger default Anti-Xray (minTotal=60, minRare=10)
            var xray = new com.l7defense.listener.AntiXrayListener(env.security);
            var miner = env.player(UUID.randomUUID());
            for (int i = 0; i < 10; i++) {
                assertFalse(xray.processMiningAction(miner, Material.STONE, "world", i, -50, 0));
            }
            for (int i = 0; i < 6; i++) {
                assertFalse(xray.processMiningAction(miner, Material.DEEPSLATE_DIAMOND_ORE, "world", i, -50, 1));
            }
            xray.close();

            // 2. Repeated right-click events while legitimately eating for 1600ms must NOT trigger FastEat
            AtomicLong now = new AtomicLong(50_000L);
            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults(), now::get);
            var actionListener = new com.l7defense.anticheat.PlayerActionAntiCheatListener(env.security, tracker, now::get);
            var eater = env.player(UUID.randomUUID());
            when(eater.getGameMode()).thenReturn(GameMode.SURVIVAL);

            var steak = mock(org.bukkit.inventory.ItemStack.class);
            when(steak.getType()).thenReturn(Material.COOKED_BEEF);
            // Simulate right-click firing every 200ms while holding RMB for 1600ms
            for (int i = 0; i < 8; i++) {
                actionListener.onInteract(new org.bukkit.event.player.PlayerInteractEvent(
                        eater, org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK, steak, null, org.bukkit.block.BlockFace.UP));
                now.addAndGet(200L);
            }
            var consume = new org.bukkit.event.player.PlayerItemConsumeEvent(eater, steak, org.bukkit.inventory.EquipmentSlot.HAND);
            actionListener.onConsume(consume);
            assertFalse(consume.isCancelled(), "Legitimate 1600ms eat with repeated right-click events must NOT cancel");
            assertEquals(0, tracker.getViolationLevel(eater.getUniqueId(), DefenseModule.ANTI_FASTUSE));

            actionListener.close();
            tracker.close();
        }
    }

    @Test
    void notifyAlertsGoOnlyToAdminsAndGroupJoinsDoNotBanIp() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(any())).thenReturn(true);
            when(env.modules.getPenalty(any())).thenReturn(PenaltyAction.NOTIFY);

            Player suspect = env.player(UUID.randomUUID());
            when(suspect.getName()).thenReturn("NormalUser");
            when(suspect.isOp()).thenReturn(false);
            when(suspect.hasPermission("l7defense.admin")).thenReturn(false);
            when(suspect.hasPermission("l7defense.alerts")).thenReturn(false);

            Player admin = env.player(UUID.randomUUID());
            when(admin.getName()).thenReturn("AdminUser");
            when(admin.isOp()).thenReturn(true);

            env.security.handleViolation(suspect, DefenseModule.ANTI_FLY, "테스트 경고");

            verify(suspect, never()).sendMessage(any(net.kyori.adventure.text.Component.class));
            verify(admin, atLeastOnce()).sendMessage(any(net.kyori.adventure.text.Component.class));

            // Group join from shared IP (e.g. PC cafe / school / proxy): 30 distinct players must not trigger IP ban
            var sec = new SecurityManager(20, 30, 15, 10, 5, 1000, 25, 100, 60, 3, 3, 15);
            String sharedIp = "203.0.113.10";
            for (int i = 0; i < 30; i++) {
                assertFalse(sec.recordAndCheckConnection(sharedIp, UUID.randomUUID()),
                        "Distinct player #" + i + " in group join should be allowed");
            }
            assertFalse(sec.isBlocked(sharedIp), "Group join must not hard-ban shared IP");

            // Moderate ping burst above window limit should throttle pings without hard-banning login IP
            for (int i = 0; i < 20; i++) {
                sec.recordAndCheckPing(sharedIp);
            }
            assertFalse(sec.isBlocked(sharedIp), "Moderate ping burst must not hard-ban IP");
        }
    }

    @Test
    void bedrockExemptAndLagGuardAndPartialBlockSupportWorkProperly() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(any())).thenReturn(true);
            when(env.modules.getPenalty(any())).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Block air = mock(Block.class);
            when(air.getType()).thenReturn(Material.AIR);
            when(air.isLiquid()).thenReturn(false);
            Block chest = mock(Block.class);
            when(chest.getType()).thenReturn(Material.CHEST);
            when(chest.isLiquid()).thenReturn(false);
            Block enderChest = mock(Block.class);
            when(enderChest.getType()).thenReturn(Material.ENDER_CHEST);
            when(enderChest.isLiquid()).thenReturn(false);

            // 1. Bedrock (Geyser/Floodgate) exemption by UUID v0 and '.' prefix
            UUID bedrockUuid = new UUID(0L, 123456L); // version() == 0
            assertEquals(0, bedrockUuid.version());
            Player bedrockByUuid = env.player(bedrockUuid);
            when(bedrockByUuid.getName()).thenReturn("SteveBE");
            when(bedrockByUuid.getGameMode()).thenReturn(GameMode.SURVIVAL);
            assertTrue(com.l7defense.anticheat.ServerHealthGuard.isBedrockPlayer(bedrockByUuid));

            Player bedrockByName = env.player(UUID.randomUUID());
            when(bedrockByName.getName()).thenReturn(".AlexBE");
            when(bedrockByName.getGameMode()).thenReturn(GameMode.SURVIVAL);
            assertTrue(com.l7defense.anticheat.ServerHealthGuard.isBedrockPlayer(bedrockByName));

            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(air);
            AtomicLong now = new AtomicLong(100_000L);
            double[] tps = { 20.0 };
            var guard = new com.l7defense.anticheat.ServerHealthGuard(now::get, () -> tps[0]);
            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults(), now::get);
            tracker.setHealthGuard(guard);
            var moveListener = new MovementAntiCheatListener(env.security, tracker, now::get);

            // Bedrock player hovering in air must not be flagged
            for (int i = 0; i < 15; i++) {
                now.addAndGet(50L);
                moveListener.onMove(new PlayerMoveEvent(bedrockByUuid,
                        new Location(world, 0, 80 + i * 0.2, 0),
                        new Location(world, 0, 80.2 + i * 0.2, 0)));
            }
            assertEquals(0, tracker.getViolationLevel(bedrockUuid, DefenseModule.ANTI_FLY));

            // 2. Low TPS & tick spike guard suppresses false positives
            Player javaPlayer = env.player(UUID.randomUUID());
            when(javaPlayer.getName()).thenReturn("JavaPlayer");
            when(javaPlayer.getGameMode()).thenReturn(GameMode.SURVIVAL);
            tps[0] = 15.0; // Below 17.5 threshold
            assertTrue(guard.isServerLagging(17.5));
            for (int i = 0; i < 15; i++) {
                now.addAndGet(50L);
                moveListener.onMove(new PlayerMoveEvent(javaPlayer,
                        new Location(world, 0, 80 + i * 0.2, 0),
                        new Location(world, 0, 80.2 + i * 0.2, 0)));
            }
            assertEquals(0, tracker.getViolationLevel(javaPlayer.getUniqueId(), DefenseModule.ANTI_FLY));

            tps[0] = 20.0;
            guard.recordLagSpike(3000L);
            assertTrue(guard.isServerLagging(17.5));
            now.addAndGet(3100L);
            assertFalse(guard.isServerLagging(17.5));

            // 3. Standing/walking across CHEST and ENDER_CHEST must not trigger Fly
            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int x = inv.getArgument(0);
                int y = inv.getArgument(1);
                if (y == 64) return (x % 2 == 0) ? chest : enderChest;
                return air;
            });
            for (int i = 0; i < 30; i++) {
                now.addAndGet(50L);
                moveListener.onMove(new PlayerMoveEvent(javaPlayer,
                        new Location(world, i * 0.2, 64.875, 0),
                        new Location(world, (i + 1) * 0.2, 64.875, 0)));
            }
            assertEquals(0, tracker.getViolationLevel(javaPlayer.getUniqueId(), DefenseModule.ANTI_FLY));

            // 4. NameEntropyChecker accepts legitimate names
            assertFalse(com.l7defense.util.NameEntropyChecker.isRandomBotName("BlueSky99"));
            assertFalse(com.l7defense.util.NameEntropyChecker.isRandomBotName("KimMinSu05"));
            assertFalse(com.l7defense.util.NameEntropyChecker.isRandomBotName("Nightshade"));

            moveListener.close();
            tracker.close();
            guard.close();
        }
    }

    @Test
    void badPacketsAndSlimeGraceAndNoSlowWorkProperly() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(any())).thenReturn(true);
            when(env.modules.getPenalty(any())).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Block air = mock(Block.class);
            when(air.getType()).thenReturn(Material.AIR);
            when(air.isLiquid()).thenReturn(false);
            Block stone = mock(Block.class);
            when(stone.getType()).thenReturn(Material.STONE);
            when(stone.isLiquid()).thenReturn(false);
            Block slime = mock(Block.class);
            when(slime.getType()).thenReturn(Material.SLIME_BLOCK);
            when(slime.isLiquid()).thenReturn(false);

            AtomicLong now = new AtomicLong(200_000L);
            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults(), now::get);
            var moveListener = new MovementAntiCheatListener(env.security, tracker, now::get);

            // 1. BadPackets: NaN coordinate & |pitch| > 90° must be blocked and logged under EXPLOIT_CRASHER
            Player badPlayer = env.player(UUID.randomUUID());
            when(badPlayer.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(badPlayer.getName()).thenReturn("BadPacketUser");
            Player admin = env.player(UUID.randomUUID());
            when(admin.isOp()).thenReturn(true);

            Location safeFrom = new Location(world, 0, 64, 0, 0f, 0f);
            PlayerMoveEvent nanMove = new PlayerMoveEvent(badPlayer, safeFrom, new Location(world, Double.NaN, 64, 0, 0f, 0f));
            moveListener.onMove(nanMove);
            assertEquals(0.0, nanMove.getTo().getX(), 0.001);

            now.addAndGet(6000L);
            PlayerMoveEvent pitchMove = new PlayerMoveEvent(badPlayer, safeFrom, new Location(world, 0.2, 64, 0, 0f, 120.0f));
            moveListener.onMove(pitchMove);
            assertEquals(0.0f, pitchMove.getTo().getPitch(), 0.001f);
            verify(admin, atLeast(2)).sendMessage(any(net.kyori.adventure.text.Component.class));

            // 2. Slime block bounce must grant grace and not trigger Fly/Step
            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int x = inv.getArgument(0);
                int y = inv.getArgument(1);
                if (x == 0 && y == 63) return slime;
                return air;
            });
            Player bouncer = env.player(UUID.randomUUID());
            when(bouncer.getGameMode()).thenReturn(GameMode.SURVIVAL);
            moveListener.onMove(new PlayerMoveEvent(bouncer, new Location(world, 0, 65, 0), new Location(world, 0, 64, 0)));
            for (int i = 0; i < 12; i++) {
                now.addAndGet(50L);
                moveListener.onMove(new PlayerMoveEvent(bouncer,
                        new Location(world, 0, 64 + i * 0.8, 0),
                        new Location(world, 0, 64 + (i + 1) * 0.8, 0)));
            }
            assertEquals(0, tracker.getViolationLevel(bouncer.getUniqueId(), DefenseModule.ANTI_FLY));
            assertEquals(0, tracker.getViolationLevel(bouncer.getUniqueId(), DefenseModule.ANTI_STEP));

            // 3. NoSlow: sprinting > 0.45/tick while hand raised >= 450ms for 6 ticks flags ANTI_SPEED
            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int y = inv.getArgument(1);
                return y <= 63 ? stone : air;
            });
            Player noSlowUser = env.player(UUID.randomUUID());
            when(noSlowUser.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(noSlowUser.getWalkSpeed()).thenReturn(0.2f);
            when(noSlowUser.isHandRaised()).thenReturn(true);
            moveListener.onMove(new PlayerMoveEvent(noSlowUser, new Location(world, 0, 64, 0), new Location(world, 0.2, 64, 0)));
            now.addAndGet(500L);
            // Refresh lastMoveTimeMs after 500ms idle so lagFactor doesn't mask the first fast tick
            moveListener.onMove(new PlayerMoveEvent(noSlowUser, new Location(world, 0.2, 64, 0), new Location(world, 0.3, 64, 0)));
            for (int i = 1; i <= 6; i++) {
                now.addAndGet(50L);
                moveListener.onMove(new PlayerMoveEvent(noSlowUser,
                        new Location(world, i * 0.45, 64, 0),
                        new Location(world, (i + 1) * 0.45, 64, 0)));
            }
            assertTrue(tracker.getViolationLevel(noSlowUser.getUniqueId(), DefenseModule.ANTI_SPEED) >= 1);

            moveListener.close();
            tracker.close();
        }
    }

    @Test
    void exploitCrasherBlocksOffhandCommandsUtf8BooksAndSignBidi() throws Exception {
        try (var env = new TestServer();
             var exploit = new com.l7defense.listener.ExploitCrasherListener(env.security)) {
            when(env.modules.isEnabled(DefenseModule.EXPLOIT_CRASHER)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.EXPLOIT_CRASHER)).thenReturn(PenaltyAction.NOTIFY);

            Player player = env.player(UUID.randomUUID());
            when(player.hasPermission("l7defense.admin")).thenReturn(false);
            when(player.hasPermission("l7defense.bypass.anticheat")).thenReturn(false);

            // 1. OffHand swap spam (> 20/s cancelled)
            boolean cancelledSwap = false;
            for (int i = 0; i < 25; i++) {
                var swap = new org.bukkit.event.player.PlayerSwapHandItemsEvent(player, null, null);
                exploit.onSwapHandItems(swap);
                if (swap.isCancelled()) cancelledSwap = true;
            }
            assertTrue(cancelledSwap, "OffHand swap spam above 20/s must be cancelled");

            // 2. WorldEdit //calc & Log4Shell JNDI commands cancelled
            var calcCmd = new org.bukkit.event.player.PlayerCommandPreprocessEvent(player, "//calc 1+1", java.util.Set.of());
            exploit.onCommandPreprocess(calcCmd);
            assertTrue(calcCmd.isCancelled());

            var jndiCmd = new org.bukkit.event.player.PlayerCommandPreprocessEvent(player, "/msg a ${jndi:ldap://evil/x}", java.util.Set.of());
            exploit.onCommandPreprocess(jndiCmd);
            assertTrue(jndiCmd.isCancelled());

            // 3. UTF-8 multibyte Book Ban (> 2048 bytes per page even if < 2048 chars)
            var bookMeta = mock(org.bukkit.inventory.meta.BookMeta.class);
            when(bookMeta.hasPages()).thenReturn(true);
            when(bookMeta.getPageCount()).thenReturn(1);
            when(bookMeta.getPages()).thenReturn(List.of("가".repeat(800))); // 800 chars, 2400 UTF-8 bytes
            var bookEvent = mock(org.bukkit.event.player.PlayerEditBookEvent.class);
            when(bookEvent.getPlayer()).thenReturn(player);
            when(bookEvent.getNewBookMeta()).thenReturn(bookMeta);
            exploit.onBookEdit(bookEvent);
            verify(bookEvent).setCancelled(true);

            // 4. Sign RTL/Bidi control char blocked
            var signEvent = mock(org.bukkit.event.block.SignChangeEvent.class);
            when(signEvent.getPlayer()).thenReturn(player);
            when(signEvent.getLines()).thenReturn(new String[]{"hello \u202E world", "", "", ""});
            exploit.onSignChange(signEvent);
            verify(signEvent).setCancelled(true);
        }
    }

    @Test
    void whitelistedIpCannotBeBlockedLocallyOrRemotely() throws Exception {
        try (var env = new TestServer()) {
            env.security.setWhitelistedIps(Set.of("127.0.0.1"));
            env.security.blockIp("127.0.0.1", "unit test local block");
            env.security.receiveRemoteBlock("127.0.0.1");
            assertFalse(env.security.isBlocked("127.0.0.1"));
            assertEquals(0, env.security.getBlockedCount());

            env.security.blockIp("198.51.100.5", "unit test non-whitelisted block");
            assertTrue(env.security.isBlocked("198.51.100.5"));
            assertEquals(1, env.security.getBlockedCount());
        }
    }

    @Test
    void partialBlockResetsFallDistanceAndEdgeAirIsNotSavedAsSafePosition() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_NOFALL)).thenReturn(true);
            when(env.modules.isEnabled(DefenseModule.ANTI_FLY)).thenReturn(true);
            when(env.modules.getPenalty(any())).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
            when(world.getMinHeight()).thenReturn(-64);
            when(world.getMaxHeight()).thenReturn(320);

            Block air = mock(Block.class);
            when(air.getType()).thenReturn(Material.AIR);
            when(air.isLiquid()).thenReturn(false);
            Block stone = mock(Block.class);
            when(stone.getType()).thenReturn(Material.STONE);
            when(stone.isLiquid()).thenReturn(false);
            Block slab = mock(Block.class);
            when(slab.getType()).thenReturn(Material.OAK_SLAB);
            when(slab.isLiquid()).thenReturn(false);

            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int x = inv.getArgument(0);
                int y = inv.getArgument(1);
                int z = inv.getArgument(2);
                if (x == 0 && y == 70 && z == 0) return slab;
                if (x == 1 && y == 66 && z == 0) return slab;
                if (x == 0 && y == 63 && z == 0) return stone;
                return air;
            });

            AtomicLong now = new AtomicLong(300_000L);
            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults(), now::get);
            var moveListener = new MovementAntiCheatListener(env.security, tracker, now::get);

            // 1. Two 3.5-block falls separated by landing on an OAK_SLAB at feet must NOT accumulate into NoFall
            Player dropper = env.player(UUID.randomUUID());
            when(dropper.getGameMode()).thenReturn(GameMode.SURVIVAL);
            moveListener.onMove(new PlayerMoveEvent(dropper, new Location(world, 0, 74, 0), new Location(world, 0, 72, 0)));
            now.addAndGet(50L);
            moveListener.onMove(new PlayerMoveEvent(dropper, new Location(world, 0, 72, 0), new Location(world, 0, 70.5, 0)));
            now.addAndGet(50L);
            moveListener.onMove(new PlayerMoveEvent(dropper, new Location(world, 0, 70.5, 0), new Location(world, 1, 69.5, 0)));
            now.addAndGet(50L);
            moveListener.onMove(new PlayerMoveEvent(dropper, new Location(world, 1, 69.5, 0), new Location(world, 1, 66.5, 0)));
            assertEquals(0, tracker.getViolationLevel(dropper.getUniqueId(), DefenseModule.ANTI_NOFALL));

            // 2. Stepping onto air adjacent to a cliff (hasSolidSupport=true, directlyOnGround=false) must NOT overwrite lastSafePosition
            Player cliffWalker = env.player(UUID.randomUUID());
            when(cliffWalker.getGameMode()).thenReturn(GameMode.SURVIVAL);
            moveListener.onMove(new PlayerMoveEvent(cliffWalker, new Location(world, 0, 64, 0), new Location(world, 0, 64, 0)));
            now.addAndGet(50L);
            moveListener.onMove(new PlayerMoveEvent(cliffWalker, new Location(world, 0, 64, 0), new Location(world, 1.2, 64, 0)));
            double lastSetbackX = Double.NaN;
            for (int i = 0; i < 30; i++) {
                now.addAndGet(50L);
                PlayerMoveEvent hover = new PlayerMoveEvent(cliffWalker,
                        new Location(world, 2.5 + i * 0.05, 64, 0),
                        new Location(world, 2.55 + i * 0.05, 64, 0));
                moveListener.onMove(hover);
                if (hover.getTo().getX() < 2.0) {
                    lastSetbackX = hover.getTo().getX();
                    break;
                }
            }
            assertTrue(Double.isFinite(lastSetbackX), "Anti-Fly setback should have triggered");
            assertTrue(lastSetbackX < 0.5, "Setback must restore solid ground (x=0), not cliff-edge air (x=1.2), got " + lastSetbackX);

            moveListener.close();
            tracker.close();
        }
    }

    @Test
    void violationLogManagerHandlesCorruptNonUtf8Bytes(@TempDir Path tempDir) throws Exception {
        Path logsDir = tempDir.resolve("logs");
        Files.createDirectories(logsDir);
        Path logFile = logsDir.resolve("violations.jsonl");
        byte[] corrupt = new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0x80, '\n'};
        byte[] valid = "{\"timestamp\":\"2026-01-01 00:00:00\",\"player\":\"Steve\",\"uuid\":\"u1\",\"ip\":\"192.0.2.1\",\"module\":\"anti_fly\",\"penalty\":\"NOTIFY\",\"reason\":\"ok\"}\n"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] combined = new byte[corrupt.length + valid.length];
        System.arraycopy(corrupt, 0, combined, 0, corrupt.length);
        System.arraycopy(valid, 0, combined, corrupt.length, valid.length);
        Files.write(logFile, combined);

        assertDoesNotThrow(() -> {
            try (var logManager = new ViolationLogManager(Logger.getAnonymousLogger(), tempDir, true, 1024L * 1024L)) {
                assertNotNull(logManager.getRecentLogs(null, 10));
            }
        });
    }

    @Test
    void captchaStatesNullSafeAndNameEntropyIgnoresUnderscores() {
        try (var states = new com.l7defense.manager.CaptchaStates()) {
            UUID id = UUID.randomUUID();
            assertDoesNotThrow(() -> {
                states.flag(null, DefenseModule.GUI_CAPTCHA);
                states.flag(id, null);
                states.join(null);
                states.start(null, DefenseModule.GUI_CAPTCHA);
                states.start(id, null);
                assertNull(states.get(null));
                assertFalse(states.needs(null, DefenseModule.GUI_CAPTCHA));
                assertFalse(states.needs(id, null));
                assertFalse(states.pass(null, DefenseModule.GUI_CAPTCHA));
                assertFalse(states.pass(id, null));
                states.discardPending(null);
                states.quit(null);
            });
        }
        assertFalse(com.l7defense.util.NameEntropyChecker.isRandomBotName("1_2_3_Steve"));
    }
}
