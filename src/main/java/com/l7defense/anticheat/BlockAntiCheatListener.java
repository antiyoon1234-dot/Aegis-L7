package com.l7defense.anticheat;

import com.l7defense.manager.SecurityManager;
import com.l7defense.module.DefenseModule;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageAbortEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 블록 상호작용 계열 안티치트 리스너.
 * - 플레이어별 단일 BlockActionState 통합으로 맵 파편화 및 누수 방지
 * - 전달체 힘(Conduit Power), 거미줄/대나무 특수 도구 즉파, 비계(SCAFFOLDING) 오탐 예외 반영
 */
public final class BlockAntiCheatListener implements Listener, AutoCloseable {

    private static final BlockFace[] ADJACENT_FACES = {
            BlockFace.DOWN, BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };

    private final SecurityManager securityManager;
    private final ViolationTracker violationTracker;
    private final AntiCheatConfig config;
    private final LongSupplier clock;

    private record DigSession(String worldName, int x, int y, int z, long startTimeMs) {}

    private static final class BlockActionState {
        DigSession activeDig;
        final Deque<Long> hardBreaks = new ArrayDeque<>();
        final Deque<Long> bridgePlaces = new ArrayDeque<>();
    }

    private final Map<UUID, BlockActionState> states = new ConcurrentHashMap<>();

    public BlockAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker) {
        this(securityManager, violationTracker, System::currentTimeMillis);
    }

    public BlockAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker, LongSupplier clock) {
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

    /* -----------------------------------------------------
     * 1. FASTBREAK / NUKER
     * ----------------------------------------------------- */

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockDamage(BlockDamageEvent event) {
        Player player = event.getPlayer();
        if (isExempt(player) || !isModuleEnabled(DefenseModule.ANTI_FASTBREAK)) return;
        Block b = event.getBlock();
        if (b == null || b.getWorld() == null) return;

        BlockActionState state = states.computeIfAbsent(player.getUniqueId(), k -> new BlockActionState());
        synchronized (state) {
            if (event.getInstaBreak()) {
                state.activeDig = null;
                return;
            }
            state.activeDig = new DigSession(
                    b.getWorld().getName(), b.getX(), b.getY(), b.getZ(), clock.getAsLong()
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBlockDamageAbort(BlockDamageAbortEvent event) {
        if (event.getPlayer() == null) return;
        BlockActionState state = states.get(event.getPlayer().getUniqueId());
        if (state != null) {
            synchronized (state) {
                state.activeDig = null;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        if (isExempt(player) || !isModuleEnabled(DefenseModule.ANTI_FASTBREAK)) return;

        Block block = event.getBlock();
        if (block == null || block.getWorld() == null) return;
        Location eye = player.getEyeLocation();
        if (eye == null || eye.getWorld() != block.getWorld()) return;

        // 1-A. 블록 파괴 사거리(Block Reach) 검사 (블록 중심 +0.5 대신 AABB 최단거리 계산으로 모서리 오탐 제거)
        int bx = block.getX(), by = block.getY(), bz = block.getZ();
        double cx = Math.max(bx, Math.min(eye.getX(), bx + 1.0));
        double cy = Math.max(by, Math.min(eye.getY(), by + 1.0));
        double cz = Math.max(bz, Math.min(eye.getZ(), bz + 1.0));
        double ddx = eye.getX() - cx, ddy = eye.getY() - cy, ddz = eye.getZ() - cz;
        double dist = Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz);
        if (dist > config.getMaxBlockReach()) {
            if (config.isCancelActions()) {
                event.setCancelled(true);
            }
            String reason = String.format(Locale.ROOT, "장거리 블록 파괴(Nuker/Reach) 감지 (거리: %.2fm > %.2fm)",
                    dist, config.getMaxBlockReach());
            violationTracker.recordViolation(player, DefenseModule.ANTI_FASTBREAK, 2, reason);
            return;
        }

        // 서버 랙(TPS 저하 / 틱 스파이크) 시 시간/빈도 기반 FastBreak·Nuker 체크만 유예 (사거리 체크는 유지)
        if (violationTracker.isServerLagging()) {
            BlockActionState lagState = states.get(player.getUniqueId());
            if (lagState != null) {
                synchronized (lagState) {
                    lagState.activeDig = null;
                    lagState.hardBreaks.clear();
                }
            }
            return;
        }

        BlockActionState state = states.computeIfAbsent(player.getUniqueId(), k -> new BlockActionState());
        Material type = block.getType();
        ItemStack tool = player.getInventory() != null ? player.getInventory().getItemInMainHand() : null;

        // 즉파/특수 예외 블록 (경도 <= 0.15, 거미줄+검/가위, 대나무+검 등)
        if (isInstantOrSpecialFastBreak(type, tool)) {
            synchronized (state) { state.activeDig = null; }
            return;
        }

        int effLevel = tool != null ? tool.getEnchantmentLevel(Enchantment.DIG_SPEED) : 0;
        int hasteAmp = Math.max(
                getPotionAmplifier(player, PotionEffectType.FAST_DIGGING),
                getPotionAmplifier(player, PotionEffectType.CONDUIT_POWER)
        );
        int fatigueAmp = getPotionAmplifier(player, PotionEffectType.SLOW_DIGGING);

        long expectedMinMs = estimateMinBreakTimeMs(
                type.getHardness(), tool, effLevel, hasteAmp, fatigueAmp, config.getFastBreakTolerance()
        );

        long now = clock.getAsLong();
        synchronized (state) {
            DigSession session = state.activeDig;
            state.activeDig = null;

            // 600ms 이상 소요되는 확실히 단단한 블록만 시간 검증 (고효율 도구/성급함/즉파 블록 오탐 방지)
            if (expectedMinMs >= 600L
                    && session != null
                    && session.worldName().equals(block.getWorld().getName())
                    && session.x() == block.getX()
                    && session.y() == block.getY()
                    && session.z() == block.getZ()) {
                long actualMs = now - session.startTimeMs();
                if (actualMs < expectedMinMs) {
                    if (config.isCancelActions()) {
                        event.setCancelled(true);
                    }
                    String reason = String.format(Locale.ROOT, "빠른 채굴(FastBreak) 감지 (%s: %dms < 최소 %dms)",
                            type.name(), actualMs, expectedMinMs);
                    violationTracker.recordViolation(player, DefenseModule.ANTI_FASTBREAK, 1, reason);
                    return;
                }
            }

            // 1-C. 단단한 블록 초당 파괴량(Nuker) 검사 (고효율 곡괭이 Nuker 우회 차단을 위해 expectedMinMs 조건 밖에서 검사)
            if (type.getHardness() >= 1.0f) {
                Deque<Long> breaks = state.hardBreaks;
                while (!breaks.isEmpty() && now - breaks.peekFirst() > 1000L) {
                    breaks.pollFirst();
                }
                breaks.addLast(now);
                if (breaks.size() > config.getMaxHardBreaksPerSec()) {
                    int count = breaks.size();
                    breaks.clear();
                    if (config.isCancelActions()) {
                        event.setCancelled(true);
                    }
                    String reason = String.format(Locale.ROOT, "뉴커(Nuker) 대량 채굴 감지 (초당 %d블록 > %d)",
                            count, config.getMaxHardBreaksPerSec());
                    violationTracker.recordViolation(player, DefenseModule.ANTI_FASTBREAK, 2, reason);
                }
            }
        }
    }

    /* -----------------------------------------------------
     * 2. SCAFFOLD
     * ----------------------------------------------------- */

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        if (isExempt(player) || !isModuleEnabled(DefenseModule.ANTI_SCAFFOLD)) return;

        Block placed = event.getBlockPlaced();
        if (placed == null || placed.getWorld() == null) return;
        // 바닐라 비계(SCAFFOLDING), 수련잎(LILY_PAD), 개구리알(FROGSPAWN)은 특수 설치 메커니즘이므로 오탐 예외 처리
        Material placedType = placed.getType();
        if (placedType == Material.SCAFFOLDING || placedType == Material.LILY_PAD || placedType == Material.FROGSPAWN) {
            return;
        }

        Location pLoc = player.getLocation();
        if (pLoc == null || pLoc.getWorld() != placed.getWorld()) return;

        // 2-A. 공중(AirPlace) 설치 검사
        Block against = event.getBlockAgainst();
        if (against != null && against.getType().isAir() && !against.isLiquid() && !hasAdjacentSupport(placed)) {
            if (config.isCancelActions()) {
                event.setCancelled(true);
            }
            violationTracker.recordViolation(player, DefenseModule.ANTI_SCAFFOLD, 2,
                    "스캐폴드 공중 설치(AirPlace) 감지");
            return;
        }

        boolean isDirectlyUnderFeet = placed.getY() == pLoc.getBlockY() - 1
                && placed.getX() == pLoc.getBlockX()
                && placed.getZ() == pLoc.getBlockZ();

        // 2-B. 정확히 본인 발 바로 아래(x, y-1, z)에 설치하면서 정면/위를 보는 경우(Silent Scaffold)
        if (isDirectlyUnderFeet && !player.isSwimming() && !player.isGliding()
                && (against == null || against.getY() <= pLoc.getBlockY() - 1)) {
            float pitch = pLoc.getPitch();
            if (pitch < config.getScaffoldMaxPitch()) {
                if (config.isCancelActions()) {
                    event.setCancelled(true);
                }
                String reason = String.format(Locale.ROOT, "스캐폴드(Scaffold) 시선 불일치 감지 (Pitch: %.1f° < %.1f°)",
                        pitch, config.getScaffoldMaxPitch());
                violationTracker.recordViolation(player, DefenseModule.ANTI_SCAFFOLD, 1, reason);
                return;
            }
        }

        boolean isUnderFeetArea = placed.getY() == pLoc.getBlockY() - 1
                && Math.abs(placed.getX() - pLoc.getBlockX()) <= 1
                && Math.abs(placed.getZ() - pLoc.getBlockZ()) <= 1;

        if (!isUnderFeetArea) return;

        // 2-C. 비은신 질주 초고속 브릿징 (서버 랙 시 유예)
        if (player.isSprinting() && !player.isSneaking() && !violationTracker.isServerLagging()) {
            long now = clock.getAsLong();
            BlockActionState state = states.computeIfAbsent(player.getUniqueId(), k -> new BlockActionState());
            synchronized (state) {
                Deque<Long> places = state.bridgePlaces;
                while (!places.isEmpty() && now - places.peekFirst() > 1000L) {
                    places.pollFirst();
                }
                places.addLast(now);
                if (places.size() >= config.getScaffoldMaxBridgePerSec()) {
                    int count = places.size();
                    places.clear();
                    if (config.isCancelActions()) {
                        event.setCancelled(true);
                    }
                    String reason = String.format(Locale.ROOT, "스캐폴드(Scaffold) 초고속 질주 브릿징 감지 (초당 %d블록)", count);
                    violationTracker.recordViolation(player, DefenseModule.ANTI_SCAFFOLD, 1, reason);
                }
            }
        }
    }

    private static boolean isInstantOrSpecialFastBreak(Material blockType, ItemStack tool) {
        if (blockType == null || blockType.getHardness() <= 0.15f) return true;
        if (blockType == Material.SLIME_BLOCK || blockType == Material.HONEY_BLOCK
                || blockType == Material.TNT || blockType == Material.SCAFFOLDING) {
            return true;
        }
        String toolName = (tool != null && !tool.getType().isAir()) ? tool.getType().name() : "";
        if (blockType == Material.BAMBOO && toolName.endsWith("_SWORD")) return true;
        if (blockType == Material.COBWEB && (toolName.endsWith("_SWORD") || "SHEARS".equals(toolName))) return true;
        return false;
    }

    private boolean hasAdjacentSupport(Block block) {
        for (BlockFace face : ADJACENT_FACES) {
            Block rel = block.getRelative(face);
            if (rel != null && !rel.getType().isAir() && !rel.isLiquid()) {
                return true;
            }
        }
        return false;
    }

    static long estimateMinBreakTimeMs(float hardness, ItemStack tool, int efficiencyLevel,
                                       int hasteAmp, int fatigueAmp, double tolerance) {
        if (hardness <= 0.0f) return 0L;

        double speedMult = getMaxToolSpeedMultiplier(tool);
        if (efficiencyLevel > 0 && speedMult > 1.0) {
            speedMult += (efficiencyLevel * efficiencyLevel + 1);
        }
        if (hasteAmp >= 0) {
            speedMult *= (1.0 + 0.2 * (hasteAmp + 1));
        }
        if (fatigueAmp >= 0) {
            double fatigueFactor = switch (fatigueAmp) {
                case 0 -> 0.3;
                case 1 -> 0.09;
                case 2 -> 0.0027;
                default -> 0.00081;
            };
            speedMult *= fatigueFactor;
        }

        double damagePerTick = speedMult / (hardness * 30.0);
        if (damagePerTick >= 1.0) {
            return 0L;
        }
        double ticks = Math.ceil(1.0 / damagePerTick);
        double theoreticalMs = ticks * 50.0;
        return Math.round(theoreticalMs * tolerance);
    }

    private static double getMaxToolSpeedMultiplier(ItemStack tool) {
        if (tool == null || tool.getType().isAir()) return 1.0;
        String name = tool.getType().name();
        if (name.startsWith("GOLDEN_")) return 12.0;
        if (name.startsWith("NETHERITE_")) return 9.0;
        if (name.startsWith("DIAMOND_")) return 8.0;
        if (name.startsWith("IRON_")) return 6.0;
        if (name.startsWith("STONE_")) return 4.0;
        if (name.startsWith("WOODEN_")) return 2.0;
        if (tool.getType() == Material.SHEARS) return 15.0;
        return 1.5;
    }

    private static int getPotionAmplifier(Player player, PotionEffectType type) {
        PotionEffect effect = player.getPotionEffect(type);
        return effect != null ? effect.getAmplifier() : -1;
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
