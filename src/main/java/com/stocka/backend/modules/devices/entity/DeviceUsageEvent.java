package com.stocka.backend.modules.devices.entity;

import java.time.LocalDateTime;

import org.hibernate.annotations.CreationTimestamp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * One event of a player's usage file: what the public did with the push button, or the show
 * starting and ending. The player numbers its events within each start, so
 * {@code (deviceRowId, bootId, seq)} identifies one and a line can never be stored twice.
 *
 * <p>Every time is UTC. {@link #recordedAt} is the player's wall clock when it wrote the line and
 * {@link #occurredAt} when the event happened (a press begins {@link #heldMs} earlier). The player
 * has no battery clock, so {@link #timeReliable} says whether {@code occurredAt} can be trusted;
 * events written before the player knew the time are re-timed from {@link #monoMs} once a reliable
 * event of the same boot arrives ({@link #timeCorrected}).
 *
 * <p>The device is a plain column, like {@link DeviceLogChunk}: the usage of a soft-deleted device stays.
 */
@Entity
@Table(
        name = "device_usage_events",
        uniqueConstraints = @UniqueConstraint(name = "uk_device_usage_event", columnNames = {"device_id", "boot_id", "seq"}),
        indexes = @Index(name = "idx_device_usage_events_time", columnList = "device_id, occurred_at")
)
public class DeviceUsageEvent {

    /** What happened. */
    public enum Type {
        /** The player started. */
        BOOT,
        /** A sensor with {@code onActive: play} (the push button) was released. */
        PRESS,
        /** The show started (not a rehearsal from the editor). */
        SHOW_START,
        /** The show ended. */
        SHOW_END,
        /** A client (the app, the editor, the local page) gave the player the time. */
        CLOCK
    }

    /** {@link #outcome} of a press that started the show. */
    public static final String OUTCOME_STARTED = "started";
    /** {@link #outcome} of a press ignored because the show was already running. */
    public static final String OUTCOME_IGNORED_PLAYING = "ignored_playing";
    /** {@link #outcome} of a press ignored because it fell outside the show's schedule. */
    public static final String OUTCOME_IGNORED_SCHEDULE = "ignored_schedule";
    /** {@link #outcome} of a press ignored because the editor was rehearsing. */
    public static final String OUTCOME_IGNORED_REHEARSAL = "ignored_rehearsal";
    /** {@link #outcome} of a press ignored for any other reason (test mode, safe state, no show). */
    public static final String OUTCOME_IGNORED_OTHER = "ignored_other";
    /** {@link #reason} of a show that played to its end. */
    public static final String REASON_COMPLETED = "completed";

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private Long id;

    @Column(name = "device_id", nullable = false)
    private Integer deviceRowId;

    @Column(name = "boot_id", nullable = false, length = 40)
    private String bootId;

    @Column(nullable = false)
    private long seq;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Type type;

    @Column(name = "mono_ms", nullable = false)
    private long monoMs;

    @Column(name = "recorded_at", nullable = false)
    private LocalDateTime recordedAt;

    @Column(name = "occurred_at", nullable = false)
    private LocalDateTime occurredAt;

    @Column(name = "time_reliable", nullable = false)
    private boolean timeReliable;

    @Column(name = "time_corrected", nullable = false)
    private boolean timeCorrected;

    @Column(length = 120)
    private String sensor;

    @Column(name = "held_ms")
    private Integer heldMs;

    @Column(length = 24)
    private String outcome;

    @Column(name = "player_state", length = 16)
    private String playerState;

    @Column(name = "show_hash", length = 80)
    private String showHash;

    @Column(name = "timeline_id")
    private Integer timelineId;

    @Column(name = "duration_ms")
    private Integer durationMs;

    @Column(name = "show_t_ms")
    private Integer showTMs;

    @Column
    private Integer cycle;

    @Column(length = 16)
    private String origin;

    @Column(length = 16)
    private String reason;

    @Column(name = "played_ms")
    private Long playedMs;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public Integer getDeviceRowId() {
        return deviceRowId;
    }

    public DeviceUsageEvent setDeviceRowId(Integer deviceRowId) {
        this.deviceRowId = deviceRowId;
        return this;
    }

    public String getBootId() {
        return bootId;
    }

    public DeviceUsageEvent setBootId(String bootId) {
        this.bootId = bootId;
        return this;
    }

    public long getSeq() {
        return seq;
    }

    public DeviceUsageEvent setSeq(long seq) {
        this.seq = seq;
        return this;
    }

    public Type getType() {
        return type;
    }

    public DeviceUsageEvent setType(Type type) {
        this.type = type;
        return this;
    }

    public long getMonoMs() {
        return monoMs;
    }

    public DeviceUsageEvent setMonoMs(long monoMs) {
        this.monoMs = monoMs;
        return this;
    }

    public LocalDateTime getRecordedAt() {
        return recordedAt;
    }

    public DeviceUsageEvent setRecordedAt(LocalDateTime recordedAt) {
        this.recordedAt = recordedAt;
        return this;
    }

    public LocalDateTime getOccurredAt() {
        return occurredAt;
    }

    public DeviceUsageEvent setOccurredAt(LocalDateTime occurredAt) {
        this.occurredAt = occurredAt;
        return this;
    }

    public boolean isTimeReliable() {
        return timeReliable;
    }

    public DeviceUsageEvent setTimeReliable(boolean timeReliable) {
        this.timeReliable = timeReliable;
        return this;
    }

    public boolean isTimeCorrected() {
        return timeCorrected;
    }

    public DeviceUsageEvent setTimeCorrected(boolean timeCorrected) {
        this.timeCorrected = timeCorrected;
        return this;
    }

    public String getSensor() {
        return sensor;
    }

    public DeviceUsageEvent setSensor(String sensor) {
        this.sensor = sensor;
        return this;
    }

    public Integer getHeldMs() {
        return heldMs;
    }

    public DeviceUsageEvent setHeldMs(Integer heldMs) {
        this.heldMs = heldMs;
        return this;
    }

    public String getOutcome() {
        return outcome;
    }

    public DeviceUsageEvent setOutcome(String outcome) {
        this.outcome = outcome;
        return this;
    }

    public String getPlayerState() {
        return playerState;
    }

    public DeviceUsageEvent setPlayerState(String playerState) {
        this.playerState = playerState;
        return this;
    }

    public String getShowHash() {
        return showHash;
    }

    public DeviceUsageEvent setShowHash(String showHash) {
        this.showHash = showHash;
        return this;
    }

    public Integer getTimelineId() {
        return timelineId;
    }

    public DeviceUsageEvent setTimelineId(Integer timelineId) {
        this.timelineId = timelineId;
        return this;
    }

    public Integer getDurationMs() {
        return durationMs;
    }

    public DeviceUsageEvent setDurationMs(Integer durationMs) {
        this.durationMs = durationMs;
        return this;
    }

    public Integer getShowTMs() {
        return showTMs;
    }

    public DeviceUsageEvent setShowTMs(Integer showTMs) {
        this.showTMs = showTMs;
        return this;
    }

    public Integer getCycle() {
        return cycle;
    }

    public DeviceUsageEvent setCycle(Integer cycle) {
        this.cycle = cycle;
        return this;
    }

    public String getOrigin() {
        return origin;
    }

    public DeviceUsageEvent setOrigin(String origin) {
        this.origin = origin;
        return this;
    }

    public String getReason() {
        return reason;
    }

    public DeviceUsageEvent setReason(String reason) {
        this.reason = reason;
        return this;
    }

    public Long getPlayedMs() {
        return playedMs;
    }

    public DeviceUsageEvent setPlayedMs(Long playedMs) {
        this.playedMs = playedMs;
        return this;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}
