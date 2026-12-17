-- V36: what the public does with the push button of a belén player (2026-12-17). The player writes
-- one usage file per day (storage/logs/usage-YYYY-MM-DD.log, one JSON line per event) that reaches
-- Stocka through the log upload of V31 (by file and byte offset, from the player or carried by the
-- belén app). While a piece of such a file is stored, its lines also become rows here, so the
-- statistics can be queried: how many presses, when, for how long, how many started the show and
-- at which point of the timeline people press while it is running.
--
-- One row per event: BOOT, PRESS (a sensor with onActive: play was released), SHOW_START, SHOW_END,
-- CLOCK (a client gave the player the time). (device_id, boot_id, seq) identifies an event (the
-- player numbers them within each start), so storing a line twice is impossible.
--
-- Times are UTC. recorded_at is the wall clock of the player when it wrote the line; occurred_at is
-- when the event happened (a press starts held_ms before it is written). The player has no battery
-- clock: time_reliable says whether occurred_at can be trusted. Events written before anybody gave
-- the player the time are re-timed from mono_ms (milliseconds since that start, monotonic) as soon
-- as a reliable event of the same boot arrives; time_corrected marks them.
--
-- The rows are never purged (a few hundred bytes per press) so one Christmas can be compared with
-- the next, and the usage pieces in device_log_chunks are kept as well so the cursor never resets.
-- device_id references the devices row (an INT), like device_log_chunks.
--
-- id is @GeneratedValue(AUTO): on MariaDB Hibernate maps AUTO to a per-table sequence named
-- device_usage_events_seq, so ddl-auto=validate in prod needs it (mirroring V31).

CREATE TABLE IF NOT EXISTS device_usage_events (
    id BIGINT NOT NULL AUTO_INCREMENT,
    device_id INT NOT NULL,
    boot_id VARCHAR(40) NOT NULL,
    seq BIGINT NOT NULL,
    type VARCHAR(16) NOT NULL,
    mono_ms BIGINT NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    time_reliable BIT(1) NOT NULL,
    time_corrected BIT(1) NOT NULL,
    sensor VARCHAR(120) NULL,
    held_ms INT NULL,
    outcome VARCHAR(24) NULL,
    player_state VARCHAR(16) NULL,
    show_hash VARCHAR(80) NULL,
    timeline_id INT NULL,
    duration_ms INT NULL,
    show_t_ms INT NULL,
    cycle INT NULL,
    origin VARCHAR(16) NULL,
    reason VARCHAR(16) NULL,
    played_ms BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_device_usage_event UNIQUE (device_id, boot_id, seq),
    CONSTRAINT fk_device_usage_event_device FOREIGN KEY (device_id) REFERENCES devices(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE INDEX IF NOT EXISTS idx_device_usage_events_time
    ON device_usage_events (device_id, occurred_at);

CREATE SEQUENCE IF NOT EXISTS device_usage_events_seq START WITH 1 INCREMENT BY 50 NOCACHE NOCYCLE;
