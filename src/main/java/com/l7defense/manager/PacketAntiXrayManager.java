package com.l7defense.manager;

import com.l7defense.listener.AntiXrayListener;
import com.l7defense.util.PaperAntiXrayConfigurator;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/**
 * 패킷 단위 광석 난수화 및 위장/은닉 방어 매니저.
 * - BlockPosKey(worldName, x, y, z) 불변 레코드를 사용하여 World/CraftWorld 강참조 메모리 누수(F-03/LEAK-04) 원천 차단
 * - 런타임 모듈 비활성화 시 모든 위장 블록 및 허니팟을 즉시 복원하는 restoreAllBlocksAndDecoys() 제공(BUG-04 해결)
 */
public class PacketAntiXrayManager implements AutoCloseable {

    public record BlockPosKey(String worldName, int x, int y, int z) {
        public static BlockPosKey from(Location loc) {
            if (loc == null || loc.getWorld() == null) return null;
            return new BlockPosKey(loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        }

        public double distanceSquared(int ox, int oy, int oz) {
            double dx = (double) x - ox;
            double dy = (double) y - oy;
            double dz = (double) z - oz;
            return dx * dx + dy * dy + dz * dz;
        }

        public Location toLocation(World world) {
            if (world == null || !worldName.equals(world.getName())) return null;
            return new Location(world, x, y, z);
        }
    }

    public record DecoyEntry(Material fakeOre, long createdAt, long expiresAt, boolean manual) {
        public DecoyEntry(Material fakeOre, long createdAt, long expiresAt) {
            this(fakeOre, createdAt, expiresAt, true);
        }

        public boolean isExpired(long now) {
            return now >= expiresAt;
        }
    }

    private final Plugin plugin;
    private final SecurityManager securityManager;
    private final Logger logger;

    private boolean enabled;
    private boolean clientMaskingEnabled;
    private boolean decoysEnabled;
    private int maxDecoysPerPlayer;
    private int decoyMinDistance;
    private int decoyMaxDistance;
    private int decoyLifetimeSeconds;
    private volatile boolean paperEngine2Active;
    private org.bukkit.scheduler.BukkitTask cleanupTask;

    private static final BlockFace[] FACES = {
            BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };

    // World 강참조 없는 불변 BlockPosKey 기반 컬렉션
    private final Map<UUID, Set<BlockPosKey>> maskedBlocks = new ConcurrentHashMap<>();
    private final Map<UUID, Map<BlockPosKey, DecoyEntry>> activeDecoys = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastScanTime = new ConcurrentHashMap<>();

    public PacketAntiXrayManager(Plugin plugin, SecurityManager securityManager, boolean enabled,
                                 boolean autoConfigurePaper, boolean clientMaskingEnabled, boolean decoysEnabled) {
        this(plugin, securityManager, enabled, autoConfigurePaper, clientMaskingEnabled, decoysEnabled, 3, 4, 8, 45);
    }

    public PacketAntiXrayManager(Plugin plugin, SecurityManager securityManager, boolean enabled,
                                 boolean autoConfigurePaper, boolean clientMaskingEnabled, boolean decoysEnabled,
                                 int maxDecoysPerPlayer, int decoyMinDistance, int decoyMaxDistance) {
        this(plugin, securityManager, enabled, autoConfigurePaper, clientMaskingEnabled, decoysEnabled,
                maxDecoysPerPlayer, decoyMinDistance, decoyMaxDistance, 45);
    }

    public PacketAntiXrayManager(Plugin plugin, SecurityManager securityManager, boolean enabled,
                                 boolean autoConfigurePaper, boolean clientMaskingEnabled, boolean decoysEnabled,
                                 int maxDecoysPerPlayer, int decoyMinDistance, int decoyMaxDistance,
                                 int decoyLifetimeSeconds) {
        this.plugin = plugin;
        this.securityManager = securityManager;
        this.logger = plugin != null ? plugin.getLogger() : Logger.getLogger("PacketAntiXrayManager");
        this.enabled = enabled;
        this.clientMaskingEnabled = clientMaskingEnabled;
        this.decoysEnabled = decoysEnabled;
        this.maxDecoysPerPlayer = Math.max(1, maxDecoysPerPlayer);
        this.decoyMinDistance = Math.max(2, decoyMinDistance);
        this.decoyMaxDistance = Math.max(this.decoyMinDistance + 1, decoyMaxDistance);
        this.decoyLifetimeSeconds = Math.max(5, decoyLifetimeSeconds);

        if (enabled && autoConfigurePaper) {
            setupPaperEngineMode2(false);
        } else {
            this.paperEngine2Active = isPaperEngineMode2Active();
        }

        if (plugin != null && Bukkit.getServer() != null) {
            try {
                this.cleanupTask = Bukkit.getScheduler().runTaskTimer(plugin, this::cleanAllExpiredDecoys, 100L, 100L);
            } catch (Throwable ignored) {}
        }
    }

    private static File getServerDir() {
        File serverDir = Bukkit.getServer() != null ? Bukkit.getWorldContainer() : null;
        return serverDir != null ? serverDir : new File(".");
    }

    public void setupPaperEngineMode2() {
        setupPaperEngineMode2(true);
    }

    public void setupPaperEngineMode2(boolean forceReload) {
        File serverDir = getServerDir();
        PaperAntiXrayConfigurator.applyEngineMode2(serverDir, logger, forceReload);
        this.paperEngine2Active = PaperAntiXrayConfigurator.isEngineMode2Enabled(serverDir);
    }

    public boolean isPaperEngineMode2Active() {
        File serverDir = getServerDir();
        boolean active = PaperAntiXrayConfigurator.isEngineMode2Enabled(serverDir);
        this.paperEngine2Active = active;
        return active;
    }

    public void onBlockAction(Player player, Block brokenBlock) {
        if (!enabled || player == null || brokenBlock == null) return;

        revealAdjacentBlocks(player, brokenBlock);

        long now = System.currentTimeMillis();
        Long last = lastScanTime.get(player.getUniqueId());
        if (last == null || now - last >= 1500) {
            lastScanTime.put(player.getUniqueId(), now);
            if (clientMaskingEnabled && !paperEngine2Active) {
                scanAndMaskHiddenOres(player, brokenBlock.getLocation());
            }
            if (decoysEnabled) {
                deployAutomaticDecoys(player, brokenBlock.getLocation());
            }
        }
    }

    public void revealAdjacentBlocks(Player player, Block brokenBlock) {
        if (player == null || brokenBlock == null) return;
        UUID actorId = player.getUniqueId();

        // 깨진 블록 자체는 서버가 AIR를 전송하므로 구 블록 패킷을 보내지 않고 캐시에서만 제거 (고스트 블록 방지)
        BlockPosKey brokenKey = BlockPosKey.from(brokenBlock.getLocation());
        if (brokenKey != null) {
            for (Set<BlockPosKey> set : maskedBlocks.values()) {
                set.remove(brokenKey);
            }
            for (Map<BlockPosKey, DecoyEntry> decoys : activeDecoys.values()) {
                DecoyEntry entry = decoys.get(brokenKey);
                if (entry != null && !entry.manual()) {
                    decoys.remove(brokenKey);
                }
            }
        }

        for (BlockFace face : FACES) {
            Block neighbor = brokenBlock.getRelative(face);
            if (neighbor == null) continue;
            BlockPosKey key = BlockPosKey.from(neighbor.getLocation());
            if (key == null) continue;
            BlockData realData = neighbor.getBlockData();

            // 1) 모든 플레이어의 마스킹 목록에서 제거 후 실제 블록 복원
            for (Map.Entry<UUID, Set<BlockPosKey>> maskedEntry : maskedBlocks.entrySet()) {
                if (maskedEntry.getValue().remove(key)) {
                    Player owner = resolvePlayer(maskedEntry.getKey(), player);
                    if (owner != null) {
                        sendSafeBlockChange(owner, key, realData);
                    }
                }
            }

            // 2) 모든 플레이어의 자동 허니팟(!manual) 즉시 제거 및 복원; 수동 허니팟은 본인 인접 파괴 시 15초 단축 유지
            for (Map.Entry<UUID, Map<BlockPosKey, DecoyEntry>> decoyOwnerEntry : activeDecoys.entrySet()) {
                UUID ownerId = decoyOwnerEntry.getKey();
                Map<BlockPosKey, DecoyEntry> decoys = decoyOwnerEntry.getValue();
                DecoyEntry entry = decoys.get(key);
                if (entry == null) continue;
                if (!entry.manual()) {
                    decoys.remove(key);
                    Player owner = resolvePlayer(ownerId, player);
                    if (owner != null) {
                        sendSafeRealBlockChange(owner, key);
                    }
                } else if (actorId.equals(ownerId)) {
                    long shortenedExpiry = Math.min(entry.expiresAt(), System.currentTimeMillis() + 15_000L);
                    decoys.put(key, new DecoyEntry(entry.fakeOre(), entry.createdAt(), shortenedExpiry, true));
                }
            }
        }
    }

    /** 폭발(TNT/네더 침대/크리퍼 등)로 노출된 모든 플레이어의 자동 허니팟 및 마스킹 블록을 즉시 복원합니다. */
    public void onBlocksExploded(List<Block> blocks) {
        if (blocks == null || blocks.isEmpty()) return;
        Set<BlockPosKey> explodedKeys = new HashSet<>(blocks.size());
        Set<BlockPosKey> neighborKeys = new HashSet<>(blocks.size() * 4);
        for (Block block : blocks) {
            if (block == null) continue;
            BlockPosKey center = BlockPosKey.from(block.getLocation());
            if (center != null) explodedKeys.add(center);
            for (BlockFace face : FACES) {
                Block neighbor = block.getRelative(face);
                if (neighbor != null) {
                    BlockPosKey nk = BlockPosKey.from(neighbor.getLocation());
                    if (nk != null) neighborKeys.add(nk);
                }
            }
        }
        // 파괴될 중심 블록은 생존 인접 블록 집합에서 제외하여 폭발 후 고스트 블록 전송 방지
        neighborKeys.removeAll(explodedKeys);
        if (explodedKeys.isEmpty() && neighborKeys.isEmpty()) return;

        for (Map.Entry<UUID, Set<BlockPosKey>> maskedEntry : maskedBlocks.entrySet()) {
            Player owner = Bukkit.getServer() != null ? Bukkit.getPlayer(maskedEntry.getKey()) : null;
            Set<BlockPosKey> set = maskedEntry.getValue();
            for (BlockPosKey key : explodedKeys) {
                set.remove(key);
            }
            for (BlockPosKey key : neighborKeys) {
                if (set.remove(key) && owner != null) {
                    sendSafeRealBlockChange(owner, key);
                }
            }
        }

        for (Map.Entry<UUID, Map<BlockPosKey, DecoyEntry>> decoyOwnerEntry : activeDecoys.entrySet()) {
            Player owner = Bukkit.getServer() != null ? Bukkit.getPlayer(decoyOwnerEntry.getKey()) : null;
            Map<BlockPosKey, DecoyEntry> decoys = decoyOwnerEntry.getValue();
            for (BlockPosKey key : explodedKeys) {
                DecoyEntry entry = decoys.get(key);
                if (entry != null && !entry.manual()) {
                    decoys.remove(key);
                }
            }
            for (BlockPosKey key : neighborKeys) {
                DecoyEntry entry = decoys.get(key);
                if (entry != null && !entry.manual()) {
                    decoys.remove(key);
                    if (owner != null) {
                        sendSafeRealBlockChange(owner, key);
                    }
                }
            }
        }
    }

    private static Player resolvePlayer(UUID ownerId, Player fallbackActor) {
        if (fallbackActor != null && ownerId.equals(fallbackActor.getUniqueId())) {
            return fallbackActor;
        }
        return Bukkit.getServer() != null ? Bukkit.getPlayer(ownerId) : null;
    }

    private static void sendSafeBlockChange(Player player, BlockPosKey key, BlockData data) {
        if (Bukkit.getServer() == null || player == null || !player.isOnline() || key == null || data == null) return;
        World world = player.getWorld();
        if (world == null || !key.worldName().equals(world.getName())) return;
        if (!world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) return;
        try {
            player.sendBlockChange(new Location(world, key.x(), key.y(), key.z()), data);
        } catch (Throwable ignored) {}
    }

    private static void sendSafeRealBlockChange(Player player, BlockPosKey key) {
        if (Bukkit.getServer() == null || player == null || !player.isOnline() || key == null) return;
        World world = player.getWorld();
        if (world == null || !key.worldName().equals(world.getName())) return;
        if (!world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) return;
        try {
            Location loc = new Location(world, key.x(), key.y(), key.z());
            player.sendBlockChange(loc, world.getBlockAt(key.x(), key.y(), key.z()).getBlockData());
        } catch (Throwable ignored) {}
    }

    public void scanAndMaskHiddenOres(Player player, Location center) {
        if (player == null || center == null) return;
        World world = center.getWorld();
        if (world == null) return;

        int playerY = center.getBlockY();
        boolean isNether = world.getEnvironment() == World.Environment.NETHER;
        if (!isNether && playerY >= 64) return;

        int cx = center.getBlockX();
        int cy = center.getBlockY();
        int cz = center.getBlockZ();
        String worldName = world.getName();

        Set<BlockPosKey> playerMasked = maskedBlocks.computeIfAbsent(player.getUniqueId(), k -> ConcurrentHashMap.newKeySet());
        if (playerMasked.size() > 300) {
            playerMasked.removeIf(pos -> !worldName.equals(pos.worldName()) || pos.distanceSquared(cx, cy, cz) > 1024);
        }

        int radiusXZ = 6;
        int radiusY = 3;

        for (int dx = -radiusXZ; dx <= radiusXZ; dx++) {
            for (int dy = -radiusY; dy <= radiusY; dy++) {
                int y = cy + dy;
                if (y < world.getMinHeight() || y >= world.getMaxHeight()) continue;
                for (int dz = -radiusXZ; dz <= radiusXZ; dz++) {
                    int x = cx + dx;
                    int z = cz + dz;

                    if (Bukkit.getServer() != null && !world.isChunkLoaded(x >> 4, z >> 4)) continue;

                    Block block = world.getBlockAt(x, y, z);
                    Material mat = block.getType();

                    if (AntiXrayListener.RARE_ORES.contains(mat)) {
                        BlockPosKey key = new BlockPosKey(worldName, x, y, z);
                        if (isFullyOccluded(block) && !playerMasked.contains(key)) {
                            if (Bukkit.getServer() != null) {
                                try {
                                    BlockData fakeData = getMaskBlockData(world, y);
                                    sendSafeBlockChange(player, key, fakeData);
                                } catch (Throwable ignored) {}
                            }
                            playerMasked.add(key);
                        }
                    }
                }
            }
        }
    }

    public boolean isFullyOccluded(Block block) {
        for (BlockFace face : FACES) {
            Block rel = block.getRelative(face);
            if (rel == null) return false;
            Material type = rel.getType();
            if (type.isAir() || !type.isOccluding()) {
                return false;
            }
        }
        return true;
    }

    private BlockData getMaskBlockData(World world, int y) {
        if (world.getEnvironment() == World.Environment.NETHER) {
            return Material.NETHERRACK.createBlockData();
        } else if (y < 0) {
            return Material.DEEPSLATE.createBlockData();
        } else {
            return Material.STONE.createBlockData();
        }
    }

    public boolean isDecoy(Player player, Location loc) {
        if (player == null || loc == null) return false;
        BlockPosKey key = BlockPosKey.from(loc);
        if (key == null) return false;
        Map<BlockPosKey, DecoyEntry> decoys = activeDecoys.get(player.getUniqueId());
        if (decoys == null) return false;
        DecoyEntry entry = decoys.get(key);
        if (entry == null) return false;
        if (entry.isExpired(System.currentTimeMillis())) {
            decoys.remove(key);
            sendSafeRealBlockChange(player, key);
            return false;
        }
        return true;
    }

    public void removeDecoy(Player player, Location loc) {
        if (player == null || loc == null) return;
        BlockPosKey key = BlockPosKey.from(loc);
        if (key == null) return;
        Map<BlockPosKey, DecoyEntry> decoys = activeDecoys.get(player.getUniqueId());
        if (decoys != null) {
            decoys.remove(key);
            sendSafeRealBlockChange(player, key);
            UUID playerId = player.getUniqueId();
            if (Bukkit.getServer() != null && plugin != null && plugin.isEnabled()) {
                try {
                    Bukkit.getScheduler().runTaskLater(plugin, () -> {
                        Player online = Bukkit.getPlayer(playerId);
                        if (online != null && online.isOnline()) {
                            sendSafeRealBlockChange(online, key);
                        }
                    }, 1L);
                } catch (Throwable ignored) {}
            }
        }
    }

    public void injectDecoy(Player player, Location loc, Material fakeOre) {
        injectDecoy(player, loc, fakeOre, decoyLifetimeSeconds);
    }

    public void injectDecoy(Player player, Location loc, Material fakeOre, int lifetimeSec) {
        injectDecoy(player, loc, fakeOre, lifetimeSec, true);
    }

    public void injectDecoy(Player player, Location loc, Material fakeOre, int lifetimeSec, boolean manual) {
        if (player == null || loc == null || fakeOre == null) return;
        BlockPosKey key = BlockPosKey.from(loc);
        if (key == null) return;
        long now = System.currentTimeMillis();
        long expiresAt = now + (lifetimeSec * 1000L);
        Map<BlockPosKey, DecoyEntry> decoys = activeDecoys.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>());
        decoys.put(key, new DecoyEntry(fakeOre, now, expiresAt, manual));
        if (Bukkit.getServer() != null) {
            try {
                sendSafeBlockChange(player, key, fakeOre.createBlockData());
            } catch (Throwable ignored) {}
        }
    }

    public void deployAutomaticDecoys(Player player, Location center) {
        if (!enabled || !decoysEnabled || player == null || !player.isOnline() || center == null) return;
        if (player.hasPermission("l7defense.admin") || player.hasPermission("l7defense.bypass.anticheat")) return;
        World world = center.getWorld();
        if (world == null) return;

        int playerY = center.getBlockY();
        boolean isNether = world.getEnvironment() == World.Environment.NETHER;
        if (!isNether && playerY >= 64) return;

        String worldName = world.getName();
        int cx = center.getBlockX();
        int cy = center.getBlockY();
        int cz = center.getBlockZ();

        Map<BlockPosKey, DecoyEntry> decoys = activeDecoys.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>());

        long now = System.currentTimeMillis();
        decoys.entrySet().removeIf(entry -> {
            BlockPosKey pos = entry.getKey();
            boolean differentWorld = !worldName.equals(pos.worldName());
            if (differentWorld || pos.distanceSquared(cx, cy, cz) > 400 || entry.getValue().isExpired(now)) {
                if (!differentWorld) {
                    sendSafeRealBlockChange(player, pos);
                }
                return true;
            }
            return false;
        });

        if (decoys.size() >= maxDecoysPerPlayer) {
            return;
        }

        Location pLoc = player.getLocation();
        double lookX = 0, lookZ = 0;
        boolean hasLook = false;
        if (pLoc != null && pLoc.getDirection() != null) {
            org.bukkit.util.Vector dir = pLoc.getDirection().setY(0);
            if (dir.lengthSquared() > 1e-4) {
                dir.normalize();
                lookX = dir.getX();
                lookZ = dir.getZ();
                hasLook = true;
            }
        }

        int needed = maxDecoysPerPlayer - decoys.size();
        int attempts = 0;
        ThreadLocalRandom rng = ThreadLocalRandom.current();

        while (needed > 0 && attempts < 36) {
            attempts++;
            double angle = rng.nextDouble(0, Math.PI * 2.0);
            double dist = rng.nextDouble(decoyMinDistance, decoyMaxDistance + 0.99);
            int dx = (int) Math.round(Math.cos(angle) * dist);
            int dz = (int) Math.round(Math.sin(angle) * dist);
            int dy = rng.nextInt(-3, 4);

            if (hasLook && dy >= -1 && dy <= 2) {
                double len = Math.hypot(dx, dz);
                if (len > 0 && ((dx * lookX + dz * lookZ) / len) > 0.7) continue;
            }

            int targetX = cx + dx;
            int targetY = cy + dy;
            int targetZ = cz + dz;

            if (targetY < world.getMinHeight() + 2 || targetY > world.getMaxHeight() - 2) continue;
            if (Bukkit.getServer() != null && !world.isChunkLoaded(targetX >> 4, targetZ >> 4)) continue;

            Block candidate = world.getBlockAt(targetX, targetY, targetZ);
            Material type = candidate.getType();

            if (!isStandardGroundRock(type)) continue;
            if (!isFullyOccluded(candidate)) continue;

            BlockPosKey candidateKey = new BlockPosKey(worldName, targetX, targetY, targetZ);
            if (decoys.containsKey(candidateKey)) continue;

            Material fakeOre;
            if (isNether) {
                fakeOre = Material.ANCIENT_DEBRIS;
            } else if (targetY < 0) {
                fakeOre = Material.DEEPSLATE_DIAMOND_ORE;
            } else {
                fakeOre = Material.DIAMOND_ORE;
            }

            injectDecoy(player, new Location(world, targetX, targetY, targetZ), fakeOre, decoyLifetimeSeconds, false);
            needed--;
        }
    }

    public void cleanAllExpiredDecoys() {
        if (Bukkit.getServer() == null) return;
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            cleanExpiredDecoys(player, now);
        }
    }

    public void cleanExpiredDecoys(Player player) {
        cleanExpiredDecoys(player, System.currentTimeMillis());
    }

    public void cleanExpiredDecoys(Player player, long now) {
        if (player == null) return;
        Map<BlockPosKey, DecoyEntry> decoys = activeDecoys.get(player.getUniqueId());
        if (decoys == null || decoys.isEmpty()) return;

        Iterator<Map.Entry<BlockPosKey, DecoyEntry>> it = decoys.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPosKey, DecoyEntry> entry = it.next();
            if (entry.getValue().isExpired(now)) {
                it.remove();
                sendSafeRealBlockChange(player, entry.getKey());
            }
        }
    }

    /** 런타임에 anti_xray 모듈이 OFF로 전환될 때 모든 온라인 플레이어의 마스킹/허니팟을 즉시 복구합니다. */
    public void restoreAllBlocksAndDecoys() {
        if (Bukkit.getServer() != null) {
            try {
                for (Player player : Bukkit.getOnlinePlayers()) {
                    Set<BlockPosKey> masked = maskedBlocks.remove(player.getUniqueId());
                    if (masked != null) {
                        for (BlockPosKey pos : masked) {
                            sendSafeRealBlockChange(player, pos);
                        }
                    }
                    Map<BlockPosKey, DecoyEntry> decoys = activeDecoys.remove(player.getUniqueId());
                    if (decoys != null) {
                        for (BlockPosKey pos : decoys.keySet()) {
                            sendSafeRealBlockChange(player, pos);
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        maskedBlocks.clear();
        activeDecoys.clear();
        lastScanTime.clear();
    }

    public void onWorldUnload(String worldName) {
        if (worldName == null) return;
        for (Set<BlockPosKey> set : maskedBlocks.values()) {
            set.removeIf(pos -> worldName.equals(pos.worldName()));
        }
        for (Map<BlockPosKey, DecoyEntry> map : activeDecoys.values()) {
            map.keySet().removeIf(pos -> worldName.equals(pos.worldName()));
        }
    }

    public void onPlayerChangedWorld(Player player) {
        if (player == null) return;
        UUID uuid = player.getUniqueId();
        maskedBlocks.remove(uuid);
        activeDecoys.remove(uuid);
    }

    public static boolean isStandardGroundRock(Material type) {
        return type == Material.STONE || type == Material.DEEPSLATE || type == Material.TUFF
                || type == Material.ANDESITE || type == Material.DIORITE || type == Material.GRANITE
                || type == Material.NETHERRACK || type == Material.BLACKSTONE || type == Material.BASALT;
    }

    public void clearDecoys(Player player) {
        if (player == null) return;
        Map<BlockPosKey, DecoyEntry> decoys = activeDecoys.remove(player.getUniqueId());
        if (decoys != null) {
            for (BlockPosKey pos : decoys.keySet()) {
                sendSafeRealBlockChange(player, pos);
            }
        }
    }

    public int getActiveDecoyCount(UUID uuid) {
        Map<BlockPosKey, DecoyEntry> map = activeDecoys.get(uuid);
        if (map == null) return 0;
        long now = System.currentTimeMillis();
        return (int) map.values().stream().filter(e -> !e.isExpired(now)).count();
    }

    public int getMaxDecoysPerPlayer() { return maxDecoysPerPlayer; }
    public void setMaxDecoysPerPlayer(int maxDecoysPerPlayer) { this.maxDecoysPerPlayer = maxDecoysPerPlayer; }
    public int getDecoyMinDistance() { return decoyMinDistance; }
    public void setDecoyMinDistance(int decoyMinDistance) { this.decoyMinDistance = decoyMinDistance; }
    public int getDecoyMaxDistance() { return decoyMaxDistance; }
    public void setDecoyMaxDistance(int decoyMaxDistance) { this.decoyMaxDistance = decoyMaxDistance; }
    public int getDecoyLifetimeSeconds() { return decoyLifetimeSeconds; }
    public void setDecoyLifetimeSeconds(int decoyLifetimeSeconds) { this.decoyLifetimeSeconds = Math.max(5, decoyLifetimeSeconds); }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isClientMaskingEnabled() { return clientMaskingEnabled; }
    public void setClientMaskingEnabled(boolean clientMaskingEnabled) { this.clientMaskingEnabled = clientMaskingEnabled; }
    public boolean isDecoysEnabled() { return decoysEnabled; }
    public void setDecoysEnabled(boolean decoysEnabled) { this.decoysEnabled = decoysEnabled; }

    public Set<Location> getMaskedBlocks(UUID uuid) {
        Set<BlockPosKey> keys = maskedBlocks.get(uuid);
        if (keys == null || keys.isEmpty()) return Collections.emptySet();
        Set<Location> result = new HashSet<>(keys.size());
        for (BlockPosKey k : keys) {
            World w = Bukkit.getServer() != null ? Bukkit.getWorld(k.worldName()) : null;
            result.add(new Location(w, k.x(), k.y(), k.z()));
        }
        return Collections.unmodifiableSet(result);
    }

    public void onPlayerQuit(Player player) {
        if (player == null) return;
        UUID uuid = player.getUniqueId();
        maskedBlocks.remove(uuid);
        activeDecoys.remove(uuid);
        lastScanTime.remove(uuid);
    }

    @Override
    public void close() {
        if (cleanupTask != null) {
            try { cleanupTask.cancel(); } catch (Throwable ignored) {}
            cleanupTask = null;
        }
        restoreAllBlocksAndDecoys();
    }
}
