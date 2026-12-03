package com.l7defense.anticheat;

import com.l7defense.manager.SecurityManager;
import com.l7defense.module.DefenseModule;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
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

/**
 * 전투 계열 안티치트 리스너.
 * <ul>
 *   <li>{@link DefenseModule#ANTI_REACH}: 공격 사거리 초과(Reach) 감지 및 타격 취소</li>
 *   <li>{@link DefenseModule#ANTI_KILLAURA}: 시야각 밖 타격(Angle/FOV), 벽 너머 타격(WallHit), 다중 동시 타격(MultiAura) 감지 및 취소</li>
 * </ul>
 */
public final class CombatAntiCheatListener implements Listener, AutoCloseable {

    private final SecurityManager securityManager;
    private final ViolationTracker violationTracker;
    private final AntiCheatConfig config;

    private record AttackRecord(long timestampMs, UUID targetId) {}
    private final Map<UUID, Deque<AttackRecord>> recentAttacks = new ConcurrentHashMap<>();

    public CombatAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker) {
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

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        // 순수 근접 직접 타격만 검사 (활/삼지창/휩쓸기 공격/가시/폭발 등 오탐 방지)
        if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(event.getDamager() instanceof Player attacker)) return;
        if (isExempt(attacker)) return;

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
        Vector closestPoint = closestPointOnBox(eyeVec, box, 0.1);
        double distance = eyeVec.distance(closestPoint);

        // 1. Reach 검사
        if (checkReach) {
            int ping = Math.min(300, Math.max(0, attacker.getPing()));
            double allowedReach = config.getMaxReach() + (ping * config.getReachPingCompensationPerMs());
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

        // 2. Packet Criticals 검사 (지면 바로 위에서 미세 낙하 패킷으로 강제 크리티컬 유도)
        if (checkCrits && isSuspiciousPacketCritical(attacker)) {
            if (config.isCancelActions()) {
                event.setCancelled(true);
            }
            String reason = String.format(Locale.ROOT, "크리티컬 핵(Packet Criticals) 감지 (fallDist=%.4f, 지면 밀착)",
                    attacker.getFallDistance());
            violationTracker.recordViolation(attacker, DefenseModule.ANTI_CRITICALS, 1, reason);
            return;
        }

        // 3. KillAura 검사 (시야각 / 벽 타격 / MultiAura)
        if (checkAura) {
            // 3-A. 시야각(FOV) 검사
            if (distance > 1.2) {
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

            // 3-B. 벽 너머 타격(WallHit) 검사
            if (distance > 1.3 && isBlockedByOccludingWall(eye, box)) {
                if (config.isCancelActions()) {
                    event.setCancelled(true);
                }
                String reason = String.format(Locale.ROOT, "벽 너머 타격(WallHit) 감지 (거리: %.2fm)", distance);
                violationTracker.recordViolation(attacker, DefenseModule.ANTI_KILLAURA, 1, reason);
                return;
            }

            // 3-C. 다중 엔티티 동시 타격(MultiAura) 검사
            if (checkMultiAura(attacker.getUniqueId(), target.getUniqueId(), System.currentTimeMillis())) {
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
        if (attacker == null || attacker.isInsideVehicle() || attacker.isGliding() || attacker.isSwimming()) {
            return false;
        }
        float fallDist = attacker.getFallDistance();
        // 바닐라 크리티컬 조건은 fallDistance > 0 이며, 패킷 크리티컬은 0.0001~0.11 사이의 극미세 낙하를 지면 바로 위에서 전송
        if (fallDist <= 0.0f || fallDist >= 0.12f) {
            return false;
        }
        Location loc = attacker.getLocation();
        if (loc == null || loc.getWorld() == null) return false;
        double yFrac = loc.getY() - Math.floor(loc.getY());
        if (yFrac > 0.08) return false;
        var below = loc.getWorld().getBlockAt(loc.getBlockX(), loc.getBlockY() - 1, loc.getBlockZ());
        var atFeet = loc.getWorld().getBlockAt(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        return below.getType().isSolid() && !atFeet.isLiquid() && !below.isLiquid();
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

        Vector[] samplePoints = new Vector[] {
                new Vector(cx, minY + height * 0.5, cz),
                new Vector(cx, minY + height * 0.85, cz),
                new Vector(cx, minY + height * 0.15, cz)
        };

        Vector eyeVec = eye.toVector();
        for (Vector pt : samplePoints) {
            Vector dir = pt.clone().subtract(eyeVec);
            double dist = dir.length();
            if (dist < 0.4) return false;
            RayTraceResult result = world.rayTraceBlocks(
                    eye, dir.normalize(), dist - 0.35, FluidCollisionMode.NEVER, true
            );
            // 하나라도 막히지 않거나 비-불투명 블록(울타리/유리/반블록 등)이면 정상 시야로 간주
            if (result == null || result.getHitBlock() == null || !result.getHitBlock().getType().isOccluding()) {
                return false;
            }
        }
        return true;
    }

    // ─── 순수 기하학 헬퍼 (단위 테스트 가능) ─────────────────────────────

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

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            recentAttacks.remove(event.getPlayer().getUniqueId());
        }
    }

    @Override
    public void close() {
        recentAttacks.clear();
    }
}
