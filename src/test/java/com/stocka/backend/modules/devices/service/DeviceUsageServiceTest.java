package com.stocka.backend.modules.devices.service;

import static com.stocka.backend.modules.devices.service.UsageFixtures.MADRID;
import static com.stocka.backend.modules.devices.service.UsageFixtures.event;
import static com.stocka.backend.modules.devices.service.UsageFixtures.press;
import static com.stocka.backend.modules.devices.service.UsageFixtures.utc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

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
import com.stocka.backend.modules.devices.service.DeviceUsageService.Query;
import com.stocka.backend.modules.devices.service.DeviceUsageService.Report;
import com.stocka.backend.modules.organizations.entity.Organization;
import com.stocka.backend.modules.timelines.entity.Timeline;
import com.stocka.backend.modules.timelines.repository.TimelineRepository;

@DisplayName("DeviceUsageService")
class DeviceUsageServiceTest {
    private static final LocalDate FRIDAY = LocalDate.of(2026, 12, 18);
    private static final LocalDate SUNDAY = LocalDate.of(2026, 12, 20);
    /** 21 December 2026, 00:30 in Madrid: still the 20th in UTC. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T23:30:00Z"), ZoneOffset.UTC);

    private DeviceUsageEventRepository repository;
    private TimelineRepository timelineRepository;
    private DevicesProperties properties;
    private DeviceUsageService service;
    private Device device;
    private Organization organization;

    @BeforeEach
    void setUp() {
        repository = mock(DeviceUsageEventRepository.class);
        timelineRepository = mock(TimelineRepository.class);
        properties = new DevicesProperties();
        service = new DeviceUsageService(repository, timelineRepository, properties, CLOCK);
        organization = mock(Organization.class);
        when(organization.getId()).thenReturn(3);
        device = mock(Device.class);
        when(device.getId()).thenReturn(1);
        when(device.getOrganization()).thenReturn(organization);
    }

    private DeviceUsageStatsDto statsOf(List<DeviceUsageEvent> events) {
        return statsOf(events, 20);
    }

    private DeviceUsageStatsDto statsOf(List<DeviceUsageEvent> events, int gap) {
        when(repository.findReliableInPeriod(eq(1), any(), any())).thenReturn(events);
        return service.stats(device, new Query(FRIDAY, SUNDAY, MADRID, gap));
    }

    @Nested
    @DisplayName("query")
    class QueryParameters {

        @Test
        @DisplayName("without parameters it is the last 30 days up to today in the configured zone, with a 20 s gap")
        void defaults() {
            Query query = service.query((LocalDate) null, null, null, null);

            assertThat(query.zone()).isEqualTo(MADRID);
            assertThat(query.to()).as("today in Madrid, not in UTC").isEqualTo(LocalDate.of(2026, 12, 21));
            assertThat(query.from()).isEqualTo(LocalDate.of(2026, 11, 22));
            assertThat(query.visitGapSeconds()).isEqualTo(20);
        }

        @Test
        @DisplayName("explicit parameters are kept and the zone name is trimmed")
        void explicit() {
            Query query = service.query(FRIDAY, SUNDAY, " Atlantic/Canary ", 45);

            assertThat(query).isEqualTo(new Query(FRIDAY, SUNDAY, java.time.ZoneId.of("Atlantic/Canary"), 45));
        }

        @Test
        @DisplayName("only 'to' gives the 30 days that end there; a blank zone is the configured one")
        void onlyTo() {
            Query query = service.query(null, SUNDAY, "  ", null);

            assertThat(query.from()).isEqualTo(LocalDate.of(2026, 11, 21));
            assertThat(query.zone()).isEqualTo(MADRID);
        }

        @Test
        @DisplayName("the parameters of the URL are parsed: days as YYYY-MM-DD, the gap as a number, blanks as absent")
        void fromText() {
            assertThat(service.query(" 2026-12-18 ", "2026-12-20", "UTC", " 45 "))
                    .isEqualTo(new Query(FRIDAY, SUNDAY, java.time.ZoneId.of("UTC"), 45));
            assertThat(service.query("", "  ", null, "")).isEqualTo(service.query((LocalDate) null, null, null, null));
        }

        @ParameterizedTest(name = "from={0}")
        @ValueSource(strings = {"yesterday", "18/12/2026", "2026-13-01", "2026-12-18T10:00"})
        @DisplayName("a day that is not a date is 400 devices.usage_range_invalid")
        void badDay(String day) {
            assertThatThrownBy(() -> service.query(day, null, null, null))
                    .isInstanceOfSatisfying(ApiException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(ex.getCode()).isEqualTo(ErrorCodes.DEVICES_USAGE_RANGE_INVALID);
                    });
        }

        @ParameterizedTest(name = "visitGap={0}")
        @ValueSource(strings = {"soon", "1.5", "20s"})
        @DisplayName("a gap that is not a whole number is 400 devices.usage_gap_invalid")
        void badGapText(String gap) {
            assertThatThrownBy(() -> service.query(null, null, null, gap))
                    .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodes.DEVICES_USAGE_GAP_INVALID));
        }

        @Test
        @DisplayName("a single day is a valid period")
        void singleDay() {
            assertThat(service.query(SUNDAY, SUNDAY, null, null).from()).isEqualTo(SUNDAY);
        }

        @Test
        @DisplayName("an unknown zone is 400 devices.usage_zone_invalid")
        void badZone() {
            assertThatThrownBy(() -> service.query((LocalDate) null, null, "Mars/Olympus", null))
                    .isInstanceOfSatisfying(ApiException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(ex.getCode()).isEqualTo(ErrorCodes.DEVICES_USAGE_ZONE_INVALID);
                    });
        }

        @ParameterizedTest(name = "visitGap={0}")
        @ValueSource(ints = {0, -5, 3601})
        @DisplayName("a gap outside 1..3600 is 400 devices.usage_gap_invalid")
        void badGap(int gap) {
            assertThatThrownBy(() -> service.query((LocalDate) null, null, null, gap))
                    .isInstanceOfSatisfying(ApiException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(ErrorCodes.DEVICES_USAGE_GAP_INVALID);
                        assertThat(ex.getParams()).containsEntry("max", 3600);
                    });
        }

        @ParameterizedTest(name = "visitGap={0}")
        @ValueSource(ints = {1, 3600})
        @DisplayName("the bounds of the gap are accepted")
        void gapBounds(int gap) {
            assertThat(service.query((LocalDate) null, null, null, gap).visitGapSeconds()).isEqualTo(gap);
        }

        @Test
        @DisplayName("a reversed period is 400 devices.usage_range_invalid")
        void reversed() {
            assertThatThrownBy(() -> service.query(SUNDAY, FRIDAY, null, null))
                    .isInstanceOfSatisfying(ApiException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(ex.getCode()).isEqualTo(ErrorCodes.DEVICES_USAGE_RANGE_INVALID);
                        assertThat(ex.getParams()).containsEntry("maxDays", 400);
                    });
        }

        @Test
        @DisplayName("a period of max-period-days days is accepted and one day more is refused")
        void tooLong() {
            properties.getUsage().setMaxPeriodDays(10);

            assertThat(service.query(SUNDAY.minusDays(9), SUNDAY, null, null).from()).isEqualTo(SUNDAY.minusDays(9));
            assertThatThrownBy(() -> service.query(SUNDAY.minusDays(10), SUNDAY, null, null))
                    .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.getCode()).isEqualTo(ErrorCodes.DEVICES_USAGE_RANGE_INVALID));
        }
    }

    @Nested
    @DisplayName("stats of a weekend")
    class Weekend {
        private DeviceUsageStatsDto stats;

        @BeforeEach
        void compute() {
            when(repository.countByDeviceRowIdAndTypeAndTimeReliableFalse(1, Type.PRESS)).thenReturn(3L);
            Timeline timeline = mock(Timeline.class);
            when(timeline.getId()).thenReturn(UsageFixtures.TIMELINE_ID);
            when(timeline.getName()).thenReturn("Pessebre 2026");
            when(timeline.getOrganization()).thenReturn(organization);
            when(timelineRepository.findAllById(any())).thenReturn(List.of(timeline));
            stats = statsOf(UsageFixtures.weekend());
        }

        @Test
        @DisplayName("the period is read between the local midnights, in UTC")
        void periodBounds() {
            verify(repository).findReliableInPeriod(1, LocalDateTime.parse("2026-12-17T23:00:00"), LocalDateTime.parse("2026-12-20T23:00:00"));
            assertThat(stats.from()).isEqualTo(FRIDAY);
            assertThat(stats.to()).isEqualTo(SUNDAY);
            assertThat(stats.zone()).isEqualTo("Europe/Madrid");
            assertThat(stats.visitGapSeconds()).isEqualTo(20);
        }

        @Test
        @DisplayName("totals count presses, starts, presses during the show and ignored ones")
        void totals() {
            Totals totals = stats.totals();

            assertThat(totals.presses()).isEqualTo(7);
            assertThat(totals.started()).isEqualTo(3);
            assertThat(totals.duringShow()).isEqualTo(2);
            assertThat(totals.outOfSchedule()).isEqualTo(1);
            assertThat(totals.ignoredOther()).isEqualTo(1);
            assertThat(totals.activeDays()).isEqualTo(2);
            assertThat(totals.unplacedPresses()).isEqualTo(3);
        }

        @Test
        @DisplayName("shows are split into completed and interrupted")
        void shows() {
            assertThat(stats.totals().shows()).isEqualTo(2);
            assertThat(stats.totals().showsCompleted()).isEqualTo(1);
            assertThat(stats.totals().showsInterrupted()).isEqualTo(1);
            assertThat(stats.showEnds()).containsExactly(java.util.Map.entry("completed", 1), java.util.Map.entry("stopped", 1));
        }

        @Test
        @DisplayName("presses during a show the button started join its visit; a longer pause starts another")
        void visits() {
            assertThat(stats.totals().visits()).isEqualTo(4);
            assertThat(stats.totals().pressesPerVisit()).isEqualTo(1.75);
        }

        @Test
        @DisplayName("hold time has its median, average and histogram")
        void heldTime() {
            assertThat(stats.totals().medianHeldMs()).isEqualTo(400);
            assertThat(stats.totals().averageHeldMs()).isEqualTo(1307);
            assertThat(stats.heldMs()).containsExactly(
                    new Bucket(0, 200L, 1), new Bucket(200, 500L, 3), new Bucket(500, 1_000L, 1),
                    new Bucket(1_000, 2_000L, 1), new Bucket(2_000, 5_000L, 0), new Bucket(5_000, null, 1));
        }

        @Test
        @DisplayName("the wait after a show is measured to the next press")
        void waitAfterShow() {
            assertThat(stats.totals().medianWaitAfterShowMs()).isEqualTo(7_350L);
            assertThat(stats.waitAfterShowMs()).extracting(Bucket::count).containsExactly(2, 0, 0, 0, 0, 0);
            assertThat(stats.waitAfterShowMs().get(5)).isEqualTo(new Bucket(900_000, null, 0));
        }

        @Test
        @DisplayName("every day of the period is listed, also the ones without activity")
        void days() {
            assertThat(stats.days()).containsExactly(
                    new Day(FRIDAY, 0, 0, 0, 0, 0),
                    new Day(LocalDate.of(2026, 12, 19), 6, 2, 2, 2, 3),
                    new Day(SUNDAY, 1, 1, 0, 0, 1));
        }

        @Test
        @DisplayName("hours and the weekday table are counted in the zone of the request")
        void hoursAndHeatmap() {
            assertThat(stats.hours()).hasSize(24);
            assertThat(stats.hours().get(18)).isEqualTo(new Hour(18, 6, 2, 2));
            assertThat(stats.hours().get(10)).isEqualTo(new Hour(10, 1, 1, 0));
            assertThat(stats.hours().get(17)).isEqualTo(new Hour(17, 0, 0, 0));
            assertThat(stats.heatmap()).hasSize(7).allSatisfy(row -> assertThat(row).hasSize(24));
            assertThat(stats.heatmap().get(5).get(18)).as("Saturday 18 h").isEqualTo(6);
            assertThat(stats.heatmap().get(6).get(10)).as("Sunday 10 h").isEqualTo(1);
            assertThat(stats.heatmap().stream().flatMap(List::stream).mapToInt(Integer::intValue).sum()).isEqualTo(7);
        }

        @Test
        @DisplayName("outcomes list every kind, also the ones that did not happen")
        void outcomes() {
            assertThat(stats.outcomes()).containsExactly(
                    java.util.Map.entry("started", 3), java.util.Map.entry("ignored_playing", 2), java.util.Map.entry("ignored_schedule", 1),
                    java.util.Map.entry("ignored_rehearsal", 0), java.util.Map.entry("ignored_other", 1));
        }

        @Test
        @DisplayName("presses during the show fall in the part of the timeline where they began")
        void timeline() {
            assertThat(stats.timelinePercent()).hasSize(20);
            assertThat(stats.timelinePercent().get(6)).isEqualTo(1);
            assertThat(stats.timelinePercent().get(15)).isEqualTo(1);
            assertThat(stats.timelinePercent().stream().mapToInt(Integer::intValue).sum()).isEqualTo(2);

            assertThat(stats.shows()).hasSize(1);
            Show show = stats.shows().get(0);
            assertThat(show.showHash()).isEqualTo(UsageFixtures.SHOW);
            assertThat(show.timelineId()).isEqualTo(UsageFixtures.TIMELINE_ID);
            assertThat(show.timelineName()).isEqualTo("Pessebre 2026");
            assertThat(show.durationMs()).isEqualTo(100_000);
            assertThat(show.bucketMs()).isEqualTo(5_000);
            assertThat(show.starts()).isEqualTo(2);
            assertThat(show.completed()).isEqualTo(1);
            assertThat(show.pressesDuringShow()).isEqualTo(2);
            assertThat(show.buckets().get(6)).isEqualTo(1);
            assertThat(show.buckets().get(15)).isEqualTo(1);
        }

        @Test
        @DisplayName("first and last event are given in local time")
        void firstAndLast() {
            assertThat(stats.totals().firstAt()).isEqualTo(LocalDateTime.parse("2026-12-19T18:00:00"));
            assertThat(stats.totals().lastAt()).isEqualTo(LocalDateTime.parse("2026-12-20T10:15:00"));
        }
    }

    @Nested
    @DisplayName("edge cases")
    class Edges {

        @Test
        @DisplayName("a period without events is all zeros and nulls")
        void empty() {
            DeviceUsageStatsDto stats = statsOf(List.of());

            Totals totals = stats.totals();
            assertThat(totals.presses()).isZero();
            assertThat(totals.visits()).isZero();
            assertThat(totals.pressesPerVisit()).isZero();
            assertThat(totals.medianHeldMs()).isNull();
            assertThat(totals.averageHeldMs()).isNull();
            assertThat(totals.medianWaitAfterShowMs()).isNull();
            assertThat(totals.firstAt()).isNull();
            assertThat(totals.lastAt()).isNull();
            assertThat(stats.days()).hasSize(3);
            assertThat(stats.shows()).isEmpty();
            assertThat(stats.showEnds()).isEmpty();
            verify(timelineRepository, never()).findAllById(any());
        }

        @Test
        @DisplayName("a wider gap merges visits and a narrower one splits them")
        void gapChangesVisits() {
            assertThat(statsOf(UsageFixtures.weekend(), 60).totals().visits()).isEqualTo(2);
            assertThat(statsOf(UsageFixtures.weekend(), 3).totals().visits()).isEqualTo(5);
        }

        @Test
        @DisplayName("the gap is counted from the release of the previous press, not from its start")
        void gapFromRelease() {
            List<DeviceUsageEvent> events = List.of(
                    press(1, "2026-12-19T12:00:00", 15_000, DeviceUsageEvent.OUTCOME_IGNORED_OTHER, null),
                    press(2, "2026-12-19T12:00:30", 100, DeviceUsageEvent.OUTCOME_IGNORED_OTHER, null));

            assertThat(statsOf(events).totals().visits()).as("15 s after the release").isEqualTo(1);
        }

        @Test
        @DisplayName("in a show running in a loop nobody started it: only the gap separates visits")
        void loopShow() {
            List<DeviceUsageEvent> events = List.of(
                    event(1, Type.SHOW_START, "2026-12-19T09:00:00").setOrigin("loop"),
                    press(2, "2026-12-19T12:00:00", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 10_000),
                    press(3, "2026-12-19T12:00:05", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 15_000),
                    press(4, "2026-12-19T16:00:00", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 20_000));

            DeviceUsageStatsDto stats = statsOf(events);

            assertThat(stats.totals().visits()).isEqualTo(2);
            assertThat(stats.totals().duringShow()).isEqualTo(3);
        }

        @Test
        @DisplayName("a first press during a show still opens a visit")
        void firstPressDuringShow() {
            List<DeviceUsageEvent> events = List.of(
                    event(1, Type.SHOW_START, "2026-12-19T12:00:00").setOrigin("sensor"),
                    press(2, "2026-12-19T12:00:10", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 10_000));

            assertThat(statsOf(events).totals().visits()).isEqualTo(1);
        }

        @Test
        @DisplayName("a show ended one day is not waited for by the first press of the next")
        void waitDoesNotCrossDays() {
            List<DeviceUsageEvent> events = List.of(
                    event(1, Type.SHOW_END, "2026-12-19T20:00:00").setReason("completed"),
                    press(2, "2026-12-20T09:00:00", 100, DeviceUsageEvent.OUTCOME_STARTED, null));

            DeviceUsageStatsDto stats = statsOf(events);

            assertThat(stats.totals().medianWaitAfterShowMs()).isNull();
            assertThat(stats.waitAfterShowMs()).extracting(Bucket::count).containsOnly(0);
        }

        @Test
        @DisplayName("a show started without the button after another ended resets the wait")
        void startWithoutButtonResetsWait() {
            List<DeviceUsageEvent> events = List.of(
                    event(1, Type.SHOW_END, "2026-12-19T12:00:00").setReason("completed"),
                    event(2, Type.SHOW_START, "2026-12-19T12:05:00").setOrigin("api"),
                    press(3, "2026-12-19T12:05:30", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 30_000));

            assertThat(statsOf(events).totals().medianWaitAfterShowMs()).isNull();
        }

        @Test
        @DisplayName("waits fall in their bars: 10 s, 30 s, 1 min, 5 min and 15 min are lower bounds")
        void waitBars() {
            List<DeviceUsageEvent> events = new java.util.ArrayList<>();
            String[] presses = {"12:00:10", "12:10:30", "12:21:00", "12:35:00", "13:15:00"};
            String[] ends = {"12:00:00", "12:10:00", "12:20:00", "12:30:00", "13:00:00"};
            for (int i = 0; i < presses.length; i++) {
                events.add(event(i * 2 + 1, Type.SHOW_END, "2026-12-19T" + ends[i]).setReason("completed"));
                events.add(press(i * 2 + 2, "2026-12-19T" + presses[i], 100, DeviceUsageEvent.OUTCOME_STARTED, null));
            }

            assertThat(statsOf(events).waitAfterShowMs()).extracting(Bucket::count).containsExactly(0, 1, 1, 1, 1, 1);
        }

        @Test
        @DisplayName("events without outcome, hold time or reason are counted without breaking anything")
        void sparseEvents() {
            List<DeviceUsageEvent> events = List.of(
                    event(1, Type.PRESS, "2026-12-19T12:00:00"),
                    event(2, Type.SHOW_END, "2026-12-19T12:01:00"),
                    event(3, Type.BOOT, "2026-12-19T12:02:00"),
                    event(4, Type.CLOCK, "2026-12-19T12:03:00"));

            DeviceUsageStatsDto stats = statsOf(events);

            assertThat(stats.totals().presses()).isEqualTo(1);
            assertThat(stats.totals().medianHeldMs()).isNull();
            assertThat(stats.totals().showsInterrupted()).isEqualTo(1);
            assertThat(stats.showEnds()).containsEntry("unknown", 1);
            assertThat(stats.outcomes().values()).containsOnly(0);
        }

        @Test
        @DisplayName("an outcome a newer player invents is listed after the known ones")
        void unknownOutcome() {
            List<DeviceUsageEvent> events = List.of(press(1, "2026-12-19T12:00:00", 100, "ignored_maintenance", null));

            assertThat(statsOf(events).outcomes()).containsEntry("ignored_maintenance", 1).hasSize(6);
        }

        @Test
        @DisplayName("a press at the very end of the show falls in the last part, and one past it too")
        void lastBucket() {
            List<DeviceUsageEvent> events = List.of(
                    press(1, "2026-12-19T12:00:00", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 100_000),
                    press(2, "2026-12-19T12:00:01", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 0),
                    press(3, "2026-12-19T12:00:02", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 99_999));

            List<Integer> percent = statsOf(events).timelinePercent();

            assertThat(percent.get(0)).isEqualTo(1);
            assertThat(percent.get(19)).isEqualTo(2);
        }

        @Test
        @DisplayName("a show without a known length has no parts and stays out of the percent table")
        void showWithoutDuration() {
            DeviceUsageEvent press = press(1, "2026-12-19T12:00:00", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 5_000)
                    .setDurationMs(null).setTimelineId(null);

            DeviceUsageStatsDto stats = statsOf(List.of(press));

            assertThat(stats.timelinePercent()).containsOnly(0);
            Show show = stats.shows().get(0);
            assertThat(show.durationMs()).isNull();
            assertThat(show.bucketMs()).isNull();
            assertThat(show.buckets()).containsOnly(0);
            assertThat(show.pressesDuringShow()).isEqualTo(1);
            assertThat(show.timelineName()).isNull();
        }

        @Test
        @DisplayName("several shows are listed most pressed first, each with its own length")
        void severalShows() {
            String other = "sha256:other";
            List<DeviceUsageEvent> events = List.of(
                    press(1, "2026-12-19T12:00:00", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 1_000),
                    press(2, "2026-12-19T13:00:00", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 30_000).setShowHash(other).setDurationMs(60_000),
                    press(3, "2026-12-19T13:00:10", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 59_000).setShowHash(other).setDurationMs(60_000));

            List<Show> shows = statsOf(events).shows();

            assertThat(shows).extracting(Show::showHash).containsExactly(other, UsageFixtures.SHOW);
            assertThat(shows.get(0).bucketMs()).isEqualTo(3_000);
            assertThat(shows.get(0).buckets().get(10)).isEqualTo(1);
            assertThat(shows.get(0).buckets().get(19)).isEqualTo(1);
        }

        @Test
        @DisplayName("the name of a timeline of another organization is never shown")
        void foreignTimeline() {
            Organization other = mock(Organization.class);
            when(other.getId()).thenReturn(99);
            Timeline timeline = mock(Timeline.class);
            when(timeline.getId()).thenReturn(UsageFixtures.TIMELINE_ID);
            when(timeline.getOrganization()).thenReturn(other);
            when(timelineRepository.findAllById(any())).thenReturn(List.of(timeline));

            assertThat(statsOf(UsageFixtures.weekend()).shows().get(0).timelineName()).isNull();
        }

        @Test
        @DisplayName("a press just after midnight in Madrid belongs to the new day")
        void zoneDecidesTheDay() {
            DeviceUsageEvent press = event(1, Type.PRESS, "2026-12-20T00:10:00").setHeldMs(100);
            assertThat(press.getOccurredAt()).as("still the 19th in UTC").isEqualTo(utc("2026-12-20T00:10:00"));

            DeviceUsageStatsDto stats = statsOf(List.of(press));

            assertThat(stats.days().get(2)).isEqualTo(new Day(SUNDAY, 1, 0, 0, 0, 1));
            assertThat(stats.hours().get(0).presses()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("report")
    class Reports {

        @Test
        @DisplayName("it carries the statistics and the events they come from")
        void carriesEvents() {
            List<DeviceUsageEvent> events = UsageFixtures.weekend();
            when(repository.countReliableInPeriod(eq(1), any(), any())).thenReturn((long) events.size());
            when(repository.findReliableInPeriod(eq(1), any(), any())).thenReturn(events);
            Query query = new Query(FRIDAY, SUNDAY, MADRID, 20);

            Report report = service.report(device, query);

            assertThat(report.device()).isSameAs(device);
            assertThat(report.query()).isEqualTo(query);
            assertThat(report.events()).isSameAs(events);
            assertThat(report.stats().totals().presses()).isEqualTo(7);
        }

        @Test
        @DisplayName("a period with more events than max-report-events is 422 and nothing is loaded")
        void tooLarge() {
            properties.getUsage().setMaxReportEvents(5);
            when(repository.countReliableInPeriod(eq(1), any(), any())).thenReturn(6L);

            assertThatThrownBy(() -> service.report(device, new Query(FRIDAY, SUNDAY, MADRID, 20)))
                    .isInstanceOfSatisfying(ApiException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                        assertThat(ex.getCode()).isEqualTo(ErrorCodes.DEVICES_USAGE_TOO_LARGE);
                        assertThat(ex.getParams()).containsEntry("max", 5);
                    });
            verify(repository, never()).findReliableInPeriod(any(), any(), any());
        }

        @Test
        @DisplayName("exactly max-report-events events is still a report")
        void atTheLimit() {
            properties.getUsage().setMaxReportEvents(5);
            when(repository.countReliableInPeriod(eq(1), any(), any())).thenReturn(5L);
            when(repository.findReliableInPeriod(eq(1), any(), any())).thenReturn(List.of());

            assertThat(service.report(device, new Query(FRIDAY, SUNDAY, MADRID, 20)).events()).isEmpty();
        }
    }
}
