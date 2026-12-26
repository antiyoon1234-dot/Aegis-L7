package com.l7defense.anticheat;

import com.l7defense.manager.SecurityManager;
import com.l7defense.module.DefenseModule;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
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
import java.util.Collection;
import java.util.Deque;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 이동 계열 안티치트 리스너 (9종 체크).
 * - SafePosition(UUID 기반) 사용으로 World/CraftWorld 강참조 메모리 누수 원천 차단
 * - onQuit(MONITOR) 및 player.isOnline() 가드로 퇴장 후 이벤트 재삽입 누수 방지
 * - 넉백이 실제로 발생하는 데미지 원인에만 이동 유예 적용 (독/기아/화염 중 Fly 우회 차단)
 * - 미로드 청크 동기 로딩 방지를 위한 청크 로드 여부 검사
 */
public final class MovementAntiCheatListener implements Listener, AutoCloseable {

    private static final Set<EntityDamageEvent.DamageCause> KNOCKBACK_DAMAGE_CAUSES = EnumSet.of(
            EntityDamageEvent.DamageCause.ENTITY_ATTACK,
            EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK,
            EntityDamageEvent.DamageCause.PROJECTILE,
            EntityDamageEvent.DamageCause.ENTITY_EXPLOSION,
            EntityDamageEvent.DamageCause.BLOCK_EXPLOSION,
            EntityDamageEvent.DamageCause.FALLING_BLOCK,
            EntityDamageEvent.DamageCause.THORNS,
            EntityDamageEvent.DamageCause.SONIC_BOOM,
            EntityDamageEvent.DamageCause.LIGHTNING,
            EntityDamageEvent.DamageCause.CUSTOM
    );

    private final SecurityManager securityManager;
    private final ViolationTracker violationTracker;
    private final AntiCheatConfig config;
    private final LongSupplier clock;
    private final Map<UUID, MovementState> states = new ConcurrentHashMap<>();

    public MovementAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker) {
        this(securityManager, violationTracker, System::currentTimeMillis);
    }

    public MovementAntiCheatListener(SecurityManager securityManager, ViolationTracker violationTracker, LongSupplier clock) {
        this.securityManager = securityManager;
        this.violationTracker = violationTracker;
        this.config = violationTracker.getConfig();
        this.clock = clock != null ? clock : System::currentTimeMillis;
    }

    /** 리로드 직후 이미 접속 중인 플레이어들에게 짧은 유예 기간과 안전 위치를 시드합니다. */
    public void seedOnlinePlayers(Collection<? extends Player> players, long graceMs) {
        if (players == null) return;
        long now = clock.getAsLong();
        for (Player p : players) {
            if (p == null || !p.isOnline()) continue;
            MovementState state = states.computeIfAbsent(p.getUniqueId(), k -> new MovementState());
            synchronized (state) {
                state.grantGrace(now, graceMs);
                SafePosition pos = SafePosition.from(p.getLocation());
                if (pos != null) state.lastSafePosition = pos;
            }
        }
    }

    static final class MovementState {
        SafePosition lastSafePosition;
        int airTicks;
        int speedBuffer;
        int jesusTicks;
        int elytraAscendTicks;
        double trackedFallDistance;
        double maxObservedFallDistance;
        double lastDeltaY;
        long lastMoveTimeMs;
        long lastFallDamageMs;
        long graceUntilMs;
        long fireworkGraceUntilMs;
        long iceGraceUntilMs;
        long handRaisedSinceMs;
        int noSlowBuffer;
        long lastBadPacketMs;
        final Deque<Long> moveTimestamps = new ArrayDeque<>();

        // Velocity(Anti-KB) 추적
        double pendingKbX;
        double pendingKbZ;
        double pendingKbMag;
        double observedKbProgress;
        int pendingKbTicks;
        long pendingKbStartMs;
        long pendingKbExpiresMs;

        void grantGrace(long now, long durationMs) {
            graceUntilMs = Math.max(graceUntilMs, now + durationMs);
            airTicks = 0;
            speedBuffer = 0;
            jesusTicks = 0;
            elytraAscendTicks = 0;
            handRaisedSinceMs = 0L;
            noSlowBuffer = 0;
            trackedFallDistance = 0.0;
            maxObservedFallDistance = 0.0;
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
        if (player == null || !player.isOnline()) return true;
        if (player.hasPermission("l7defense.admin") || player.hasPermission("l7defense.bypass.anticheat")) return true;
        if (config.isExemptBedrock() && ServerHealthGuard.isBedrockPlayer(player)) return true;
        GameMode gm = player.getGameMode();
        if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR) return true;
        return player.isDead() || player.isSleeping() || player.isInsideVehicle()
                || player.getAllowFlight() || player.isFlying() || player.isRiptiding();
    }

    private MovementState getOnlineState(Player player) {
        if (player == null || !player.isOnline()) return null;
        return states.computeIfAbsent(player.getUniqueId(), k -> new MovementState());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        if (p == null) return;
        MovementState state = states.computeIfAbsent(p.getUniqueId(), k -> new MovementState());
        synchronized (state) {
            state.grantGrace(clock.getAsLong(), 3000L);
            SafePosition pos = SafePosition.from(p.getLocation());
            if (pos != null) state.lastSafePosition = pos;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        MovementState state = getOnlineState(event.getPlayer());
        if (state == null) return;
        synchronized (state) {
            state.grantGrace(clock.getAsLong(), 2500L);
            state.clearPendingKb();
            SafePosition pos = SafePosition.from(event.getTo());
            if (pos != null) state.lastSafePosition = pos;
            state.moveTimestamps.clear();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        MovementState state = getOnlineState(event.getPlayer());
        if (state == null) return;
        synchronized (state) {
            state.grantGrace(clock.getAsLong(), 3000L);
            state.clearPendingKb();
            SafePosition pos = SafePosition.from(event.getRespawnLocation());
            if (pos != null) state.lastSafePosition = pos;
            state.moveTimestamps.clear();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVelocity(PlayerVelocityEvent event) {
        Player player = event.getPlayer();
        MovementState state = getOnlineState(player);
        if (state == null) return;
        long now = clock.getAsLong();
        synchronized (state) {
            state.grantGrace(now, 2000L);
            if (isModuleEnabled(DefenseModule.ANTI_VELOCITY) && !isBasicExempt(player) && !player.isGliding()) {
                Vector vel = event.getVelocity();
                if (vel != null) {
                    double mag = Math.hypot(vel.getX(), vel.getZ());
                    if (mag >= 0.35) {
                        state.pendingKbX = vel.getX();
                        state.pendingKbZ = vel.getZ();
                        state.pendingKbMag = mag;
                        state.observedKbProgress = 0.0;
                        state.pendingKbTicks = 0;
                        int ping = Math.min(300, Math.max(0, player.getPing()));
                        state.pendingKbStartMs = now + Math.max(50L, ping);
                        state.pendingKbExpiresMs = now + 1000L + (ping * 3L);
                    }
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            if (event.getCause() == EntityDamageEvent.DamageCause.FALL) {
                MovementState state = getOnlineState(player);
                if (state != null) {
                    synchronized (state) {
                        state.lastFallDamageMs = clock.getAsLong();
                    }
                }
                return;
            }
            if (!KNOCKBACK_DAMAGE_CAUSES.contains(event.getCause())) return;
            MovementState state = getOnlineState(player);
            if (state == null) return;
            synchronized (state) {
                state.grantGrace(clock.getAsLong(), 1200L);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleExit(VehicleExitEvent event) {
        Entity exited = event.getExited();
        if (exited instanceof Player player) {
            MovementState state = getOnlineState(player);
            if (state == null) return;
            synchronized (state) {
                state.grantGrace(clock.getAsLong(), 1500L);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onToggleGlide(EntityToggleGlideEvent event) {
        if (event.getEntity() instanceof Player player) {
            MovementState state = getOnlineState(player);
            if (state == null) return;
            synchronized (state) {
                state.grantGrace(clock.getAsLong(), 2000L);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFireworkBoost(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        if (player == null || !player.isOnline() || !player.isGliding()) return;
        ItemStack item = event.getItem();
        if (item != null && item.getType() == Material.FIREWORK_ROCKET) {
            MovementState state = getOnlineState(player);
            if (state == null) return;
            synchronized (state) {
                state.fireworkGraceUntilMs = clock.getAsLong() + 4500L;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        MovementState state = getOnlineState(event.getPlayer());
        if (state == null) return;
        synchronized (state) {
            state.grantGrace(clock.getAsLong(), 2000L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        MovementState state = getOnlineState(player);
        if (state == null || event.getBlockPlaced() == null || player.getLocation() == null) return;
        Location pLoc = player.getLocation();
        Block placed = event.getBlockPlaced();
        if (Math.abs(placed.getX() - pLoc.getBlockX()) <= 1
                && Math.abs(placed.getZ() - pLoc.getBlockZ()) <= 1
                && placed.getY() >= pLoc.getBlockY() - 2
                && placed.getY() <= pLoc.getBlockY()) {
            synchronized (state) {
                state.grantGrace(clock.getAsLong(), 600L);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRiptide(org.bukkit.event.player.PlayerRiptideEvent event) {
        MovementState state = getOnlineState(event.getPlayer());
        if (state == null) return;
        synchronized (state) {
            state.grantGrace(clock.getAsLong(), 2500L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBedLeave(org.bukkit.event.player.PlayerBedLeaveEvent event) {
        MovementState state = getOnlineState(event.getPlayer());
        if (state == null) return;
        synchronized (state) {
            state.grantGrace(clock.getAsLong(), 1200L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(org.bukkit.event.block.BlockPistonExtendEvent event) {
        grantPistonGrace(event.getBlock(), event.getBlocks());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(org.bukkit.event.block.BlockPistonRetractEvent event) {
        grantPistonGrace(event.getBlock(), event.getBlocks());
    }

    private void grantPistonGrace(Block piston, java.util.List<Block> movedBlocks) {
        if (piston == null || piston.getWorld() == null) return;
        World world = piston.getWorld();
        java.util.List<Player> players;
        try {
            players = world.getPlayers();
        } catch (Throwable ignored) {
            return;
        }
        if (players == null || players.isEmpty()) return;
        long now = clock.getAsLong();
        Location pistonLoc = piston.getLocation();
        for (Player p : players) {
            if (p == null || !p.isOnline()) continue;
            Location pLoc = p.getLocation();
            if (pLoc == null || pLoc.getWorld() != world) continue;
            boolean near = pistonLoc != null && pLoc.distanceSquared(pistonLoc) <= 16.0;
            if (!near && movedBlocks != null) {
                for (Block b : movedBlocks) {
                    if (b != null && b.getLocation() != null && pLoc.distanceSquared(b.getLocation()) <= 16.0) {
                        near = true;
                        break;
                    }
                }
            }
            if (near) {
                MovementState state = getOnlineState(p);
                if (state != null) {
                    synchronized (state) {
                        state.grantGrace(now, 1500L);
                    }
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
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

        long now = clock.getAsLong();
        MovementState state = states.computeIfAbsent(player.getUniqueId(), k -> new MovementState());
        synchronized (state) {
            // BadPackets: NaN/Infinity 좌표·시야각 또는 |pitch| > 90° 우회/크래셔 차단
            boolean invalidTo = !Double.isFinite(to.getX()) || !Double.isFinite(to.getY()) || !Double.isFinite(to.getZ())
                    || !Float.isFinite(to.getYaw()) || !Float.isFinite(to.getPitch())
                    || Math.abs(to.getPitch()) > 90.05f;
            if (invalidTo) {
                boolean validFrom = Double.isFinite(from.getX()) && Double.isFinite(from.getY()) && Double.isFinite(from.getZ())
                        && Float.isFinite(from.getYaw()) && Float.isFinite(from.getPitch());
                if (validFrom) {
                    event.setTo(from);
                } else {
                    event.setCancelled(true);
                }
                if (now - state.lastBadPacketMs >= 5000L) {
                    state.lastBadPacketMs = now;
                    securityManager.handleViolation(player, DefenseModule.EXPLOIT_CRASHER,
                            "비정상 이동 패킷(BadPackets: NaN/Infinity 또는 Pitch > 90°)");
                }
                return;
            }

            if (state.lastSafePosition == null) {
                state.lastSafePosition = SafePosition.from(from);
            }

            double dx = to.getX() - from.getX();
            double dy = to.getY() - from.getY();
            double dz = to.getZ() - from.getZ();
            double horizDist = Math.hypot(dx, dz);

            // 서버 랙(TPS 저하 / 틱 스파이크 직후) 시 시간·속도 민감 체크 일시 유예 및 버퍼 초기화
            if (violationTracker.isServerLagging()) {
                state.airTicks = 0;
                state.speedBuffer = 0;
                state.jesusTicks = 0;
                state.elytraAscendTicks = 0;
                state.handRaisedSinceMs = 0L;
                state.noSlowBuffer = 0;
                state.moveTimestamps.clear();
                state.clearPendingKb();
                state.lastMoveTimeMs = now;
                state.lastDeltaY = dy;
                return;
            }

            // 0. ElytraFly 체크
            if (player.isGliding()) {
                state.airTicks = 0;
                state.trackedFallDistance = 0.0;
                state.maxObservedFallDistance = 0.0;
                state.handRaisedSinceMs = 0L;
                state.noSlowBuffer = 0;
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

            // 1. Timer 체크
            if (checkTimer && !inGrace && (horizDist > 1e-4 || Math.abs(dy) > 1e-4)) {
                if (checkTimerHack(event, player, state, now)) {
                    return;
                }
            }

            // 2. Velocity (Anti-KB) 체크
            if (checkVelocity && state.pendingKbMag > 0.0) {
                EnvironmentInfo kbEnv = inspectEnvironment(from);
                checkVelocityHack(player, state, from, kbEnv, dx, dz, now);
            }

            if (horizDist < 1e-4 && Math.abs(dy) < 1e-4) {
                state.speedBuffer = 0;
                state.noSlowBuffer = 0;
                return;
            }

            EnvironmentInfo env = inspectEnvironment(to);
            if (env.onIce) {
                state.iceGraceUntilMs = now + 1200L;
            }
            if (env.onSlimeOrBubble) {
                state.grantGrace(now, 1500L);
                inGrace = true;
            }

            if (env.hasSolidSupport) {
                if (env.directlyOnGround && checkNoFall && !inGrace && !env.negatesFallDamage
                        && !player.hasPotionEffect(PotionEffectType.SLOW_FALLING)
                        && !player.hasPotionEffect(PotionEffectType.LEVITATION)) {
                    checkNoFallHack(player, state, now);
                }
                state.airTicks = 0;
                if (env.directlyOnGround || dy >= 0 || env.negatesFallDamage) {
                    state.trackedFallDistance = 0.0;
                    state.maxObservedFallDistance = 0.0;
                }
                if (env.directlyOnGround && !env.inLiquid) {
                    state.lastSafePosition = SafePosition.from(to);
                }
            } else if (env.inLiquid || env.onClimbable || env.inSlowingBlock) {
                state.airTicks = 0;
                state.trackedFallDistance = 0.0;
                state.maxObservedFallDistance = 0.0;
            } else {
                state.airTicks++;
                double serverFall = player.getFallDistance();
                if (serverFall > state.maxObservedFallDistance) {
                    state.maxObservedFallDistance = serverFall;
                }
                if (dy < 0) {
                    state.trackedFallDistance += (-dy);
                } else if (dy > 0) {
                    state.trackedFallDistance = 0.0;
                    state.maxObservedFallDistance = 0.0;
                }
            }

            long elapsedMs = state.lastMoveTimeMs > 0 ? Math.max(1L, now - state.lastMoveTimeMs) : 50L;
            state.lastMoveTimeMs = now;

            if (inGrace) {
                state.lastDeltaY = dy;
                return;
            }

            // 3. Phase / NoClip 체크 (수평 벽 관통만 검사 — 수직 필러링/끼임 오탐 방지)
            if (checkPhase && horizDist > 0.30) {
                if (checkPhaseHack(event, player, from, to)) {
                    state.lastDeltaY = dy;
                    return;
                }
            }

            // 4. Step / HighJump 체크 (물/액체에서 육지로 나오는 경우 제외)
            if (checkStep && dy > 0.65 && !env.onClimbable && !env.inLiquid
                    && !isLiquidAt(from)) {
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

            // 7. Speed & NoSlow 체크
            boolean raisingHand = false;
            try { raisingHand = player.isHandRaised(); } catch (Throwable ignored) {}
            if (raisingHand) {
                if (state.handRaisedSinceMs <= 0L) {
                    state.handRaisedSinceMs = now;
                }
            } else {
                state.handRaisedSinceMs = 0L;
                state.noSlowBuffer = 0;
            }

            if (checkSpeed && !env.inLiquid && state.handRaisedSinceMs > 0L
                    && (now - state.handRaisedSinceMs) >= 450L) {
                double maxUseSpeed = calculateMaxHorizontalSpeed(
                        0.32,
                        player.getWalkSpeed(),
                        getPotionAmplifier(player, PotionEffectType.SPEED),
                        env.onIce || now < state.iceGraceUntilMs,
                        env.onSoulBlock ? getBootsEnchantLevel(player, Enchantment.SOUL_SPEED) : 0,
                        0,
                        false,
                        env.hasCeiling,
                        elapsedMs
                );
                if (horizDist > maxUseSpeed) {
                    state.noSlowBuffer++;
                    if (state.noSlowBuffer >= 6) {
                        if (config.isCancelActions()) {
                            event.setTo(resolveSetback(state, event.getFrom()));
                        }
                        String reason = String.format(Locale.ROOT, "아이템 사용 중 고속 이동(NoSlow) 감지 (이동: %.2f > 허용: %.2f)",
                                horizDist, maxUseSpeed);
                        violationTracker.recordViolation(player, DefenseModule.ANTI_SPEED, 1, reason);
                        state.noSlowBuffer = 0;
                        state.lastDeltaY = dy;
                        return;
                    }
                } else if (state.noSlowBuffer > 0) {
                    state.noSlowBuffer--;
                }
            }

            if (checkSpeed && horizDist > 0.30) {
                checkSpeedHack(event, player, state, env, horizDist, elapsedMs, now);
            }

            state.lastDeltaY = dy;
        }
    }

    private Location resolveSetback(MovementState state, Location fallback) {
        if (state.lastSafePosition != null && state.lastSafePosition.isSameWorld(fallback.getWorld())) {
            Location loc = state.lastSafePosition.toLocation(fallback.getWorld());
            if (loc != null) return loc;
        }
        return fallback;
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
        // 클라이언트 핑(RTT) 경과 전 이동 패킷은 넉백 수신 이전 패킷이므로 카운트하지 않음
        if (now < state.pendingKbStartMs) {
            return;
        }
        state.pendingKbTicks++;

        if (state.pendingKbTicks >= 6) {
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
        if (!isChunkSafe(world, tx, tz)) return true;
        return world.getBlockAt(tx, ty, tz).getType().isSolid()
                || world.getBlockAt(tx, ty + 1, tz).getType().isSolid();
    }

    private boolean checkPhaseHack(PlayerMoveEvent event, Player player, Location from, Location to) {
        if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()) {
            return false;
        }
        World world = to.getWorld();
        if (world == null || !isChunkSafe(world, to.getBlockX(), to.getBlockZ())) return false;
        // 출발 위치가 이미 블록 내부인 경우(끼임 탈출 시도) 오탐 방지
        Material fromFeet = world.getBlockAt(from.getBlockX(), from.getBlockY(), from.getBlockZ()).getType();
        if (isFullPhaseBlockingMaterial(fromFeet)) return false;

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
        double maxAllowedStep = config.getMaxStepHeight() + (jumpAmp >= 0 ? (jumpAmp + 1) * 0.18 : 0.0);

        if (dy > maxAllowedStep) {
            if (config.isCancelActions()) {
                event.setTo(resolveSetback(state, event.getFrom()));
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

        if (dy > 0.35 && pitch > 0.0f) {
            state.elytraAscendTicks++;
            if (state.elytraAscendTicks >= 6) {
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
        // 3초 슬라이딩 윈도우로 단발성 네트워크 패킷 버스트(랙 스파이크) 오탐 방지
        while (!ts.isEmpty() && now - ts.peekFirst() > 3000L) {
            ts.pollFirst();
        }
        ts.addLast(now);

        int limitInThreeSec = config.getMaxMovePacketsPerSec() * 3;
        if (ts.size() > limitInThreeSec) {
            double pps = ts.size() / 3.0;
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

        boolean invalidAscend = state.airTicks > allowedAscendTicks && dy > 0.06;
        boolean invalidHover = state.airTicks > config.getMaxAirTicks() && dy >= -0.04;

        if (invalidAscend || invalidHover) {
            int ticks = state.airTicks;
            if (config.isCancelActions()) {
                event.setTo(resolveSetback(state, event.getFrom()));
                state.airTicks = 0;
            }
            String type = invalidAscend ? "공중 상승(Fly/AirJump)" : "중력 무시 체공(Hover/Glide)";
            String reason = String.format(Locale.ROOT, "비행 핵 감지: %s (airTicks=%d, dY=%.3f)", type, ticks, dy);
            violationTracker.recordViolation(player, DefenseModule.ANTI_FLY, 1, reason);
            return true;
        }
        return false;
    }

    private void checkNoFallHack(Player player, MovementState state, long now) {
        double tracked = state.trackedFallDistance;
        if (tracked < 6.0) return;

        // 실제 낙하 데미지를 방금 받았거나 낙하 도중 서버가 정상적인 fallDistance를 관측했다면 오탐 방지
        if ((now - state.lastFallDamageMs) <= 600L) return;
        double observed = Math.max(state.maxObservedFallDistance, player.getFallDistance());
        if (observed < tracked * 0.35 && observed < 1.0) {
            int featherLevel = getBootsEnchantLevel(player, Enchantment.PROTECTION_FALL);
            double expectedDamage = calculateExpectedFallDamage(tracked, featherLevel);
            if (config.isCancelActions() && expectedDamage > 0.0) {
                player.damage(expectedDamage);
            }
            String reason = String.format(Locale.ROOT, "낙하 데미지 무시(NoFall) 감지 (실제 낙하: %.1fm, 최대 관측: %.1fm)", tracked, observed);
            violationTracker.recordViolation(player, DefenseModule.ANTI_NOFALL, 1, reason);
        }
    }

    private boolean checkJesusHack(PlayerMoveEvent event, Player player, MovementState state,
                                   EnvironmentInfo env, double horizDist, double dy) {
        if (!env.onLiquidSurface || env.hasSolidSupport || player.isSwimming() || player.isInWater()) {
            state.jesusTicks = 0;
            return false;
        }
        if (getBootsEnchantLevel(player, Enchantment.FROST_WALKER) > 0) {
            state.jesusTicks = 0;
            return false;
        }

        if (horizDist > 0.14 && Math.abs(dy) < 0.03) {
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
                                EnvironmentInfo env, double horizDist, long elapsedMs, long now) {
        int speedAmp = getPotionAmplifier(player, PotionEffectType.SPEED);
        int soulSpeedLevel = getBootsEnchantLevel(player, Enchantment.SOUL_SPEED);
        int depthStriderLevel = getBootsEnchantLevel(player, Enchantment.DEPTH_STRIDER);
        boolean hasDolphin = player.hasPotionEffect(PotionEffectType.DOLPHINS_GRACE);

        double maxAllowed = calculateMaxHorizontalSpeed(
                config.getBaseMaxHorizontalSpeed(),
                player.getWalkSpeed(),
                speedAmp,
                env.onIce || now < state.iceGraceUntilMs,
                env.onSoulBlock ? soulSpeedLevel : 0,
                env.inLiquid ? depthStriderLevel : 0,
                env.inLiquid && hasDolphin,
                env.hasCeiling,
                elapsedMs
        );

        if (horizDist > maxAllowed) {
            state.speedBuffer++;
            if (state.speedBuffer >= 4) {
                if (config.isCancelActions()) {
                    event.setTo(resolveSetback(state, event.getFrom()));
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
        if (mat.hasGravity()) return false;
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

    private static boolean isChunkSafe(World world, int bx, int bz) {
        try {
            // Mock World에서는 기본적으로 false가 반환될 수 있으므로, getBlockAt이 null이 아닌 경우 테스트 호환성 유지
            return world.isChunkLoaded(bx >> 4, bz >> 4) || world.getUID() == null;
        } catch (Throwable ignored) {
            return true;
        }
    }

    // ─── 주변 블록 환경 스캔 ────────────────────────────────────────────

    static final class EnvironmentInfo {
        boolean hasSolidSupport;
        boolean directlyOnGround;
        boolean inLiquid;
        boolean onLiquidSurface;
        boolean onClimbable;
        boolean inSlowingBlock;
        boolean onIce;
        boolean onSoulBlock;
        boolean hasCeiling;
        boolean negatesFallDamage;
        boolean onSlimeOrBubble;
    }

    private static boolean isLiquidAt(Location loc) {
        if (loc == null || loc.getWorld() == null) return false;
        World world = loc.getWorld();
        int bx = loc.getBlockX(), by = loc.getBlockY(), bz = loc.getBlockZ();
        if (!isChunkSafe(world, bx, bz)) return false;
        Block feet = world.getBlockAt(bx, by, bz);
        Block below = world.getBlockAt(bx, by - 1, bz);
        return (feet != null && isWaterOrLiquid(feet)) || (below != null && isWaterOrLiquid(below));
    }

    private EnvironmentInfo inspectEnvironment(Location loc) {
        EnvironmentInfo info = new EnvironmentInfo();
        World world = loc.getWorld();
        if (world == null) return info;

        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        double yFrac = loc.getY() - Math.floor(loc.getY());

        boolean liquidBelow = false;
        boolean liquidAtFeet = false;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int x = bx + dx;
                int z = bz + dz;
                if (!isChunkSafe(world, x, z)) {
                    info.hasSolidSupport = true; // 미로드 청크에서는 오탐 방지를 위해 보수적으로 지지 판정
                    continue;
                }
                Block below = world.getBlockAt(x, by - 1, z);
                Block feet = world.getBlockAt(x, by, z);
                if (below == null || feet == null) continue;

                Material belowType = below.getType();
                Material feetType = feet.getType();

                if ((belowType.isSolid() && !belowType.isAir())
                        || isPartialGroundSupport(feetType)
                        || belowType == Material.LILY_PAD || feetType == Material.LILY_PAD) {
                    info.hasSolidSupport = true;
                    if (dx == 0 && dz == 0 && ((belowType.isSolid() && !belowType.isAir() && yFrac < 0.25)
                            || isPartialGroundSupport(feetType))) {
                        info.directlyOnGround = true;
                    }
                } else {
                    // 울타리/담장/울타리 문은 높이가 1.5블록이므로 by-2 지지 여부도 함께 검사 (울타리 위 Fly 오탐 방지)
                    Block twoBelow = world.getBlockAt(x, by - 2, z);
                    if (twoBelow != null && isTallSupport(twoBelow.getType())) {
                        info.hasSolidSupport = true;
                    }
                }
                if (isWaterOrLiquid(feet)) {
                    liquidAtFeet = true;
                    info.inLiquid = true;
                    info.negatesFallDamage = true;
                }
                if (isWaterOrLiquid(below)) {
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
                if (belowType == Material.SOUL_SAND || belowType == Material.SOUL_SOIL
                        || feetType == Material.SOUL_SAND) {
                    info.onSoulBlock = true;
                }
                if (belowType == Material.SLIME_BLOCK || feetType == Material.SLIME_BLOCK
                        || belowType == Material.BUBBLE_COLUMN || feetType == Material.BUBBLE_COLUMN) {
                    info.onSlimeOrBubble = true;
                }
                if (isFallSafeBlock(belowType) || isFallSafeBlock(feetType)) {
                    info.negatesFallDamage = true;
                }
            }
        }

        info.onLiquidSurface = liquidBelow && !liquidAtFeet;

        // 보트나 셜커 위에 서 있을 때 Fly 오탐 방지 (Mock 환경 안전 가드 포함)
        if (!info.hasSolidSupport && isChunkSafe(world, bx, bz)) {
            try {
                java.util.Collection<Entity> nearby = world.getNearbyEntities(loc, 1.2, 1.5, 1.2);
                if (nearby != null) {
                    for (Entity e : nearby) {
                        if (e instanceof org.bukkit.entity.Boat || e instanceof org.bukkit.entity.Shulker) {
                            info.hasSolidSupport = true;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        if (isChunkSafe(world, bx, bz)) {
            Block aboveHead = world.getBlockAt(bx, by + 2, bz);
            if (aboveHead != null && aboveHead.getType().isSolid()) {
                info.hasCeiling = true;
            }
        }
        return info;
    }

    private static boolean isWaterOrLiquid(Block block) {
        if (block.isLiquid()) return true;
        Material type = block.getType();
        if (type == Material.KELP || type == Material.KELP_PLANT
                || type == Material.SEAGRASS || type == Material.TALL_SEAGRASS
                || type == Material.BUBBLE_COLUMN) {
            return true;
        }
        try {
            return block.getBlockData() instanceof Waterlogged wl && wl.isWaterlogged();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isPartialGroundSupport(Material mat) {
        if (mat == null || mat.isAir()) return false;
        switch (mat) {
            case SOUL_SAND, FARMLAND, DIRT_PATH, SNOW, MUD,
                 CHEST, TRAPPED_CHEST, ENDER_CHEST, ENCHANTING_TABLE,
                 ANVIL, CHIPPED_ANVIL, DAMAGED_ANVIL, BREWING_STAND,
                 FLOWER_POT, END_PORTAL_FRAME, BELL, CAMPFIRE, SOUL_CAMPFIRE,
                 HOPPER, CAULDRON, WATER_CAULDRON, LAVA_CAULDRON, POWDER_SNOW_CAULDRON,
                 BIG_DRIPLEAF, CAKE, IRON_BARS, SHULKER_BOX,
                 DAYLIGHT_DETECTOR, LECTERN, STONECUTTER, COMPOSTER, CONDUIT, CHAIN -> {
                return true;
            }
            default -> {
                String name = mat.name();
                return name.endsWith("_SLAB") || name.endsWith("_CARPET") || name.endsWith("_BED")
                        || name.endsWith("_STAIRS") || name.endsWith("_TRAPDOOR")
                        || name.endsWith("_PANE") || name.endsWith("_SHULKER_BOX")
                        || name.endsWith("_HEAD") || name.endsWith("_SKULL");
            }
        }
    }

    private static boolean isTallSupport(Material mat) {
        if (mat == null || mat.isAir()) return false;
        String name = mat.name();
        return name.endsWith("_FENCE") || name.endsWith("_WALL") || name.endsWith("_FENCE_GATE");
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
