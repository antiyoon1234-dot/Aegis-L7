package com.l7defense.anticheat;

import com.l7defense.TestServer;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ViolationTrackerTest {

    @Test
    void accumulatesVlAndTriggersPenaltyAtThreshold() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_FLY)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_FLY)).thenReturn(PenaltyAction.KICK);

            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults());
            var player = env.player(UUID.randomUUID());

            // ANTI_FLY default threshold is 5
            for (int i = 1; i < 5; i++) {
                assertFalse(tracker.recordViolation(player, DefenseModule.ANTI_FLY, 1, "Fly test"));
                assertEquals(i, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_FLY));
            }
            verify(player, never()).kick(any(Component.class));

            // 5th violation triggers KICK and resets VL
            assertTrue(tracker.recordViolation(player, DefenseModule.ANTI_FLY, 1, "Fly test"));
            verify(player, times(1)).kick(any(Component.class));
            assertEquals(0, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_FLY));
            tracker.close();
        }
    }

    @Test
    void respectsDisabledModuleAndResetViolations() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_SPEED)).thenReturn(false);
            when(env.modules.isEnabled(DefenseModule.ANTI_REACH)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_REACH)).thenReturn(PenaltyAction.NOTIFY);

            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults());
            var player = env.player(UUID.randomUUID());

            assertFalse(tracker.recordViolation(player, DefenseModule.ANTI_SPEED, 10, "Disabled"));
            assertEquals(0, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_SPEED));

            tracker.recordViolation(player, DefenseModule.ANTI_REACH, 2, "Reach");
            assertEquals(2, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_REACH));

            tracker.resetViolations(player.getUniqueId());
            assertEquals(0, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_REACH));
            tracker.close();
        }
    }
}
