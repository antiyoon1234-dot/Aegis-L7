package com.l7defense.anticheat;

import com.l7defense.TestServer;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CombatAntiCheatTest {

    @Test
    void geometricHelpersComputeDistanceAndAngle() {
        BoundingBox box = new BoundingBox(5.0, 0.0, 0.0, 6.0, 2.0, 1.0);
        Vector eye = new Vector(0.0, 1.6, 0.5);
        Vector closest = CombatAntiCheatListener.closestPointOnBox(eye, box, 0.1);
        assertEquals(4.9, eye.distance(closest), 0.01);

        double straight = CombatAntiCheatListener.angleBetweenDegrees(new Vector(1, 0, 0), new Vector(5, 0, 0));
        assertEquals(0.0, straight, 0.01);

        double behind = CombatAntiCheatListener.angleBetweenDegrees(new Vector(-1, 0, 0), new Vector(5, 0, 0));
        assertEquals(180.0, behind, 0.01);
    }

    @Test
    void cancelsReachHackAndIncrementsVl() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_REACH)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_REACH)).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Player attacker = env.player(UUID.randomUUID());
            when(attacker.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(attacker.getPing()).thenReturn(20);
            Location eye = new Location(world, 0, 65.6, 0, -90f, 0f); // looking +X
            when(attacker.getEyeLocation()).thenReturn(eye);

            Entity target = mock(Entity.class);
            when(target.getUniqueId()).thenReturn(UUID.randomUUID());
            when(target.getWorld()).thenReturn(world);
            // 5.5 blocks away along +X
            when(target.getBoundingBox()).thenReturn(new BoundingBox(5.5, 64.0, -0.3, 6.1, 65.8, 0.3));

            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults());
            var listener = new CombatAntiCheatListener(env.security, tracker);

            var event = mockAttackEvent(attacker, target);
            listener.onEntityDamageByEntity(event);

            assertTrue(event.isCancelled(), "Reach attack > 5 blocks should be cancelled");
            assertEquals(1, tracker.getViolationLevel(attacker.getUniqueId(), DefenseModule.ANTI_REACH));

            listener.close();
            tracker.close();
        }
    }

    @Test
    void cancelsOutOfFovKillAuraAndMultiAura() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_KILLAURA)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_KILLAURA)).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Player attacker = env.player(UUID.randomUUID());
            when(attacker.getGameMode()).thenReturn(GameMode.SURVIVAL);
            // Looking towards -X (yaw = 90)
            Location eye = new Location(world, 0, 65.6, 0, 90f, 0f);
            when(attacker.getEyeLocation()).thenReturn(eye);

            Entity behindTarget = mock(Entity.class);
            when(behindTarget.getUniqueId()).thenReturn(UUID.randomUUID());
            when(behindTarget.getWorld()).thenReturn(world);
            // Target is at +X (behind attacker, > 2.2m distance)
            when(behindTarget.getBoundingBox()).thenReturn(new BoundingBox(2.6, 64.0, -0.3, 3.2, 65.8, 0.3));

            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults());
            var listener = new CombatAntiCheatListener(env.security, tracker);

            var event = mockAttackEvent(attacker, behindTarget);
            listener.onEntityDamageByEntity(event);

            assertTrue(event.isCancelled(), "Attacking target directly behind should be cancelled");
            assertEquals(1, tracker.getViolationLevel(attacker.getUniqueId(), DefenseModule.ANTI_KILLAURA));

            // MultiAura helper: 3 distinct targets within 50ms
            UUID attackerId = attacker.getUniqueId();
            long t = 10_000L;
            assertFalse(listener.checkMultiAura(attackerId, UUID.randomUUID(), t));
            assertFalse(listener.checkMultiAura(attackerId, UUID.randomUUID(), t + 20));
            assertTrue(listener.checkMultiAura(attackerId, UUID.randomUUID(), t + 40));

            listener.close();
            tracker.close();
        }
    }

    private static EntityDamageByEntityEvent mockAttackEvent(Player attacker, Entity target) {
        EntityDamageByEntityEvent event = mock(EntityDamageByEntityEvent.class);
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
        when(event.getCause()).thenReturn(EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        when(event.getDamager()).thenReturn(attacker);
        when(event.getEntity()).thenReturn(target);
        when(event.isCancelled()).thenAnswer(inv -> cancelled.get());
        doAnswer(inv -> { cancelled.set(inv.getArgument(0)); return null; }).when(event).setCancelled(anyBoolean());
        return event;
    }
}
