package com.l7defense.anticheat;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.l7defense.manager.SecurityManager;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * 안티치트 위반 점수(Violation Level, VL) 누적 및 처벌 연동 매니저.
 * <p>
 * - (UUID, DefenseModule)별 독립적인 시간 감쇠(lazy decay)를 적용하여,
 *   관리자 조회(`/l7def vl`)나 다른 모듈의 위반이 감쇠 타이머를 갱신하지 않도록 보장합니다.
 * - 재접속을 이용한 VL 초기화 우회를 막기 위해 퇴장 시 즉시 삭제하지 않고 TTL 캐시로 관리합니다.
 */
public final class ViolationTracker implements Listener, AutoCloseable {

    private record VlEntry(int count, long lastUpdatedMs) {}
    private record CooldownKey(UUID playerId, DefenseModule module) {}

    private final SecurityManager securityManager;
    private final AntiCheatConfig config;
    private final LongSupplier clock;
    private final long decayMs;
    private volatile ServerHealthGuard healthGuard;

    // UUID -> (DefenseModule -> VlEntry), 메모리 상한 및 자동 만료 보장
    private final Cache<UUID, Map<DefenseModule, VlEntry>> violations;
    private final Cache<CooldownKey, Long> penaltyCooldowns;

    public ViolationTracker(SecurityManager securityManager, AntiCheatConfig config) {
        this(securityManager, config, System::currentTimeMillis);
    }

    public ViolationTracker(SecurityManager securityManager, AntiCheatConfig config, LongSupplier clock) {
        this.securityManager = securityManager;
        this.config = config != null ? config : AntiCheatConfig.defaults();
        this.clock = clock != null ? clock : System::currentTimeMillis;
        this.decayMs = this.config.getVlDecaySeconds() * 1000L;

        this.violations = Caffeine.newBuilder()
                .expireAfterWrite(Math.max(120L, this.config.getVlDecaySeconds() * 2L), TimeUnit.SECONDS)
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
        long now = clock.getAsLong();
        Map<DefenseModule, VlEntry> playerMap = violations.get(uuid, k -> new ConcurrentHashMap<>());
        VlEntry updated = playerMap.compute(module, (m, prev) -> {
            if (prev == null || (now - prev.lastUpdatedMs) >= decayMs) {
                return new VlEntry(amount, now);
            }
            return new VlEntry(prev.count + amount, now);
        });

        int currentVl = updated.count;
        int threshold = config.getVlThreshold(module);
        if (currentVl < threshold) {
            return false;
        }

        CooldownKey cdKey = new CooldownKey(uuid, module);
        AtomicBoolean acquired = new AtomicBoolean(false);
        penaltyCooldowns.asMap().compute(cdKey, (k, until) -> {
            if (until != null && now < until) {
                return until;
            }
            acquired.set(true);
            return now + config.getPenaltyCooldownMs();
        });
        if (!acquired.get()) {
            return false;
        }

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
        Map<DefenseModule, VlEntry> playerMap = violations.getIfPresent(playerId);
        if (playerMap == null) return 0;
        VlEntry entry = playerMap.get(module);
        if (entry == null) return 0;
        if ((clock.getAsLong() - entry.lastUpdatedMs) >= decayMs) {
            playerMap.remove(module, entry);
            return 0;
        }
        return entry.count;
    }

    public Map<DefenseModule, Integer> getAllViolations(UUID playerId) {
        if (playerId == null) return Collections.emptyMap();
        Map<DefenseModule, VlEntry> playerMap = violations.getIfPresent(playerId);
        if (playerMap == null || playerMap.isEmpty()) return Collections.emptyMap();
        long now = clock.getAsLong();
        Map<DefenseModule, Integer> snapshot = new EnumMap<>(DefenseModule.class);
        for (Map.Entry<DefenseModule, VlEntry> e : playerMap.entrySet()) {
            VlEntry val = e.getValue();
            if (val == null || (now - val.lastUpdatedMs) >= decayMs) {
                playerMap.remove(e.getKey(), val);
            } else if (val.count > 0) {
                snapshot.put(e.getKey(), val.count);
            }
        }
        return snapshot;
    }

    public void resetViolations(UUID playerId) {
        if (playerId == null) return;
        violations.invalidate(playerId);
        penaltyCooldowns.asMap().keySet().removeIf(k -> playerId.equals(k.playerId));
    }

    public AntiCheatConfig getConfig() {
        return config;
    }

    public void setHealthGuard(ServerHealthGuard healthGuard) {
        this.healthGuard = healthGuard;
    }

    public ServerHealthGuard getHealthGuard() {
        return healthGuard;
    }

    public boolean isServerLagging() {
        ServerHealthGuard guard = this.healthGuard;
        return guard != null && guard.isServerLagging(config.getMinTps());
    }

    @Override
    public void close() {
        violations.invalidateAll();
        penaltyCooldowns.invalidateAll();
    }
}
