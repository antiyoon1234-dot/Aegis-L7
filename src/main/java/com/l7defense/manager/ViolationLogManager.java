package com.l7defense.manager;

import com.google.gson.Gson;
import com.l7defense.module.DefenseModule;
import com.l7defense.module.PenaltyAction;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * 안티치트 및 보안 위반 로그 영구 저장(JSONL) + 인게임 빠른 조회 매니저.
 * <p>
 * 메인 스레드 I/O 블로킹 및 OOM을 방지하기 위해 크기 제한(4,096건) 단일 데몬 스레드 풀에서 비동기 기록하며,
 * 최근 500건의 로그를 메모리 링 버퍼에 유지하여 {@code /l7def logs} 명령으로 즉시 조회할 수 있습니다.
 */
public final class ViolationLogManager implements AutoCloseable {

    private static final int MAX_MEMORY_ENTRIES = 500;
    private static final int MAX_QUEUE_CAPACITY = 4096;
    private static final long DEFAULT_MAX_FILE_BYTES = 5L * 1024L * 1024L; // 5MB 로테이션
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    public record LogEntry(
            String timestamp,
            String player,
            String uuid,
            String ip,
            String module,
            String penalty,
            String reason
    ) {}

    private final Logger logger;
    private final Path logFile;
    private final boolean enabled;
    private final long maxFileBytes;
    private final Gson gson = new Gson();
    private final Deque<LogEntry> ringBuffer = new ArrayDeque<>(MAX_MEMORY_ENTRIES);
    private final ThreadPoolExecutor writerExecutor;
    private volatile boolean closed = false;

    public ViolationLogManager(Logger logger, Path dataFolder, boolean enabled) {
        this(logger, dataFolder, enabled, DEFAULT_MAX_FILE_BYTES);
    }

    public ViolationLogManager(Logger logger, Path dataFolder, boolean enabled, long maxFileBytes) {
        this.logger = logger;
        this.enabled = enabled;
        this.maxFileBytes = Math.max(1024L, maxFileBytes);
        this.logFile = dataFolder != null ? dataFolder.resolve("logs").resolve("violations.jsonl") : null;
        this.writerExecutor = (enabled && this.logFile != null)
                ? new ThreadPoolExecutor(
                        1, 1, 0L, TimeUnit.MILLISECONDS,
                        new ArrayBlockingQueue<>(MAX_QUEUE_CAPACITY),
                        r -> {
                            Thread t = new Thread(r, "Aegis-L7-ViolationLogger");
                            t.setDaemon(true);
                            return t;
                        },
                        new ThreadPoolExecutor.DiscardPolicy())
                : null;

        if (enabled && logFile != null) {
            loadExistingTail();
        }
    }

    public void logViolation(String playerName, String uuid, String ip,
                             DefenseModule module, PenaltyAction penalty, String reason) {
        if (!enabled || closed) return;

        LogEntry entry = new LogEntry(
                TIME_FMT.format(Instant.now()),
                playerName != null ? playerName : "unknown",
                uuid != null ? uuid : "",
                ip != null ? ip : "",
                module != null ? module.getId() : "unknown",
                penalty != null ? penalty.name() : "NOTIFY",
                reason != null ? reason : ""
        );

        synchronized (ringBuffer) {
            if (ringBuffer.size() >= MAX_MEMORY_ENTRIES) {
                ringBuffer.pollFirst();
            }
            ringBuffer.addLast(entry);
        }

        if (writerExecutor != null && !closed) {
            String jsonLine = gson.toJson(entry);
            try {
                writerExecutor.execute(() -> appendLine(jsonLine));
            } catch (RejectedExecutionException ignored) {
                // 종료 경쟁 상태 또는 대기열 포화 시 안전하게 드롭
            }
        }
    }

    /**
     * 최근 위반 로그를 최신순으로 반환합니다.
     *
     * @param playerFilter null 또는 빈 문자열이면 전체 조회, 지정 시 해당 플레이어(대소문자 무시)만 필터링
     * @param limit        최대 반환 개수
     */
    public List<LogEntry> getRecentLogs(String playerFilter, int limit) {
        int cap = Math.max(1, Math.min(100, limit));
        String filter = (playerFilter != null && !playerFilter.isBlank())
                ? playerFilter.trim().toLowerCase(Locale.ROOT)
                : null;

        List<LogEntry> snapshot;
        synchronized (ringBuffer) {
            snapshot = new ArrayList<>(ringBuffer);
        }

        List<LogEntry> result = new ArrayList<>(cap);
        for (int i = snapshot.size() - 1; i >= 0 && result.size() < cap; i--) {
            LogEntry entry = snapshot.get(i);
            if (filter == null || entry.player().toLowerCase(Locale.ROOT).equals(filter)) {
                result.add(entry);
            }
        }
        return result;
    }

    public Path getLogFile() {
        return logFile;
    }

    public boolean isEnabled() {
        return enabled && !closed;
    }

    private void loadExistingTail() {
        if (!Files.exists(logFile)) return;
        Deque<String> tail = new ArrayDeque<>(MAX_MEMORY_ENTRIES);
        try (java.io.BufferedReader reader = Files.newBufferedReader(logFile, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                if (tail.size() >= MAX_MEMORY_ENTRIES) {
                    tail.pollFirst();
                }
                tail.addLast(trimmed);
            }
            synchronized (ringBuffer) {
                for (String entryLine : tail) {
                    try {
                        LogEntry parsed = gson.fromJson(entryLine, LogEntry.class);
                        if (parsed != null && parsed.player() != null) {
                            if (ringBuffer.size() >= MAX_MEMORY_ENTRIES) ringBuffer.pollFirst();
                            ringBuffer.addLast(parsed);
                        }
                    } catch (Exception ignored) {}
                }
            }
        } catch (IOException | java.io.UncheckedIOException ex) {
            if (logger != null) {
                logger.warning("[L7-Log] 기존 위반 로그 로드 실패: " + ex.getMessage());
            }
        }
    }

    private void appendLine(String jsonLine) {
        try {
            Path parent = logFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (Files.exists(logFile) && Files.size(logFile) >= maxFileBytes) {
                Path backup = logFile.resolveSibling("violations.jsonl.old");
                Files.move(logFile, backup, StandardCopyOption.REPLACE_EXISTING);
            }
            try (BufferedWriter bw = Files.newBufferedWriter(
                    logFile, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                bw.write(jsonLine);
                bw.newLine();
            }
        } catch (IOException ex) {
            if (logger != null) {
                logger.warning("[L7-Log] 위반 로그 파일 기록 실패: " + ex.getMessage());
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        if (writerExecutor != null) {
            writerExecutor.shutdown();
            try {
                if (!writerExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                    writerExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                writerExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }
}
