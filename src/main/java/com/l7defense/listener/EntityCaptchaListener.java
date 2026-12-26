package com.l7defense.listener;

import com.l7defense.manager.SecurityManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 3D 물리 엔티티 캡챠 (Moving Entity Captcha).
 * - O(1) UUID 기반 보호 조회 + WeakReference 엔티티 참조(LEAK-05 해결)
 * - Paper setVisibleByDefault(false) + showEntity 적용으로 신규 접속자에게 타인의 캡챠가 노출되지 않도록 수정(BUG-11 해결)
 */
public final class EntityCaptchaListener implements Listener, AutoCloseable {

    private record CaptchaHandle(UUID entityId, WeakReference<ArmorStand> ref) {}

    private final Plugin plugin;
    private final SecurityManager securityManager;
    private final boolean enabled;

    private final Map<UUID, CaptchaHandle> captchaEntities = new ConcurrentHashMap<>();
    private final Set<UUID> captchaEntityIds = ConcurrentHashMap.newKeySet();
    private final com.l7defense.util.PlayerTasks tasks;

    public EntityCaptchaListener(Plugin plugin, SecurityManager securityManager, boolean enabled) {
        this.plugin = plugin;
        this.tasks = new com.l7defense.util.PlayerTasks(plugin);
        this.securityManager = securityManager;
        this.enabled = enabled;
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (!enabled) return;

        Player player = event.getPlayer();
        if (securityManager.needsEntityCaptcha(player.getUniqueId())) {
            tasks.later(player, "open", 20L, () -> spawnCaptchaEntity(player));
        }
    }

    public void spawnCaptchaEntity(Player player) {
        if (!player.isOnline() || !securityManager.needsEntityCaptcha(player.getUniqueId())) return;
        remove(player.getUniqueId());

        org.bukkit.util.Vector dir = player.getLocation().getDirection().setY(0);
        if (dir.lengthSquared() < 1e-4) {
            dir = new org.bukkit.util.Vector(0, 0, 1);
        } else {
            dir.normalize();
        }
        Location loc = player.getLocation().clone();
        for (double step = 0.5; step <= 2.2; step += 0.5) {
            Location candidate = player.getLocation().clone().add(dir.clone().multiply(step));
            if (candidate.getBlock().getType().isSolid() || candidate.clone().add(0, 1, 0).getBlock().getType().isSolid()) {
                break;
            }
            loc = candidate;
        }

        ArmorStand stand;
        try {
            stand = (ArmorStand) player.getWorld().spawnEntity(loc, EntityType.ARMOR_STAND);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("[L7] 3D 캡챠 생성 실패: " + ex.getMessage());
            retryUnavailable(player);
            return;
        }
        if (!stand.isValid()) {
            stand.remove();
            retryUnavailable(player);
            return;
        }
        stand.setVisible(false);
        stand.setGravity(false);
        stand.setInvulnerable(false);
        stand.setPersistent(false);
        stand.setCollidable(false);
        try {
            stand.addDisabledSlots(
                    org.bukkit.inventory.EquipmentSlot.HEAD,
                    org.bukkit.inventory.EquipmentSlot.CHEST,
                    org.bukkit.inventory.EquipmentSlot.LEGS,
                    org.bukkit.inventory.EquipmentSlot.FEET,
                    org.bukkit.inventory.EquipmentSlot.HAND,
                    org.bukkit.inventory.EquipmentSlot.OFF_HAND
            );
        } catch (Throwable ignored) {}
        stand.getEquipment().setHelmet(new ItemStack(Material.LIME_CONCRETE));
        stand.customName(Component.text("클릭하여 봇 방지 통과", NamedTextColor.GREEN));
        stand.setCustomNameVisible(true);

        // 기본 비가시 처리 후 대상 플레이어에게만 표시 (추후 접속자 포함 타인 노출 원천 차단)
        try {
            stand.setVisibleByDefault(false);
            player.showEntity(plugin, stand);
        } catch (Throwable ignored) {
            try {
                for (Player other : Bukkit.getOnlinePlayers()) {
                    if (!other.getUniqueId().equals(player.getUniqueId())) {
                        other.hideEntity(plugin, stand);
                    }
                }
            } catch (Throwable ignored2) {}
        }

        UUID standId = stand.getUniqueId();
        CaptchaHandle handle = new CaptchaHandle(standId, new WeakReference<>(stand));
        captchaEntities.put(player.getUniqueId(), handle);
        captchaEntityIds.add(standId);
        player.sendMessage(Component.text("눈앞의 초록색 블록(엔티티)을 좌클릭하여 타격하세요!", NamedTextColor.RED));

        UUID playerId = player.getUniqueId();
        tasks.later(playerId, "timeout", 20L * 15L, targetPlayer -> {
            if (captchaEntities.get(playerId) != handle) return;
            remove(playerId);
            var mm = securityManager.getModuleManager();
            if (mm != null && !mm.isEnabled(com.l7defense.module.DefenseModule.ENTITY_CAPTCHA)) {
                securityManager.passEntityCaptcha(targetPlayer);
                return;
            }
            securityManager.handleViolation(targetPlayer, com.l7defense.module.DefenseModule.ENTITY_CAPTCHA, "3D 캡챠 타임아웃");
            if (mm != null && mm.getPenalty(com.l7defense.module.DefenseModule.ENTITY_CAPTCHA) == com.l7defense.module.PenaltyAction.NOTIFY) {
                securityManager.passEntityCaptcha(targetPlayer);
            } else if (targetPlayer.isOnline()) {
                tasks.later(playerId, "retry", 20L, p -> {
                    if (p.isOnline()) spawnCaptchaEntity(p);
                });
            }
        });
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        if (!enabled) return;

        if (event.getDamager() instanceof Player player) {
            CaptchaHandle handle = captchaEntities.get(player.getUniqueId());
            if (handle != null && event.getEntity().getUniqueId().equals(handle.entityId)) {
                event.setCancelled(true);
                securityManager.passEntityCaptcha(player);
                player.sendMessage(Component.text("봇 방지 시스템을 통과했습니다!", NamedTextColor.GREEN));
                remove(player.getUniqueId());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        remove(event.getPlayer().getUniqueId());
    }

    private void remove(UUID id) {
        tasks.cancel(id);
        CaptchaHandle handle = captchaEntities.remove(id);
        if (handle != null) {
            captchaEntityIds.remove(handle.entityId);
            removeEntity(handle);
        }
    }

    private void removeEntity(CaptchaHandle handle) {
        Entity entity = Bukkit.getServer() != null ? Bukkit.getEntity(handle.entityId) : null;
        if (entity == null) entity = handle.ref.get();
        if (entity != null) entity.remove();
    }

    private void retryUnavailable(Player player) {
        var mm = securityManager.getModuleManager();
        if (mm != null && !mm.isEnabled(com.l7defense.module.DefenseModule.ENTITY_CAPTCHA)) {
            securityManager.passEntityCaptcha(player);
            return;
        }
        securityManager.offerCaptchaRetry(player);
        if (mm != null && mm.getPenalty(com.l7defense.module.DefenseModule.ENTITY_CAPTCHA) == com.l7defense.module.PenaltyAction.NOTIFY) {
            securityManager.handleViolation(player, com.l7defense.module.DefenseModule.ENTITY_CAPTCHA, "3D 캡챠 생성 불가 (주의 통과)");
            securityManager.passEntityCaptcha(player);
        } else {
            player.kick(Component.text("캡챠를 생성할 수 없습니다. 잠시 후 다시 접속해주세요.", NamedTextColor.RED));
            if (player.isOnline()) {
                tasks.later(player.getUniqueId(), "retry", 20L, p -> {
                    if (p.isOnline()) spawnCaptchaEntity(p);
                });
            }
        }
    }

    @EventHandler
    public void protect(org.bukkit.event.entity.EntityDamageEvent event) {
        if (captchaEntityIds.contains(event.getEntity().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler
    public void protectEquipment(org.bukkit.event.player.PlayerInteractEntityEvent event) {
        if (captchaEntityIds.contains(event.getRightClicked().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler
    public void protectArmorStandManipulate(org.bukkit.event.player.PlayerArmorStandManipulateEvent event) {
        if (captchaEntityIds.contains(event.getRightClicked().getUniqueId())) event.setCancelled(true);
    }

    @Override public void close() {
        tasks.close();
        for (CaptchaHandle handle : captchaEntities.values()) {
            removeEntity(handle);
        }
        captchaEntities.clear();
        captchaEntityIds.clear();
    }
}
