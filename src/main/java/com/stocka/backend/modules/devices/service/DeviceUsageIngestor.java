package com.stocka.backend.modules.devices.service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stocka.backend.modules.devices.entity.DeviceUsageEvent;
import com.stocka.backend.modules.devices.entity.DeviceUsageEvent.Type;
import com.stocka.backend.modules.devices.repository.DeviceUsageEventRepository;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns the lines of a player's usage file into {@link DeviceUsageEvent} rows.
 *
 * <p>A usage file ({@code usage-YYYY-MM-DD.log}) travels like any other log file of the player; while
 * {@link DeviceLogService#append} stores a piece of one, it hands the new text to {@link #ingest}.
 * Each line is a JSON object {@code {v, boot, seq, mono, at, reliable, type, ...}} (the format is
 * documented in {@code rpi4-system/app/usage.py}). A line that is not JSON, has no identity or names
 * an unknown type is skipped: a newer player must never block the upload of its own log. A line whose
 * {@code (boot, seq)} is already stored is skipped as well.
 *
 * <p>After storing, the events of every boot touched are re-timed: when the boot has an event
 * written with a reliable clock, that event ties the monotonic clock of the boot to the real time
 * and every event written before the player knew the time gets its real time from it.
 */
@Service
public class DeviceUsageIngestor {
    /** Usage files start with this prefix; every other log file is plain text. */
    public static final String FILE_PREFIX = "usage-";

    private static final Logger log = LoggerFactory.getLogger(DeviceUsageIngestor.class);
    private static final int MAX_BOOT_ID = 40;
    private static final int MAX_SENSOR = 120;
    private static final int MAX_SHOW_HASH = 80;

    private final DeviceUsageEventRepository repository;
    private final ObjectMapper objectMapper;

    public DeviceUsageIngestor(DeviceUsageEventRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    /**
     * Whether a log file is a usage file.
     *
     * @param fileName file name
     * @return {@code true} for {@code usage-*.log}
     */
    public static boolean isUsageFile(String fileName) {
        return fileName != null && fileName.startsWith(FILE_PREFIX);
    }

    /**
     * Stores the events of a piece of a usage file and re-times the boots it touches.
     *
     * @param deviceRowId device row id
     * @param text        whole lines of the file
     * @return how many events were new
     */
    @Transactional
    public int ingest(Integer deviceRowId, String text) {
        Map<String, List<DeviceUsageEvent>> parsed = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            DeviceUsageEvent event = parse(deviceRowId, line);
            if (event != null) {
                parsed.computeIfAbsent(event.getBootId(), k -> new ArrayList<>()).add(event);
            }
        }
        if (parsed.isEmpty()) {
            return 0;
        }
        List<DeviceUsageEvent> stored = repository.findOfBoots(deviceRowId, parsed.keySet());
        Set<String> known = new HashSet<>();
        Map<String, List<DeviceUsageEvent>> byBoot = new LinkedHashMap<>();
        for (DeviceUsageEvent event : stored) {
            known.add(key(event));
            byBoot.computeIfAbsent(event.getBootId(), k -> new ArrayList<>()).add(event);
        }
        List<DeviceUsageEvent> fresh = new ArrayList<>();
        for (List<DeviceUsageEvent> events : parsed.values()) {
            for (DeviceUsageEvent event : events) {
                if (known.add(key(event))) {
                    fresh.add(event);
                    byBoot.computeIfAbsent(event.getBootId(), k -> new ArrayList<>()).add(event);
                }
            }
        }
        Set<DeviceUsageEvent> changed = new LinkedHashSet<>(fresh);
        for (List<DeviceUsageEvent> events : byBoot.values()) {
            changed.addAll(retime(events));
        }
        repository.saveAll(changed);
        if (!fresh.isEmpty()) {
            log.debug("device_usage_ingested device={} events={}", deviceRowId, fresh.size());
        }
        return fresh.size();
    }

    /**
     * Gives the events of one boot written without a reliable clock their real time, when the boot
     * has an event that knows it.
     *
     * @param events every event of one boot
     * @return the events that changed
     */
    static List<DeviceUsageEvent> retime(List<DeviceUsageEvent> events) {
        DeviceUsageEvent reference = null;
        for (DeviceUsageEvent event : events) {
            boolean original = event.isTimeReliable() && !event.isTimeCorrected();
            if (original && (reference == null || event.getSeq() < reference.getSeq())) {
                reference = event;
            }
        }
        if (reference == null) {
            return List.of();
        }
        List<DeviceUsageEvent> changed = new ArrayList<>();
        for (DeviceUsageEvent event : events) {
            if (event.isTimeReliable()) {
                continue;
            }
            LocalDateTime written = reference.getRecordedAt().plus(event.getMonoMs() - reference.getMonoMs(), ChronoUnit.MILLIS);
            event.setOccurredAt(written.minus(heldOf(event), ChronoUnit.MILLIS))
                    .setTimeReliable(true)
                    .setTimeCorrected(true);
            changed.add(event);
        }
        return changed;
    }

    private DeviceUsageEvent parse(Integer deviceRowId, String line) {
        if (line.isBlank()) {
            return null;
        }
        JsonNode node;
        try {
            node = objectMapper.readTree(line);
        } catch (JacksonException ex) {
            return null;
        }
        if (node == null || !node.isObject()) {
            return null;
        }
        Type type = typeOf(node.path("type").asText(""));
        String boot = node.path("boot").asText("");
        if (type == null || boot.isBlank() || boot.length() > MAX_BOOT_ID
                || !node.path("seq").isIntegralNumber() || !node.path("at").isNumber() || !node.path("mono").isNumber()) {
            return null;
        }
        LocalDateTime recorded = LocalDateTime.ofInstant(Instant.ofEpochMilli(node.path("at").asLong()), ZoneOffset.UTC);
        DeviceUsageEvent event = new DeviceUsageEvent()
                .setDeviceRowId(deviceRowId)
                .setBootId(boot)
                .setSeq(node.path("seq").asLong())
                .setType(type)
                .setMonoMs(node.path("mono").asLong())
                .setRecordedAt(recorded)
                .setTimeReliable(node.path("reliable").asBoolean(false))
                .setTimeCorrected(false)
                .setSensor(text(node, "sensor", MAX_SENSOR))
                .setHeldMs(nonNegative(node, "heldMs"))
                .setOutcome(text(node, "outcome", 24))
                .setPlayerState(text(node, "state", 16))
                .setShowHash(text(node, "show", MAX_SHOW_HASH))
                .setTimelineId(nonNegative(node, "timelineId"))
                .setDurationMs(nonNegative(node, "durationMs"))
                .setShowTMs(nonNegative(node, "showT"))
                .setCycle(nonNegative(node, "cycle"))
                .setOrigin(text(node, "origin", 16))
                .setReason(text(node, "reason", 16))
                .setPlayedMs(node.path("playedMs").isNumber() ? Math.max(0, node.path("playedMs").asLong()) : null);
        return event.setOccurredAt(recorded.minus(heldOf(event), ChronoUnit.MILLIS));
    }

    /** A press is written when the button is released: it began {@code heldMs} earlier. */
    private static long heldOf(DeviceUsageEvent event) {
        return event.getType() == Type.PRESS && event.getHeldMs() != null ? event.getHeldMs() : 0;
    }

    private static Type typeOf(String raw) {
        return switch (raw) {
            case "boot" -> Type.BOOT;
            case "press" -> Type.PRESS;
            case "show_start" -> Type.SHOW_START;
            case "show_end" -> Type.SHOW_END;
            case "clock" -> Type.CLOCK;
            default -> null;
        };
    }

    private static String text(JsonNode node, String field, int max) {
        JsonNode value = node.path(field);
        if (!value.isString() || value.asText().isBlank()) {
            return null;
        }
        String text = value.asText();
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static Integer nonNegative(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isNumber()) {
            return null;
        }
        long number = value.asLong();
        return number < 0 || number > Integer.MAX_VALUE ? null : (int) number;
    }

    private static String key(DeviceUsageEvent event) {
        return event.getBootId() + "#" + event.getSeq();
    }
}
