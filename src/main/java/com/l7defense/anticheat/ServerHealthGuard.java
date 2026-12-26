package com.l7defense.anticheat;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.UUID;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;

/**
 * 서버 랙(TPS 저하 / 메인 스레드 틱 스파이크) 적응형 보호 및 Bedrock(Geyser/Floodgate) 플레이어 판별 유틸리티.
 * <p>
 * - GrimAC 표준: Geyser/Floodgate 베드락 유저는 이동/전투 물리 차이로 인한 오탐 방지를 위해 면제합니다.
 * - Ghost Anticheat / NoCheatPlus 표준: 서버 TPS 저하 또는 순간 틱 스파이크 직후에는 시간/속도 민감 체크를 일시 유예합니다.
 */
public final class ServerHealthGuard implements AutoCloseable {

    private static final long TICK_SPIKE_THRESHOLD_MS = 120L;
    private static final long TICK_SPIKE_GRACE_MS = 3000L;

    private final LongSupplier clock;
    private final DoubleSupplier tpsSupplier;

    private volatile long lastTickTimeMs;
    private volatile long lagSpikeUntilMs;
    private BukkitTask monitorTask;

    public ServerHealthGuard() {
        this(System::currentTimeMillis, ServerHealthGuard::readServerTps);
    }

    public ServerHealthGuard(LongSupplier clock, DoubleSupplier tpsSupplier) {
        this.clock = clock != null ? clock : System::currentTimeMillis;
        this.tpsSupplier = tpsSupplier != null ? tpsSupplier : ServerHealthGuard::readServerTps;
    }

    /** 메인 스레드에서 1틱마다 실행되는 틱 스파이크 모니터를 시작합니다. */
    public void start(Plugin plugin) {
        stop();
        if (plugin == null || Bukkit.getServer() == null) return;
        try {
            this.lastTickTimeMs = clock.getAsLong();
            this.monitorTask = Bukkit.getScheduler().runTaskTimer(plugin, this::onTick, 1L, 1L);
        } catch (Throwable ignored) {
            // Mock/비표준 테스트 환경 무시
        }
    }

    void onTick() {
        long now = clock.getAsLong();
        long prev = lastTickTimeMs;
        lastTickTimeMs = now;
        if (prev > 0L && (now - prev) > TICK_SPIKE_THRESHOLD_MS) {
            lagSpikeUntilMs = Math.max(lagSpikeUntilMs, now + TICK_SPIKE_GRACE_MS);
        }
    }

    /** 수동으로 틱 스파이크 유예 상태를 기록합니다 (테스트 및 외부 연동용). */
    public void recordLagSpike(long durationMs) {
        long now = clock.getAsLong();
        lagSpikeUntilMs = Math.max(lagSpikeUntilMs, now + Math.max(0L, durationMs));
    }

    /** 현재 서버 TPS가 기준치 미만이거나 최근 3초 내 틱 스파이크가 있었으면 true를 반환합니다. */
    public boolean isServerLagging(double minTps) {
        long now = clock.getAsLong();
        if (now < lagSpikeUntilMs) {
            return true;
        }
        try {
            double tps = tpsSupplier.getAsDouble();
            return Double.isFinite(tps) && tps > 0.0 && tps < minTps;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 현재 Paper 서버의 최근 1분 TPS를 안전하게 반환합니다 (조회 불가 시 20.0). */
    public static double getCurrentTps() {
        return readServerTps();
    }

    private static double readServerTps() {
        try {
            if (Bukkit.getServer() == null) return 20.0;
            double[] tps = Bukkit.getTPS();
            if (tps == null || tps.length == 0) return 20.0;
            return tps[0];
        } catch (Throwable ignored) {
            return 20.0;
        }
    }

    /**
     * Geyser / Floodgate 경유 Bedrock 에디션 플레이어 여부를 판별합니다.
     * Floodgate UUID(version 0) 또는 기본 접두사('.', '*')를 확인합니다.
     */
    public static boolean isBedrockPlayer(Player player) {
        if (player == null) return false;
        try {
            UUID id = player.getUniqueId();
            if (id != null && id.version() == 0) {
                return true;
            }
            String name = player.getName();
            if (name != null && (name.startsWith(".") || name.startsWith("*"))) {
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    public void stop() {
        if (monitorTask != null) {
            try {
                if (!monitorTask.isCancelled()) {
                    monitorTask.cancel();
                }
            } catch (Throwable ignored) {}
            monitorTask = null;
        }
    }

    @Override
    public void close() {
        stop();
        lagSpikeUntilMs = 0L;
        lastTickTimeMs = 0L;
    }
}
