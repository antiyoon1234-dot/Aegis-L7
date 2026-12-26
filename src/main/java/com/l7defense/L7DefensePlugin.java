package com.l7defense;

import com.l7defense.anticheat.BlockAntiCheatListener;
import com.l7defense.anticheat.CombatAntiCheatListener;
import com.l7defense.anticheat.MovementAntiCheatListener;
import com.l7defense.anticheat.PlayerActionAntiCheatListener;
import com.l7defense.anticheat.ViolationTracker;
import com.l7defense.command.L7DefCommand;
import com.l7defense.listener.AntiXrayListener;
import com.l7defense.listener.BlockCrasherListener;
import com.l7defense.listener.BrandTimingListener;
import com.l7defense.listener.CaptchaListener;
import com.l7defense.listener.ChatAiListener;
import com.l7defense.listener.ClientModDetectorListener;
import com.l7defense.listener.ConnectionListener;
import com.l7defense.listener.EntityCaptchaListener;
import com.l7defense.listener.ExploitCrasherListener;
import com.l7defense.listener.MapCaptchaListener;
import com.l7defense.listener.MovementHeuristicsListener;
import com.l7defense.listener.OffensiveDefenseListener;
import com.l7defense.listener.PacketSpamListener;
import com.l7defense.listener.PingFloodListener;
import com.l7defense.listener.ResourcePackVerifier;
import com.l7defense.manager.AdminGuiManager;
import com.l7defense.manager.AlertManager;
import com.l7defense.manager.DiscordWebhookManager;
import com.l7defense.manager.PacketAntiXrayManager;
import com.l7defense.manager.PlayerSessions;
import com.l7defense.manager.SecurityManager;
import com.l7defense.manager.ViolationLogManager;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.ModuleConfigManager;
import com.l7defense.util.FirewallManager;
import com.l7defense.util.GeoIpManager;
import com.l7defense.util.RedisManager;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * L7 Defense Plugin — 올인원 L7 DDoS 방어 · 패킷 Anti-Xray · 종합 안티치트 플러그인.
 */
public final class L7DefensePlugin extends JavaPlugin {

    private SecurityManager securityManager;
    private final List<AutoCloseable> lifecycles = new ArrayList<>();
    private AlertManager alertManager;
    private FirewallManager firewallManager;
    private GeoIpManager geoIpManager;
    private RedisManager redisManager;
    private ModuleConfigManager moduleManager;
    private PacketAntiXrayManager packetAntiXrayManager;
    private ViolationTracker violationTracker;
    private DiscordWebhookManager discordWebhookManager;
    private ViolationLogManager violationLogManager;

    @Override
    public void onEnable() {
        long startTime = System.currentTimeMillis();
        Logger logger = getLogger();

        logger.info("═══════════════════════════════════════════");
        logger.info("  Aegis-L7 Defense Plugin v" + getDescription().getVersion());
        logger.info("  보안 · 패킷 Anti-Xray · 종합 안티치트 초기화 중...");
        logger.info("═══════════════════════════════════════════");

        saveDefaultConfig();
        initializeFromConfig(L7Config.load(getConfig()));

        long elapsed = System.currentTimeMillis() - startTime;
        logger.info("═══════════════════════════════════════════");
        logger.info("  Aegis-L7 활성화 완료! (" + elapsed + "ms)");
        logger.info("═══════════════════════════════════════════");
    }

    private void initializeFromConfig(L7Config cfg) {
        Logger logger = getLogger();

        this.moduleManager = new ModuleConfigManager(this);
        lifecycles.add(moduleManager);

        if (firewallManager == null) {
            firewallManager = new FirewallManager(this, logger, cfg.firewallEnabled(), cfg.firewallCommandBlock(), cfg.firewallCommandUnblock());
        } else {
            firewallManager.updateConfiguration(cfg.firewallEnabled(), cfg.firewallCommandBlock(), cfg.firewallCommandUnblock());
        }
        geoIpManager = new GeoIpManager(logger, true, true, cfg.blockForeignUnderAttack(), cfg.allowedCountries());

        securityManager = new SecurityManager(
                cfg.maxConnections(), cfg.connectionWindowSeconds(),
                cfg.maxPings(), cfg.pingWindowSeconds(),
                cfg.blockDurationMinutes(), cfg.maxCacheSize(),
                cfg.attackThreshold(), cfg.denialThreshold(), cfg.attackWindowSeconds(),
                cfg.botSuspiciousThreshold(), cfg.rejoinMinDelaySeconds(), cfg.rejoinMaxDelaySeconds()
        );
        securityManager.setModules(firewallManager, geoIpManager);
        securityManager.setModuleManager(moduleManager);
        securityManager.setWhitelistedIps(cfg.whitelistedIps());

        PluginManager pm = getServer().getPluginManager();
        PlayerSessions sessions = new PlayerSessions(this);
        securityManager.setSessions(sessions);
        registerLifecycleListener(pm, sessions);

        if (redisManager != null) redisManager.shutdown();
        redisManager = new RedisManager(this, logger, securityManager,
                cfg.redisEnabled(), cfg.redisHost(), cfg.redisPort(), cfg.redisPassword());
        securityManager.setRedisManager(redisManager);

        alertManager = new AlertManager(this, securityManager);
        securityManager.setAlertManager(alertManager);

        AdminGuiManager guiManager = new AdminGuiManager(securityManager);
        registerLifecycleListener(pm, guiManager);

        PluginCommand cmd = getCommand("l7def");
        if (cmd != null) {
            L7DefCommand handler = new L7DefCommand(securityManager, alertManager, guiManager, this);
            cmd.setExecutor(handler);
            cmd.setTabCompleter(handler);
        }

        // Pre-login & Ping listeners
        pm.registerEvents(new ConnectionListener(securityManager, logger,
                true, cfg.nameBypassAll(), cfg.whitelistedPlayers(), cfg.whitelistedIps(),
                true, cfg.pingOnlyUnderAttack(), cfg.rejoinVerificationEnabled(),
                cfg.hostnameValidationEnabled(), cfg.hostnameBlockNumericIp(), cfg.allowedDomains(),
                true, cfg.vpnOnlyUnderAttack()), this);
        pm.registerEvents(new PingFloodListener(securityManager, logger, cfg.whitelistedIps()), this);

        // Smart Captcha Suite
        CaptchaListener guiCaptcha = new CaptchaListener(this, securityManager);
        EntityCaptchaListener entityCaptcha = new EntityCaptchaListener(this, securityManager, true);
        MapCaptchaListener mapCaptcha = new MapCaptchaListener(this, securityManager);
        ResourcePackVerifier rpCaptcha = new ResourcePackVerifier(this, securityManager, true);
        registerLifecycleListener(pm, guiCaptcha);
        registerLifecycleListener(pm, entityCaptcha);
        registerLifecycleListener(pm, mapCaptcha);
        registerLifecycleListener(pm, rpCaptcha);

        securityManager.setGuiCaptchaTrigger(guiCaptcha::openCaptcha);
        securityManager.setEntityCaptchaTrigger(entityCaptcha::spawnCaptchaEntity);
        securityManager.setMapCaptchaTrigger(mapCaptcha::triggerMapCaptcha);
        securityManager.setRpCaptchaTrigger(rpCaptcha::startVerification);

        // Post-login L7, Bot, Exploit & Offensive Defense listeners
        boolean spamEn = moduleManager.isEnabled(DefenseModule.PACKET_SPAM);
        boolean brandEn = moduleManager.isEnabled(DefenseModule.BRAND);
        boolean moveEn = moduleManager.isEnabled(DefenseModule.MOVEMENT);

        registerLifecycleListener(pm, new PacketSpamListener(securityManager, spamEn, cfg.packetSpamMaxActionsPerSec()));
        registerLifecycleListener(pm, new MovementHeuristicsListener(securityManager, moveEn));
        registerLifecycleListener(pm, new ChatAiListener(securityManager));
        ExploitCrasherListener exploitListener = new ExploitCrasherListener(securityManager);
        registerLifecycleListener(pm, exploitListener);
        registerLifecycleListener(pm, new OffensiveDefenseListener(securityManager, this));
        registerLifecycleListener(pm, new BlockCrasherListener(securityManager));

        // Anti-Xray Suite
        PacketAntiXrayManager packetAntiXray = new PacketAntiXrayManager(
                this, securityManager, cfg.xrayPacketEnabled(), cfg.xrayPaperAutoEngine2(),
                cfg.xrayClientMasking(), cfg.xrayDecoyTraps(),
                cfg.xrayMaxDecoysPerPlayer(), cfg.xrayDecoyMinDistance(),
                cfg.xrayDecoyMaxDistance(), cfg.xrayDecoyLifetimeSeconds()
        );
        this.packetAntiXrayManager = packetAntiXray;
        lifecycles.add(packetAntiXray);

        AntiXrayListener antiXrayListener = new AntiXrayListener(
                securityManager, cfg.xrayMinTotalBlocks(), cfg.xrayMinRareOres(), cfg.xrayRareOreRatio()
        );
        antiXrayListener.setPacketAntiXrayManager(packetAntiXray);
        registerLifecycleListener(pm, antiXrayListener);

        // 16-Check Anti-Cheat Subsystem
        com.l7defense.anticheat.ServerHealthGuard healthGuard = new com.l7defense.anticheat.ServerHealthGuard();
        healthGuard.start(this);
        lifecycles.add(healthGuard);

        ViolationTracker tracker = new ViolationTracker(securityManager, cfg.antiCheat());
        tracker.setHealthGuard(healthGuard);
        this.violationTracker = tracker;
        lifecycles.add(tracker);

        MovementAntiCheatListener movementAntiCheat = new MovementAntiCheatListener(securityManager, tracker);
        movementAntiCheat.seedOnlinePlayers(getServer().getOnlinePlayers(), 2500L);
        registerLifecycleListener(pm, movementAntiCheat);
        registerLifecycleListener(pm, new CombatAntiCheatListener(securityManager, tracker));
        registerLifecycleListener(pm, new BlockAntiCheatListener(securityManager, tracker));
        registerLifecycleListener(pm, new PlayerActionAntiCheatListener(securityManager, tracker));

        // Runtime anti_xray toggle-off restoration hook
        moduleManager.setToggleListener((mod, isEnabled) -> {
            if (mod == DefenseModule.ANTI_XRAY && !isEnabled && this.packetAntiXrayManager != null) {
                this.packetAntiXrayManager.restoreAllBlocksAndDecoys();
            }
        });

        // Observability: Violation JSONL Log & Discord Webhook
        this.violationLogManager = new ViolationLogManager(
                logger, getDataFolder() != null ? getDataFolder().toPath() : null, cfg.violationLoggingEnabled()
        );
        lifecycles.add(violationLogManager);
        securityManager.setViolationLogManager(violationLogManager);

        this.discordWebhookManager = new DiscordWebhookManager(
                logger, cfg.discordWebhookEnabled(), cfg.discordWebhookUrl(),
                cfg.discordMinIntervalSeconds(), cfg.discordNotifyAntiCheat(),
                cfg.discordNotifyAttack(), cfg.discordServerName()
        );
        lifecycles.add(discordWebhookManager);
        securityManager.setDiscordWebhookManager(discordWebhookManager);

        // Plugin Messaging Channels
        BrandTimingListener brandListener = new BrandTimingListener(this, securityManager, brandEn);
        lifecycles.add(brandListener);
        ClientModDetectorListener wdlListener = new ClientModDetectorListener(securityManager);
        registerIncomingChannel("minecraft:brand", brandListener);
        registerIncomingChannel("minecraft:register", exploitListener);
        registerIncomingChannel("wdl:init", wdlListener);
        registerIncomingChannel("wdl:control", wdlListener);
        registerIncomingChannel("worlddownloader:init", wdlListener);

        final AlertManager currentAlerts = this.alertManager;
        pm.registerEvents(new Listener() {
            @EventHandler(priority = EventPriority.MONITOR)
            public void onJoin(PlayerJoinEvent e) { brandListener.recordJoin(e.getPlayer()); }
            @EventHandler
            public void onQuit(PlayerQuitEvent e) {
                brandListener.recordQuit(e.getPlayer());
                currentAlerts.removeMutedPlayer(e.getPlayer().getUniqueId());
            }
        }, this);

        // Schedulers
        alertManager.startAlertScheduler(Math.max(1, cfg.alertIntervalSeconds()) * 20L);
        SecurityManager currentSecurity = securityManager;
        long evalTicks = Math.max(1, cfg.attackEvalIntervalSeconds()) * 20L;
        getServer().getScheduler().runTaskTimerAsynchronously(this, currentSecurity::evaluateAttackStatus, evalTicks, evalTicks);

        logger.info("[모듈] 35개 방어 모듈 · 종합 안티치트(16종) · Discord("
                + (discordWebhookManager.isEnabled() ? "ON" : "OFF") + ") 준비 완료");
    }

    private <T extends Listener & AutoCloseable> void registerLifecycleListener(PluginManager pm, T listener) {
        lifecycles.add(listener);
        pm.registerEvents(listener, this);
    }

    private void registerIncomingChannel(String channel, org.bukkit.plugin.messaging.PluginMessageListener listener) {
        try {
            getServer().getMessenger().registerIncomingPluginChannel(this, channel, listener);
        } catch (Exception ignored) {}
    }

    public boolean reloadPlugin() {
        getLogger().info("[리로드] 설정 재적용 시작...");
        reloadConfig();
        final L7Config cfg;
        try {
            cfg = L7Config.load(getConfig());
        } catch (IllegalArgumentException ex) {
            getLogger().warning("[리로드] 기존 방어 설정 유지: " + ex.getMessage());
            return false;
        }
        SecurityManager.RuntimeSnapshot snapshot = (securityManager != null) ? securityManager.exportSnapshot() : null;
        stopRuntime();
        getServer().getScheduler().cancelTasks(this);
        HandlerList.unregisterAll(this);
        getServer().getMessenger().unregisterIncomingPluginChannel(this);
        initializeFromConfig(cfg);
        if (snapshot != null && securityManager != null) {
            securityManager.importSnapshot(snapshot);
        }
        getLogger().info("[리로드] 설정 재적용 완료");
        return true;
    }

    @Override
    public void onDisable() {
        stopRuntime();
        getServer().getScheduler().cancelTasks(this);
        getServer().getMessenger().unregisterIncomingPluginChannel(this);
        if (firewallManager != null) firewallManager.close();
        getLogger().info("비활성화 완료");
    }

    private void stopRuntime() {
        if (alertManager != null) alertManager.close();
        if (securityManager != null) securityManager.shutdown();
        if (redisManager != null) redisManager.shutdown();
        if (geoIpManager != null) geoIpManager.close();
        for (int i = lifecycles.size() - 1; i >= 0; i--) {
            try { lifecycles.get(i).close(); }
            catch (Exception ex) { getLogger().log(Level.WARNING, "[L7] 리소스 정리 실패", ex); }
        }
        lifecycles.clear();
    }

    public SecurityManager getSecurityManager() { return securityManager; }
    public AlertManager getAlertManager() { return alertManager; }
    public PacketAntiXrayManager getPacketAntiXrayManager() { return packetAntiXrayManager; }
    public ViolationTracker getViolationTracker() { return violationTracker; }
    public DiscordWebhookManager getDiscordWebhookManager() { return discordWebhookManager; }
    public ViolationLogManager getViolationLogManager() { return violationLogManager; }
}
