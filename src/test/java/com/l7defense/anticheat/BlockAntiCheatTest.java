package com.l7defense.anticheat;

import com.l7defense.TestServer;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BlockAntiCheatTest {

    @Test
    void estimatesVanillaBreakTimeAccurately() {
        ItemStack diamondPick = mock(ItemStack.class);
        when(diamondPick.getType()).thenReturn(Material.DIAMOND_PICKAXE);

        // Obsidian hardness = 50.0, Diamond pickaxe (speed 8.0) -> ~9.4s vanilla -> with 0.65 tolerance > 5000ms
        long obsidianMs = BlockAntiCheatListener.estimateMinBreakTimeMs(50.0f, diamondPick, 0, -1, -1, 0.65);
        assertTrue(obsidianMs > 5000L, "Obsidian should require > 5s with plain diamond pickaxe");

        // Stone hardness = 1.5 with Efficiency V + Haste II -> instant break (0ms)
        long instaStone = BlockAntiCheatListener.estimateMinBreakTimeMs(1.5f, diamondPick, 5, 1, -1, 0.65);
        assertEquals(0L, instaStone, "Eff V + Haste II stone should be instant break");
    }

    @Test
    void cancelsFastBreakOnObsidian() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_FASTBREAK)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_FASTBREAK)).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            when(world.getName()).thenReturn("world");

            Player player = env.player(UUID.randomUUID());
            when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(player.getEyeLocation()).thenReturn(new Location(world, 0, 65.6, 0));

            ItemStack hand = mock(ItemStack.class);
            when(hand.getType()).thenReturn(Material.DIAMOND_PICKAXE);
            when(hand.getEnchantmentLevel(any())).thenReturn(0);
            when(player.getInventory().getItemInMainHand()).thenReturn(hand);

            Block obsidian = mock(Block.class);
            when(obsidian.getWorld()).thenReturn(world);
            when(obsidian.getX()).thenReturn(2);
            when(obsidian.getY()).thenReturn(65);
            when(obsidian.getZ()).thenReturn(0);
            when(obsidian.getLocation()).thenReturn(new Location(world, 2, 65, 0));
            when(obsidian.getType()).thenReturn(Material.OBSIDIAN);

            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults());
            var listener = new BlockAntiCheatListener(env.security, tracker);

            // Start digging and immediately break obsidian in 0ms
            listener.onBlockDamage(new BlockDamageEvent(player, obsidian, BlockFace.NORTH, hand, false));
            var breakEvent = new BlockBreakEvent(obsidian, player);
            listener.onBlockBreak(breakEvent);

            assertTrue(breakEvent.isCancelled(), "Instant obsidian break should be cancelled");
            assertEquals(1, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_FASTBREAK));

            listener.close();
            tracker.close();
        }
    }

    @Test
    void cancelsSilentScaffoldLookingHorizontally() throws Exception {
        try (var env = new TestServer()) {
            when(env.modules.isEnabled(DefenseModule.ANTI_SCAFFOLD)).thenReturn(true);
            when(env.modules.getPenalty(DefenseModule.ANTI_SCAFFOLD)).thenReturn(PenaltyAction.NOTIFY);

            World world = mock(World.class);
            Player player = env.player(UUID.randomUUID());
            when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
            // Pitch = 0.0 (looking straight ahead, NOT looking down at feet)
            when(player.getLocation()).thenReturn(new Location(world, 0.5, 65.0, 0.5, 0f, 0f));

            Block placed = mock(Block.class);
            when(placed.getWorld()).thenReturn(world);
            when(placed.getX()).thenReturn(0);
            when(placed.getY()).thenReturn(64); // directly beneath feet
            when(placed.getZ()).thenReturn(0);

            Block against = mock(Block.class);
            when(against.getType()).thenReturn(Material.STONE);

            BlockState state = mock(BlockState.class);
            ItemStack item = mock(ItemStack.class);

            var tracker = new ViolationTracker(env.security, AntiCheatConfig.defaults());
            var listener = new BlockAntiCheatListener(env.security, tracker);

            var placeEvent = new BlockPlaceEvent(placed, state, against, item, player, true, EquipmentSlot.HAND);
            listener.onBlockPlace(placeEvent);

            assertTrue(placeEvent.isCancelled(), "Placing block beneath feet while looking horizontally should be cancelled");
            assertEquals(1, tracker.getViolationLevel(player.getUniqueId(), DefenseModule.ANTI_SCAFFOLD));

            listener.close();
            tracker.close();
        }
    }
}
