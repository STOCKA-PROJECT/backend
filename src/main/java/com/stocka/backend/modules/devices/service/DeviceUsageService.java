package com.stocka.backend.modules.devices.service;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stocka.backend.modules.common.error.ApiException;
import com.stocka.backend.modules.common.error.ErrorCodes;
import com.stocka.backend.modules.devices.config.DevicesProperties;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto.Bucket;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto.Day;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto.Hour;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto.Show;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto.Totals;
import com.stocka.backend.modules.devices.entity.Device;
import com.stocka.backend.modules.devices.entity.DeviceUsageEvent;
import com.stocka.backend.modules.devices.entity.DeviceUsageEvent.Type;
import com.stocka.backend.modules.devices.repository.DeviceUsageEventRepository;
import com.stocka.backend.modules.timelines.entity.Timeline;
import com.stocka.backend.modules.timelines.repository.TimelineRepository;

/**
 * Usage statistics of a player: how many times the public pressed the push button, when, for how
 * long, how many presses started the show and at which point of the timeline people press while it
 * is running. They are computed from the {@link DeviceUsageEvent} rows of a period, with the days
 * and hours counted in the time zone of the request.
 *
 * <p>A push button cannot tell people apart, so "how many people" is an estimate: presses are
 * grouped into <em>visits</em>. A press starts a new visit when more than the gap (20 seconds by
 * default) has passed since the previous press was released, unless it is made during a show that
 * a press started: that one belongs to the visit that started the show. (A show running in a loop
 * was started by nobody, so there only the gap counts.)
 *
 * <p>Only events whose time is known count, because the others cannot be placed in a day; see
 * {@link DeviceUsageIngestor} for how an event gets its time.
 */
@Service
public class DeviceUsageService {
    /** Longest gap a request may ask for between two presses of one visit. */
    public static final int MAX_VISIT_GAP_SECONDS = 3600;
    /** Days a request covers when it names no period: the last ones up to today. */
    static final int DEFAULT_PERIOD_DAYS = 30;

    private static final String ORIGIN_SENSOR = "sensor";
    private static final int BUCKETS = DeviceUsageStatsDto.TIMELINE_BUCKETS;
    private static final long[] HELD_BOUNDS_MS = {0, 200, 500, 1_000, 2_000, 5_000};
    private static final long[] WAIT_BOUNDS_MS = {0, 10_000, 30_000, 60_000, 300_000, 900_000};

    private final DeviceUsageEventRepository repository;
    private final TimelineRepository timelineRepository;
    private final DevicesProperties.Usage settings;
    private final Clock clock;

    @Autowired
    public DeviceUsageService(DeviceUsageEventRepository repository, TimelineRepository timelineRepository, DevicesProperties properties) {
        this(repository, timelineRepository, properties, Clock.systemUTC());
    }

    DeviceUsageService(DeviceUsageEventRepository repository, TimelineRepository timelineRepository, DevicesProperties properties, Clock clock) {
        this.repository = repository;
        this.timelineRepository = timelineRepository;
        this.settings = properties.getUsage();
        this.clock = clock;
    }

    /**
     * A period with its time zone and visit gap, after validation.
     *
     * @param from            first day, inclusive
     * @param to              last day, inclusive
     * @param zone            time zone the days are counted in
     * @param visitGapSeconds seconds without a press that end a visit
     */
    public record Query(LocalDate from, LocalDate to, ZoneId zone, int visitGapSeconds) {
    }

    /**
     * What an Excel report needs: the statistics and the events they come from.
     *
     * @param device the player
     * @param query  the period
     * @param stats  its statistics
     * @param events its events, oldest first, with times in UTC
     */
    public record Report(Device device, Query query, DeviceUsageStatsDto stats, List<DeviceUsageEvent> events) {
    }

    /**
     * Validates the parameters of a request as they come in the URL and fills in what it leaves out.
     *
     * @param from            first day as {@code YYYY-MM-DD}, or {@code null}/blank
     * @param to              last day as {@code YYYY-MM-DD}, or {@code null}/blank
     * @param zone            time zone name, or {@code null}/blank
     * @param visitGapSeconds visit gap in seconds, or {@code null}/blank
     * @return the period
     * @throws ApiException the same as {@link #query(LocalDate, LocalDate, String, Integer)}; a day
     *                      that is not a date is {@link ErrorCodes#DEVICES_USAGE_RANGE_INVALID} and a
     *                      gap that is not a number {@link ErrorCodes#DEVICES_USAGE_GAP_INVALID}
     */
    public Query query(String from, String to, String zone, String visitGapSeconds) {
        Integer gap = null;
        if (visitGapSeconds != null && !visitGapSeconds.isBlank()) {
            try {
                gap = Integer.valueOf(visitGapSeconds.trim());
            } catch (NumberFormatException ex) {
                throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.DEVICES_USAGE_GAP_INVALID, Map.of("max", MAX_VISIT_GAP_SECONDS), ex);
            }
        }
        return query(day(from), day(to), zone, gap);
    }

    private LocalDate day(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.DEVICES_USAGE_RANGE_INVALID, Map.of("maxDays", settings.getMaxPeriodDays()), ex);
        }
    }

    /**
     * Validates the parameters of a request and fills in what it leaves out.
     *
     * @param from            first day, or {@code null} for 30 days ending at {@code to}
     * @param to              last day, or {@code null} for today in the zone
     * @param zone            time zone name, or {@code null}/blank for the configured one
     * @param visitGapSeconds visit gap, or {@code null} for the configured one
     * @return the period
     * @throws ApiException 400 {@link ErrorCodes#DEVICES_USAGE_ZONE_INVALID},
     *                      {@link ErrorCodes#DEVICES_USAGE_GAP_INVALID} (param {@code max}) or
     *                      {@link ErrorCodes#DEVICES_USAGE_RANGE_INVALID} (param {@code maxDays})
     */
    public Query query(LocalDate from, LocalDate to, String zone, Integer visitGapSeconds) {
        ZoneId zoneId = settings.getZone();
        if (zone != null && !zone.isBlank()) {
            try {
                zoneId = ZoneId.of(zone.trim());
            } catch (DateTimeException ex) {
                throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.DEVICES_USAGE_ZONE_INVALID, Map.of(), ex);
            }
        }
        int gap = visitGapSeconds == null ? settings.getVisitGapSeconds() : visitGapSeconds;
        if (gap < 1 || gap > MAX_VISIT_GAP_SECONDS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.DEVICES_USAGE_GAP_INVALID, Map.of("max", MAX_VISIT_GAP_SECONDS));
        }
        LocalDate last = to != null ? to : LocalDate.now(clock.withZone(zoneId));
        LocalDate first = from != null ? from : last.minusDays(DEFAULT_PERIOD_DAYS - 1L);
        if (last.isBefore(first) || ChronoUnit.DAYS.between(first, last) >= settings.getMaxPeriodDays()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.DEVICES_USAGE_RANGE_INVALID, Map.of("maxDays", settings.getMaxPeriodDays()));
        }
        return new Query(first, last, zoneId, gap);
    }

    /**
     * The statistics of a period.
     *
     * @param device the player
     * @param query  the period ({@link #query})
     * @return its statistics
     */
    @Transactional(readOnly = true)
    public DeviceUsageStatsDto stats(Device device, Query query) {
        return compute(device, query, events(device, query));
    }

    /**
     * The statistics of a period together with its events, for the Excel report.
     *
     * @param device the player
     * @param query  the period ({@link #query})
     * @return statistics and events
     * @throws ApiException 422 {@link ErrorCodes#DEVICES_USAGE_TOO_LARGE} (param {@code max}) when the
     *                      period has more events than one report may list
     */
    @Transactional(readOnly = true)
    public Report report(Device device, Query query) {
        long count = repository.countReliableInPeriod(device.getId(), startOf(query), endOf(query));
        if (count > settings.getMaxReportEvents()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, ErrorCodes.DEVICES_USAGE_TOO_LARGE, Map.of("max", settings.getMaxReportEvents()));
        }
        List<DeviceUsageEvent> events = events(device, query);
        return new Report(device, query, compute(device, query, events), events);
    }

    /**
     * The local time of an event in a zone.
     *
     * @param utc  time in UTC, as the events store it
     * @param zone target zone
     * @return the same instant in {@code zone}
     */
    public static LocalDateTime local(LocalDateTime utc, ZoneId zone) {
        return utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime();
    }

    // ------------------------------------------------------------------ computing

    private List<DeviceUsageEvent> events(Device device, Query query) {
        return repository.findReliableInPeriod(device.getId(), startOf(query), endOf(query));
    }

    private static LocalDateTime startOf(Query query) {
        return query.from().atStartOfDay(query.zone()).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    private static LocalDateTime endOf(Query query) {
        return query.to().plusDays(1).atStartOfDay(query.zone()).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    private DeviceUsageStatsDto compute(Device device, Query query, List<DeviceUsageEvent> events) {
        ZoneId zone = query.zone();
        Map<LocalDate, int[]> byDay = new LinkedHashMap<>(); // presses, started, duringShow, shows, visits
        for (LocalDate day = query.from(); !day.isAfter(query.to()); day = day.plusDays(1)) {
            byDay.put(day, new int[5]);
        }
        int[][] byHour = new int[24][3];
        int[][] heatmap = new int[7][24];
        int[] held = new int[HELD_BOUNDS_MS.length];
        int[] wait = new int[WAIT_BOUNDS_MS.length];
        int[] percent = new int[BUCKETS];
        Map<String, Integer> outcomes = new LinkedHashMap<>();
        for (String outcome : List.of(DeviceUsageEvent.OUTCOME_STARTED, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING,
                DeviceUsageEvent.OUTCOME_IGNORED_SCHEDULE, DeviceUsageEvent.OUTCOME_IGNORED_REHEARSAL, DeviceUsageEvent.OUTCOME_IGNORED_OTHER)) {
            outcomes.put(outcome, 0);
        }
        Map<String, Integer> showEnds = new LinkedHashMap<>();
        Map<String, ShowAcc> shows = new LinkedHashMap<>();
        List<Integer> heldValues = new ArrayList<>();
        List<Long> waitValues = new ArrayList<>();

        int presses = 0;
        int started = 0;
        int duringShow = 0;
        int showStarts = 0;
        int completed = 0;
        int interrupted = 0;
        int visits = 0;
        LocalDateTime lastRelease = null;
        LocalDateTime lastShowEnd = null;
        boolean startedByButton = false; // whether the show now running was started by a press

        for (DeviceUsageEvent event : events) {
            LocalDateTime at = local(event.getOccurredAt(), zone);
            int[] day = byDay.get(at.toLocalDate());
            if (day == null) {
                continue; // outside the period: cannot happen with the range of the query
            }
            switch (event.getType()) {
                case PRESS -> {
                    boolean during = event.getShowTMs() != null;
                    boolean start = DeviceUsageEvent.OUTCOME_STARTED.equals(event.getOutcome());
                    presses++;
                    day[0]++;
                    byHour[at.getHour()][0]++;
                    heatmap[at.getDayOfWeek().getValue() - 1][at.getHour()]++;
                    if (start) {
                        started++;
                        day[1]++;
                        byHour[at.getHour()][1]++;
                    }
                    if (during) {
                        duringShow++;
                        day[2]++;
                        byHour[at.getHour()][2]++;
                        ShowAcc show = shows.computeIfAbsent(showKey(event), k -> new ShowAcc(event));
                        show.learn(event);
                        show.presses++;
                        show.positions.add(event.getShowTMs());
                        Integer duration = event.getDurationMs();
                        if (duration != null && duration > 0) {
                            percent[bucketOf(event.getShowTMs(), duration)]++;
                        }
                    }
                    if (event.getOutcome() != null) {
                        outcomes.merge(event.getOutcome(), 1, Integer::sum);
                    }
                    int heldMs = event.getHeldMs() == null ? 0 : event.getHeldMs();
                    if (event.getHeldMs() != null) {
                        heldValues.add(heldMs);
                        held[boundOf(HELD_BOUNDS_MS, heldMs)]++;
                    }
                    boolean sameVisit = during && startedByButton;
                    boolean newVisit = !sameVisit && (lastRelease == null
                            || Duration.between(lastRelease, at).getSeconds() > query.visitGapSeconds());
                    if (newVisit || visits == 0) {
                        visits++;
                        day[4]++;
                    }
                    lastRelease = at.plus(heldMs, ChronoUnit.MILLIS);
                    if (lastShowEnd != null) {
                        if (lastShowEnd.toLocalDate().equals(at.toLocalDate())) {
                            long waited = Math.max(0, Duration.between(lastShowEnd, at).toMillis());
                            waitValues.add(waited);
                            wait[boundOf(WAIT_BOUNDS_MS, waited)]++;
                        }
                        lastShowEnd = null;
                    }
                }
                case SHOW_START -> {
                    showStarts++;
                    day[3]++;
                    ShowAcc show = shows.computeIfAbsent(showKey(event), k -> new ShowAcc(event));
                    show.learn(event);
                    show.starts++;
                    startedByButton = ORIGIN_SENSOR.equals(event.getOrigin());
                    lastShowEnd = null;
                }
                case SHOW_END -> {
                    String reason = event.getReason() == null ? "unknown" : event.getReason();
                    showEnds.merge(reason, 1, Integer::sum);
                    if (DeviceUsageEvent.REASON_COMPLETED.equals(reason)) {
                        completed++;
                        ShowAcc show = shows.computeIfAbsent(showKey(event), k -> new ShowAcc(event));
                        show.learn(event);
                        show.completed++;
                    } else {
                        interrupted++;
                    }
                    lastShowEnd = at;
                    startedByButton = false;
                }
                default -> {
                    // BOOT and CLOCK only matter for the times of the other events
                }
            }
        }

        int activeDays = (int) byDay.values().stream().filter(day -> day[0] > 0).count();
        Totals totals = new Totals(
                presses,
                started,
                duringShow,
                outcomes.get(DeviceUsageEvent.OUTCOME_IGNORED_SCHEDULE),
                outcomes.get(DeviceUsageEvent.OUTCOME_IGNORED_REHEARSAL) + outcomes.get(DeviceUsageEvent.OUTCOME_IGNORED_OTHER),
                showStarts,
                completed,
                interrupted,
                visits,
                visits == 0 ? 0 : Math.round(presses * 100.0 / visits) / 100.0,
                median(heldValues) == null ? null : median(heldValues).intValue(),
                heldValues.isEmpty() ? null : (int) Math.round(heldValues.stream().mapToInt(Integer::intValue).average().orElse(0)),
                median(waitValues),
                activeDays,
                repository.countByDeviceRowIdAndTypeAndTimeReliableFalse(device.getId(), Type.PRESS),
                events.isEmpty() ? null : local(events.get(0).getOccurredAt(), zone),
                events.isEmpty() ? null : local(events.get(events.size() - 1).getOccurredAt(), zone));

        List<Day> days = byDay.entrySet().stream()
                .map(e -> new Day(e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2], e.getValue()[3], e.getValue()[4]))
                .toList();
        List<Hour> hours = new ArrayList<>();
        for (int hour = 0; hour < 24; hour++) {
            hours.add(new Hour(hour, byHour[hour][0], byHour[hour][1], byHour[hour][2]));
        }
        List<List<Integer>> heat = Arrays.stream(heatmap).map(row -> Arrays.stream(row).boxed().toList()).toList();
        return new DeviceUsageStatsDto(
                query.from(),
                query.to(),
                zone.getId(),
                query.visitGapSeconds(),
                totals,
                days,
                hours,
                heat,
                histogram(HELD_BOUNDS_MS, held),
                histogram(WAIT_BOUNDS_MS, wait),
                outcomes,
                showEnds,
                Arrays.stream(percent).boxed().toList(),
                showList(device, shows));
    }

    private List<Show> showList(Device device, Map<String, ShowAcc> shows) {
        Set<Integer> ids = shows.values().stream().map(s -> s.timelineId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Integer, String> names = ids.isEmpty() ? Map.of() : timelineRepository.findAllById(ids).stream()
                .filter(t -> t.getOrganization().getId().equals(device.getOrganization().getId()))
                .collect(Collectors.toMap(Timeline::getId, Timeline::getName));
        return shows.values().stream()
                .sorted(Comparator.comparingInt((ShowAcc s) -> s.presses).thenComparingInt(s -> s.starts).reversed())
                .map(s -> s.toDto(s.timelineId == null ? null : names.get(s.timelineId)))
                .toList();
    }

    private static String showKey(DeviceUsageEvent event) {
        return event.getShowHash() == null ? "" : event.getShowHash();
    }

    private static int bucketOf(int positionMs, int durationMs) {
        return (int) Math.min(BUCKETS - 1L, Math.max(0L, (long) positionMs * BUCKETS / durationMs));
    }

    /** Index of the last bound not above {@code value}. */
    private static int boundOf(long[] bounds, long value) {
        int index = 0;
        for (int i = 1; i < bounds.length; i++) {
            if (value >= bounds[i]) {
                index = i;
            }
        }
        return index;
    }

    private static List<Bucket> histogram(long[] bounds, int[] counts) {
        List<Bucket> out = new ArrayList<>();
        for (int i = 0; i < bounds.length; i++) {
            out.add(new Bucket(bounds[i], i + 1 < bounds.length ? bounds[i + 1] : null, counts[i]));
        }
        return out;
    }

    private static <T extends Number & Comparable<T>> Long median(List<T> values) {
        if (values.isEmpty()) {
            return null;
        }
        List<T> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int middle = sorted.size() / 2;
        if (sorted.size() % 2 == 1) {
            return sorted.get(middle).longValue();
        }
        return Math.round((sorted.get(middle - 1).longValue() + sorted.get(middle).longValue()) / 2.0);
    }

    /** What is known of one show while its events are read. */
    private static final class ShowAcc {
        private final String showHash;
        private Integer timelineId;
        private Integer durationMs;
        private int starts;
        private int completed;
        private int presses;
        private final List<Integer> positions = new ArrayList<>();

        private ShowAcc(DeviceUsageEvent event) {
            this.showHash = event.getShowHash();
        }

        private void learn(DeviceUsageEvent event) {
            if (timelineId == null) {
                timelineId = event.getTimelineId();
            }
            if (durationMs == null && event.getDurationMs() != null && event.getDurationMs() > 0) {
                durationMs = event.getDurationMs();
            }
        }

        private Show toDto(String timelineName) {
            int[] buckets = new int[BUCKETS];
            if (durationMs != null) {
                positions.forEach(position -> buckets[bucketOf(position, durationMs)]++);
            }
            Integer bucketMs = durationMs == null ? null : (int) Math.ceil(durationMs / (double) BUCKETS);
            return new Show(showHash, timelineId, timelineName, durationMs, starts, completed, presses, bucketMs,
                    Arrays.stream(buckets).boxed().toList());
        }
    }
}
