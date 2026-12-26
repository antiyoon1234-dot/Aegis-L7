package com.l7defense.anticheat;

import com.l7defense.manager.SecurityManager;
import com.l7defense.module.DefenseModule;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 전투 계열 안티치트 리스너.
 * - ANTI_REACH: 핑 보정 포함 히트박스 최단거리 Reach 검사
 * - ANTI_CRITICALS: 저천장/카펫/거미줄/계단 예외를 반영한 Packet Criticals 검사
 * - ANTI_KILLAURA: 시야각(FOV), 5-포인트 벽 관통(WallHit), MultiAura 검사
 */
public final class CombatAntiCheatListener implements Listener, AutoCloseable {

    private final SecurityManager securityManager;
    private final ViolationTracker violationTracker;
    private final AntiCheatConfig config;
    private final LongSupplier clock;

    private record AttackRecord(long timestampMs, UUID targetId) {}
    private record CritBuffer(int count, long lastMs) {}
    private final Map<UUID, Deque<AttackRecord>> recentAttacks = new ConcurrentHashMap<>();
    private final Map<UUID, CritBuffer> critBuffers = new ConcurrentHashMap<>();

    public CombatAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker) {
        this(securityManager, violationTracker, System::currentTimeMillis);
    }

    public CombatAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker, LongSupplier clock) {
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

    private static boolean isLargeOrIrregularEntity(Entity entity) {
        return entity instanceof org.bukkit.entity.EnderDragon
                || entity instanceof org.bukkit.entity.ComplexEntityPart
                || entity instanceof org.bukkit.entity.Giant
                || entity instanceof org.bukkit.entity.Ghast
                || entity instanceof org.bukkit.entity.Slime // MagmaCube extends Slime
                || entity instanceof org.bukkit.entity.Ravager
                || entity instanceof org.bukkit.entity.Wither;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(event.getDamager() instanceof Player attacker)) return;
        if (isExempt(attacker)) return;

        if (attacker.isSleeping()) {
            event.setCancelled(true);
            return;
        }

        Entity target = event.getEntity();
        if (target == null || target.equals(attacker)) return;

        boolean checkReach = isModuleEnabled(DefenseModule.ANTI_REACH);
        boolean checkAura = isModuleEnabled(DefenseModule.ANTI_KILLAURA);
        boolean checkCrits = isModuleEnabled(DefenseModule.ANTI_CRITICALS);
        if (!checkReach && !checkAura && !checkCrits) return;

        Location eye = attacker.getEyeLocation();
        if (eye == null || eye.getWorld() == null || eye.getWorld() != target.getWorld()) return;

        BoundingBox box = target.getBoundingBox();
        Vector eyeVec = eye.toVector();
        Vector closestPoint = closestPointOnBox(eyeVec, box, 0.25);
        double distance = eyeVec.distance(closestPoint);
        boolean largeEntity = isLargeOrIrregularEntity(target);

        // 1. Reach 검사
        if (checkReach) {
            int ping = Math.min(300, Math.max(0, attacker.getPing()));
            double allowedReach = config.getMaxReach() + (ping * config.getReachPingCompensationPerMs())
                    + (largeEntity ? 0.75 : 0.0);
            if (distance > allowedReach) {
                if (config.isCancelActions()) {
                    event.setCancelled(true);
                }
                String reason = String.format(Locale.ROOT, "리치 핵(Reach) 감지 (거리: %.2fm > 허용: %.2fm, ping=%dms)",
                        distance, allowedReach, ping);
                violationTracker.recordViolation(attacker, DefenseModule.ANTI_REACH, 1, reason);
                return;
            }
        }

        // 2. Packet Criticals 검사 (단발성 정상 점프 착지 오탐 방지를 위해 3초 내 2회 연속 감지 시 위반 처리)
        if (checkCrits && isSuspiciousPacketCritical(attacker)) {
            if (incrementCritBuffer(attacker.getUniqueId(), clock.getAsLong()) >= 2) {
                if (config.isCancelActions()) {
                    event.setCancelled(true);
                }
                String reason = String.format(Locale.ROOT, "크리티컬 핵(Packet Criticals) 감지 (fallDist=%.4f, 지면 밀착)",
                        attacker.getFallDistance());
                violationTracker.recordViolation(attacker, DefenseModule.ANTI_CRITICALS, 1, reason);
                return;
            }
        }

        // 3. KillAura 검사 (시야각 / 벽 타격 / MultiAura)
        if (checkAura) {
            if (!largeEntity && distance > 2.2) {
                double angleDeg = angleBetweenDegrees(eye.getDirection(), closestPoint.clone().subtract(eyeVec));
                if (angleDeg > config.getMaxAttackAngleDegrees()) {
                    if (config.isCancelActions()) {
                        event.setCancelled(true);
                    }
                    String reason = String.format(Locale.ROOT, "킬아우라 시야각 이탈 감지 (각도: %.1f° > 허용: %.1f°)",
                            angleDeg, config.getMaxAttackAngleDegrees());
                    violationTracker.recordViolation(attacker, DefenseModule.ANTI_KILLAURA, 1, reason);
                    return;
                }
            }

            if (!largeEntity && distance > 2.4 && isBlockedByOccludingWall(eye, box)) {
                if (config.isCancelActions()) {
                    event.setCancelled(true);
                }
                String reason = String.format(Locale.ROOT, "벽 너머 타격(WallHit) 감지 (거리: %.2fm)", distance);
                violationTracker.recordViolation(attacker, DefenseModule.ANTI_KILLAURA, 1, reason);
                return;
            }

            if (!violationTracker.isServerLagging() && attacker.getPing() < 250
                    && checkMultiAura(attacker.getUniqueId(), target.getUniqueId(), clock.getAsLong())) {
                if (config.isCancelActions()) {
                    event.setCancelled(true);
                }
                String reason = String.format(Locale.ROOT, "다중 엔티티 동시 타격(MultiAura) 감지 (%dms 내 %d명 이상)",
                        config.getMultiAuraWindowMs(), config.getMultiAuraMaxTargets());
                violationTracker.recordViolation(attacker, DefenseModule.ANTI_KILLAURA, 2, reason);
            }
        }
    }

    static boolean isSuspiciousPacketCritical(Player attacker) {
        if (attacker == null || attacker.isInsideVehicle() || attacker.isGliding() || attacker.isSwimming()
                || attacker.isClimbing()) {
            return false;
        }
        if (attacker.hasPotionEffect(org.bukkit.potion.PotionEffectType.JUMP)
                || attacker.hasPotionEffect(org.bukkit.potion.PotionEffectType.SLOW_FALLING)
                || attacker.hasPotionEffect(org.bukkit.potion.PotionEffectType.LEVITATION)) {
            return false;
        }
        float fallDist = attacker.getFallDistance();
        if (fallDist <= 0.0f || fallDist >= 0.12f) {
            return false;
        }
        Location loc = attacker.getLocation();
        if (loc == null || loc.getWorld() == null) return false;
        double yFrac = loc.getY() - Math.floor(loc.getY());
        if (yFrac > 0.08) return false;

        World world = loc.getWorld();
        int bx = loc.getBlockX(), by = loc.getBlockY(), bz = loc.getBlockZ();
        Block below = world.getBlockAt(bx, by - 1, bz);
        Block atFeet = world.getBlockAt(bx, by, bz);
        Block aboveHead = world.getBlockAt(bx, by + 2, bz);
        if (below == null || atFeet == null) return false;

        // 저천장 머리 부딪힘 점프 / 특수 블록(사다리·덩굴·눈·반블록·계단·울타리·상자 등) 위에서는 오탐 방지
        if (aboveHead != null && aboveHead.getType().isSolid()) return false;
        Material feetMat = atFeet.getType();
        Material belowMat = below.getType();
        String feetName = feetMat.name();
        String belowName = belowMat.name();
        if (feetMat == Material.COBWEB || feetMat == Material.LADDER || feetMat == Material.VINE
                || feetMat == Material.SCAFFOLDING || feetMat == Material.TWISTING_VINES
                || feetMat == Material.TWISTING_VINES_PLANT || feetMat == Material.WEEPING_VINES
                || feetMat == Material.WEEPING_VINES_PLANT || feetMat == Material.CAVE_VINES
                || feetMat == Material.CAVE_VINES_PLANT || feetMat == Material.SNOW
                || feetMat == Material.POWDER_SNOW || feetMat == Material.SWEET_BERRY_BUSH
                || feetMat == Material.LILY_PAD || feetName.endsWith("_CARPET")
                || feetName.endsWith("_SLAB") || feetName.endsWith("_STAIRS") || feetName.endsWith("_TRAPDOOR")) {
            return false;
        }
        if (belowMat == Material.SLIME_BLOCK || belowMat == Material.SOUL_SAND
                || belowMat == Material.HONEY_BLOCK || belowMat == Material.HAY_BLOCK
                || belowMat == Material.POWDER_SNOW || belowMat == Material.BUBBLE_COLUMN
                || belowMat == Material.CHEST || belowMat == Material.TRAPPED_CHEST
                || belowMat == Material.ENDER_CHEST
                || belowName.endsWith("_SLAB") || belowName.endsWith("_STAIRS")
                || belowName.endsWith("_BED") || belowName.endsWith("_FENCE")
                || belowName.endsWith("_WALL") || belowName.endsWith("_FENCE_GATE")) {
            return false;
        }

        return belowMat.isSolid() && !atFeet.isLiquid() && !below.isLiquid();
    }

    boolean checkMultiAura(UUID attackerId, UUID targetId, long nowMs) {
        Deque<AttackRecord> queue = recentAttacks.computeIfAbsent(attackerId, k -> new ArrayDeque<>());
        synchronized (queue) {
            long window = config.getMultiAuraWindowMs();
            while (!queue.isEmpty() && nowMs - queue.peekFirst().timestampMs() > window) {
                queue.pollFirst();
            }
            queue.addLast(new AttackRecord(nowMs, targetId));

            Set<UUID> distinctTargets = new HashSet<>();
            for (AttackRecord rec : queue) {
                distinctTargets.add(rec.targetId());
            }
            if (distinctTargets.size() >= config.getMultiAuraMaxTargets()) {
                queue.clear();
                return true;
            }
            return false;
        }
    }

    private boolean isBlockedByOccludingWall(Location eye, BoundingBox box) {
        World world = eye.getWorld();
        if (world == null || box == null) return false;

        double cx = box.getCenterX();
        double cz = box.getCenterZ();
        double minY = box.getMinY();
        double maxY = box.getMaxY();
        double height = Math.max(0.2, maxY - minY);
        double halfX = Math.max(0.1, (box.getMaxX() - box.getMinX()) * 0.35);
        double halfZ = Math.max(0.1, (box.getMaxZ() - box.getMinZ()) * 0.35);

        Vector[] samplePoints = new Vector[] {
                new Vector(cx, minY + height * 0.5, cz),
                new Vector(cx, minY + height * 0.85, cz),
                new Vector(cx, minY + height * 0.15, cz),
                new Vector(cx + halfX, minY + height * 0.5, cz + halfZ),
                new Vector(cx - halfX, minY + height * 0.5, cz - halfZ)
        };

        Vector eyeVec = eye.toVector();
        for (Vector pt : samplePoints) {
            Vector dir = pt.clone().subtract(eyeVec);
            double dist = dir.length();
            if (dist < 0.4) return false;
            RayTraceResult result = world.rayTraceBlocks(
                    eye, dir.normalize(), dist - 0.35, FluidCollisionMode.NEVER, true
            );
            if (result == null || result.getHitBlock() == null || !result.getHitBlock().getType().isOccluding()) {
                return false;
            }
        }
        return true;
    }

    static Vector closestPointOnBox(Vector point, BoundingBox box, double expand) {
        if (box == null) return point.clone();
        double minX = box.getMinX() - expand;
        double maxX = box.getMaxX() + expand;
        double minY = box.getMinY() - expand;
        double maxY = box.getMaxY() + expand;
        double minZ = box.getMinZ() - expand;
        double maxZ = box.getMaxZ() + expand;

        double x = Math.max(minX, Math.min(point.getX(), maxX));
        double y = Math.max(minY, Math.min(point.getY(), maxY));
        double z = Math.max(minZ, Math.min(point.getZ(), maxZ));
        return new Vector(x, y, z);
    }

    static double angleBetweenDegrees(Vector lookDir, Vector toTarget) {
        if (lookDir == null || toTarget == null) return 0.0;
        double len1 = lookDir.length();
        double len2 = toTarget.length();
        if (len1 < 1e-6 || len2 < 1e-6) return 0.0;
        double dot = lookDir.dot(toTarget) / (len1 * len2);
        dot = Math.max(-1.0, Math.min(1.0, dot));
        return Math.toDegrees(Math.acos(dot));
    }

    private int incrementCritBuffer(UUID attackerId, long nowMs) {
        CritBuffer updated = critBuffers.compute(attackerId, (id, prev) -> {
            if (prev == null || (nowMs - prev.lastMs()) > 3000L) {
                return new CritBuffer(1, nowMs);
            }
            return new CritBuffer(prev.count() + 1, nowMs);
        });
        return updated.count();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            recentAttacks.remove(event.getPlayer().getUniqueId());
            critBuffers.remove(event.getPlayer().getUniqueId());
        }
    }

    @Override
    public void close() {
        recentAttacks.clear();
        critBuffers.clear();
    }
}
