package com.l7defense.anticheat;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.l7defense.manager.SecurityManager;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 안티치트 위반 점수(Violation Level, VL) 누적 및 처벌 연동 매니저.
 * <p>
 * 단발성 지연/오탐으로 인한 즉시 킥을 방지하기 위해 모듈별 VL을 누적하고,
 * 설정된 임계치에 도달했을 때 기존 SecurityManager의 모듈 처벌(NOTIFY/KICK/BAN)을 발동합니다.
 */
public final class ViolationTracker implements Listener, AutoCloseable {

    private final SecurityManager securityManager;
    private final AntiCheatConfig config;

    // UUID -> (DefenseModule -> AtomicInteger VL), 일정 시간 위반이 없으면 자동 소멸(감쇠)
    private final Cache<UUID, Map<DefenseModule, AtomicInteger>> violations;
    // (UUID + Module)별 처벌 알림 쿨다운
    private final Cache<String, Long> penaltyCooldowns;

    public ViolationTracker(SecurityManager securityManager, AntiCheatConfig config) {
        this.securityManager = securityManager;
        this.config = config != null ? config : AntiCheatConfig.defaults();
        this.violations = Caffeine.newBuilder()
                .expireAfterAccess(this.config.getVlDecaySeconds(), TimeUnit.SECONDS)
                .maximumSize(10_000)
                .build();
        this.penaltyCooldowns = Caffeine.newBuilder()
                .expireAfterWrite(Math.max(10L, this.config.getPenaltyCooldownMs() / 1000L + 5L), TimeUnit.SECONDS)
                .maximumSize(20_000)
                .build();
    }

    /**
     * 위반 점수를 누적하고 임계치 도달 시 SecurityManager에 처벌을 위임합니다.
     *
     * @return 임계치에 도달하여 처벌/알림이 발동되었으면 true
     */
    public boolean recordViolation(Player player, DefenseModule module, int amount, String detail) {
        if (player == null || module == null || amount <= 0) return false;
        if (securityManager.getModuleManager() == null || !securityManager.getModuleManager().isEnabled(module)) {
            return false;
        }

        UUID uuid = player.getUniqueId();
        Map<DefenseModule, AtomicInteger> playerMap = violations.get(uuid, k -> new ConcurrentHashMap<>());
        int currentVl = playerMap.computeIfAbsent(module, k -> new AtomicInteger(0)).addAndGet(amount);
        int threshold = config.getVlThreshold(module);

        if (currentVl < threshold) {
            return false;
        }

        long now = System.currentTimeMillis();
        String cooldownKey = uuid + ":" + module.getId();
        Long until = penaltyCooldowns.getIfPresent(cooldownKey);
        if (until != null && now < until) {
            return false;
        }

        penaltyCooldowns.put(cooldownKey, now + config.getPenaltyCooldownMs());
        String fullReason = detail + " (VL: " + currentVl + "/" + threshold + ")";
        securityManager.handleViolation(player, module, fullReason);

        PenaltyAction penalty = securityManager.getModuleManager().getPenalty(module);
        if (penalty == PenaltyAction.KICK || penalty == PenaltyAction.BAN) {
            playerMap.remove(module);
        }
        return true;
    }

    public int getViolationLevel(UUID playerId, DefenseModule module) {
        if (playerId == null || module == null) return 0;
        Map<DefenseModule, AtomicInteger> playerMap = violations.getIfPresent(playerId);
        if (playerMap == null) return 0;
        AtomicInteger vl = playerMap.get(module);
        return vl != null ? vl.get() : 0;
    }

    public Map<DefenseModule, Integer> getAllViolations(UUID playerId) {
        if (playerId == null) return Collections.emptyMap();
        Map<DefenseModule, AtomicInteger> playerMap = violations.getIfPresent(playerId);
        if (playerMap == null || playerMap.isEmpty()) return Collections.emptyMap();
        Map<DefenseModule, Integer> snapshot = new EnumMap<>(DefenseModule.class);
        for (Map.Entry<DefenseModule, AtomicInteger> e : playerMap.entrySet()) {
            int val = e.getValue().get();
            if (val > 0) snapshot.put(e.getKey(), val);
        }
        return snapshot;
    }

    public void resetViolations(UUID playerId) {
        if (playerId == null) return;
        violations.invalidate(playerId);
    }

    public AntiCheatConfig getConfig() {
        return config;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            violations.invalidate(event.getPlayer().getUniqueId());
        }
    }

    @Override
    public void close() {
        violations.invalidateAll();
        penaltyCooldowns.invalidateAll();
    }
}
