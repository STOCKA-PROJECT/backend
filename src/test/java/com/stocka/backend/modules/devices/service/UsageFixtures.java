package com.stocka.backend.modules.devices.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import com.stocka.backend.modules.devices.entity.DeviceUsageEvent;
import com.stocka.backend.modules.devices.entity.DeviceUsageEvent.Type;

/**
 * A weekend of usage shared by the tests of the usage statistics, in Europe/Madrid time.
 *
 * <p>Saturday 19 December 2026: a press at 18:00:00 starts the show (100 s, timeline 7); two more
 * presses while it runs, at 30 s and 75 s; it completes at 18:01:40.3. At 18:01:50 a press starts
 * it again and it is stopped at 18:02:20. Then one press out of schedule (18:02:25) and one
 * ignored and held six seconds (18:02:30). Sunday 20: a single press at 10:15 starts the show.
 *
 * <p>Expected: 7 presses, 3 that start the show, 2 during the show, 4 visits (with a gap of 20 s).
 */
public final class UsageFixtures {
    public static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    public static final String SHOW = "sha256:6e46887d00000000000000000000000000000000000000000000000000000000";
    public static final int TIMELINE_ID = 7;
    public static final int DURATION_MS = 100_000;
    public static final String BOOT = "boot-a";

    private UsageFixtures() {
    }

    /**
     * The events of the weekend, oldest first, as the repository would return them.
     *
     * @return events with UTC times
     */
    public static List<DeviceUsageEvent> weekend() {
        List<DeviceUsageEvent> out = new ArrayList<>();
        out.add(press(out.size() + 1, "2026-12-19T18:00:00", 300, DeviceUsageEvent.OUTCOME_STARTED, null));
        out.add(event(out.size() + 1, Type.SHOW_START, "2026-12-19T18:00:00.300").setOrigin("sensor").setSensor("Polsador"));
        out.add(press(out.size() + 1, "2026-12-19T18:00:30", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 30_000));
        out.add(press(out.size() + 1, "2026-12-19T18:01:15", 1_500, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 75_000));
        out.add(event(out.size() + 1, Type.SHOW_END, "2026-12-19T18:01:40.300").setReason("completed").setPlayedMs(100_000L));
        out.add(press(out.size() + 1, "2026-12-19T18:01:50", 600, DeviceUsageEvent.OUTCOME_STARTED, null));
        out.add(event(out.size() + 1, Type.SHOW_START, "2026-12-19T18:01:50.600").setOrigin("sensor").setSensor("Polsador"));
        out.add(event(out.size() + 1, Type.SHOW_END, "2026-12-19T18:02:20").setReason("stopped").setShowTMs(29_400).setPlayedMs(29_400L));
        out.add(press(out.size() + 1, "2026-12-19T18:02:25", 250, DeviceUsageEvent.OUTCOME_IGNORED_SCHEDULE, null));
        out.add(press(out.size() + 1, "2026-12-19T18:02:30", 6_000, DeviceUsageEvent.OUTCOME_IGNORED_OTHER, null));
        out.add(press(out.size() + 1, "2026-12-20T10:15:00", 400, DeviceUsageEvent.OUTCOME_STARTED, null));
        return out;
    }

    /**
     * A press that began at a local time.
     *
     * @param seq     sequence within the boot
     * @param local   when the button went down, Europe/Madrid
     * @param heldMs  how long it was held
     * @param outcome what it caused
     * @param showT   point of the timeline when it began during a show, else {@code null}
     * @return the event
     */
    public static DeviceUsageEvent press(int seq, String local, int heldMs, String outcome, Integer showT) {
        return event(seq, Type.PRESS, local)
                .setSensor("Polsador")
                .setHeldMs(heldMs)
                .setOutcome(outcome)
                .setPlayerState(showT == null ? "IDLE" : "PLAYING")
                .setShowTMs(showT)
                .setCycle(showT == null ? null : 1);
    }

    /**
     * An event of the fixture show at a local time.
     *
     * @param seq   sequence within the boot
     * @param type  event type
     * @param local when it happened, Europe/Madrid
     * @return the event, reliable and not corrected
     */
    public static DeviceUsageEvent event(int seq, Type type, String local) {
        LocalDateTime utc = utc(local);
        return new DeviceUsageEvent()
                .setDeviceRowId(1)
                .setBootId(BOOT)
                .setSeq(seq)
                .setType(type)
                .setMonoMs(seq * 1_000L)
                .setRecordedAt(utc)
                .setOccurredAt(utc)
                .setTimeReliable(true)
                .setTimeCorrected(false)
                .setShowHash(SHOW)
                .setTimelineId(TIMELINE_ID)
                .setDurationMs(DURATION_MS);
    }

    /**
     * A Europe/Madrid local time as the UTC time the events store.
     *
     * @param local ISO local date-time
     * @return the same instant in UTC
     */
    public static LocalDateTime utc(String local) {
        return LocalDateTime.parse(local).atZone(MADRID).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
