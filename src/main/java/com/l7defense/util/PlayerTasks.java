package com.l7defense.util;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 스레드 안전 및 GC 안전(WeakReference) 플레이어 타이머 관리자.
 * 재접속/재발급/종료 시 이전 세션의 타이머를 취소하고,
 * Bukkit 스케줄러 클로저에 Player 강참조(CraftPlayer)가 남지 않도록 UUID/WeakReference를 사용합니다.
 */
public final class PlayerTasks implements AutoCloseable {
    private final Plugin plugin;
    private final Map<UUID, Map<String, BukkitTask>> tasks = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public PlayerTasks(Plugin plugin) { this.plugin = plugin; }

    public synchronized void later(Player player, String kind, long delay, Runnable action) {
        if (player == null || action == null || closed) return;
        schedule(player.getUniqueId(), new WeakReference<>(player), kind, delay, p -> action.run());
    }

    public synchronized void later(UUID playerId, String kind, long delay, Consumer<Player> action) {
        if (playerId == null || action == null || closed) return;
        Player current = Bukkit.getServer() != null ? Bukkit.getPlayer(playerId) : null;
        schedule(playerId, new WeakReference<>(current), kind, delay, action);
    }

    private void schedule(UUID id, WeakReference<Player> playerRef, String kind, long delay, Consumer<Player> action) {
        var perPlayer = tasks.computeIfAbsent(id, key -> new ConcurrentHashMap<>());
        BukkitTask previous = perPlayer.remove(kind);
        if (previous != null) previous.cancel();
        AtomicReference<BukkitTask> holder = new AtomicReference<>();
        try {
            BukkitTask scheduled = Bukkit.getScheduler().runTaskLater(plugin, () -> {
                synchronized (PlayerTasks.this) {
                    BukkitTask self = holder.get();
                    if (self != null) {
                        perPlayer.remove(kind, self);
                    }
                    if (perPlayer.isEmpty()) tasks.remove(id, perPlayer);
                }
                if (closed) return;
                Player online = Bukkit.getServer() != null ? Bukkit.getPlayer(id) : null;
                if (online == null) online = playerRef.get();
                if (online != null && online.isOnline()) {
                    action.accept(online);
                }
            }, delay);
            holder.set(scheduled);
            perPlayer.put(kind, scheduled);
        } catch (Throwable ignored) {
            if (perPlayer.isEmpty()) tasks.remove(id, perPlayer);
        }
    }

    public synchronized void cancel(UUID id) {
        if (id == null) return;
        var old = tasks.remove(id);
        if (old != null) old.values().forEach(BukkitTask::cancel);
    }

    public synchronized void cancel(UUID id, String kind) {
        if (id == null || kind == null) return;
        var perPlayer = tasks.get(id);
        if (perPlayer == null) return;
        BukkitTask removed = perPlayer.remove(kind);
        if (removed != null) removed.cancel();
        if (perPlayer.isEmpty()) tasks.remove(id, perPlayer);
    }

    @Override
    public synchronized void close() {
        closed = true;
        tasks.values().forEach(map -> map.values().forEach(BukkitTask::cancel));
        tasks.clear();
    }
}
