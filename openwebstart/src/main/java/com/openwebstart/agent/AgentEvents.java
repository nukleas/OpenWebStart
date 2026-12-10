package com.openwebstart.agent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Emits newline-delimited JSON lifecycle events and updates an optional atomic
 * status file so external orchestrators and AI agents can observe OWS launches.
 */
public final class AgentEvents {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private AgentEvents() {
    }

    public static void emit(final String eventType, final Map<String, Object> fields) {
        final boolean enabled = AgentConfig.getCurrent().isJsonEvents()
                || Boolean.parseBoolean(System.getProperty(AgentConfig.PROP_JSON_EVENTS, "false"));
        if (!enabled) {
            return;
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", eventType);
        payload.put("timestamp", Instant.now().toString());
        if (fields != null) {
            payload.putAll(fields);
        }
        System.out.println(GSON.toJson(payload));
        System.out.flush();
    }

    public static void emitAlways(final String eventType, final Map<String, Object> fields) {
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", eventType);
        payload.put("timestamp", Instant.now().toString());
        if (fields != null) {
            payload.putAll(fields);
        }
        System.out.println(GSON.toJson(payload));
        System.out.flush();
    }

    public static void writeStatusFile(final String statusFilePath, final Map<String, Object> status) {
        final String pathStr = statusFilePath != null
                ? statusFilePath
                : System.getProperty(AgentConfig.PROP_STATUS_FILE);
        if (pathStr == null || pathStr.trim().isEmpty()) {
            return;
        }
        try {
            final Path target = Paths.get(pathStr).toAbsolutePath();
            final Path parent = target.getParent();
            if (parent != null && !Files.isDirectory(parent)) {
                Files.createDirectories(parent);
            }
            final Map<String, Object> merged = new LinkedHashMap<>();
            if (Files.isRegularFile(target)) {
                try {
                    final String existing = new String(Files.readAllBytes(target), StandardCharsets.UTF_8);
                    @SuppressWarnings("unchecked")
                    final Map<String, Object> existingMap = GSON.fromJson(existing, LinkedHashMap.class);
                    if (existingMap != null) {
                        merged.putAll(existingMap);
                    }
                } catch (Exception ignored) {
                    // overwrite corrupted status file
                }
            }
            merged.putAll(status);
            merged.put("updated_at", Instant.now().toString());

            final Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
            Files.write(tmp, GSON.toJson(merged).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            System.err.println("[OWS-AGENT] Failed to write status file '" + pathStr + "': " + e.getMessage());
        }
    }

    public static long extractPid(final Process process) {
        if (process == null) {
            return -1L;
        }
        // Java 9+ Process.pid()
        try {
            final Method pidMethod = Process.class.getMethod("pid");
            final Object val = pidMethod.invoke(process);
            if (val instanceof Number) {
                return ((Number) val).longValue();
            }
        } catch (Exception ignored) {
            // Java 8 fallback below
        }
        // Java 8 UNIXProcess.pid field
        try {
            final Field pidField = process.getClass().getDeclaredField("pid");
            pidField.setAccessible(true);
            return pidField.getLong(process);
        } catch (Exception ignored) {
            return -1L;
        }
    }

    public static String toJson(final Object value) {
        return GSON.toJson(value);
    }
}
