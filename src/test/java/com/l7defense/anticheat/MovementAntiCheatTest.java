package com.l7defense.anticheat;

import com.l7defense.TestServer;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerMoveEvent;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class MovementAntiCheatTest {

    @Test
    void calculatesHorizontalSpeedModifiersCorrectly() {
        double base = MovementAntiCheatListener.calculateMaxHorizontalSpeed(
                0.78, 0.2f, -1, false, 0, 0, false, false, 50L);
        assertEquals(0.78, base, 0.001);

        double withSpeed2 = MovementAntiCheatListener.calculateMaxHorizontalSpeed(
                0.78, 0.2f, 1, false, 0, 0, false, false, 50L);
        assertTrue(withSpeed2 > base * 1.4);

        double onIceWithCeiling = MovementAntiCheatListener.calculateMaxHorizontalSpeed(
                0.78, 0.2f, -1, true, 0, 0, false, true, 50L);
        assertTrue(onIceWithCeiling > base * 2.0);
    }

    @Test
    void calculatesFallDamageWithFeatherFalling() {
        assertEquals(0.0, MovementAntiCheatListener.calculateExpectedFallDamage(3.0, 0));
        assertEquals(7.0, MovementAntiCheatListener.calculateExpectedFallDamage(10.0, 0), 0.01);
        double withFF4 = MovementAntiCheatListener.calculateExpectedFallDamage(10.0, 4);
        assertEquals(7.0 * (1.0 - 0.48), withFF4, 0.01);
    }

    @Test
    void detectsFlyAndSetbacksToSafeGround() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_FLY)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_FLY)).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Block airBlock = mock(Block.class);
            when(airBlock.getType()).thenReturn(Material.AIR);
            when(airBlock.isLiquid()).thenReturn(false);

            Block stoneBlock = mock(Block.class);
            when(stoneBlock.getType()).thenReturn(Material.STONE);
            when(stoneBlock.isLiquid()).thenReturn(false);

            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int y = inv.getArgument(1);
                return y <= 63 ? stoneBlock : airBlock;
            });

            Player player = env.player(UUID.randomUUID());
            when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(player.getWalkSpeed()).thenReturn(0.2f);
            when(player.getWorld()).thenReturn(world);

            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults());
            var listener = new MovementAntiCheatListener(env.security, tracker);

            // Establish safe ground at Y=64
            Location ground = new Location(world, 0, 64, 0);
            listener.onMove(new PlayerMoveEvent(player, ground, new Location(world, 0.2, 64, 0)));

            // Repeatedly ascend in midair beyond allowed ascend ticks (default 8)
            boolean setbackOccurred = false;
            double y = 65.0;
            for (int i = 0; i < 11; i++) {
                Location from = new Location(world, 0.2, y, 0);
                Location to = new Location(world, 0.2, y + 0.4, 0);
                PlayerMoveEvent move = new PlayerMoveEvent(player, from, to);
                listener.onMove(move);
                if (move.getTo().getY() == 64.0) {
                    setbackOccurred = true;
                    break;
                }
                y += 0.4;
            }

            assertTrue(setbackOccurred, "Fly hack should trigger setback to safe ground");
            assertTrue(tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_FLY) >= 1);

            listener.close();
            tracker.close();
        }
    }

    @Test
    void detectsNoFallAndAppliesDamage() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_NOFALL)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_NOFALL)).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Block airBlock = mock(Block.class);
            when(airBlock.getType()).thenReturn(Material.AIR);
            when(airBlock.isLiquid()).thenReturn(false);

            Block stoneBlock = mock(Block.class);
            when(stoneBlock.getType()).thenReturn(Material.STONE);
            when(stoneBlock.isLiquid()).thenReturn(false);

            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int y = inv.getArgument(1);
                return y <= 63 ? stoneBlock : airBlock;
            });

            Player player = env.player(UUID.randomUUID());
            when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(player.getFallDistance()).thenReturn(0.0f); // Spoofed onGround -> 0 fall distance
            when(player.getWorld()).thenReturn(world);

            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults());
            var listener = new MovementAntiCheatListener(env.security, tracker);

            // Fall 8 blocks from Y=72 down to Y=64
            for (int y = 72; y > 64; y--) {
                listener.onMove(new PlayerMoveEvent(player, new Location(world, 0, y, 0), new Location(world, 0, y - 1, 0)));
            }
            // Land on Y=64 (block at Y=63 is STONE)
            listener.onMove(new PlayerMoveEvent(player, new Location(world, 0, 64.5, 0), new Location(world, 0, 64.0, 0)));

            verify(player, atLeastOnce()).damage(anyDouble());
            assertTrue(tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_NOFALL) >= 1);

            listener.close();
            tracker.close();
        }
    }

    @Test
    void detectsJesusWaterWalking() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_JESUS)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_JESUS)).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Block airBlock = mock(Block.class);
            when(airBlock.getType()).thenReturn(Material.AIR);
            when(airBlock.isLiquid()).thenReturn(false);

            Block waterBlock = mock(Block.class);
            when(waterBlock.getType()).thenReturn(Material.WATER);
            when(waterBlock.isLiquid()).thenReturn(true);

            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int y = inv.getArgument(1);
                return y <= 62 ? waterBlock : airBlock;
            });

            Player player = env.player(UUID.randomUUID());
            when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(player.getWorld()).thenReturn(world);

            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults());
            var listener = new MovementAntiCheatListener(env.security, tracker);

            // Walk flat across water surface at Y=63 for 14 ticks (threshold = 12)
            for (int i = 0; i < 14; i++) {
                Location from = new Location(world, i * 0.25, 63.0, 0);
                Location to = new Location(world, (i + 1) * 0.25, 63.0, 0);
                listener.onMove(new PlayerMoveEvent(player, from, to));
            }

            assertTrue(tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_JESUS) >= 1);

            listener.close();
            tracker.close();
        }
    }
}
