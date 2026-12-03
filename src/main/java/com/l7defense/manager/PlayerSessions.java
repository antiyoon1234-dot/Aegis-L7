package com.l7defense.manager;

import com.l7defense.util.IpUtils;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * 메인 스레드에서 만든 접속 스냅샷과 플레이어별 크기가 제한된 비동기 작업함.
 * - WeakIdentityKey를 사용하여 비동기 스레드에서 Player 메서드를 전혀 호출하지 않고도
 *   CraftPlayer 강참조 메모리 누수를 원천 차단합니다.
 */
public final class PlayerSessions implements Listener, AutoCloseable {
    public record Snapshot(UUID id, String ip, UUID connectionId, boolean admin) {
        public Snapshot(UUID id, String ip, UUID connectionId) {
            this(id, ip, connectionId, false);
        }
    }

    private static final class WeakIdentityKey extends WeakReference<Player> {
        private final int identityHash;

        WeakIdentityKey(Player player, ReferenceQueue<Player> queue) {
            super(player, queue);
            this.identityHash = System.identityHashCode(player);
        }

        @Override
        public int hashCode() {
            return identityHash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof WeakIdentityKey other)) return false;
            Player a = this.get();
            Player b = other.get();
            return a != null && a == b;
        }
    }

    private record ActionKey(Snapshot session, String kind) {}
    private record Action(UUID playerId, WeakReference<Player> playerRef, Consumer<Player> task) {}

    private final ReferenceQueue<Player> refQueue = new ReferenceQueue<>();
    private final ConcurrentHashMap<WeakIdentityKey, Snapshot> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Snapshot> sessionsById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ActionKey, Action> mailbox = new ConcurrentHashMap<>();
    private final Plugin plugin;
    private final BukkitTask drainTask;
    private volatile boolean closed;

    public PlayerSessions(Plugin plugin) {
        this.plugin = plugin;
        drainTask = Bukkit.getScheduler().runTaskTimer(plugin, this::drain, 1L, 1L);
        for (Player player : Bukkit.getOnlinePlayers()) register(player);
    }

    private void expungeStaleKeys() {
        WeakIdentityKey stale;
        while ((stale = (WeakIdentityKey) refQueue.poll()) != null) {
            Snapshot removed = sessions.remove(stale);
            if (removed != null) {
                sessionsById.remove(removed.id(), removed);
                mailbox.keySet().removeIf(k -> removed.equals(k.session));
            }
        }
    }

    public Snapshot get(Player player) {
        if (player == null || closed) return null;
        return sessions.get(new WeakIdentityKey(player, null));
    }

    public Snapshot get(UUID playerId) {
        if (playerId == null || closed) return null;
        return sessionsById.get(playerId);
    }

    public void register(Player player) {
        if (player == null || closed) return;
        expungeStaleKeys();
        boolean isAdmin = false;
        try {
            isAdmin = player.isOp() || player.hasPermission("l7defense.admin");
        } catch (Throwable ignored) {}
        Snapshot snap = new Snapshot(player.getUniqueId(), IpUtils.getIp(player), UUID.randomUUID(), isAdmin);
        Snapshot previous = sessions.put(new WeakIdentityKey(player, refQueue), snap);
        sessionsById.put(snap.id(), snap);
        if (previous != null) {
            mailbox.keySet().removeIf(key -> previous.equals(key.session));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) { register(event.getPlayer()); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() == null) return;
        Snapshot old = sessions.remove(new WeakIdentityKey(event.getPlayer(), null));
        if (old != null) {
            sessionsById.remove(old.id(), old);
            mailbox.keySet().removeIf(key -> old.equals(key.session));
        }
        expungeStaleKeys();
    }

    // kind는 플러그인이 정한 고정 문자열만 사용하며 사용자 입력을 키로 사용하지 않습니다.
    public void submit(Player player, String kind, Runnable task) {
        if (player == null || kind == null || task == null || closed) return;
        Snapshot session = get(player);
        if (session == null) return;
        ActionKey key = new ActionKey(session, kind);
        mailbox.putIfAbsent(key, new Action(session.id(), new WeakReference<>(player), p -> task.run()));
        if (closed || get(player) != session) mailbox.remove(key);
    }

    public void submit(UUID playerId, String kind, Consumer<Player> task) {
        if (playerId == null || kind == null || task == null || closed) return;
        Snapshot session = sessionsById.get(playerId);
        if (session == null) return;
        ActionKey key = new ActionKey(session, kind);
        mailbox.putIfAbsent(key, new Action(playerId, new WeakReference<>(null), task));
        if (closed || get(playerId) != session) mailbox.remove(key);
    }

    private void drain() {
        if (closed) return;
        expungeStaleKeys();
        int remaining = 512;
        for (var entry : mailbox.entrySet()) {
            if (remaining-- == 0) break;
            Action action = mailbox.remove(entry.getKey());
            if (action == null) continue;
            Player player = action.playerRef.get();
            if (player == null && Bukkit.getServer() != null) {
                player = Bukkit.getPlayer(action.playerId);
            }
            if (player == null || get(player) != entry.getKey().session || !player.isOnline()) continue;
            try { action.task.accept(player); }
            catch (Throwable ex) { plugin.getLogger().log(Level.WARNING, "[L7] 플레이어 작업 실패", ex); }
        }
    }

    @Override public void close() {
        closed = true;
        drainTask.cancel();
        mailbox.clear();
        sessions.clear();
        sessionsById.clear();
    }
}
