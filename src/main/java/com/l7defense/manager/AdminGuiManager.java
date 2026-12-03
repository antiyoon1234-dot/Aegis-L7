package com.l7defense.manager;

import com.l7defense.module.DefenseModule;
import com.l7defense.module.ModuleConfigManager;
import com.l7defense.module.PenaltyAction;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

public class AdminGuiManager implements Listener, AutoCloseable {

    private static final int PAGE_SIZE = 27; // 슬롯 18..44 (3줄)
    private static final int SLOT_PREV = 45;
    private static final int SLOT_PAGE_INFO = 49;
    private static final int SLOT_NEXT = 53;

    private static final class AdminGuiHolder implements org.bukkit.inventory.InventoryHolder {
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
    private final String GUI_TITLE = "§8[L7] 방어 시스템 관리 패널";

    public AdminGuiManager(SecurityManager securityManager) {
        this.securityManager = securityManager;
    }

    public void openGui(Player player) {
        openGui(player, 0);
    }

    public void openGui(Player player, int page) {
        int maxPage = getMaxPage();
        int clamped = Math.max(0, Math.min(page, maxPage));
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

    private void populateGui(Inventory inv, int page) {
        inv.clear();

        // 1. 서버 전체 통계 (4번 슬롯)
        ItemStack statsItem = new ItemStack(Material.BEACON);
        ItemMeta statsMeta = statsItem.getItemMeta();
        statsMeta.setDisplayName("§b§l[ 서버 보안 통계 ]");
        List<String> statsLore = new ArrayList<>();
        statsLore.add("§7누적 방어 횟수: §f" + securityManager.getLifetimeBlockedCount());
        statsLore.add("§7현재 차단 IP 수: §f" + securityManager.getBlockedCount());
        statsLore.add("§7공격 방어 모드: " + (securityManager.isUnderAttack() ? "§c§l[ 가동 중 ]" : "§a[ 안전함 ]"));
        statsLore.add("§7등록된 방어 모듈: §e" + DefenseModule.values().length + "개");
        statsMeta.setLore(statsLore);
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
            prevMeta.setDisplayName("§e◀ 이전 페이지 (" + page + "/" + (maxPage + 1) + ")");
            prev.setItemMeta(prevMeta);
            inv.setItem(SLOT_PREV, prev);
        }

        ItemStack pageInfo = new ItemStack(Material.BOOK);
        ItemMeta pageMeta = pageInfo.getItemMeta();
        pageMeta.setDisplayName("§f페이지 §b" + (page + 1) + " §7/ §b" + (maxPage + 1));
        List<String> pageLore = new ArrayList<>();
        pageLore.add("§7좌/우 화살표로 모듈 페이지를 이동할 수 있습니다.");
        pageMeta.setLore(pageLore);
        pageInfo.setItemMeta(pageMeta);
        inv.setItem(SLOT_PAGE_INFO, pageInfo);

        if (page < maxPage) {
            ItemStack next = new ItemStack(Material.ARROW);
            ItemMeta nextMeta = next.getItemMeta();
            nextMeta.setDisplayName("§e다음 페이지 ▶ (" + (page + 2) + "/" + (maxPage + 1) + ")");
            next.setItemMeta(nextMeta);
            inv.setItem(SLOT_NEXT, next);
        }
    }

    private ItemStack createModuleItem(DefenseModule module, ModuleConfigManager configManager) {
        Material mat = getMaterialForModule(module);
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();

        boolean isEnabled = configManager.isEnabled(module);
        PenaltyAction penalty = configManager.getPenalty(module);

        meta.setDisplayName((isEnabled ? "§a§l[ON] §f" : "§c§l[OFF] §7") + module.getId().toUpperCase(java.util.Locale.ROOT));

        List<String> lore = new ArrayList<>();
        lore.add("§7" + module.getDescription());
        lore.add("");
        lore.add("§f▶ 현재 상태: " + (isEnabled ? "§a활성화됨" : "§c비활성화됨"));
        lore.add("§f▶ 적발 시 처벌: §e" + penalty.name());
        lore.add("");
        lore.add("§b[좌클릭] §7상태(ON/OFF) 전환");
        lore.add("§d[우클릭] §7처벌 수위 변경");

        meta.setLore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private Material getMaterialForModule(DefenseModule module) {
        switch (module) {
            case PING: return Material.COMPASS;
            case VPN: return Material.ENDER_EYE;
            case ENTROPY: return Material.NAME_TAG;
            case GUI_CAPTCHA: return Material.CHEST;
            case ENTITY_CAPTCHA: return Material.ARMOR_STAND;
            case RP_CAPTCHA: return Material.JUKEBOX;
            case MAP_CAPTCHA: return Material.FILLED_MAP;
            case PACKET_SPAM: return Material.REPEATER;
            case MOVEMENT: return Material.LEATHER_BOOTS;
            case BRAND: return Material.MINECART;
            case EXPLOIT_CRASHER: return Material.TNT;
            case CHAT_AI: return Material.WRITABLE_BOOK;
            case GEYSER_BLOCK: return Material.BEDROCK;
            case SLP_CRASHER: return Material.TNT_MINECART;
            case HONEYPOT: return Material.GHAST_TEAR;
            case MACRO_CHECK: return Material.CLOCK;
            case MAP_STEALER: return Material.SPYGLASS;
            case LIGHT_CRASHER: return Material.GLOWSTONE;
            case ANTI_XRAY: return Material.DIAMOND_ORE;
            case ANTI_FLY: return Material.FEATHER;
            case ANTI_SPEED: return Material.SUGAR;
            case ANTI_NOFALL: return Material.SLIME_BLOCK;
            case ANTI_JESUS: return Material.LILY_PAD;
            case ANTI_REACH: return Material.TRIDENT;
            case ANTI_KILLAURA: return Material.NETHERITE_SWORD;
            case ANTI_FASTBREAK: return Material.NETHERITE_PICKAXE;
            case ANTI_SCAFFOLD: return Material.SCAFFOLDING;
            case ANTI_TIMER: return Material.RECOVERY_COMPASS;
            case ANTI_CRITICALS: return Material.GOLDEN_SWORD;
            case ANTI_VELOCITY: return Material.SHIELD;
            case ANTI_FASTUSE: return Material.BOW;
            case ANTI_PHASE: return Material.IRON_BARS;
            case ANTI_STEP: return Material.OAK_STAIRS;
            case ANTI_INVMOVE: return Material.ENDER_CHEST;
            case ANTI_ELYTRA: return Material.ELYTRA;
            default: return Material.PAPER;
        }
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
        if (clicked == null || clicked.getType() == Material.AIR || !clicked.hasItemMeta() || !clicked.getItemMeta().hasDisplayName()) return;

        // 페이지 이동 버튼 처리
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

        String displayName = clicked.getItemMeta().getDisplayName();
        if (displayName == null) return;
        // 모듈 이름 파싱 ("§a§l[ON] §fPING" -> "PING")
        String moduleId = displayName.replaceAll("§[0-9a-fk-or]", "").replace("[ON] ", "").replace("[OFF] ", "").trim();

        DefenseModule module = DefenseModule.fromId(moduleId.toLowerCase(java.util.Locale.ROOT));
        if (module == null) return;

        ModuleConfigManager configManager = securityManager.getModuleManager();

        // 좌클릭: ON/OFF 토글
        if (event.isLeftClick()) {
            boolean newState = !configManager.isEnabled(module);
            configManager.setEnabled(module, newState);
            player.sendMessage("§a[L7] §f" + module.getId() + " §7모듈이 " + (newState ? "§a활성화" : "§c비활성화") + " §7되었습니다.");
        }
        // 우클릭: 처벌 상태 순환 변경 (BAN -> KICK -> NOTIFY -> BAN)
        else if (event.isRightClick()) {
            PenaltyAction current = configManager.getPenalty(module);
            PenaltyAction next = getNextPenalty(current);
            configManager.setPenalty(module, next);
            player.sendMessage("§a[L7] §f" + module.getId() + " §7모듈의 처벌이 §e" + next.name() + " §7(으)로 변경되었습니다.");
        }

        // 인벤토리 닫힘/재오픈 깜빡임 없이 현재 열린 GUI 항목을 즉시 제자리 갱신
        populateGui(event.getView().getTopInventory(), holder.getPage());
    }

    @EventHandler
    public void onInventoryDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof AdminGuiHolder) event.setCancelled(true);
    }

    private PenaltyAction getNextPenalty(PenaltyAction current) {
        switch (current) {
            case BAN: return PenaltyAction.KICK;
            case KICK: return PenaltyAction.NOTIFY;
            case NOTIFY: return PenaltyAction.BAN;
            default: return PenaltyAction.BAN;
        }
    }

    /**
     * 플러그인 리로드/비활성화 시 열려있는 관리자 GUI를 강제로 닫아
     * 리스너 해제 후 GUI 아이템을 꺼내가는 익스플로잇을 차단합니다.
     */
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
