package com.l7defense.command;

import com.l7defense.L7DefensePlugin;
import com.l7defense.anticheat.ViolationTracker;
import com.l7defense.manager.AdminGuiManager;
import com.l7defense.manager.AlertManager;
import com.l7defense.manager.DiscordWebhookManager;
import com.l7defense.manager.PacketAntiXrayManager;
import com.l7defense.manager.SecurityManager;
import com.l7defense.manager.ViolationLogManager;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.ModuleConfigManager;
import com.l7defense.module.PenaltyAction;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code /l7def} 관리 명령어 라우터 및 탭 완성기.
 */
public class L7DefCommand implements CommandExecutor, TabCompleter {

    private static final String USAGE_TEXT = "/l7def <gui|status|alert|modules|toggle|penalty|xray|vl|logs|discord|unban|test|reload>";
    private static final List<String> ROOT_SUBCOMMANDS = List.of(
            "status", "gui", "alert", "modules", "toggle", "penalty",
            "xray", "vl", "logs", "discord", "unban", "test", "reload"
    );

    private final SecurityManager securityManager;
    private final AlertManager alertManager;
    private final AdminGuiManager guiManager;
    private final Plugin plugin;

    public L7DefCommand(SecurityManager securityManager, AlertManager alertManager, AdminGuiManager guiManager, Plugin plugin) {
        this.securityManager = securityManager;
        this.alertManager = alertManager;
        this.guiManager = guiManager;
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("l7defense.admin")) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }

        if (args.length == 0) {
            if (sender instanceof Player player) {
                guiManager.openGui(player);
                return true;
            }
            sendConsoleHelp(sender);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "gui" -> handleGui(sender);
            case "alert" -> handleAlert(sender, args);
            case "reload" -> handleReload(sender);
            case "xray" -> handleXray(sender, args);
            case "status" -> handleStatus(sender);
            case "unban", "unblock", "reset" -> handleUnban(sender, args);
            case "modules" -> handleModules(sender);
            case "toggle" -> handleToggle(sender, args);
            case "test" -> handleTest(sender, args);
            case "penalty" -> handlePenalty(sender, args);
            case "vl" -> handleVl(sender, args);
            case "logs" -> handleLogs(sender, args);
            case "discord" -> handleDiscord(sender, args);
            default -> sender.sendMessage("§c알 수 없는 명령어입니다. §7(" + USAGE_TEXT + ")");
        }
        return true;
    }

    private void sendConsoleHelp(CommandSender sender) {
        sender.sendMessage("§c/l7def status §7- 방어 시스템 상태");
        sender.sendMessage("§c/l7def modules §7- 켜고 끌 수 있는 방어 모듈 목록");
        sender.sendMessage("§c/l7def toggle <모듈> §7- 해당 기능 ON/OFF");
        sender.sendMessage("§c/l7def penalty <모듈> <BAN|KICK|NOTIFY> §7- 처벌 수위 변경");
        sender.sendMessage("§c/l7def vl [플레이어] | reset <플레이어> §7- 안티치트 VL 조회/초기화");
        sender.sendMessage("§c/l7def logs [플레이어] [개수] §7- 최근 위반 로그 조회");
        sender.sendMessage("§c/l7def discord [test] §7- Discord Webhook 상태/테스트");
    }

    private void handleGui(CommandSender sender) {
        if (sender instanceof Player player) {
            guiManager.openGui(player);
        } else {
            sender.sendMessage("§c콘솔에서는 GUI를 열 수 없습니다.");
        }
    }

    private void handleAlert(CommandSender sender, String[] args) {
        if (args.length >= 2 && args[1].equalsIgnoreCase("global")) {
            boolean enabled = alertManager.toggleGlobalAlert();
            sender.sendMessage("§a[L7] 전역 공격 경고 알림이 " + (enabled ? "§a활성화" : "§c비활성화") + " §7되었습니다.");
            return;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§c콘솔에서는 '/l7def alert global'을 사용해주세요.");
            return;
        }
        boolean enabled = alertManager.togglePlayerAlert(player.getUniqueId());
        player.sendMessage("§a[L7] 개인 보안 경고 알림 수신이 " + (enabled ? "§a활성화" : "§c비활성화") + " §7되었습니다.");
    }

    private void handleReload(CommandSender sender) {
        if (!(plugin instanceof L7DefensePlugin l7)) {
            sender.sendMessage("§c[L7] 플러그인 인스턴스를 리로드할 수 없습니다.");
            return;
        }
        boolean reloaded = l7.reloadPlugin();
        sender.sendMessage(reloaded
                ? "§a[L7] 설정을 다시 불러왔습니다."
                : "§c[L7] 잘못된 설정입니다. 기존 방어를 유지합니다. 콘솔을 확인해주세요.");
    }

    private void handleXray(CommandSender sender, String[] args) {
        PacketAntiXrayManager pxManager = (plugin instanceof L7DefensePlugin l7) ? l7.getPacketAntiXrayManager() : null;
        if (args.length >= 2 && args[1].equalsIgnoreCase("engine2")) {
            if (pxManager != null) {
                pxManager.setupPaperEngineMode2();
                sender.sendMessage("§a[L7-AntiXray] Paper Engine-Mode 2(패킷 난수화) 설정을 적용하고 리로드했습니다.");
            } else {
                sender.sendMessage("§c[L7-AntiXray] 패킷 매니저가 초기화되지 않았습니다.");
            }
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("decoy")) {
            handleXrayDecoy(sender, args, pxManager);
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("clear")) {
            if (pxManager != null && sender instanceof Player player) {
                pxManager.clearDecoys(player);
                sender.sendMessage("§a[L7-AntiXray] 활성화된 가짜 광석 허니팟을 모두 초기화했습니다.");
            } else {
                sender.sendMessage("§c플레이어만 실행 가능합니다.");
            }
            return;
        }
        sender.sendMessage("§b[L7 엑스레이 방어 및 패킷 난수화 상태]");
        boolean active = pxManager != null && pxManager.isPaperEngineMode2Active();
        sender.sendMessage("§7Paper Engine-Mode 2: " + (active ? "§a[가동 중]" : "§c[미적용/설정필요]"));
        sender.sendMessage("§7패킷 마스킹(은닉): " + (pxManager != null && pxManager.isClientMaskingEnabled() ? "§a[ON]" : "§c[OFF]"));
        sender.sendMessage("§7허니팟 패킷 트랩: " + (pxManager != null && pxManager.isDecoysEnabled() ? "§a[ON]" : "§c[OFF]"));
        if (sender instanceof Player player && pxManager != null) {
            sender.sendMessage("§7현재 활성 허니팟 수: §e" + pxManager.getActiveDecoyCount(player.getUniqueId()) + "개");
        }
        sender.sendMessage("§e/l7def xray engine2 §7- Paper Engine-Mode 2 즉시 강제 적용");
        sender.sendMessage("§e/l7def xray decoy [거리] §7- 현재 시선 앞 벽 속에 테스트용 가짜 다이아 허니팟 주입");
        sender.sendMessage("§e/l7def xray clear §7- 내 주변 가짜 허니팟 초기화");
    }

    private void handleXrayDecoy(CommandSender sender, String[] args, PacketAntiXrayManager pxManager) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§c이 명령어는 인게임 플레이어만 실행할 수 있습니다.");
            return;
        }
        if (pxManager == null) {
            sender.sendMessage("§c[L7-AntiXray] 패킷 매니저가 초기화되지 않았습니다.");
            return;
        }
        int dist = parseClampedInt(args, 2, 3, 1, 15);
        int lifetime = parseClampedInt(args, 3, pxManager.getDecoyLifetimeSeconds(), 5, 600);

        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection();
        if (dir.lengthSquared() < 1e-6) {
            player.sendMessage("§c[L7-AntiXray] 시선 방향을 확인할 수 없습니다.");
            return;
        }
        dir.normalize();
        Location target = eye.clone().add(dir.multiply(dist));
        World world = player.getWorld();
        if (target.getBlockY() < world.getMinHeight() || target.getBlockY() >= world.getMaxHeight()) {
            player.sendMessage("§c[L7-AntiXray] 대상 위치가 월드 높이 범위를 벗어났습니다.");
            return;
        }
        Block b = target.getBlock();
        Material realType = b.getType();
        if (realType.isAir() || b.isLiquid() || realType == Material.BEDROCK || b.getState() instanceof TileState) {
            player.sendMessage("§c[L7-AntiXray] 공기·액체·기반암·상자/블록 엔티티에는 허니팟을 주입할 수 없습니다. 지하 돌/심층암 벽을 바라보고 실행해주세요.");
            return;
        }
        Material fakeMat = world.getEnvironment() == World.Environment.NETHER
                ? Material.ANCIENT_DEBRIS
                : (target.getBlockY() < 0 ? Material.DEEPSLATE_DIAMOND_ORE : Material.DIAMOND_ORE);
        pxManager.injectDecoy(player, b.getLocation(), fakeMat, lifetime);
        if (securityManager.getModuleManager() != null && !securityManager.getModuleManager().isEnabled(DefenseModule.ANTI_XRAY)) {
            player.sendMessage("§c[주의] 현재 anti_xray 모듈이 OFF 상태입니다. '/l7def toggle anti_xray'로 켜야 적발 경고가 발동합니다.");
        }
        player.sendMessage("§a[L7-AntiXray] 시선 방향 " + dist + "블록 앞 벽 속에 가짜 광석 허니팟을 주입했습니다! (유효시간: §e" + lifetime + "초§a)");
        player.sendMessage("§7위치: §e" + world.getName() + " " + b.getX() + ", " + b.getY() + ", " + b.getZ() + " §7(가짜 광석: §b" + fakeMat.name() + "§7)");
    }

    private void handleStatus(CommandSender sender) {
        sender.sendMessage("§b[L7 방어 시스템 상태]");
        sender.sendMessage("§7현재 차단된 캐시 IP 수: §f" + securityManager.getBlockedCount());
        sender.sendMessage("§7누적 차단 횟수: §f" + securityManager.getLifetimeBlockedCount());
        sender.sendMessage("§7공격 방어 모드: " + (securityManager.isUnderAttack() ? "§c[가동 중]" : "§a[안전함]"));
        double tps = com.l7defense.anticheat.ServerHealthGuard.getCurrentTps();
        ViolationTracker tracker = (plugin instanceof L7DefensePlugin l7) ? l7.getViolationTracker() : null;
        boolean lagging = tracker != null && tracker.isServerLagging();
        sender.sendMessage(String.format(Locale.ROOT, "§7서버 TPS / 랙 가드: %s%.1f TPS §7(%s§7)",
                tps < 17.5 ? "§c" : "§a", tps, lagging ? "§e유예 가동 중" : "§a정상 감시"));
    }

    private void handleUnban(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("§c사용법: /l7def unban <IP>");
            return;
        }
        String targetIp = args[1];
        boolean wasBlocked = securityManager.unblockIp(targetIp);
        if (wasBlocked) {
            sender.sendMessage("§a[L7] 성공적으로 IP(" + targetIp + ")의 차단(블랙리스트)을 해제했습니다!");
        } else {
            sender.sendMessage("§e[L7] 해당 IP(" + targetIp + ")는 현재 차단 목록에 없지만, 관련된 모든 검증 캐시를 완전히 초기화했습니다.");
        }
    }

    private void handleModules(CommandSender sender) {
        ModuleConfigManager configManager = securityManager.getModuleManager();
        if (configManager == null) {
            sender.sendMessage("§c[L7] 모듈 매니저가 초기화되지 않았습니다.");
            return;
        }
        sender.sendMessage("§b[L7 방어 시스템 모듈 목록 (" + DefenseModule.values().length + "종)]");
        for (DefenseModule mod : DefenseModule.values()) {
            String status = configManager.isEnabled(mod) ? "§a[ON]" : "§c[OFF]";
            String pen = "§e" + configManager.getPenalty(mod).name();
            sender.sendMessage(status + " §f" + mod.getId() + " §7(" + pen + ") - " + mod.getDescription());
        }
    }

    private void handleToggle(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("§c사용법: /l7def toggle <모듈>");
            return;
        }
        ModuleConfigManager configManager = securityManager.getModuleManager();
        if (configManager == null) {
            sender.sendMessage("§c[L7] 모듈 매니저가 초기화되지 않았습니다.");
            return;
        }
        DefenseModule mod = DefenseModule.fromId(args[1]);
        if (mod == null) {
            sender.sendMessage("존재하지 않는 모듈입니다.");
            return;
        }
        boolean newState = !configManager.isEnabled(mod);
        configManager.setEnabled(mod, newState);
        sender.sendMessage("§a[L7] §f" + mod.getId() + " §7모듈이 " + (newState ? "§a활성화" : "§c비활성화") + " §7되었습니다.");
    }

    private void handleTest(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("§c사용법: /l7def test <모듈>");
            return;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("인게임에서만 테스트 가능합니다.");
            return;
        }
        DefenseModule mod = DefenseModule.fromId(args[1]);
        if (mod == null) {
            sender.sendMessage("존재하지 않는 모듈입니다.");
            return;
        }
        sender.sendMessage("§e[L7] §f" + mod.getId() + " §e모듈의 공격자 시뮬레이션을 시작합니다...");
        securityManager.simulateTest(player, mod);
    }

    private void handlePenalty(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("§c사용법: /l7def penalty <모듈> <BAN|KICK|NOTIFY>");
            return;
        }
        ModuleConfigManager configManager = securityManager.getModuleManager();
        if (configManager == null) {
            sender.sendMessage("§c[L7] 모듈 매니저가 초기화되지 않았습니다.");
            return;
        }
        DefenseModule mod = DefenseModule.fromId(args[1]);
        if (mod == null) {
            sender.sendMessage("§c존재하지 않는 모듈입니다.");
            return;
        }
        try {
            PenaltyAction action = PenaltyAction.valueOf(args[2].toUpperCase(Locale.ROOT));
            configManager.setPenalty(mod, action);
            sender.sendMessage("§a모듈 '" + mod.getId() + "' 의 처벌 수위가 " + action.name() + "(으)로 변경되었습니다.");
        } catch (IllegalArgumentException e) {
            sender.sendMessage("§c잘못된 처벌 수위입니다. (BAN, KICK, NOTIFY 중 택 1)");
        }
    }

    private void handleVl(CommandSender sender, String[] args) {
        ViolationTracker tracker = (plugin instanceof L7DefensePlugin l7) ? l7.getViolationTracker() : null;
        if (tracker == null) {
            sender.sendMessage("§c[L7-AC] 안티치트 트래커가 초기화되지 않았습니다.");
            return;
        }
        if (args.length >= 3 && args[1].equalsIgnoreCase("reset")) {
            Player target = Bukkit.getPlayerExact(args[2]);
            if (target == null) {
                sender.sendMessage("§c온라인 상태인 플레이어를 찾을 수 없습니다: " + args[2]);
                return;
            }
            tracker.resetViolations(target.getUniqueId());
            sender.sendMessage("§a[L7-AC] §f" + target.getName() + " §7의 안티치트 위반 점수(VL)를 초기화했습니다.");
            return;
        }
        Player target;
        if (args.length >= 2) {
            target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage("§c온라인 상태인 플레이어를 찾을 수 없습니다: " + args[1]);
                return;
            }
        } else if (sender instanceof Player p) {
            target = p;
        } else {
            sender.sendMessage("§c사용법: /l7def vl <플레이어> 또는 /l7def vl reset <플레이어>");
            return;
        }
        Map<DefenseModule, Integer> vls = tracker.getAllViolations(target.getUniqueId());
        sender.sendMessage("§b[L7-AC] §f" + target.getName() + " §7위반 점수(VL) 현황:");
        if (vls.isEmpty()) {
            sender.sendMessage("§a  누적된 위반 기록이 없습니다.");
        } else {
            for (Map.Entry<DefenseModule, Integer> entry : vls.entrySet()) {
                int thresh = tracker.getConfig().getVlThreshold(entry.getKey());
                sender.sendMessage("§7  - §e" + entry.getKey().getId() + "§7: §c" + entry.getValue() + "§7/" + thresh);
            }
        }
    }

    private void handleLogs(CommandSender sender, String[] args) {
        ViolationLogManager logManager = (plugin instanceof L7DefensePlugin l7) ? l7.getViolationLogManager() : null;
        if (logManager == null) {
            sender.sendMessage("§c[L7-Log] 위반 로그 매니저가 초기화되지 않았습니다.");
            return;
        }
        String playerFilter = null;
        int limit = 10;
        if (args.length >= 2) {
            try {
                limit = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                playerFilter = args[1];
                if (args.length >= 3) {
                    try { limit = Integer.parseInt(args[2]); } catch (NumberFormatException ignored) {}
                }
            }
        }
        var entries = logManager.getRecentLogs(playerFilter, limit);
        sender.sendMessage("§b[L7 위반 로그] §7" + (playerFilter != null ? "플레이어: §f" + playerFilter : "전체 최근 기록")
                + " §7(최대 " + Math.max(1, Math.min(100, limit)) + "건)");
        if (entries.isEmpty()) {
            sender.sendMessage("§a  기록된 위반 로그가 없습니다.");
        } else {
            for (var entry : entries) {
                sender.sendMessage("§8[" + entry.timestamp() + "] §e" + entry.player()
                        + " §7(§c" + entry.module() + "§7/§6" + entry.penalty() + "§7): §f" + entry.reason());
            }
        }
    }

    private void handleDiscord(CommandSender sender, String[] args) {
        DiscordWebhookManager discord = (plugin instanceof L7DefensePlugin l7) ? l7.getDiscordWebhookManager() : null;
        if (discord == null || !discord.isEnabled()) {
            sender.sendMessage("§c[L7-Discord] Discord Webhook이 비활성화되어 있거나 URL이 설정되지 않았습니다. config.yml을 확인해주세요.");
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("test")) {
            boolean sent = discord.sendTestMessage();
            sender.sendMessage(sent
                    ? "§a[L7-Discord] 테스트 알림을 비동기로 전송했습니다. Discord 채널을 확인해주세요."
                    : "§e[L7-Discord] 전송 간격 제한(Rate Limit) 중입니다. 잠시 후 다시 시도해주세요.");
            return;
        }
        sender.sendMessage("§b[L7-Discord] §aWebhook 활성화됨 §7(/l7def discord test 로 테스트 가능)");
    }

    private static int parseClampedInt(String[] args, int index, int defaultVal, int min, int max) {
        if (args.length <= index) return defaultVal;
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(args[index])));
        } catch (NumberFormatException ignored) {
            return defaultVal;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> completions = new ArrayList<>();
        if (!sender.hasPermission("l7defense.admin")) return completions;

        if (args.length == 1) {
            completions.addAll(ROOT_SUBCOMMANDS);
        } else if (args.length == 2) {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "alert" -> completions.add("global");
                case "discord" -> completions.add("test");
                case "logs" -> {
                    completions.add("10");
                    completions.add("20");
                    for (Player p : Bukkit.getOnlinePlayers()) completions.add(p.getName());
                }
                case "xray" -> completions.addAll(List.of("engine2", "decoy", "clear", "status"));
                case "vl" -> {
                    completions.add("reset");
                    for (Player p : Bukkit.getOnlinePlayers()) completions.add(p.getName());
                }
                case "toggle", "penalty", "test" -> {
                    for (DefenseModule mod : DefenseModule.values()) completions.add(mod.getId());
                }
                default -> {}
            }
        } else if (args.length == 3) {
            if (args[0].equalsIgnoreCase("vl") && args[1].equalsIgnoreCase("reset")) {
                for (Player p : Bukkit.getOnlinePlayers()) completions.add(p.getName());
            } else if (args[0].equalsIgnoreCase("penalty")) {
                completions.addAll(List.of("BAN", "KICK", "NOTIFY"));
            }
        }
        String prefix = args.length > 0 ? args[args.length - 1].toLowerCase(Locale.ROOT) : "";
        completions.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(prefix));
        return completions;
    }
}
