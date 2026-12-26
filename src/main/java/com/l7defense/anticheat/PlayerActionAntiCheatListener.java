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
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 플레이어 아이템 사용 및 인벤토리 행동 안티치트 리스너.
 * - 플레이어별 단일 ActionState 객체로 7개 분산 맵을 통합해 부분 누수 방지
 * - 슬롯 변경/아이템 드롭 시 섭취/활 당김 타이머 초기화로 오탐 방지
 * - LongSupplier clock 주입으로 결정론적 단위 테스트 지원
 */
public final class PlayerActionAntiCheatListener implements Listener, AutoCloseable {

    private final SecurityManager securityManager;
    private final ViolationTracker violationTracker;
    private final AntiCheatConfig config;
    private final LongSupplier clock;

    private static final class ActionState {
        long consumeStartMs;
        long bowDrawStartMs;
        final Deque<Long> bowShots = new ArrayDeque<>();
        boolean containerOpen;
        int consecutiveMoveTicks;
        long lastHorizMoveMs;
        long invMoveGraceUntilMs;
        int sprintingClickCount;
        long lastSprintingClickMs;
    }

    private final Map<UUID, ActionState> states = new ConcurrentHashMap<>();

    public PlayerActionAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker) {
        this(securityManager, violationTracker, System::currentTimeMillis);
    }

    public PlayerActionAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker, LongSupplier clock) {
        this.securityManager = securityManager;
        this.violationTracker = violationTracker;
        this.config = violationTracker.getConfig();
        this.clock = clock != null ? clock : System::currentTimeMillis;
    }

    private boolean isModuleEnabled(DefenseModule module) {
        return securityManager.getModuleManager() != null
                && securityManager.getModuleManager().isEnabled(module);
    }

    private boolean isExempt(Player player) {
        if (player == null || !player.isOnline()) return true;
        if (player.hasPermission("l7defense.admin") || player.hasPermission("l7defense.bypass.anticheat")) return true;
        if (config.isExemptBedrock() && ServerHealthGuard.isBedrockPlayer(player)) return true;
        GameMode gm = player.getGameMode();
        return gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR || player.isDead();
    }

    private ActionState getOnlineState(Player player) {
        if (player == null || !player.isOnline()) return null;
        return states.computeIfAbsent(player.getUniqueId(), k -> new ActionState());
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
        ActionState state = getOnlineState(player);
        if (state == null) return;

        long now = clock.getAsLong();
        synchronized (state) {
            if (type == Material.BOW) {
                // 우클릭 유지 중 반복 발생하는 PlayerInteractEvent가 활 당김 시작 시각을 덮어쓰는 오탐 방지
                if (state.bowDrawStartMs <= 0L || (now - state.bowDrawStartMs) > 5000L) {
                    state.bowDrawStartMs = now;
                }
            } else if (type.isEdible() || type == Material.POTION || type == Material.MILK_BUCKET || type == Material.HONEY_BOTTLE) {
                // 우클릭 유지 중 반복 발생하는 PlayerInteractEvent가 음식 섭취 시작 시각을 덮어쓰는 오탐 방지
                if (state.consumeStartMs <= 0L || (now - state.consumeStartMs) > 2500L) {
                    state.consumeStartMs = now;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemHeldChange(PlayerItemHeldEvent event) {
        ActionState state = states.get(event.getPlayer().getUniqueId());
        if (state != null) {
            synchronized (state) {
                state.consumeStartMs = 0L;
                state.bowDrawStartMs = 0L;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemDrop(PlayerDropItemEvent event) {
        ActionState state = states.get(event.getPlayer().getUniqueId());
        if (state != null) {
            synchronized (state) {
                state.consumeStartMs = 0L;
                state.bowDrawStartMs = 0L;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        Player player = event.getPlayer();
        if (isExempt(player) || !isModuleEnabled(DefenseModule.ANTI_FASTUSE) || violationTracker.isServerLagging()) return;

        ActionState state = states.get(player.getUniqueId());
        if (state == null) return;

        long start;
        synchronized (state) {
            start = state.consumeStartMs;
            state.consumeStartMs = 0L;
        }
        if (start <= 0L) return;

        long elapsed = clock.getAsLong() - start;
        Material itemType = event.getItem() != null ? event.getItem().getType() : Material.AIR;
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
        if (isExempt(player) || !isModuleEnabled(DefenseModule.ANTI_FASTUSE) || violationTracker.isServerLagging()) return;

        ItemStack bow = event.getBow();
        if (bow == null || bow.getType() != Material.BOW) return;

        ActionState state = getOnlineState(player);
        if (state == null) return;
        long now = clock.getAsLong();

        synchronized (state) {
            long start = state.bowDrawStartMs;
            state.bowDrawStartMs = 0L;
            if (start > 0L && event.getForce() >= 0.9f) {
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

            Deque<Long> shots = state.bowShots;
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
            ActionState state = getOnlineState(player);
            if (state == null) return;
            synchronized (state) {
                state.containerOpen = true;
                state.consecutiveMoveTicks = 0;
                state.invMoveGraceUntilMs = clock.getAsLong() + 1200L;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) {
            ActionState state = states.get(player.getUniqueId());
            if (state != null) {
                synchronized (state) {
                    state.containerOpen = false;
                    state.consecutiveMoveTicks = 0;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVelocity(PlayerVelocityEvent event) {
        ActionState state = getOnlineState(event.getPlayer());
        if (state == null) return;
        synchronized (state) {
            state.invMoveGraceUntilMs = Math.max(state.invMoveGraceUntilMs, clock.getAsLong() + 1500L);
            state.consecutiveMoveTicks = 0;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        ActionState state = getOnlineState(event.getPlayer());
        if (state == null) return;
        synchronized (state) {
            state.invMoveGraceUntilMs = Math.max(state.invMoveGraceUntilMs, clock.getAsLong() + 1500L);
            state.consecutiveMoveTicks = 0;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        resetStateForTransition(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        resetStateForTransition(event.getPlayer());
    }

    private void resetStateForTransition(Player player) {
        if (player == null) return;
        ActionState state = states.get(player.getUniqueId());
        if (state == null) return;
        synchronized (state) {
            state.containerOpen = false;
            state.consecutiveMoveTicks = 0;
            state.consumeStartMs = 0L;
            state.bowDrawStartMs = 0L;
            state.sprintingClickCount = 0;
            state.invMoveGraceUntilMs = Math.max(state.invMoveGraceUntilMs, clock.getAsLong() + 1500L);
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
        if (!isModuleEnabled(DefenseModule.ANTI_INVMOVE) || violationTracker.isServerLagging()) return;

        ActionState state = getOnlineState(player);
        if (state == null) return;

        double horiz = Math.hypot(to.getX() - from.getX(), to.getZ() - from.getZ());
        long now = clock.getAsLong();

        synchronized (state) {
            if (horiz > 0.18) {
                state.lastHorizMoveMs = now;
                state.consecutiveMoveTicks++;

                if (state.containerOpen) {
                    if (now < state.invMoveGraceUntilMs) return;
                    if (player.isInWater()) return;
                    org.bukkit.World world = to.getWorld();
                    int bx = to.getBlockX();
                    int by = to.getBlockY();
                    int bz = to.getBlockZ();
                    if (world.getUID() != null && !world.isChunkLoaded(bx >> 4, bz >> 4)) return;
                    Material below = world.getBlockAt(bx, by - 1, bz).getType();
                    Material atFeet = world.getBlockAt(bx, by, bz).getType();
                    if (atFeet == Material.WATER || atFeet == Material.LAVA || atFeet == Material.BUBBLE_COLUMN
                            || below == Material.ICE || below == Material.PACKED_ICE || below == Material.BLUE_ICE
                            || below == Material.FROSTED_ICE || below == Material.BUBBLE_COLUMN || below == Material.LAVA) {
                        return;
                    }
                    if (state.consecutiveMoveTicks >= 8) {
                        if (config.isCancelActions()) {
                            event.setTo(from);
                            player.closeInventory();
                        }
                        state.consecutiveMoveTicks = 0;
                        violationTracker.recordViolation(player, DefenseModule.ANTI_INVMOVE, 1,
                                "인벤토리 창을 연 채 이동(InvMove) 감지");
                    }
                }
            } else {
                state.consecutiveMoveTicks = 0;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (isExempt(player) || player.isInsideVehicle() || player.isGliding()) return;
        if (!isModuleEnabled(DefenseModule.ANTI_INVMOVE) || violationTracker.isServerLagging()) return;

        ActionState state = states.get(player.getUniqueId());
        if (state == null) return;

        long now = clock.getAsLong();
        boolean suspicious = false;
        synchronized (state) {
            if (now < state.invMoveGraceUntilMs) return;
            boolean movingWhileClick = state.lastHorizMoveMs > 0
                    && (now - state.lastHorizMoveMs) <= 150L
                    && state.consecutiveMoveTicks >= 4
                    && player.isSprinting();
            if (movingWhileClick) {
                if ((now - state.lastSprintingClickMs) > 2000L) {
                    state.sprintingClickCount = 1;
                } else {
                    state.sprintingClickCount++;
                }
                state.lastSprintingClickMs = now;
                if (state.sprintingClickCount >= 3) {
                    suspicious = true;
                    state.sprintingClickCount = 0;
                }
            } else {
                state.sprintingClickCount = 0;
            }
        }

        if (suspicious) {
            if (config.isCancelActions()) {
                event.setCancelled(true);
            }
            violationTracker.recordViolation(player, DefenseModule.ANTI_INVMOVE, 1,
                    "질주 이동 중 인벤토리 클릭(InvMove) 감지");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            states.remove(event.getPlayer().getUniqueId());
        }
    }

    @Override
    public void close() {
        states.clear();
    }
}
