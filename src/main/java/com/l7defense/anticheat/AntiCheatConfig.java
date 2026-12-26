package com.l7defense.anticheat;

import com.l7defense.module.DefenseModule;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.EnumMap;
import java.util.Map;

/**
 * 종합 안티치트 설정값 보관 클래스.
 * config.yml의 anti-cheat 섹션에서 로드되며, NaN/Infinity 및 범위 밖 값에 대해 안전한 기본값을 적용합니다.
 */
public final class AntiCheatConfig {

    private final boolean cancelActions;
    private final int vlDecaySeconds;
    private final long penaltyCooldownMs;

    // Movement
    private final int maxAirTicks;
    private final int maxAirAscendTicks;
    private final double baseMaxHorizontalSpeed;
    private final int jesusTicksThreshold;
    private final int maxMovePacketsPerSec;
    private final double maxStepHeight;
    private final double maxElytraHorizontalSpeed;
    private final double velocityMinRatio;

    // Combat
    private final double maxReach;
    private final double reachPingCompensationPerMs;
    private final double maxAttackAngleDegrees;
    private final long multiAuraWindowMs;
    private final int multiAuraMaxTargets;

    // Block & Item Use
    private final double fastBreakTolerance;
    private final double maxBlockReach;
    private final int maxHardBreaksPerSec;
    private final float scaffoldMaxPitch;
    private final int scaffoldMaxBridgePerSec;
    private final long minFoodConsumeMs;
    private final long minFullBowDrawMs;
    private final int maxBowShotsPerSec;
    private final double minTps;
    private final boolean exemptBedrock;

    private final Map<DefenseModule, Integer> vlThresholds;

    public AntiCheatConfig(
            boolean cancelActions,
            int vlDecaySeconds,
            long penaltyCooldownMs,
            int maxAirTicks,
            int maxAirAscendTicks,
            double baseMaxHorizontalSpeed,
            int jesusTicksThreshold,
            int maxMovePacketsPerSec,
            double maxStepHeight,
            double maxElytraHorizontalSpeed,
            double velocityMinRatio,
            double maxReach,
            double reachPingCompensationPerMs,
            double maxAttackAngleDegrees,
            long multiAuraWindowMs,
            int multiAuraMaxTargets,
            double fastBreakTolerance,
            double maxBlockReach,
            int maxHardBreaksPerSec,
            float scaffoldMaxPitch,
            int scaffoldMaxBridgePerSec,
            long minFoodConsumeMs,
            long minFullBowDrawMs,
            int maxBowShotsPerSec,
            Map<DefenseModule, Integer> vlThresholds) {
        this(cancelActions, vlDecaySeconds, penaltyCooldownMs,
                maxAirTicks, maxAirAscendTicks, baseMaxHorizontalSpeed, jesusTicksThreshold,
                maxMovePacketsPerSec, maxStepHeight, maxElytraHorizontalSpeed, velocityMinRatio,
                maxReach, reachPingCompensationPerMs, maxAttackAngleDegrees, multiAuraWindowMs, multiAuraMaxTargets,
                fastBreakTolerance, maxBlockReach, maxHardBreaksPerSec, scaffoldMaxPitch, scaffoldMaxBridgePerSec,
                minFoodConsumeMs, minFullBowDrawMs, maxBowShotsPerSec, 17.5, true, vlThresholds);
    }

    public AntiCheatConfig(
            boolean cancelActions,
            int vlDecaySeconds,
            long penaltyCooldownMs,
            int maxAirTicks,
            int maxAirAscendTicks,
            double baseMaxHorizontalSpeed,
            int jesusTicksThreshold,
            int maxMovePacketsPerSec,
            double maxStepHeight,
            double maxElytraHorizontalSpeed,
            double velocityMinRatio,
            double maxReach,
            double reachPingCompensationPerMs,
            double maxAttackAngleDegrees,
            long multiAuraWindowMs,
            int multiAuraMaxTargets,
            double fastBreakTolerance,
            double maxBlockReach,
            int maxHardBreaksPerSec,
            float scaffoldMaxPitch,
            int scaffoldMaxBridgePerSec,
            long minFoodConsumeMs,
            long minFullBowDrawMs,
            int maxBowShotsPerSec,
            double minTps,
            boolean exemptBedrock,
            Map<DefenseModule, Integer> vlThresholds) {
        this.cancelActions = cancelActions;
        this.vlDecaySeconds = Math.max(5, vlDecaySeconds);
        this.penaltyCooldownMs = Math.max(500L, penaltyCooldownMs);
        this.maxAirTicks = Math.max(6, maxAirTicks);
        this.maxAirAscendTicks = Math.max(2, maxAirAscendTicks);
        this.baseMaxHorizontalSpeed = Math.max(0.45, finiteOr(baseMaxHorizontalSpeed, 0.78));
        this.jesusTicksThreshold = Math.max(3, jesusTicksThreshold);
        this.maxMovePacketsPerSec = Math.max(22, maxMovePacketsPerSec);
        this.maxStepHeight = Math.max(0.55, finiteOr(maxStepHeight, 0.65));
        this.maxElytraHorizontalSpeed = Math.max(1.5, finiteOr(maxElytraHorizontalSpeed, 2.15));
        this.velocityMinRatio = Math.max(0.05, Math.min(0.6, finiteOr(velocityMinRatio, 0.15)));
        this.maxReach = Math.max(3.1, finiteOr(maxReach, 3.45));
        this.reachPingCompensationPerMs = Math.max(0.0, finiteOr(reachPingCompensationPerMs, 0.0025));
        this.maxAttackAngleDegrees = Math.max(45.0, Math.min(180.0, finiteOr(maxAttackAngleDegrees, 75.0)));
        this.multiAuraWindowMs = Math.max(50L, multiAuraWindowMs);
        this.multiAuraMaxTargets = Math.max(2, multiAuraMaxTargets);
        this.fastBreakTolerance = Math.max(0.3, Math.min(1.0, finiteOr(fastBreakTolerance, 0.65)));
        this.maxBlockReach = Math.max(4.5, finiteOr(maxBlockReach, 5.6));
        this.maxHardBreaksPerSec = Math.max(5, maxHardBreaksPerSec);
        this.scaffoldMaxPitch = (float) Math.max(0.0, Math.min(80.0, finiteOr(scaffoldMaxPitch, 30.0)));
        this.scaffoldMaxBridgePerSec = Math.max(4, scaffoldMaxBridgePerSec);
        this.minFoodConsumeMs = Math.max(400L, minFoodConsumeMs);
        this.minFullBowDrawMs = Math.max(300L, minFullBowDrawMs);
        this.maxBowShotsPerSec = Math.max(3, maxBowShotsPerSec);
        this.minTps = Math.max(1.0, Math.min(20.0, finiteOr(minTps, 17.5)));
        this.exemptBedrock = exemptBedrock;
        this.vlThresholds = new EnumMap<>(DefenseModule.class);
        if (vlThresholds != null) {
            this.vlThresholds.putAll(vlThresholds);
        }
    }

    private static double finiteOr(double value, double fallback) {
        return Double.isFinite(value) ? value : fallback;
    }

    public static AntiCheatConfig defaults() {
        Map<DefenseModule, Integer> thresholds = defaultThresholds();
        return new AntiCheatConfig(
                true, 60, 5000L,
                22, 8, 0.95, 12, 30,
                1.05, 3.2, 0.08,
                3.85, 0.003, 110.0, 150L, 3,
                0.35, 6.2, 26, 10.0f, 14,
                800L, 450L, 6,
                17.5, true,
                thresholds
        );
    }

    public static AntiCheatConfig fromConfig(FileConfiguration config) {
        if (config == null) return defaults();
        Map<DefenseModule, Integer> thresholds = defaultThresholds();
        for (DefenseModule m : thresholds.keySet()) {
            int val = config.getInt("anti-cheat.vl-thresholds." + m.getId(), thresholds.get(m));
            thresholds.put(m, Math.max(1, val));
        }

        return new AntiCheatConfig(
                config.getBoolean("anti-cheat.cancel-actions", true),
                config.getInt("anti-cheat.vl-decay-seconds", 60),
                config.getLong("anti-cheat.penalty-cooldown-ms", 5000L),
                config.getInt("anti-cheat.movement.max-air-ticks", 22),
                config.getInt("anti-cheat.movement.max-air-ascend-ticks", 8),
                config.getDouble("anti-cheat.movement.base-max-horizontal-speed", 0.95),
                config.getInt("anti-cheat.movement.jesus-ticks-threshold", 12),
                config.getInt("anti-cheat.movement.max-move-packets-per-sec", 30),
                config.getDouble("anti-cheat.movement.max-step-height", 1.05),
                config.getDouble("anti-cheat.movement.max-elytra-horizontal-speed", 3.2),
                config.getDouble("anti-cheat.movement.velocity-min-ratio", 0.08),
                config.getDouble("anti-cheat.combat.max-reach", 3.85),
                config.getDouble("anti-cheat.combat.reach-ping-compensation-per-ms", 0.003),
                config.getDouble("anti-cheat.combat.max-attack-angle-degrees", 110.0),
                config.getLong("anti-cheat.combat.multi-aura-window-ms", 150L),
                config.getInt("anti-cheat.combat.multi-aura-max-targets", 3),
                config.getDouble("anti-cheat.block.fast-break-tolerance", 0.35),
                config.getDouble("anti-cheat.block.max-block-reach", 6.2),
                config.getInt("anti-cheat.block.max-hard-breaks-per-sec", 26),
                (float) config.getDouble("anti-cheat.block.scaffold-max-pitch", 10.0),
                config.getInt("anti-cheat.block.scaffold-max-bridge-per-sec", 14),
                config.getLong("anti-cheat.item-use.min-food-consume-ms", 800L),
                config.getLong("anti-cheat.item-use.min-full-bow-draw-ms", 450L),
                config.getInt("anti-cheat.item-use.max-bow-shots-per-sec", 6),
                config.getDouble("anti-cheat.min-tps", 17.5),
                config.getBoolean("anti-cheat.exempt-bedrock", true),
                thresholds
        );
    }

    private static Map<DefenseModule, Integer> defaultThresholds() {
        Map<DefenseModule, Integer> map = new EnumMap<>(DefenseModule.class);
        map.put(DefenseModule.ANTI_FLY, 5);
        map.put(DefenseModule.ANTI_SPEED, 6);
        map.put(DefenseModule.ANTI_NOFALL, 3);
        map.put(DefenseModule.ANTI_JESUS, 5);
        map.put(DefenseModule.ANTI_REACH, 4);
        map.put(DefenseModule.ANTI_KILLAURA, 4);
        map.put(DefenseModule.ANTI_FASTBREAK, 5);
        map.put(DefenseModule.ANTI_SCAFFOLD, 5);
        map.put(DefenseModule.ANTI_TIMER, 6);
        map.put(DefenseModule.ANTI_CRITICALS, 4);
        map.put(DefenseModule.ANTI_VELOCITY, 4);
        map.put(DefenseModule.ANTI_FASTUSE, 4);
        map.put(DefenseModule.ANTI_PHASE, 4);
        map.put(DefenseModule.ANTI_STEP, 5);
        map.put(DefenseModule.ANTI_INVMOVE, 4);
        map.put(DefenseModule.ANTI_ELYTRA, 5);
        return map;
    }

    public boolean isCancelActions() { return cancelActions; }
    public int getVlDecaySeconds() { return vlDecaySeconds; }
    public long getPenaltyCooldownMs() { return penaltyCooldownMs; }
    public int getMaxAirTicks() { return maxAirTicks; }
    public int getMaxAirAscendTicks() { return maxAirAscendTicks; }
    public double getBaseMaxHorizontalSpeed() { return baseMaxHorizontalSpeed; }
    public int getJesusTicksThreshold() { return jesusTicksThreshold; }
    public int getMaxMovePacketsPerSec() { return maxMovePacketsPerSec; }
    public double getMaxStepHeight() { return maxStepHeight; }
    public double getMaxElytraHorizontalSpeed() { return maxElytraHorizontalSpeed; }
    public double getVelocityMinRatio() { return velocityMinRatio; }
    public double getMaxReach() { return maxReach; }
    public double getReachPingCompensationPerMs() { return reachPingCompensationPerMs; }
    public double getMaxAttackAngleDegrees() { return maxAttackAngleDegrees; }
    public long getMultiAuraWindowMs() { return multiAuraWindowMs; }
    public int getMultiAuraMaxTargets() { return multiAuraMaxTargets; }
    public double getFastBreakTolerance() { return fastBreakTolerance; }
    public double getMaxBlockReach() { return maxBlockReach; }
    public int getMaxHardBreaksPerSec() { return maxHardBreaksPerSec; }
    public float getScaffoldMaxPitch() { return scaffoldMaxPitch; }
    public int getScaffoldMaxBridgePerSec() { return scaffoldMaxBridgePerSec; }
    public long getMinFoodConsumeMs() { return minFoodConsumeMs; }
    public long getMinFullBowDrawMs() { return minFullBowDrawMs; }
    public int getMaxBowShotsPerSec() { return maxBowShotsPerSec; }
    public double getMinTps() { return minTps; }
    public boolean isExemptBedrock() { return exemptBedrock; }

    public int getVlThreshold(DefenseModule module) {
        return vlThresholds.getOrDefault(module, 5);
    }
}
