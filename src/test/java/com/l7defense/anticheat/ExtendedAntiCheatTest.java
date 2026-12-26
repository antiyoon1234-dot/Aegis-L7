package com.l7defense.anticheat;

import com.l7defense.TestServer;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class ExtendedAntiCheatTest {

    @Test
    void detectsPacketCriticalsAndCancelsAttack() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_CRITICALS)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_CRITICALS)).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Block stone = mock(Block.class);
            when(stone.getType()).thenReturn(Material.STONE);
            when(stone.isLiquid()).thenReturn(false);
            Block air = mock(Block.class);
            when(air.getType()).thenReturn(Material.AIR);
            when(air.isLiquid()).thenReturn(false);

            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int y = inv.getArgument(1);
                return y <= 63 ? stone : air;
            });

            Player attacker = env.player(UUID.randomUUID());
            when(attacker.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(attacker.getLocation()).thenReturn(new Location(world, 0, 64.02, 0));
            when(attacker.getEyeLocation()).thenReturn(new Location(world, 0, 65.62, 0, -90f, 0f));
            when(attacker.getFallDistance()).thenReturn(0.05f); // micro packet critical

            Entity target = mock(Entity.class);
            when(target.getUniqueId()).thenReturn(UUID.randomUUID());
            when(target.getWorld()).thenReturn(world);
            when(target.getBoundingBox()).thenReturn(new BoundingBox(1.5, 64.0, -0.3, 2.1, 65.8, 0.3));

            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults());
            var listener = new CombatAntiCheatListener(env.security, tracker);

            EntityDamageByEntityEvent event = mock(EntityDamageByEntityEvent.class);
            var cancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
            when(event.getCause()).thenReturn(EntityDamageEvent.DamageCause.ENTITY_ATTACK);
            when(event.getDamager()).thenReturn(attacker);
            when(event.getEntity()).thenReturn(target);
            when(event.isCancelled()).thenAnswer(inv -> cancelled.get());
            doAnswer(inv -> { cancelled.set(inv.getArgument(0)); return null; }).when(event).setCancelled(anyBoolean());

            listener.onEntityDamageByEntity(event);
            assertFalse(event.isCancelled(), "Single borderline crit should be buffered to prevent false positives");
            listener.onEntityDamageByEntity(event);

            assertTrue(event.isCancelled(), "Consecutive packet criticals should cancel attack");
            assertEquals(1, tracker.getViolationLevel(attacker.getUniqueId(), DefenseModule.ANTI_CRITICALS));
            listener.close();
            tracker.close();
        }
    }

    @Test
    void detectsPhaseAndStepAndElytraAndVelocity() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_PHASE)).thenReturn(true);
            when(env.modules.isEnabled(DefenseModule.ANTI_STEP)).thenReturn(true);
            when(env.modules.isEnabled(DefenseModule.ANTI_ELYTRA)).thenReturn(true);
            when(env.modules.isEnabled(DefenseModule.ANTI_VELOCITY)).thenReturn(true);
            when(env.modules.getPenalty(any())).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Block stone = mock(Block.class);
            when(stone.getType()).thenReturn(Material.STONE);
            when(stone.isLiquid()).thenReturn(false);
            Block air = mock(Block.class);
            when(air.getType()).thenReturn(Material.AIR);
            when(air.isLiquid()).thenReturn(false);

            // Wall at x >= 5; floor at y <= 63
            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int x = inv.getArgument(0);
                int y = inv.getArgument(1);
                if (y <= 63) return stone;
                if (x >= 5 && y <= 66) return stone;
                return air;
            });

            var clock = new java.util.concurrent.atomic.AtomicLong(100_000L);
            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults(), clock::get);
            var listener = new MovementAntiCheatListener(env.security, tracker, clock::get);

            // 1. Phase into solid stone wall at x=5
            Player phaser = env.player(UUID.randomUUID());
            when(phaser.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(phaser.getWorld()).thenReturn(world);
            Location beforeWall = new Location(world, 4.8, 64.0, 0.5);
            Location insideWall = new Location(world, 5.2, 64.0, 0.5);
            PlayerMoveEvent phaseMove = new PlayerMoveEvent(phaser, beforeWall, insideWall);
            listener.onMove(phaseMove);
            assertEquals(4.8, phaseMove.getTo().getX(), 0.01);
            assertEquals(1, tracker.getViolationLevel(phaser.getUniqueId(), DefenseModule.ANTI_PHASE));

            // 2. Step up 1.5 blocks in a single tick
            Player stepper = env.player(UUID.randomUUID());
            when(stepper.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(stepper.getWorld()).thenReturn(world);
            PlayerMoveEvent stepMove = new PlayerMoveEvent(stepper, new Location(world, 0, 64.0, 0), new Location(world, 0.2, 65.5, 0));
            listener.onMove(stepMove);
            assertEquals(64.0, stepMove.getTo().getY(), 0.01);
            assertEquals(1, tracker.getViolationLevel(stepper.getUniqueId(), DefenseModule.ANTI_STEP));

            // 3. ElytraFly overspeed without firework boost
            Player flyer = env.player(UUID.randomUUID());
            when(flyer.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(flyer.isGliding()).thenReturn(true);
            when(flyer.getWorld()).thenReturn(world);
            PlayerMoveEvent elytraMove = new PlayerMoveEvent(flyer, new Location(world, 0, 80, 0), new Location(world, 3.5, 80, 0));
            listener.onMove(elytraMove);
            assertEquals(0.0, elytraMove.getTo().getX(), 0.01);
            assertEquals(1, tracker.getViolationLevel(flyer.getUniqueId(), DefenseModule.ANTI_ELYTRA));

            // 4. Anti-Velocity: receives 0.6 X knockback, moves 0.01 for 6 ticks after ping RTT
            Player kbPlayer = env.player(UUID.randomUUID());
            when(kbPlayer.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(kbPlayer.getWorld()).thenReturn(world);
            listener.onVelocity(new PlayerVelocityEvent(kbPlayer, new Vector(0.6, 0.3, 0.0)));
            clock.addAndGet(100L);
            for (int i = 0; i < 6; i++) {
                clock.addAndGet(50L);
                listener.onMove(new PlayerMoveEvent(kbPlayer, new Location(world, 0, 64, 0), new Location(world, 0.01, 64, 0)));
            }
            assertEquals(1, tracker.getViolationLevel(kbPlayer.getUniqueId(), DefenseModule.ANTI_VELOCITY));

            listener.close();
            tracker.close();
        }
    }

    @Test
    void detectsFastEatFastBowAndInvMove() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_FASTUSE)).thenReturn(true);
            when(env.modules.isEnabled(DefenseModule.ANTI_INVMOVE)).thenReturn(true);
            when(env.modules.getPenalty(any())).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Block stone = mock(Block.class);
            when(stone.getType()).thenReturn(Material.STONE);
            Block air = mock(Block.class);
            when(air.getType()).thenReturn(Material.AIR);
            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int y = inv.getArgument(1);
                return y <= 63 ? stone : air;
            });

            Player player = env.player(UUID.randomUUID());
            when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(player.getWorld()).thenReturn(world);

            var now = new java.util.concurrent.atomic.AtomicLong(10_000L);
            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults(), now::get);
            var listener = new PlayerActionAntiCheatListener(env.security, tracker, now::get);

            // 1. FastEat: right-click apple and immediately consume in 0ms
            ItemStack apple = mock(ItemStack.class);
            when(apple.getType()).thenReturn(Material.APPLE);
            listener.onInteract(new PlayerInteractEvent(player, Action.RIGHT_CLICK_AIR, apple, null, org.bukkit.block.BlockFace.SELF));
            PlayerItemConsumeEvent consume = new PlayerItemConsumeEvent(player, apple, EquipmentSlot.HAND);
            listener.onConsume(consume);
            assertTrue(consume.isCancelled(), "Instant eating should be cancelled");
            assertEquals(1, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_FASTUSE));

            // 2. FastBow: right-click bow and immediately shoot at full force 1.0
            ItemStack bow = mock(ItemStack.class);
            when(bow.getType()).thenReturn(Material.BOW);
            listener.onInteract(new PlayerInteractEvent(player, Action.RIGHT_CLICK_AIR, bow, null, org.bukkit.block.BlockFace.SELF));
            EntityShootBowEvent shoot = mock(EntityShootBowEvent.class);
            var shootCancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
            when(shoot.getEntity()).thenReturn(player);
            when(shoot.getBow()).thenReturn(bow);
            when(shoot.getForce()).thenReturn(1.0f);
            when(shoot.isCancelled()).thenAnswer(inv -> shootCancelled.get());
            doAnswer(inv -> { shootCancelled.set(inv.getArgument(0)); return null; }).when(shoot).setCancelled(anyBoolean());
            listener.onShootBow(shoot);
            assertTrue(shoot.isCancelled(), "Instant full-charge bow shot should be cancelled");
            assertEquals(2, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_FASTUSE));

            // 3. InvMove: open container, advance past 1200ms grace, move 8 sustained ticks
            InventoryOpenEvent openEvent = mock(InventoryOpenEvent.class);
            when(openEvent.getPlayer()).thenReturn(player);
            listener.onInventoryOpen(openEvent);
            now.addAndGet(1300L);
            for (int i = 0; i < 8; i++) {
                now.addAndGet(50L);
                Location from = new Location(world, i * 0.25, 64, 0);
                Location to = new Location(world, (i + 1) * 0.25, 64, 0);
                listener.onMove(new PlayerMoveEvent(player, from, to));
            }
            verify(player, atLeastOnce()).closeInventory();
            assertEquals(1, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_INVMOVE));

            listener.close();
            tracker.close();
        }
    }
}
