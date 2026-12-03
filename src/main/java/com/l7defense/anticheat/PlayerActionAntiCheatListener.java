package com.l7defense.anticheat;

import com.l7defense.manager.SecurityManager;
import com.l7defense.module.DefenseModule;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 플레이어 아이템 사용 및 인벤토리 행동 안티치트 리스너.
 * <ul>
 *   <li>{@link DefenseModule#ANTI_FASTUSE}: 빠른 음식 섭취(FastEat) 및 빠른 활 차징/연사(FastBow) 감지 및 취소</li>
 *   <li>{@link DefenseModule#ANTI_INVMOVE}: 인벤토리/상자를 연 채 이동하거나 이동 중 인벤토리 클릭(InvMove) 감지 및 차단</li>
 * </ul>
 */
public final class PlayerActionAntiCheatListener implements Listener, AutoCloseable {

    private final SecurityManager securityManager;
    private final ViolationTracker violationTracker;
    private final AntiCheatConfig config;

    // FastEat / FastBow 시작 타임스탬프
    private final Map<UUID, Long> consumeStartMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> bowDrawStartMs = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<Long>> bowShotHistory = new ConcurrentHashMap<>();

    // InvMove 추적
    private final Set<UUID> openContainers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Integer> consecutiveMoveTicks = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastHorizMoveMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> invMoveGraceUntilMs = new ConcurrentHashMap<>();

    public PlayerActionAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker) {
        this.securityManager = securityManager;
        this.violationTracker = violationTracker;
        this.config = violationTracker.getConfig();
    }

    private boolean isModuleEnabled(DefenseModule module) {
        return securityManager.getModuleManager() != null
                && securityManager.getModuleManager().isEnabled(module);
    }

    private boolean isExempt(Player player) {
        if (player == null) return true;
        if (player.hasPermission("l7defense.admin") || player.hasPermission("l7defense.bypass.anticheat")) return true;
        GameMode gm = player.getGameMode();
        return gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR || player.isDead();
    }

    /* -----------------------------------------------------
     * 1. FASTEAT & FASTBOW (ANTI_FASTUSE)
     * ----------------------------------------------------- */

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        if (isExempt(player) || !isModuleEnabled(DefenseModule.ANTI_FASTUSE)) return;

        ItemStack item = event.getItem();
        if (item == null || item.getType().isAir()) return;
        Material type = item.getType();
        long now = System.currentTimeMillis();

        if (type == Material.BOW) {
            bowDrawStartMs.put(player.getUniqueId(), now);
        } else if (type.isEdible() || type == Material.POTION || type == Material.MILK_BUCKET || type == Material.HONEY_BOTTLE) {
            consumeStartMs.put(player.getUniqueId(), now);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        Player player = event.getPlayer();
        if (isExempt(player) || !isModuleEnabled(DefenseModule.ANTI_FASTUSE)) return;

        Long start = consumeStartMs.remove(player.getUniqueId());
        if (start == null) return;

        long elapsed = System.currentTimeMillis() - start;
        Material itemType = event.getItem() != null ? event.getItem().getType() : Material.AIR;
        // 말린 켈프는 바닐라에서 16틱(800ms), 일반 음식/포션은 32틱(1600ms)
        long minRequired = (itemType == Material.DRIED_KELP)
                ? Math.max(350L, config.getMinFoodConsumeMs() / 2L)
                : config.getMinFoodConsumeMs();

        if (elapsed < minRequired) {
            if (config.isCancelActions()) {
                event.setCancelled(true);
            }
            String reason = String.format(Locale.ROOT, "빠른 음식 섭취(FastEat) 감지 (%s: %dms < 최소 %dms)",
                    itemType.name(), elapsed, minRequired);
            violationTracker.recordViolation(player, DefenseModule.ANTI_FASTUSE, 1, reason);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onShootBow(EntityShootBowEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (isExempt(player) || !isModuleEnabled(DefenseModule.ANTI_FASTUSE)) return;

        ItemStack bow = event.getBow();
        if (bow == null || bow.getType() != Material.BOW) return;

        long now = System.currentTimeMillis();
        UUID uuid = player.getUniqueId();

        // 패턴 A: 풀차징(force >= 0.9)을 비정상적으로 빠르게 발사
        Long start = bowDrawStartMs.remove(uuid);
        if (start != null && event.getForce() >= 0.9f) {
            long elapsed = now - start;
            if (elapsed < config.getMinFullBowDrawMs()) {
                if (config.isCancelActions()) {
                    event.setCancelled(true);
                }
                String reason = String.format(Locale.ROOT, "빠른 활 차징(FastBow) 감지 (풀차지 %dms < 최소 %dms)",
                        elapsed, config.getMinFullBowDrawMs());
                violationTracker.recordViolation(player, DefenseModule.ANTI_FASTUSE, 1, reason);
                return;
            }
        }

        // 패턴 B: 초당 활 연사 횟수 초과
        Deque<Long> shots = bowShotHistory.computeIfAbsent(uuid, k -> new ArrayDeque<>());
        synchronized (shots) {
            while (!shots.isEmpty() && now - shots.peekFirst() > 1000L) {
                shots.pollFirst();
            }
            shots.addLast(now);
            if (shots.size() > config.getMaxBowShotsPerSec()) {
                int count = shots.size();
                shots.clear();
                if (config.isCancelActions()) {
                    event.setCancelled(true);
                }
                String reason = String.format(Locale.ROOT, "활 연사 핵(FastBow) 감지 (초당 %d발 > %d발)",
                        count, config.getMaxBowShotsPerSec());
                violationTracker.recordViolation(player, DefenseModule.ANTI_FASTUSE, 2, reason);
            }
        }
    }

    /* -----------------------------------------------------
     * 2. INVMOVE (ANTI_INVMOVE)
     * ----------------------------------------------------- */

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) {
            openContainers.add(player.getUniqueId());
            consecutiveMoveTicks.put(player.getUniqueId(), 0);
            // 상자 열기 직후 관성 미끄러짐 오탐 방지 (600ms 유예)
            invMoveGraceUntilMs.put(player.getUniqueId(), System.currentTimeMillis() + 600L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) {
            openContainers.remove(player.getUniqueId());
            consecutiveMoveTicks.remove(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVelocity(PlayerVelocityEvent event) {
        if (event.getPlayer() != null) {
            invMoveGraceUntilMs.put(event.getPlayer().getUniqueId(), System.currentTimeMillis() + 1500L);
            consecutiveMoveTicks.put(event.getPlayer().getUniqueId(), 0);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (event.getPlayer() != null) {
            invMoveGraceUntilMs.put(event.getPlayer().getUniqueId(), System.currentTimeMillis() + 1500L);
            consecutiveMoveTicks.put(event.getPlayer().getUniqueId(), 0);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event instanceof PlayerTeleportEvent) return;
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from == null || to == null || from.getWorld() == null || from.getWorld() != to.getWorld()) return;

        Player player = event.getPlayer();
        if (isExempt(player) || player.isInsideVehicle() || player.isGliding()) return;
        if (!isModuleEnabled(DefenseModule.ANTI_INVMOVE)) return;

        UUID uuid = player.getUniqueId();
        double horiz = Math.hypot(to.getX() - from.getX(), to.getZ() - from.getZ());
        long now = System.currentTimeMillis();

        if (horiz > 0.14) {
            lastHorizMoveMs.put(uuid, now);
            int ticks = consecutiveMoveTicks.merge(uuid, 1, Integer::sum);

            if (openContainers.contains(uuid)) {
                Long grace = invMoveGraceUntilMs.get(uuid);
                if (grace != null && now < grace) return;
                // 물이나 얼음 위 관성 이동 제외
                Material below = to.getWorld().getBlockAt(to.getBlockX(), to.getBlockY() - 1, to.getBlockZ()).getType();
                Material atFeet = to.getWorld().getBlockAt(to.getBlockX(), to.getBlockY(), to.getBlockZ()).getType();
                if (atFeet == Material.WATER || below == Material.ICE || below == Material.PACKED_ICE || below == Material.BLUE_ICE) {
                    return;
                }
                if (ticks >= 4) {
                    if (config.isCancelActions()) {
                        event.setTo(from);
                        player.closeInventory();
                    }
                    consecutiveMoveTicks.put(uuid, 0);
                    violationTracker.recordViolation(player, DefenseModule.ANTI_INVMOVE, 1,
                            "인벤토리 창을 연 채 이동(InvMove) 감지");
                }
            }
        } else {
            consecutiveMoveTicks.put(uuid, 0);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (isExempt(player) || player.isInsideVehicle() || player.isGliding()) return;
        if (!isModuleEnabled(DefenseModule.ANTI_INVMOVE)) return;

        UUID uuid = player.getUniqueId();
        long now = System.currentTimeMillis();
        Long grace = invMoveGraceUntilMs.get(uuid);
        if (grace != null && now < grace) return;

        Long lastMove = lastHorizMoveMs.get(uuid);
        int moveTicks = consecutiveMoveTicks.getOrDefault(uuid, 0);

        // 최근 150ms 이내에 3틱 이상 연속 수평 이동(질주/보행)하면서 인벤토리를 클릭하는 경우
        if (lastMove != null && (now - lastMove) <= 150L && moveTicks >= 3 && player.isSprinting()) {
            if (config.isCancelActions()) {
                event.setCancelled(true);
            }
            violationTracker.recordViolation(player, DefenseModule.ANTI_INVMOVE, 1,
                    "질주 이동 중 인벤토리 클릭(InvMove) 감지");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            UUID id = event.getPlayer().getUniqueId();
            consumeStartMs.remove(id);
            bowDrawStartMs.remove(id);
            bowShotHistory.remove(id);
            openContainers.remove(id);
            consecutiveMoveTicks.remove(id);
            lastHorizMoveMs.remove(id);
            invMoveGraceUntilMs.remove(id);
        }
    }

    @Override
    public void close() {
        consumeStartMs.clear();
        bowDrawStartMs.clear();
        bowShotHistory.clear();
        openContainers.clear();
        consecutiveMoveTicks.clear();
        lastHorizMoveMs.clear();
        invMoveGraceUntilMs.clear();
    }
}
