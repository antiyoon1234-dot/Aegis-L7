package com.l7defense.listener;

import com.l7defense.manager.PacketAntiXrayManager;
import com.l7defense.manager.SecurityManager;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.ModuleConfigManager;
import com.l7defense.module.PenaltyAction;
import com.l7defense.util.PaperAntiXrayConfigurator;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.File;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PacketAntiXrayTest {

    private Plugin plugin;
    private SecurityManager securityManager;
    private ModuleConfigManager moduleManager;
    private Player player;
    private UUID playerUuid;
    private World world;

    @BeforeEach
    void setUp() {
        plugin = Mockito.mock(Plugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("PacketAntiXrayTest"));

        securityManager = Mockito.mock(SecurityManager.class);
        moduleManager = Mockito.mock(ModuleConfigManager.class);
        when(securityManager.getModuleManager()).thenReturn(moduleManager);
        when(moduleManager.isEnabled(DefenseModule.ANTI_XRAY)).thenReturn(true);
        when(moduleManager.getPenalty(DefenseModule.ANTI_XRAY)).thenReturn(PenaltyAction.NOTIFY);

        playerUuid = UUID.randomUUID();
        player = Mockito.mock(Player.class);
        when(player.getUniqueId()).thenReturn(playerUuid);
        when(player.getName()).thenReturn("TestMiner");
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);

        world = Mockito.mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getEnvironment()).thenReturn(World.Environment.NORMAL);
    }

    @Test
    @DisplayName("PaperAntiXrayConfigurator: config/paper-world-defaults.yml 에 Engine-Mode 2 자동 설정 적용 검증")
    void testPaperEngineMode2AutoConfig(@TempDir File tempDir) {
        assertFalse(PaperAntiXrayConfigurator.isEngineMode2Enabled(tempDir));

        // Engine-Mode 2 적용
        boolean success = PaperAntiXrayConfigurator.applyEngineMode2(tempDir, Logger.getLogger("test"));
        assertTrue(success);

        File configFile = new File(tempDir, "config/paper-world-defaults.yml");
        assertTrue(configFile.exists());

        // 설정 파일 내용 검증
        YamlConfiguration config = YamlConfiguration.loadConfiguration(configFile);
        assertTrue(config.getBoolean("anticheat.anti-xray.enabled"));
        assertEquals(2, config.getInt("anticheat.anti-xray.engine-mode"));
        assertFalse(config.contains("anticheat.anti-xray.chunk-edge-mode"), "Deprecated chunk-edge-mode must not be written");
        assertFalse(config.getBoolean("anticheat.anti-xray.lava-obscures", true));
        assertFalse(config.getStringList("anticheat.anti-xray.hidden-blocks").contains("air"), "air must not be in default hidden-blocks");
        assertTrue(config.getStringList("anticheat.anti-xray.hidden-blocks").contains("diamond_ore"));
        assertTrue(config.getStringList("anticheat.anti-xray.hidden-blocks").contains("ancient_debris"));

        assertTrue(PaperAntiXrayConfigurator.isEngineMode2Enabled(tempDir));
    }

    @Test
    @DisplayName("PacketAntiXrayManager: 6면이 밀폐된 블록(Occluded) 검사 로직 검증")
    void testIsFullyOccluded() {
        PacketAntiXrayManager manager = new PacketAntiXrayManager(plugin, securityManager, true, false, true, true);

        Block block = Mockito.mock(Block.class);
        Block solidNeighbor = Mockito.mock(Block.class);
        when(solidNeighbor.getType()).thenReturn(Material.STONE);

        // 6면 모두 고체 돌 블록으로 둘러싸임
        for (BlockFace face : new BlockFace[]{BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
            when(block.getRelative(face)).thenReturn(solidNeighbor);
        }

        assertTrue(manager.isFullyOccluded(block));

        // 1면이 공기로 노출됨
        Block airNeighbor = Mockito.mock(Block.class);
        when(airNeighbor.getType()).thenReturn(Material.AIR);
        when(block.getRelative(BlockFace.UP)).thenReturn(airNeighbor);

        assertFalse(manager.isFullyOccluded(block));
    }

    @Test
    @DisplayName("PacketAntiXrayManager: 허니팟 가짜 다이아몬드 패킷 주입 및 ESP 채굴 적발 검증")
    void testDecoyTrapViolation() {
        PacketAntiXrayManager packetManager = new PacketAntiXrayManager(plugin, securityManager, true, false, true, true);
        AntiXrayListener listener = new AntiXrayListener(securityManager);
        listener.setPacketAntiXrayManager(packetManager);

        Location loc = new Location(world, 10, -30, 10);
        Block block = Mockito.mock(Block.class);
        when(block.getLocation()).thenReturn(loc);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(10);
        when(block.getY()).thenReturn(-30);
        when(block.getZ()).thenReturn(10);
        when(block.getType()).thenReturn(Material.STONE);
        BlockData stoneData = Mockito.mock(BlockData.class);
        when(block.getBlockData()).thenReturn(stoneData);

        // 허니팟 패킷 주입
        packetManager.injectDecoy(player, loc, Material.DIAMOND_ORE);
        assertTrue(packetManager.isDecoy(player, loc));

        // 유저가 가짜 광석을 타겟팅하여 채굴
        BlockBreakEvent breakEvent = new BlockBreakEvent(block, player);
        listener.onBlockBreak(breakEvent);

        // 이벤트가 취소되고 허니팟이 제거되며 보안 경고가 발생해야 함
        assertTrue(breakEvent.isCancelled());
        assertFalse(packetManager.isDecoy(player, loc));
        verify(securityManager, times(1)).handleViolation(eq(player), eq(DefenseModule.ANTI_XRAY), contains("X-Ray ESP 패킷 트랩 적발"));
    }

    @Test
    @DisplayName("PacketAntiXrayManager: 인접 블록 파괴 시 허니팟이 해제되지 않고 유지되는지 검증")
    void testAdjacentBlockBreakDoesNotDisarmDecoy() {
        PacketAntiXrayManager packetManager = new PacketAntiXrayManager(plugin, securityManager, true, false, true, true);

        Location decoyLoc = new Location(world, 10, -30, 10);
        packetManager.injectDecoy(player, decoyLoc, Material.DEEPSLATE_DIAMOND_ORE);
        assertTrue(packetManager.isDecoy(player, decoyLoc));

        // 허니팟 바로 앞 인접 블록 파괴
        Block adjacentBlock = Mockito.mock(Block.class);
        Location adjLoc = new Location(world, 9, -30, 10);
        when(adjacentBlock.getLocation()).thenReturn(adjLoc);
        Block defaultNeighbor = Mockito.mock(Block.class);
        when(defaultNeighbor.getLocation()).thenReturn(new Location(world, 0, 0, 0));
        when(adjacentBlock.getRelative(any(BlockFace.class))).thenReturn(defaultNeighbor);

        Block eastNeighbor = Mockito.mock(Block.class);
        when(eastNeighbor.getLocation()).thenReturn(decoyLoc);
        when(adjacentBlock.getRelative(BlockFace.EAST)).thenReturn(eastNeighbor);

        packetManager.revealAdjacentBlocks(player, adjacentBlock);

        // 인접 블록이 파괴되어도 허니팟은 여전히 유지되어야 함 (투시 유저 적발 대기)
        assertTrue(packetManager.isDecoy(player, decoyLoc));

        // clearDecoys 호출 시 정상 제거 확인
        packetManager.clearDecoys(player);
        assertFalse(packetManager.isDecoy(player, decoyLoc));
        assertEquals(0, packetManager.getActiveDecoyCount(playerUuid));
    }

    @Test
    @DisplayName("PacketAntiXrayManager: deployAutomaticDecoys 밀폐 암석 자동 감지 및 가짜 다이아 주입 검증")
    void testDeployAutomaticDecoys() {
        when(player.isOnline()).thenReturn(true);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);

        PacketAntiXrayManager packetManager = new PacketAntiXrayManager(
                plugin, securityManager, true, false, true, true, 2, 3, 5
        );

        Block solidBlock = Mockito.mock(Block.class);
        when(solidBlock.getType()).thenReturn(Material.DEEPSLATE);
        for (BlockFace face : new BlockFace[]{BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
            Block occl = Mockito.mock(Block.class);
            when(occl.getType()).thenReturn(Material.DEEPSLATE);
            when(solidBlock.getRelative(face)).thenReturn(occl);
        }

        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(invocation -> {
            Block b = Mockito.mock(Block.class);
            when(b.getType()).thenReturn(Material.DEEPSLATE);
            int x = invocation.getArgument(0);
            int y = invocation.getArgument(1);
            int z = invocation.getArgument(2);
            when(b.getLocation()).thenReturn(new Location(world, x, y, z));
            for (BlockFace face : new BlockFace[]{BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
                Block occl = Mockito.mock(Block.class);
                when(occl.getType()).thenReturn(Material.DEEPSLATE);
                when(b.getRelative(face)).thenReturn(occl);
            }
            return b;
        });

        Location center = new Location(world, 0, -20, 0);
        packetManager.deployAutomaticDecoys(player, center);

        assertTrue(packetManager.getActiveDecoyCount(playerUuid) > 0);
        assertTrue(packetManager.getActiveDecoyCount(playerUuid) <= 2);
    }

    @Test
    @DisplayName("PacketAntiXrayManager: 허니팟 시간 만료(TTL) 시 자동 삭제 및 원래 블록 복원 검증")
    void testDecoyAutoExpiration() {
        PacketAntiXrayManager packetManager = new PacketAntiXrayManager(plugin, securityManager, true, false, true, true, 3, 4, 8, 1);

        Location decoyLoc = new Location(world, 15, -20, 15);
        Block block = Mockito.mock(Block.class);
        when(block.getLocation()).thenReturn(decoyLoc);
        when(block.getBlockData()).thenReturn(Mockito.mock(BlockData.class));
        when(world.getBlockAt(decoyLoc)).thenReturn(block);

        // 1초 유효시간의 허니팟 주입
        packetManager.injectDecoy(player, decoyLoc, Material.DIAMOND_ORE, 1);
        assertTrue(packetManager.isDecoy(player, decoyLoc));
        assertEquals(1, packetManager.getActiveDecoyCount(playerUuid));

        // 만료 시간 경과 시뮬레이션: cleanExpiredDecoys 에 미래 시간 전달
        long futureTime = System.currentTimeMillis() + 2000L;
        packetManager.cleanExpiredDecoys(player, futureTime);

        // 만료 후 허니팟 자동 삭제 검증
        assertEquals(0, packetManager.getActiveDecoyCount(playerUuid));
    }

    @Test
    @DisplayName("PacketAntiXrayManager: 소수점/시선각이 포함된 Location 키 정규화 검증")
    void testDecoyLocationNormalization() {
        PacketAntiXrayManager packetManager = new PacketAntiXrayManager(plugin, securityManager, true, false, true, true);
        Location fractional = new Location(world, 12.7, -15.3, 8.9, 45.0f, -30.0f);
        Location exact = new Location(world, 12, -16, 8);

        packetManager.injectDecoy(player, fractional, Material.DEEPSLATE_DIAMOND_ORE);
        assertTrue(packetManager.isDecoy(player, exact));
        packetManager.removeDecoy(player, exact);
        assertFalse(packetManager.isDecoy(player, fractional));
    }

    @Test
    @DisplayName("PaperAntiXrayConfigurator: 이미 Engine-Mode 2가 켜진 경우 불필요한 덮어쓰기 방지 검증")
    void testPaperEngineMode2Idempotent(@TempDir File tempDir) {
        assertTrue(PaperAntiXrayConfigurator.applyEngineMode2(tempDir, Logger.getLogger("test")));
        File configFile = new File(tempDir, "config/paper-world-defaults.yml");
        assertTrue(configFile.setLastModified(1_000_000L));
        long mtimeBefore = configFile.lastModified();

        // 재호출 시 이미 활성화되어 있으므로 파일을 다시 쓰지 않아야 함
        assertTrue(PaperAntiXrayConfigurator.applyEngineMode2(tempDir, Logger.getLogger("test")));
        assertEquals(mtimeBefore, configFile.lastModified());
    }

    @Test
    @DisplayName("PacketAntiXrayManager: 타 월드(네더 등) 이동 후 만료 허니팟 정리 시 교차 월드 고스트 블록 패킷 미전송 검증")
    void testCrossWorldDecoyCleanupNeverSendsForeignWorldPacket() throws Exception {
        try (var env = new com.l7defense.TestServer()) {
            World overworld = Mockito.mock(World.class);
            World nether = Mockito.mock(World.class);
            when(overworld.getName()).thenReturn("world");
            when(nether.getName()).thenReturn("world_nether");
            when(overworld.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
            when(nether.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);

            Player p = env.player(UUID.randomUUID());
            when(p.getWorld()).thenReturn(overworld);

            PacketAntiXrayManager manager = new PacketAntiXrayManager(env.plugin, env.security, true, false, false, true, 3, 4, 8, 1);
            Location owLoc = new Location(overworld, 10, -20, 10);
            Block owBlock = Mockito.mock(Block.class);
            when(owBlock.getBlockData()).thenReturn(Mockito.mock(BlockData.class));
            when(overworld.getBlockAt(10, -20, 10)).thenReturn(owBlock);

            manager.injectDecoy(p, owLoc, Material.DEEPSLATE_DIAMOND_ORE, 1);
            clearInvocations(p);

            // 플레이어가 네더로 이동한 뒤 오버월드 허니팟이 만료되어 정리됨
            when(p.getWorld()).thenReturn(nether);
            manager.cleanExpiredDecoys(p, System.currentTimeMillis() + 5000L);

            // 네더에 있는 플레이어에게 오버월드 좌표 sendBlockChange가 절대 전송되지 않아야 함
            verify(p, never()).sendBlockChange(any(Location.class), any(BlockData.class));
            assertEquals(0, manager.getActiveDecoyCount(p.getUniqueId()));
            manager.close();
        }
    }

    @Test
    @DisplayName("PacketAntiXrayManager: 폭발 및 타 플레이어 인접 채굴 시 자동 허니팟 즉시 해제 검증")
    void testExplosionAndOtherPlayerBreakDisarmAutoDecoys() throws Exception {
        try (var env = new com.l7defense.TestServer()) {
            World w = Mockito.mock(World.class);
            when(w.getName()).thenReturn("world");
            when(w.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);

            Player owner = env.player(UUID.randomUUID());
            Player other = env.player(UUID.randomUUID());
            when(owner.getWorld()).thenReturn(w);
            when(other.getWorld()).thenReturn(w);

            Block defaultAir = Mockito.mock(Block.class);
            when(defaultAir.getLocation()).thenReturn(new Location(w, 0, 0, 0));
            when(defaultAir.getBlockData()).thenReturn(Mockito.mock(BlockData.class));

            Block decoyBlock1 = Mockito.mock(Block.class);
            Location decoyLoc1 = new Location(w, 10, -20, 10);
            when(decoyBlock1.getLocation()).thenReturn(decoyLoc1);
            when(decoyBlock1.getBlockData()).thenReturn(Mockito.mock(BlockData.class));
            when(decoyBlock1.getRelative(any(BlockFace.class))).thenReturn(defaultAir);
            when(w.getBlockAt(10, -20, 10)).thenReturn(decoyBlock1);

            Block adjBroken = Mockito.mock(Block.class);
            when(adjBroken.getLocation()).thenReturn(new Location(w, 9, -20, 10));
            when(adjBroken.getBlockData()).thenReturn(Mockito.mock(BlockData.class));
            when(adjBroken.getRelative(any(BlockFace.class))).thenReturn(defaultAir);
            when(adjBroken.getRelative(BlockFace.EAST)).thenReturn(decoyBlock1);

            Block decoyBlock2 = Mockito.mock(Block.class);
            Location decoyLoc2 = new Location(w, 20, -20, 20);
            when(decoyBlock2.getLocation()).thenReturn(decoyLoc2);
            when(decoyBlock2.getBlockData()).thenReturn(Mockito.mock(BlockData.class));
            when(w.getBlockAt(20, -20, 20)).thenReturn(decoyBlock2);

            Block exploded = Mockito.mock(Block.class);
            when(exploded.getLocation()).thenReturn(new Location(w, 19, -20, 20));
            when(exploded.getRelative(any(BlockFace.class))).thenReturn(defaultAir);
            when(exploded.getRelative(BlockFace.EAST)).thenReturn(decoyBlock2);

            PacketAntiXrayManager manager = new PacketAntiXrayManager(env.plugin, env.security, true, false, false, true);
            // Inject automatic decoys (manual = false)
            manager.injectDecoy(owner, decoyLoc1, Material.DEEPSLATE_DIAMOND_ORE, 60, false);
            manager.injectDecoy(owner, decoyLoc2, Material.DEEPSLATE_DIAMOND_ORE, 60, false);
            assertTrue(manager.isDecoy(owner, decoyLoc1));
            assertTrue(manager.isDecoy(owner, decoyLoc2));

            // Other player breaks adjacent block -> owner's auto-decoy 1 must be disarmed
            manager.revealAdjacentBlocks(other, adjBroken);
            assertFalse(manager.isDecoy(owner, decoyLoc1), "Other player breaking adjacent block must disarm auto-decoy");
            assertTrue(manager.isDecoy(owner, decoyLoc2));

            // Explosion adjacent to auto-decoy 2 -> must be disarmed
            manager.onBlocksExploded(java.util.List.of(exploded));
            assertFalse(manager.isDecoy(owner, decoyLoc2), "Explosion near auto-decoy must disarm it");

            manager.close();
        }
    }
}
