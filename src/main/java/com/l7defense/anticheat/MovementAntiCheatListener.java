package com.l7defense.anticheat;

import com.l7defense.manager.SecurityManager;
import com.l7defense.module.DefenseModule;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 이동 계열 안티치트 리스너.
 * <ul>
 *   <li>{@link DefenseModule#ANTI_FLY}: 공중 비행, 글라이드, 에어점프 감지 및 위치 복귀</li>
 *   <li>{@link DefenseModule#ANTI_SPEED}: 수평 이동 속도 초과(Speed/BHop) 감지 및 위치 복귀</li>
 *   <li>{@link DefenseModule#ANTI_NOFALL}: 낙하 거리 스푸핑(NoFall) 감지 및 실제 낙하 데미지 적용</li>
 *   <li>{@link DefenseModule#ANTI_JESUS}: 물/용암 위 수상 보행(Jesus/WaterWalk) 감지 및 차단</li>
 *   <li>{@link DefenseModule#ANTI_TIMER}: 클라이언트 틱 가속(Timer) 감지 및 차단</li>
 *   <li>{@link DefenseModule#ANTI_PHASE}: 고체 벽 관통(Phase/NoClip) 감지 및 위치 복귀</li>
 *   <li>{@link DefenseModule#ANTI_STEP}: 스텝/하이점프(Step/HighJump) 감지 및 위치 복귀</li>
 *   <li>{@link DefenseModule#ANTI_ELYTRA}: 겉날개 비정상 비행(ElytraFly) 감지 및 차단</li>
 *   <li>{@link DefenseModule#ANTI_VELOCITY}: 안티 넉백(Anti-KB/Velocity) 감지</li>
 * </ul>
 */
public final class MovementAntiCheatListener implements Listener, AutoCloseable {

    private final SecurityManager securityManager;
    private final ViolationTracker violationTracker;
    private final AntiCheatConfig config;
    private final Map<UUID, MovementState> states = new ConcurrentHashMap<>();

    public MovementAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker) {
        this.securityManager = securityManager;
        this.violationTracker = violationTracker;
        this.config = violationTracker.getConfig();
    }

    static final class MovementState {
        Location lastSafeLocation;
        int airTicks;
        int speedBuffer;
        int jesusTicks;
        int elytraAscendTicks;
        double trackedFallDistance;
        double lastDeltaY;
        long lastMoveTimeMs;
        long graceUntilMs;
        long fireworkGraceUntilMs;
        final Deque<Long> moveTimestamps = new ArrayDeque<>();

        // Velocity(Anti-KB) 추적
        double pendingKbX;
        double pendingKbZ;
        double pendingKbMag;
        double observedKbProgress;
        int pendingKbTicks;
        long pendingKbExpiresMs;

        void grantGrace(long now, long durationMs) {
            graceUntilMs = Math.max(graceUntilMs, now + durationMs);
            airTicks = 0;
            speedBuffer = 0;
            jesusTicks = 0;
            elytraAscendTicks = 0;
            trackedFallDistance = 0.0;
        }

        void clearPendingKb() {
            pendingKbMag = 0.0;
            pendingKbTicks = 0;
            observedKbProgress = 0.0;
        }
    }

    private boolean isModuleEnabled(DefenseModule module) {
        return securityManager.getModuleManager() != null
                && securityManager.getModuleManager().isEnabled(module);
    }

    private boolean isBasicExempt(Player player) {
        if (player == null) return true;
        if (player.hasPermission("l7defense.admin") || player.hasPermission("l7defense.bypass.anticheat")) return true;
        GameMode gm = player.getGameMode();
        if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR) return true;
        return player.isDead() || player.isSleeping() || player.isInsideVehicle()
                || player.getAllowFlight() || player.isFlying() || player.isRiptiding();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (event.getPlayer() != null) {
            MovementState state = states.computeIfAbsent(event.getPlayer().getUniqueId(), k -> new MovementState());
            state.grantGrace(System.currentTimeMillis(), 3000L);
            state.lastSafeLocation = event.getPlayer().getLocation();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (event.getPlayer() != null) {
            MovementState state = states.computeIfAbsent(event.getPlayer().getUniqueId(), k -> new MovementState());
            state.grantGrace(System.currentTimeMillis(), 2500L);
            state.clearPendingKb();
            if (event.getTo() != null) {
                state.lastSafeLocation = event.getTo().clone();
            }
            state.moveTimestamps.clear();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        if (event.getPlayer() != null) {
            MovementState state = states.computeIfAbsent(event.getPlayer().getUniqueId(), k -> new MovementState());
            state.grantGrace(System.currentTimeMillis(), 3000L);
            state.clearPendingKb();
            state.lastSafeLocation = event.getRespawnLocation();
            state.moveTimestamps.clear();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVelocity(PlayerVelocityEvent event) {
        Player player = event.getPlayer();
        if (player == null) return;
        long now = System.currentTimeMillis();
        MovementState state = states.computeIfAbsent(player.getUniqueId(), k -> new MovementState());
        state.grantGrace(now, 2000L);

        if (isModuleEnabled(DefenseModule.ANTI_VELOCITY) && !isBasicExempt(player) && !player.isGliding()) {
            Vector vel = event.getVelocity();
            if (vel != null) {
                double mag = Math.hypot(vel.getX(), vel.getZ());
                if (mag >= 0.25) {
                    state.pendingKbX = vel.getX();
                    state.pendingKbZ = vel.getZ();
                    state.pendingKbMag = mag;
                    state.observedKbProgress = 0.0;
                    state.pendingKbTicks = 0;
                    state.pendingKbExpiresMs = now + 500L;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            MovementState state = states.computeIfAbsent(player.getUniqueId(), k -> new MovementState());
            state.grantGrace(System.currentTimeMillis(), 1200L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleExit(VehicleExitEvent event) {
        Entity exited = event.getExited();
        if (exited instanceof Player player) {
            MovementState state = states.computeIfAbsent(player.getUniqueId(), k -> new MovementState());
            state.grantGrace(System.currentTimeMillis(), 1500L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onToggleGlide(EntityToggleGlideEvent event) {
        if (event.getEntity() instanceof Player player) {
            MovementState state = states.computeIfAbsent(player.getUniqueId(), k -> new MovementState());
            state.grantGrace(System.currentTimeMillis(), 2000L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFireworkBoost(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        if (player == null || !player.isGliding()) return;
        ItemStack item = event.getItem();
        if (item != null && item.getType() == Material.FIREWORK_ROCKET) {
            MovementState state = states.computeIfAbsent(player.getUniqueId(), k -> new MovementState());
            state.fireworkGraceUntilMs = System.currentTimeMillis() + 4500L;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        if (event.getPlayer() != null) {
            MovementState state = states.computeIfAbsent(event.getPlayer().getUniqueId(), k -> new MovementState());
            state.grantGrace(System.currentTimeMillis(), 2000L);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            states.remove(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event instanceof PlayerTeleportEvent) return;
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from == null || to == null || from.getWorld() == null || from.getWorld() != to.getWorld()) return;

        Player player = event.getPlayer();
        if (isBasicExempt(player)) return;

        long now = System.currentTimeMillis();
        MovementState state = states.computeIfAbsent(player.getUniqueId(), k -> new MovementState());
        if (state.lastSafeLocation == null) {
            state.lastSafeLocation = from.clone();
        }

        double dx = to.getX() - from.getX();
        double dy = to.getY() - from.getY();
        double dz = to.getZ() - from.getZ();
        double horizDist = Math.hypot(dx, dz);

        // 0. ElytraFly 체크 (겉날개 활강 중에는 일반 Fly/Speed 대신 ElytraFly 검사 수행)
        if (player.isGliding()) {
            long elapsedMs = state.lastMoveTimeMs > 0 ? Math.max(1L, now - state.lastMoveTimeMs) : 50L;
            state.lastMoveTimeMs = now;
            if (isModuleEnabled(DefenseModule.ANTI_ELYTRA)
                    && now >= state.graceUntilMs
                    && now >= state.fireworkGraceUntilMs) {
                checkElytraFlyHack(event, player, state, horizDist, dy, to.getPitch(), elapsedMs);
            }
            state.lastDeltaY = dy;
            return;
        }

        boolean checkFly = isModuleEnabled(DefenseModule.ANTI_FLY);
        boolean checkSpeed = isModuleEnabled(DefenseModule.ANTI_SPEED);
        boolean checkNoFall = isModuleEnabled(DefenseModule.ANTI_NOFALL);
        boolean checkJesus = isModuleEnabled(DefenseModule.ANTI_JESUS);
        boolean checkTimer = isModuleEnabled(DefenseModule.ANTI_TIMER);
        boolean checkPhase = isModuleEnabled(DefenseModule.ANTI_PHASE);
        boolean checkStep = isModuleEnabled(DefenseModule.ANTI_STEP);
        boolean checkVelocity = isModuleEnabled(DefenseModule.ANTI_VELOCITY);
        if (!checkFly && !checkSpeed && !checkNoFall && !checkJesus && !checkTimer
                && !checkPhase && !checkStep && !checkVelocity) {
            return;
        }

        boolean inGrace = now < state.graceUntilMs;

        // 1. Timer 체크 (이동 패킷 빈도 검사)
        if (checkTimer && !inGrace && (horizDist > 1e-4 || Math.abs(dy) > 1e-4)) {
            if (checkTimerHack(event, player, state, now)) {
                return;
            }
        }

        // 2. Velocity (Anti-KB) 체크 (넉백 유예 시간 중에도 동작)
        if (checkVelocity && state.pendingKbMag > 0.0) {
            EnvironmentInfo kbEnv = inspectEnvironment(from);
            checkVelocityHack(player, state, from, kbEnv, dx, dz, now);
        }

        // 위치 변동이 없으면(단순 고개 회전) 나머지 이동 검사 생략
        if (horizDist < 1e-4 && Math.abs(dy) < 1e-4) {
            return;
        }

        EnvironmentInfo env = inspectEnvironment(to);

        // 착지 판정 및 안전한 위치 갱신
        if (env.hasSolidSupport) {
            if (checkNoFall && !inGrace && !env.negatesFallDamage
                    && !player.hasPotionEffect(PotionEffectType.SLOW_FALLING)
                    && !player.hasPotionEffect(PotionEffectType.LEVITATION)) {
                checkNoFallHack(player, state);
            }
            state.airTicks = 0;
            state.trackedFallDistance = 0.0;
            if (!env.inLiquid) {
                state.lastSafeLocation = to.clone();
            }
        } else if (env.inLiquid || env.onClimbable || env.inSlowingBlock) {
            state.airTicks = 0;
            state.trackedFallDistance = 0.0;
        } else {
            state.airTicks++;
            if (dy < 0) {
                state.trackedFallDistance += (-dy);
            } else if (dy > 0) {
                state.trackedFallDistance = 0.0;
            }
        }

        long elapsedMs = state.lastMoveTimeMs > 0 ? Math.max(1L, now - state.lastMoveTimeMs) : 50L;
        state.lastMoveTimeMs = now;

        if (inGrace) {
            state.lastDeltaY = dy;
            return;
        }

        // 3. Phase / NoClip (고체 벽 관통) 체크
        if (checkPhase && horizDist > 0.15) {
            if (checkPhaseHack(event, player, from, to)) {
                state.lastDeltaY = dy;
                return;
            }
        }

        // 4. Step / HighJump (비정상 단차/높이 점프) 체크
        if (checkStep && dy > 0.55 && !env.onClimbable && !env.inLiquid) {
            if (checkStepHack(event, player, state, env, dy)) {
                state.lastDeltaY = dy;
                return;
            }
        }

        // 5. Fly / Glide / AirJump 체크
        if (checkFly && !env.hasSolidSupport && !env.inLiquid && !env.onClimbable && !env.inSlowingBlock) {
            if (checkFlyHack(event, player, state, dy)) {
                state.lastDeltaY = dy;
                return;
            }
        }

        // 6. Jesus (WaterWalk) 체크
        if (checkJesus) {
            if (checkJesusHack(event, player, state, env, horizDist, dy)) {
                state.lastDeltaY = dy;
                return;
            }
        }

        // 7. Speed 체크
        if (checkSpeed && horizDist > 0.25) {
            checkSpeedHack(event, player, state, env, horizDist, elapsedMs);
        }

        state.lastDeltaY = dy;
    }

    private void checkVelocityHack(Player player, MovementState state, Location from,
                                   EnvironmentInfo env, double dx, double dz, long now) {
        if (now > state.pendingKbExpiresMs || env.inLiquid || env.inSlowingBlock || env.onClimbable) {
            state.clearPendingKb();
            return;
        }
        double dirX = state.pendingKbX / state.pendingKbMag;
        double dirZ = state.pendingKbZ / state.pendingKbMag;
        double projected = dx * dirX + dz * dirZ;
        if (projected > state.observedKbProgress) {
            state.observedKbProgress = projected;
        }
        state.pendingKbTicks++;

        if (state.pendingKbTicks >= 4) {
            double minExpected = state.pendingKbMag * config.getVelocityMinRatio();
            if (state.observedKbProgress < minExpected && !isWallInDirection(from, dirX, dirZ)) {
                String reason = String.format(Locale.ROOT, "안티 넉백(Velocity) 감지 (실제 밀림: %.3f < 최소 기대: %.3f)",
                        state.observedKbProgress, minExpected);
                violationTracker.recordViolation(player, DefenseModule.ANTI_VELOCITY, 1, reason);
            }
            state.clearPendingKb();
        }
    }

    private boolean isWallInDirection(Location from, double dirX, double dirZ) {
        World world = from.getWorld();
        if (world == null) return true;
        int tx = (int) Math.floor(from.getX() + dirX * 0.8);
        int ty = from.getBlockY();
        int tz = (int) Math.floor(from.getZ() + dirZ * 0.8);
        return world.getBlockAt(tx, ty, tz).getType().isSolid()
                || world.getBlockAt(tx, ty + 1, tz).getType().isSolid();
    }

    private boolean checkPhaseHack(PlayerMoveEvent event, Player player, Location from, Location to) {
        if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()) {
            return false;
        }
        World world = to.getWorld();
        if (world == null) return false;
        Material feetMat = world.getBlockAt(to.getBlockX(), to.getBlockY(), to.getBlockZ()).getType();
        Material headMat = world.getBlockAt(to.getBlockX(), to.getBlockY() + 1, to.getBlockZ()).getType();

        if (isFullPhaseBlockingMaterial(feetMat) && isFullPhaseBlockingMaterial(headMat)) {
            if (config.isCancelActions()) {
                event.setTo(from);
            }
            String reason = String.format(Locale.ROOT, "벽 뚫기(Phase/NoClip) 감지 (%s 내부 관통)", feetMat.name());
            violationTracker.recordViolation(player, DefenseModule.ANTI_PHASE, 1, reason);
            return true;
        }
        return false;
    }

    private boolean checkStepHack(PlayerMoveEvent event, Player player, MovementState state,
                                  EnvironmentInfo env, double dy) {
        if (player.hasPotionEffect(PotionEffectType.LEVITATION) || env.negatesFallDamage) {
            return false;
        }
        int jumpAmp = getPotionAmplifier(player, PotionEffectType.JUMP);
        double maxAllowedStep = config.getMaxStepHeight() + (jumpAmp >= 0 ? (jumpAmp + 1) * 0.14 : 0.0);

        if (dy > maxAllowedStep) {
            if (config.isCancelActions()) {
                Location setback = (state.lastSafeLocation != null
                        && state.lastSafeLocation.getWorld() == event.getFrom().getWorld())
                        ? state.lastSafeLocation.clone()
                        : event.getFrom();
                event.setTo(setback);
            }
            String reason = String.format(Locale.ROOT, "스텝/하이점프(Step) 감지 (단일 틱 상승: %.2fm > %.2fm)",
                    dy, maxAllowedStep);
            violationTracker.recordViolation(player, DefenseModule.ANTI_STEP, 1, reason);
            return true;
        }
        return false;
    }

    private void checkElytraFlyHack(PlayerMoveEvent event, Player player, MovementState state,
                                    double horizDist, double dy, float pitch, long elapsedMs) {
        double maxElytraSpeed = config.getMaxElytraHorizontalSpeed();
        if (elapsedMs > 70L) {
            maxElytraSpeed *= Math.min(2.0, elapsedMs / 50.0);
        }

        if (horizDist > maxElytraSpeed) {
            if (config.isCancelActions()) {
                event.setTo(event.getFrom());
            }
            String reason = String.format(Locale.ROOT, "겉날개 과속(ElytraFly) 감지 (속도: %.2f > %.2f)", horizDist, maxElytraSpeed);
            violationTracker.recordViolation(player, DefenseModule.ANTI_ELYTRA, 1, reason);
            return;
        }

        // 급강하 반동 없이 수평/하향 시선으로 지속 상승하는 겉날개 비행 핵
        if (dy > 0.35 && pitch > -10.0f) {
            state.elytraAscendTicks++;
            if (state.elytraAscendTicks >= 5) {
                if (config.isCancelActions()) {
                    event.setTo(event.getFrom());
                }
                String reason = String.format(Locale.ROOT, "겉날개 무폭죽 상승(ElytraFly) 감지 (연속 %d틱, dY=%.2f)",
                        state.elytraAscendTicks, dy);
                violationTracker.recordViolation(player, DefenseModule.ANTI_ELYTRA, 1, reason);
                state.elytraAscendTicks = 0;
            }
        } else {
            state.elytraAscendTicks = 0;
        }
    }

    private boolean checkTimerHack(PlayerMoveEvent event, Player player, MovementState state, long now) {
        Deque<Long> ts = state.moveTimestamps;
        while (!ts.isEmpty() && now - ts.peekFirst() > 2000L) {
            ts.pollFirst();
        }
        ts.addLast(now);

        int limitInTwoSec = config.getMaxMovePacketsPerSec() * 2;
        if (ts.size() > limitInTwoSec) {
            double pps = ts.size() / 2.0;
            ts.clear();
            if (config.isCancelActions()) {
                event.setTo(event.getFrom());
            }
            String reason = String.format(Locale.ROOT, "타이머 핵 감지 (이동 패킷 %.1f/s > %d/s)", pps, config.getMaxMovePacketsPerSec());
            violationTracker.recordViolation(player, DefenseModule.ANTI_TIMER, 2, reason);
            return true;
        }
        return false;
    }

    private boolean checkFlyHack(PlayerMoveEvent event, Player player, MovementState state, double dy) {
        if (player.hasPotionEffect(PotionEffectType.LEVITATION)
                || player.hasPotionEffect(PotionEffectType.SLOW_FALLING)) {
            return false;
        }

        int jumpBoostAmp = getPotionAmplifier(player, PotionEffectType.JUMP);
        int allowedAscendTicks = config.getMaxAirAscendTicks() + (jumpBoostAmp >= 0 ? (jumpBoostAmp + 1) * 3 : 0);

        boolean invalidAscend = state.airTicks > allowedAscendTicks && dy > 0.05;
        boolean invalidHover = state.airTicks > config.getMaxAirTicks() && dy >= -0.08;

        if (invalidAscend || invalidHover) {
            if (config.isCancelActions() && state.lastSafeLocation != null
                    && state.lastSafeLocation.getWorld() == event.getFrom().getWorld()) {
                event.setTo(state.lastSafeLocation.clone());
                state.airTicks = 0;
            }
            String type = invalidAscend ? "공중 상승(Fly/AirJump)" : "중력 무시 체공(Hover/Glide)";
            String reason = String.format(Locale.ROOT, "비행 핵 감지: %s (airTicks=%d, dY=%.3f)", type, state.airTicks, dy);
            violationTracker.recordViolation(player, DefenseModule.ANTI_FLY, 1, reason);
            return true;
        }
        return false;
    }

    private void checkNoFallHack(Player player, MovementState state) {
        double tracked = state.trackedFallDistance;
        if (tracked < 4.0) return;

        float reported = player.getFallDistance();
        if (reported < tracked * 0.5) {
            int featherLevel = getBootsEnchantLevel(player, Enchantment.PROTECTION_FALL);
            double expectedDamage = calculateExpectedFallDamage(tracked, featherLevel);
            if (config.isCancelActions() && expectedDamage > 0.0) {
                player.damage(expectedDamage);
            }
            String reason = String.format(Locale.ROOT, "낙하 데미지 무시(NoFall) 감지 (실제 낙하: %.1fm, 보고: %.1fm)", tracked, reported);
            violationTracker.recordViolation(player, DefenseModule.ANTI_NOFALL, 1, reason);
        }
    }

    private boolean checkJesusHack(PlayerMoveEvent event, Player player, MovementState state,
                                   EnvironmentInfo env, double horizDist, double dy) {
        if (!env.onLiquidSurface || env.hasSolidSupport || player.isSwimming()) {
            state.jesusTicks = 0;
            return false;
        }
        if (getBootsEnchantLevel(player, Enchantment.FROST_WALKER) > 0) {
            state.jesusTicks = 0;
            return false;
        }

        if (horizDist > 0.12 && Math.abs(dy) < 0.035) {
            state.jesusTicks++;
            if (state.jesusTicks >= config.getJesusTicksThreshold()) {
                if (config.isCancelActions()) {
                    event.setTo(event.getFrom());
                }
                String reason = String.format(Locale.ROOT, "수상 보행(Jesus) 감지 (연속 %d틱, dY=%.4f)", state.jesusTicks, dy);
                violationTracker.recordViolation(player, DefenseModule.ANTI_JESUS, 1, reason);
                state.jesusTicks = Math.max(0, state.jesusTicks - 2);
                return true;
            }
        } else {
            state.jesusTicks = 0;
        }
        return false;
    }

    private void checkSpeedHack(PlayerMoveEvent event, Player player, MovementState state,
                                EnvironmentInfo env, double horizDist, long elapsedMs) {
        int speedAmp = getPotionAmplifier(player, PotionEffectType.SPEED);
        int soulSpeedLevel = getBootsEnchantLevel(player, Enchantment.SOUL_SPEED);
        int depthStriderLevel = getBootsEnchantLevel(player, Enchantment.DEPTH_STRIDER);
        boolean hasDolphin = player.hasPotionEffect(PotionEffectType.DOLPHINS_GRACE);

        double maxAllowed = calculateMaxHorizontalSpeed(
                config.getBaseMaxHorizontalSpeed(),
                player.getWalkSpeed(),
                speedAmp,
                env.onIce,
                env.onSoulBlock ? soulSpeedLevel : 0,
                env.inLiquid ? depthStriderLevel : 0,
                env.inLiquid && hasDolphin,
                env.hasCeiling,
                elapsedMs
        );

        if (horizDist > maxAllowed) {
            state.speedBuffer++;
            if (state.speedBuffer >= 2) {
                if (config.isCancelActions()) {
                    Location setback = (state.lastSafeLocation != null
                            && state.lastSafeLocation.getWorld() == event.getFrom().getWorld())
                            ? state.lastSafeLocation.clone()
                            : event.getFrom();
                    event.setTo(setback);
                }
                String reason = String.format(Locale.ROOT, "스피드 핵 감지 (이동: %.2f블록/틱 > 허용: %.2f)", horizDist, maxAllowed);
                violationTracker.recordViolation(player, DefenseModule.ANTI_SPEED, 1, reason);
                state.speedBuffer = 0;
            }
        } else if (state.speedBuffer > 0) {
            state.speedBuffer--;
        }
    }

    // ─── 순수 계산 헬퍼 (단위 테스트 가능) ─────────────────────────────

    static double calculateMaxHorizontalSpeed(
            double baseSpeed,
            float walkSpeed,
            int speedPotionAmp,
            boolean onIce,
            int activeSoulSpeedLevel,
            int activeDepthStriderLevel,
            boolean activeDolphinGrace,
            boolean hasCeiling,
            long elapsedMs) {
        double max = baseSpeed;
        if (walkSpeed > 0.2f) {
            max *= (walkSpeed / 0.2f);
        }
        if (speedPotionAmp >= 0) {
            max *= (1.0 + 0.22 * (speedPotionAmp + 1));
        }
        if (onIce) {
            max *= 1.65;
        }
        if (activeSoulSpeedLevel > 0) {
            max *= (1.0 + 0.20 * activeSoulSpeedLevel);
        }
        if (activeDepthStriderLevel > 0) {
            max *= (1.0 + 0.15 * activeDepthStriderLevel);
        }
        if (activeDolphinGrace) {
            max *= 1.80;
        }
        if (hasCeiling) {
            max *= 1.35;
        }
        if (elapsedMs > 70L) {
            double lagFactor = Math.min(2.0, elapsedMs / 50.0);
            max *= lagFactor;
        }
        return max;
    }

    static double calculateExpectedFallDamage(double fallDistance, int featherFallingLevel) {
        if (fallDistance <= 3.0) return 0.0;
        double raw = fallDistance - 3.0;
        double reduction = Math.min(0.80, Math.max(0, featherFallingLevel) * 0.12);
        return Math.max(0.5, raw * (1.0 - reduction));
    }

    static boolean isFullPhaseBlockingMaterial(Material mat) {
        if (mat == null || mat.isAir() || !mat.isOccluding()) return false;
        if (mat.hasGravity()) return false; // 모래/자갈 낙하 끼임 오탐 방지
        String name = mat.name();
        return !name.contains("DOOR") && !name.contains("GATE") && !name.contains("PISTON")
                && !name.contains("SHULKER") && !name.contains("SLAB") && !name.contains("STAIRS");
    }

    private static int getPotionAmplifier(Player player, PotionEffectType type) {
        PotionEffect effect = player.getPotionEffect(type);
        return effect != null ? effect.getAmplifier() : -1;
    }

    private static int getBootsEnchantLevel(Player player, Enchantment enchant) {
        if (player.getInventory() == null) return 0;
        ItemStack boots = player.getInventory().getBoots();
        if (boots == null || boots.getType().isAir()) return 0;
        return boots.getEnchantmentLevel(enchant);
    }

    // ─── 주변 블록 환경 스캔 ────────────────────────────────────────────

    static final class EnvironmentInfo {
        boolean hasSolidSupport;
        boolean inLiquid;
        boolean onLiquidSurface;
        boolean onClimbable;
        boolean inSlowingBlock;
        boolean onIce;
        boolean onSoulBlock;
        boolean hasCeiling;
        boolean negatesFallDamage;
    }

    private EnvironmentInfo inspectEnvironment(Location loc) {
        EnvironmentInfo info = new EnvironmentInfo();
        World world = loc.getWorld();
        if (world == null) return info;

        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();

        boolean liquidBelow = false;
        boolean liquidAtFeet = false;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Block below = world.getBlockAt(bx + dx, by - 1, bz + dz);
                Block feet = world.getBlockAt(bx + dx, by, bz + dz);

                Material belowType = below.getType();
                Material feetType = feet.getType();

                if (belowType.isSolid() && !belowType.isAir()) {
                    info.hasSolidSupport = true;
                }
                if (belowType == Material.LILY_PAD || feetType == Material.LILY_PAD) {
                    info.hasSolidSupport = true;
                }
                if (feet.isLiquid()) {
                    liquidAtFeet = true;
                    info.inLiquid = true;
                    info.negatesFallDamage = true;
                }
                if (below.isLiquid()) {
                    liquidBelow = true;
                    info.negatesFallDamage = true;
                }
                if (isClimbable(feetType) || isClimbable(belowType)) {
                    info.onClimbable = true;
                    info.negatesFallDamage = true;
                }
                if (isSlowingBlock(feetType) || isSlowingBlock(belowType)) {
                    info.inSlowingBlock = true;
                    info.negatesFallDamage = true;
                }
                if (isIce(belowType)) {
                    info.onIce = true;
                }
                if (belowType == Material.SOUL_SAND || belowType == Material.SOUL_SOIL) {
                    info.onSoulBlock = true;
                }
                if (isFallSafeBlock(belowType) || isFallSafeBlock(feetType)) {
                    info.negatesFallDamage = true;
                }
            }
        }

        info.onLiquidSurface = liquidBelow && !liquidAtFeet;

        Block aboveHead = world.getBlockAt(bx, by + 2, bz);
        if (aboveHead.getType().isSolid()) {
            info.hasCeiling = true;
        }
        return info;
    }

    private static boolean isClimbable(Material mat) {
        return mat == Material.LADDER || mat == Material.VINE || mat == Material.SCAFFOLDING
                || mat == Material.TWISTING_VINES || mat == Material.TWISTING_VINES_PLANT
                || mat == Material.WEEPING_VINES || mat == Material.WEEPING_VINES_PLANT
                || mat == Material.CAVE_VINES || mat == Material.CAVE_VINES_PLANT;
    }

    private static boolean isSlowingBlock(Material mat) {
        return mat == Material.COBWEB || mat == Material.SWEET_BERRY_BUSH
                || mat == Material.POWDER_SNOW || mat == Material.BUBBLE_COLUMN;
    }

    private static boolean isIce(Material mat) {
        return mat == Material.ICE || mat == Material.PACKED_ICE
                || mat == Material.BLUE_ICE || mat == Material.FROSTED_ICE;
    }

    private static boolean isFallSafeBlock(Material mat) {
        return mat == Material.SLIME_BLOCK || mat == Material.HONEY_BLOCK
                || mat == Material.HAY_BLOCK || mat == Material.WATER
                || mat == Material.COBWEB || mat == Material.SWEET_BERRY_BUSH
                || mat == Material.POWDER_SNOW || mat.name().endsWith("_BED");
    }

    @Override
    public void close() {
        states.clear();
    }
}
