package com.l7defense.anticheat;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.Objects;
import java.util.UUID;

/**
 * World 객체에 대한 강참조(CraftWorld 메모리 누수) 없이 안전 위치 좌표를 보관하는 불변 값 객체.
 */
public record SafePosition(UUID worldId, String worldName, double x, double y, double z, float yaw, float pitch) {

    public static SafePosition from(Location loc) {
        if (loc == null || loc.getWorld() == null) return null;
        return new SafePosition(
                loc.getWorld().getUID(),
                loc.getWorld().getName(),
                loc.getX(), loc.getY(), loc.getZ(),
                loc.getYaw(), loc.getPitch()
        );
    }

    public boolean isSameWorld(World world) {
        if (world == null) return false;
        if (worldId != null && world.getUID() != null) {
            return worldId.equals(world.getUID());
        }
        return Objects.equals(worldName, world.getName());
    }

    public Location toLocation(World fallbackWorld) {
        World w = null;
        if (Bukkit.getServer() != null) {
            if (worldId != null) w = Bukkit.getWorld(worldId);
            if (w == null && worldName != null) w = Bukkit.getWorld(worldName);
        }
        if (w == null && isSameWorld(fallbackWorld)) {
            w = fallbackWorld;
        }
        if (w == null) return null;
        return new Location(w, x, y, z, yaw, pitch);
    }
}
