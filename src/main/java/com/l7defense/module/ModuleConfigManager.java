package com.l7defense.module;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * 인게임 명령어/GUI로 모듈을 켜고 끄거나 페널티를 변경할 수 있도록
 * 상태를 메모리에 보관하고 디바운스 방식으로 config.yml에 반영하는 매니저입니다.
 */
public class ModuleConfigManager implements AutoCloseable {

    private final Plugin plugin;
    private final Map<DefenseModule, ModuleState> states = new ConcurrentHashMap<>();
    private volatile BiConsumer<DefenseModule, Boolean> toggleListener;
    private volatile BukkitTask pendingSaveTask;
    private volatile boolean dirty;

    public static class ModuleState {
        public final boolean enabled;
        public final PenaltyAction penalty;

        public ModuleState(boolean enabled, PenaltyAction penalty) {
            this.enabled = enabled;
            this.penalty = penalty;
        }
    }

    public ModuleConfigManager(Plugin plugin) {
        this.plugin = plugin;
        loadFromConfig();
    }

    public void setToggleListener(BiConsumer<DefenseModule, Boolean> toggleListener) {
        this.toggleListener = toggleListener;
    }

    public void loadFromConfig() {
        FileConfiguration config = plugin.getConfig();
        boolean missingEntries = false;
        for (DefenseModule module : DefenseModule.values()) {
            String path = "dynamic-modules." + module.getId();

            if (!config.contains(path)) {
                config.set(path + ".enabled", module.isDefaultEnabled());
                config.set(path + ".penalty", "NOTIFY");
                missingEntries = true;
            }

            boolean enabled = config.getBoolean(path + ".enabled", module.isDefaultEnabled());
            String penaltyStr = config.getString(path + ".penalty", "NOTIFY").toUpperCase(Locale.ROOT);

            PenaltyAction action;
            try {
                action = PenaltyAction.valueOf(penaltyStr);
            } catch (Exception e) {
                action = PenaltyAction.NOTIFY;
            }

            states.put(module, new ModuleState(enabled, action));
        }
        if (missingEntries) {
            scheduleSave();
        }
    }

    public boolean isEnabled(DefenseModule module) {
        if (module == null) return false;
        ModuleState state = states.get(module);
        return state != null && state.enabled;
    }

    public PenaltyAction getPenalty(DefenseModule module) {
        if (module == null) return PenaltyAction.NOTIFY;
        ModuleState state = states.get(module);
        return state != null ? state.penalty : PenaltyAction.NOTIFY;
    }

    public void setEnabled(DefenseModule module, boolean enabled) {
        if (module == null) return;
        states.compute(module, (key, old) -> new ModuleState(enabled, old != null ? old.penalty : PenaltyAction.NOTIFY));
        plugin.getConfig().set("dynamic-modules." + module.getId() + ".enabled", enabled);
        scheduleSave();

        BiConsumer<DefenseModule, Boolean> listener = this.toggleListener;
        if (listener != null) {
            try { listener.accept(module, enabled); } catch (Throwable ignored) {}
        }
    }

    public void setPenalty(DefenseModule module, PenaltyAction penalty) {
        if (module == null || penalty == null) return;
        states.compute(module, (key, old) -> new ModuleState(old != null ? old.enabled : module.isDefaultEnabled(), penalty));
        plugin.getConfig().set("dynamic-modules." + module.getId() + ".penalty", penalty.name());
        scheduleSave();
    }

    private synchronized void scheduleSave() {
        dirty = true;
        if (Bukkit.getServer() == null || !plugin.isEnabled()) {
            flushSave();
            return;
        }
        if (pendingSaveTask != null && !pendingSaveTask.isCancelled()) {
            return;
        }
        try {
            pendingSaveTask = Bukkit.getScheduler().runTaskLater(plugin, this::flushSave, 40L);
        } catch (Throwable ignored) {
            flushSave();
        }
    }

    public synchronized void flushSave() {
        if (pendingSaveTask != null) {
            try { pendingSaveTask.cancel(); } catch (Throwable ignored) {}
            pendingSaveTask = null;
        }
        if (!dirty) return;
        dirty = false;
        try {
            plugin.saveConfig();
        } catch (Throwable ignored) {}
    }

    @Override
    public void close() {
        flushSave();
    }
}
