package com.l7defense.listener;

import com.l7defense.manager.SecurityManager;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;

/**
 * 클라이언트 핑거프린팅 (Client Brand Payload Validation).
 * 1.20.2+ Configuration 페이즈 호환성을 유지하면서 비정상 크기 또는 Null 바이트 포함 악성 Brand 페이로드를 감지합니다.
 */
public final class BrandTimingListener implements PluginMessageListener, AutoCloseable {

    private final SecurityManager securityManager;
    private final boolean enabled;

    public BrandTimingListener(Plugin plugin, SecurityManager securityManager, boolean enabled) {
        this.securityManager = securityManager;
        this.enabled = enabled;
    }

    public void recordJoin(Player player) {
        // 1.20.2+에서는 타이밍 델타 기반 오탐을 제거하고 페이로드 유효성만 검사합니다.
    }

    public void recordQuit(Player player) {
        // 별도 플레이어 상태 캐시 없음 (메모리 점유 0)
    }

    @Override
    public void onPluginMessageReceived(@NotNull String channel, @NotNull Player player, @NotNull byte[] message) {
        boolean isBrandEnabled = securityManager.getModuleManager() != null
                ? securityManager.getModuleManager().isEnabled(com.l7defense.module.DefenseModule.BRAND) : enabled;
        if (!isBrandEnabled || !channel.equals("minecraft:brand")) return;
        if (player.hasPermission("l7defense.admin") || player.hasPermission("l7defense.bypass.anticheat")) return;

        if (message.length == 0 || message.length > 256) {
            securityManager.challengeHeuristic(player, com.l7defense.module.DefenseModule.BRAND,
                    "비정상적 Client Brand 페이로드 크기 (" + message.length + " bytes)");
            return;
        }
        for (byte b : message) {
            if (b == 0) {
                securityManager.challengeHeuristic(player, com.l7defense.module.DefenseModule.BRAND,
                        "비정상적 Client Brand 페이로드 (Null 바이트 포함)");
                return;
            }
        }
    }

    @Override
    public void close() {
        // 정리할 상태 없음
    }
}
