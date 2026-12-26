package com.l7defense.manager;

import com.l7defense.module.DefenseModule;
import com.l7defense.module.ModuleConfigManager;
import com.l7defense.module.PenaltyAction;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 54슬롯 페이지네이션 관리자 제어 패널 (Adventure Component API 사용).
 */
public class AdminGuiManager implements Listener, AutoCloseable {

    private static final int PAGE_SIZE = 27; // 슬롯 18..44 (3줄)
    private static final int SLOT_PREV = 45;
    private static final int SLOT_PAGE_INFO = 49;
    private static final int SLOT_NEXT = 53;
    private static final Component GUI_TITLE = Component.text("[L7] 방어 시스템 관리 패널", NamedTextColor.DARK_GRAY);

    private static final class AdminGuiHolder implements InventoryHolder {
        private Inventory inventory;
        private int page;

        AdminGuiHolder(int page) {
            this.page = Math.max(0, page);
        }

        @Override
        public Inventory getInventory() { return inventory; }
        void setInventory(Inventory inventory) { this.inventory = inventory; }
        int getPage() { return page; }
        void setPage(int page) { this.page = Math.max(0, page); }
    }

    private final SecurityManager securityManager;

    public AdminGuiManager(SecurityManager securityManager) {
        this.securityManager = securityManager;
    }

    public void openGui(Player player) {
        openGui(player, 0);
    }

    public void openGui(Player player, int page) {
        int clamped = Math.max(0, Math.min(page, getMaxPage()));
        AdminGuiHolder holder = new AdminGuiHolder(clamped);
        Inventory inv = Bukkit.createInventory(holder, 54, GUI_TITLE);
        holder.setInventory(inv);
        populateGui(inv, clamped);
        player.openInventory(inv);
    }

    private int getMaxPage() {
        int total = DefenseModule.values().length;
        return Math.max(0, (total - 1) / PAGE_SIZE);
    }

    private static Component noItalic(Component c) {
        return c.decoration(TextDecoration.ITALIC, false);
    }

    private void populateGui(Inventory inv, int page) {
        inv.clear();

        // 1. 서버 전체 통계 (4번 슬롯)
        ItemStack statsItem = new ItemStack(Material.BEACON);
        ItemMeta statsMeta = statsItem.getItemMeta();
        statsMeta.displayName(noItalic(Component.text("[ 서버 보안 통계 ]", NamedTextColor.AQUA, TextDecoration.BOLD)));
        List<Component> statsLore = new ArrayList<>();
        statsLore.add(noItalic(Component.text("누적 방어 횟수: ", NamedTextColor.GRAY)
                .append(Component.text(securityManager.getLifetimeBlockedCount(), NamedTextColor.WHITE))));
        statsLore.add(noItalic(Component.text("현재 차단 IP 수: ", NamedTextColor.GRAY)
                .append(Component.text(securityManager.getBlockedCount(), NamedTextColor.WHITE))));
        statsLore.add(noItalic(Component.text("공격 방어 모드: ", NamedTextColor.GRAY)
                .append(securityManager.isUnderAttack()
                        ? Component.text("[ 가동 중 ]", NamedTextColor.RED, TextDecoration.BOLD)
                        : Component.text("[ 안전함 ]", NamedTextColor.GREEN))));
        double tps = com.l7defense.anticheat.ServerHealthGuard.getCurrentTps();
        statsLore.add(noItalic(Component.text("현재 서버 TPS: ", NamedTextColor.GRAY)
                .append(Component.text(String.format(Locale.ROOT, "%.1f", tps),
                        tps < 17.5 ? NamedTextColor.RED : NamedTextColor.GREEN))));
        statsLore.add(noItalic(Component.text("등록된 방어 모듈: ", NamedTextColor.GRAY)
                .append(Component.text(DefenseModule.values().length + "개", NamedTextColor.YELLOW))));
        statsMeta.lore(statsLore);
        statsItem.setItemMeta(statsMeta);
        inv.setItem(4, statsItem);

        // 2. 모듈 리스트 렌더링 (18..44번 슬롯, 페이지당 27개)
        DefenseModule[] all = DefenseModule.values();
        int start = page * PAGE_SIZE;
        int end = Math.min(all.length, start + PAGE_SIZE);
        int slot = 18;
        ModuleConfigManager configManager = securityManager.getModuleManager();
        for (int i = start; i < end; i++) {
            inv.setItem(slot++, createModuleItem(all[i], configManager));
        }

        // 3. 하단 페이지네이션 바 (45..53번 슬롯)
        int maxPage = getMaxPage();
        if (page > 0) {
            ItemStack prev = new ItemStack(Material.ARROW);
            ItemMeta prevMeta = prev.getItemMeta();
            prevMeta.displayName(noItalic(Component.text("◀ 이전 페이지 (" + page + "/" + (maxPage + 1) + ")", NamedTextColor.YELLOW)));
            prev.setItemMeta(prevMeta);
            inv.setItem(SLOT_PREV, prev);
        }

        ItemStack pageInfo = new ItemStack(Material.BOOK);
        ItemMeta pageMeta = pageInfo.getItemMeta();
        pageMeta.displayName(noItalic(Component.text("페이지 ", NamedTextColor.WHITE)
                .append(Component.text(page + 1, NamedTextColor.AQUA))
                .append(Component.text(" / ", NamedTextColor.GRAY))
                .append(Component.text(maxPage + 1, NamedTextColor.AQUA))));
        pageMeta.lore(List.of(noItalic(Component.text("좌/우 화살표로 모듈 페이지를 이동할 수 있습니다.", NamedTextColor.GRAY))));
        pageInfo.setItemMeta(pageMeta);
        inv.setItem(SLOT_PAGE_INFO, pageInfo);

        if (page < maxPage) {
            ItemStack next = new ItemStack(Material.ARROW);
            ItemMeta nextMeta = next.getItemMeta();
            nextMeta.displayName(noItalic(Component.text("다음 페이지 ▶ (" + (page + 2) + "/" + (maxPage + 1) + ")", NamedTextColor.YELLOW)));
            next.setItemMeta(nextMeta);
            inv.setItem(SLOT_NEXT, next);
        }
    }

    private ItemStack createModuleItem(DefenseModule module, ModuleConfigManager configManager) {
        ItemStack item = new ItemStack(getMaterialForModule(module));
        ItemMeta meta = item.getItemMeta();

        boolean isEnabled = configManager != null && configManager.isEnabled(module);
        PenaltyAction penalty = configManager != null ? configManager.getPenalty(module) : PenaltyAction.NOTIFY;

        Component prefix = isEnabled
                ? Component.text("[ON] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                : Component.text("[OFF] ", NamedTextColor.RED, TextDecoration.BOLD);
        meta.displayName(noItalic(prefix.append(Component.text(module.getId().toUpperCase(Locale.ROOT),
                isEnabled ? NamedTextColor.WHITE : NamedTextColor.GRAY))));

        List<Component> lore = new ArrayList<>();
        lore.add(noItalic(Component.text(module.getDescription(), NamedTextColor.GRAY)));
        lore.add(Component.empty());
        lore.add(noItalic(Component.text("▶ 현재 상태: ", NamedTextColor.WHITE)
                .append(Component.text(isEnabled ? "활성화됨" : "비활성화됨", isEnabled ? NamedTextColor.GREEN : NamedTextColor.RED))));
        lore.add(noItalic(Component.text("▶ 적발 시 처벌: ", NamedTextColor.WHITE)
                .append(Component.text(penalty.name(), NamedTextColor.YELLOW))));
        lore.add(Component.empty());
        lore.add(noItalic(Component.text("[좌클릭] ", NamedTextColor.AQUA).append(Component.text("상태(ON/OFF) 전환", NamedTextColor.GRAY))));
        lore.add(noItalic(Component.text("[우클릭] ", NamedTextColor.LIGHT_PURPLE).append(Component.text("처벌 수위 변경", NamedTextColor.GRAY))));

        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private Material getMaterialForModule(DefenseModule module) {
        return switch (module) {
            case PING -> Material.COMPASS;
            case VPN -> Material.ENDER_EYE;
            case ENTROPY -> Material.NAME_TAG;
            case GUI_CAPTCHA -> Material.CHEST;
            case ENTITY_CAPTCHA -> Material.ARMOR_STAND;
            case RP_CAPTCHA -> Material.JUKEBOX;
            case MAP_CAPTCHA -> Material.FILLED_MAP;
            case PACKET_SPAM -> Material.REPEATER;
            case MOVEMENT -> Material.LEATHER_BOOTS;
            case BRAND -> Material.MINECART;
            case EXPLOIT_CRASHER -> Material.TNT;
            case CHAT_AI -> Material.WRITABLE_BOOK;
            case GEYSER_BLOCK -> Material.BEDROCK;
            case SLP_CRASHER -> Material.TNT_MINECART;
            case HONEYPOT -> Material.GHAST_TEAR;
            case MACRO_CHECK -> Material.CLOCK;
            case MAP_STEALER -> Material.SPYGLASS;
            case LIGHT_CRASHER -> Material.GLOWSTONE;
            case ANTI_XRAY -> Material.DIAMOND_ORE;
            case ANTI_FLY -> Material.FEATHER;
            case ANTI_SPEED -> Material.SUGAR;
            case ANTI_NOFALL -> Material.SLIME_BLOCK;
            case ANTI_JESUS -> Material.LILY_PAD;
            case ANTI_REACH -> Material.TRIDENT;
            case ANTI_KILLAURA -> Material.NETHERITE_SWORD;
            case ANTI_FASTBREAK -> Material.NETHERITE_PICKAXE;
            case ANTI_SCAFFOLD -> Material.SCAFFOLDING;
            case ANTI_TIMER -> Material.RECOVERY_COMPASS;
            case ANTI_CRITICALS -> Material.GOLDEN_SWORD;
            case ANTI_VELOCITY -> Material.SHIELD;
            case ANTI_FASTUSE -> Material.BOW;
            case ANTI_PHASE -> Material.IRON_BARS;
            case ANTI_STEP -> Material.OAK_STAIRS;
            case ANTI_INVMOVE -> Material.ENDER_CHEST;
            case ANTI_ELYTRA -> Material.ELYTRA;
        };
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof AdminGuiHolder holder)) return;

        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!player.hasPermission("l7defense.admin")) return;
        int rawSlot = event.getRawSlot();
        if (rawSlot < 0 || rawSlot >= event.getView().getTopInventory().getSize()) return;

        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType() == Material.AIR) return;

        if (rawSlot == SLOT_PREV && holder.getPage() > 0) {
            holder.setPage(holder.getPage() - 1);
            populateGui(event.getView().getTopInventory(), holder.getPage());
            return;
        }
        if (rawSlot == SLOT_NEXT && holder.getPage() < getMaxPage()) {
            holder.setPage(holder.getPage() + 1);
            populateGui(event.getView().getTopInventory(), holder.getPage());
            return;
        }

        if (rawSlot < 18 || rawSlot >= 18 + PAGE_SIZE) return;
        int moduleIndex = holder.getPage() * PAGE_SIZE + (rawSlot - 18);
        DefenseModule[] all = DefenseModule.values();
        if (moduleIndex < 0 || moduleIndex >= all.length) return;
        DefenseModule module = all[moduleIndex];

        ModuleConfigManager configManager = securityManager.getModuleManager();
        if (configManager == null) return;

        if (event.isLeftClick()) {
            boolean newState = !configManager.isEnabled(module);
            configManager.setEnabled(module, newState);
            player.sendMessage(Component.text("[L7] ", NamedTextColor.GREEN)
                    .append(Component.text(module.getId() + " ", NamedTextColor.WHITE))
                    .append(Component.text("모듈이 ", NamedTextColor.GRAY))
                    .append(Component.text(newState ? "활성화" : "비활성화", newState ? NamedTextColor.GREEN : NamedTextColor.RED))
                    .append(Component.text(" 되었습니다.", NamedTextColor.GRAY)));
        } else if (event.isRightClick()) {
            PenaltyAction next = getNextPenalty(configManager.getPenalty(module));
            configManager.setPenalty(module, next);
            player.sendMessage(Component.text("[L7] ", NamedTextColor.GREEN)
                    .append(Component.text(module.getId() + " ", NamedTextColor.WHITE))
                    .append(Component.text("모듈의 처벌이 ", NamedTextColor.GRAY))
                    .append(Component.text(next.name(), NamedTextColor.YELLOW))
                    .append(Component.text(" (으)로 변경되었습니다.", NamedTextColor.GRAY)));
        }

        populateGui(event.getView().getTopInventory(), holder.getPage());
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof AdminGuiHolder) event.setCancelled(true);
    }

    private PenaltyAction getNextPenalty(PenaltyAction current) {
        return switch (current) {
            case BAN -> PenaltyAction.KICK;
            case KICK -> PenaltyAction.NOTIFY;
            case NOTIFY -> PenaltyAction.BAN;
        };
    }

    @Override
    public void close() {
        if (Bukkit.getServer() == null) return;
        try {
            for (Player player : Bukkit.getOnlinePlayers()) {
                var open = player.getOpenInventory();
                if (open != null && open.getTopInventory() != null
                        && open.getTopInventory().getHolder() instanceof AdminGuiHolder) {
                    player.closeInventory();
                }
            }
        } catch (Throwable ignored) {}
    }
}
