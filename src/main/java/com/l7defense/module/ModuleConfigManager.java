package com.l7defense.module;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * 인게임 명령어/GUI로 모듈을 켜고 끄거나 페널티를 변경할 수 있도록
 * 상태를 메모리에 보관하고 별도 {@code runtime-state.yml}에 비동기 디바운스 저장하는 매니저.
 * <p>
 * {@code config.yml}을 직접 덮어쓰지 않으므로 사용자가 작성한 주석(#)이 영구 보존됩니다.
 */
public class ModuleConfigManager implements AutoCloseable {

    private final Plugin plugin;
    private final Path stateFile;
    private final Map<DefenseModule, ModuleState> states = new ConcurrentHashMap<>();
    private final ExecutorService ioExecutor;
    private volatile BiConsumer<DefenseModule, Boolean> toggleListener;
    private volatile BukkitTask pendingSaveTask;
    private volatile boolean dirty;
    private volatile boolean closed;

    public static class ModuleState {
        public final boolean enabled;
        public final PenaltyAction penalty;

        public ModuleState(boolean enabled, PenaltyAction penalty) {
            this.enabled = enabled;
            this.penalty = penalty;
        }
    }

    public ModuleConfigManager(Plugin plugin) {
        this(plugin, resolveStateFile(plugin));
    }

    public ModuleConfigManager(Plugin plugin, Path stateFile) {
        this.plugin = plugin;
        this.stateFile = stateFile;
        this.ioExecutor = stateFile != null
                ? Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "Aegis-L7-StateSaver");
                    t.setDaemon(true);
                    return t;
                })
                : null;
        loadFromConfig();
    }

    private static Path resolveStateFile(Plugin plugin) {
        if (plugin == null) return null;
        File dataFolder = plugin.getDataFolder();
        return dataFolder != null ? dataFolder.toPath().resolve("runtime-state.yml") : null;
    }

    public void setToggleListener(BiConsumer<DefenseModule, Boolean> toggleListener) {
        this.toggleListener = toggleListener;
    }

    public Path getStateFile() {
        return stateFile;
    }

    public void loadFromConfig() {
        FileConfiguration baseConfig = plugin.getConfig();
        YamlConfiguration runtimeConfig = (stateFile != null && Files.exists(stateFile))
                ? YamlConfiguration.loadConfiguration(stateFile.toFile())
                : null;

        for (DefenseModule module : DefenseModule.values()) {
            String path = "dynamic-modules." + module.getId();

            boolean enabled = baseConfig.getBoolean(path + ".enabled", module.isDefaultEnabled());
            String penaltyStr = baseConfig.getString(path + ".penalty", "NOTIFY");

            // runtime-state.yml 에 인게임 변경 이력이 있으면 우선 적용
            if (runtimeConfig != null) {
                if (runtimeConfig.contains(path + ".enabled")) {
                    enabled = runtimeConfig.getBoolean(path + ".enabled", enabled);
                }
                if (runtimeConfig.contains(path + ".penalty")) {
                    penaltyStr = runtimeConfig.getString(path + ".penalty", penaltyStr);
                }
            }

            PenaltyAction action = parsePenalty(penaltyStr);
            states.put(module, new ModuleState(enabled, action));
        }
    }

    private static PenaltyAction parsePenalty(String raw) {
        if (raw == null || raw.isBlank()) return PenaltyAction.NOTIFY;
        try {
            return PenaltyAction.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return PenaltyAction.NOTIFY;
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
        scheduleSave();

        BiConsumer<DefenseModule, Boolean> listener = this.toggleListener;
        if (listener != null) {
            try { listener.accept(module, enabled); } catch (Throwable ignored) {}
        }
    }

    public void setPenalty(DefenseModule module, PenaltyAction penalty) {
        if (module == null || penalty == null) return;
        states.compute(module, (key, old) -> new ModuleState(old != null ? old.enabled : module.isDefaultEnabled(), penalty));
        scheduleSave();
    }

    private synchronized void scheduleSave() {
        dirty = true;
        if (stateFile == null || closed) return;
        if (Bukkit.getServer() == null || !plugin.isEnabled()) {
            flushSaveSync();
            return;
        }
        if (pendingSaveTask != null && !pendingSaveTask.isCancelled()) {
            return;
        }
        try {
            pendingSaveTask = Bukkit.getScheduler().runTaskLater(plugin, this::triggerAsyncFlush, 40L);
        } catch (Throwable ignored) {
            flushSaveSync();
        }
    }

    private synchronized void triggerAsyncFlush() {
        pendingSaveTask = null;
        if (!dirty || stateFile == null) return;
        dirty = false;
        String serialized = buildStateYaml();
        if (ioExecutor != null && !ioExecutor.isShutdown()) {
            try {
                ioExecutor.execute(() -> writeAtomic(serialized));
                return;
            } catch (Exception ignored) {}
        }
        writeAtomic(serialized);
    }

    public synchronized void flushSave() {
        flushSaveSync();
    }

    private synchronized void flushSaveSync() {
        if (pendingSaveTask != null) {
            try { pendingSaveTask.cancel(); } catch (Throwable ignored) {}
            pendingSaveTask = null;
        }
        if (!dirty || stateFile == null) return;
        dirty = false;
        writeAtomic(buildStateYaml());
    }

    private String buildStateYaml() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(java.util.List.of(
                "Aegis-L7 런타임 모듈 상태 파일 (GUI/명령어 변경분이 자동 저장됩니다)",
                "config.yml의 주석 보존을 위해 런타임 변경 상태만 별도로 보관합니다."
        ));
        for (DefenseModule module : DefenseModule.values()) {
            ModuleState st = states.get(module);
            if (st == null) continue;
            String path = "dynamic-modules." + module.getId();
            yaml.set(path + ".enabled", st.enabled);
            yaml.set(path + ".penalty", st.penalty.name());
        }
        return yaml.saveToString();
    }

    private void writeAtomic(String content) {
        if (stateFile == null) return;
        try {
            Path parent = stateFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = stateFile.resolveSibling("runtime-state.yml.tmp");
            Files.writeString(tmp, content, java.nio.charset.StandardCharsets.UTF_8);
            Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicEx) {
            try {
                Files.writeString(stateFile, content, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IOException ex) {
                if (plugin != null && plugin.getLogger() != null) {
                    plugin.getLogger().warning("[L7] runtime-state.yml 저장 실패: " + ex.getMessage());
                }
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        flushSaveSync();
        if (ioExecutor != null) {
            ioExecutor.shutdown();
            try {
                if (!ioExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                    ioExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                ioExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }
}
