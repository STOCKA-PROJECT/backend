package com.stocka.backend.modules.devices.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Usage statistics of a player over a period ({@code GET /organizations/{orgSlug}/devices/{id}/usage}):
 * what the public did with the push button and how the shows went. Days and hours are counted in
 * {@link #zone}. Only the events whose time is known are counted; {@code totals.unplacedPresses}
 * says how many presses of the device are still waiting for one.
 *
 * @param from            first day, inclusive
 * @param to              last day, inclusive
 * @param zone            time zone of the days and hours
 * @param visitGapSeconds seconds without a press that end a visit
 * @param totals          the figures of the whole period
 * @param days            one entry per day of the period, in order (also the days without activity)
 * @param hours           24 entries, one per hour of the day
 * @param heatmap         presses by weekday (7 rows, Monday first) and hour (24 columns)
 * @param heldMs          how long the button was held, as a histogram
 * @param waitAfterShowMs how long after a show ended somebody pressed again, as a histogram
 * @param outcomes        presses by outcome ({@code started}, {@code ignored_playing}, ...)
 * @param showEnds        shows by the reason they ended ({@code completed}, {@code stopped}, ...)
 * @param timelinePercent presses made while the show was running, by the point of the timeline in
 *                        {@value #TIMELINE_BUCKETS} equal parts (every show of the period together)
 * @param shows           the same per show, with its real length, most pressed first
 */
public record DeviceUsageStatsDto(
        LocalDate from,
        LocalDate to,
        String zone,
        int visitGapSeconds,
        Totals totals,
        List<Day> days,
        List<Hour> hours,
        List<List<Integer>> heatmap,
        List<Bucket> heldMs,
        List<Bucket> waitAfterShowMs,
        Map<String, Integer> outcomes,
        Map<String, Integer> showEnds,
        List<Integer> timelinePercent,
        List<Show> shows) {

    /** Parts a timeline is divided into to say where people press. */
    public static final int TIMELINE_BUCKETS = 20;

    /**
     * Figures of the whole period.
     *
     * @param presses               presses of the push button
     * @param started               presses that started the show
     * @param duringShow            presses made while the show was running
     * @param outOfSchedule         presses ignored because they fell outside the show's schedule
     * @param ignoredOther          presses ignored for another reason (rehearsal, test mode, safe state)
     * @param shows                 shows started, by the button or otherwise
     * @param showsCompleted        shows that played to the end
     * @param showsInterrupted      shows that were stopped before the end
     * @param visits                estimated visits: runs of presses with less than the gap between
     *                              them, a press during a show belonging to the visit that started it
     * @param pressesPerVisit       presses per visit, 0 without visits
     * @param medianHeldMs          median time the button was held, or {@code null}
     * @param averageHeldMs         average time the button was held, or {@code null}
     * @param medianWaitAfterShowMs median time between the end of a show and the next press, or {@code null}
     * @param activeDays            days with at least one press
     * @param unplacedPresses       presses of the device, in any period, whose time is not known yet
     * @param firstAt               first event of the period in {@code zone}, or {@code null}
     * @param lastAt                last event of the period in {@code zone}, or {@code null}
     */
    public record Totals(
            int presses,
            int started,
            int duringShow,
            int outOfSchedule,
            int ignoredOther,
            int shows,
            int showsCompleted,
            int showsInterrupted,
            int visits,
            double pressesPerVisit,
            Integer medianHeldMs,
            Integer averageHeldMs,
            Long medianWaitAfterShowMs,
            int activeDays,
            long unplacedPresses,
            LocalDateTime firstAt,
            LocalDateTime lastAt) {
    }

    /**
     * One day of the period.
     *
     * @param day        the day
     * @param presses    presses
     * @param started    presses that started the show
     * @param duringShow presses made while the show was running
     * @param shows      shows started
     * @param visits     visits that began that day
     */
    public record Day(LocalDate day, int presses, int started, int duringShow, int shows, int visits) {
    }

    /**
     * One hour of the day, over the whole period.
     *
     * @param hour       hour, 0 to 23
     * @param presses    presses
     * @param started    presses that started the show
     * @param duringShow presses made while the show was running
     */
    public record Hour(int hour, int presses, int started, int duringShow) {
    }

    /**
     * One bar of a histogram of durations.
     *
     * @param fromMs lower bound, inclusive
     * @param toMs   upper bound, exclusive, or {@code null} for the last, open bar
     * @param count  how many fall in it
     */
    public record Bucket(long fromMs, Long toMs, int count) {
    }

    /**
     * One show played in the period.
     *
     * @param showHash          hash of the show package
     * @param timelineId        timeline it was exported from, or {@code null}
     * @param timelineName      name of that timeline when it still exists in the organization, or {@code null}
     * @param durationMs        length of one cycle, or {@code null} when unknown
     * @param starts            times it started
     * @param completed         times it played to the end
     * @param pressesDuringShow presses made while it was running
     * @param bucketMs          length of each part of {@code buckets}, or {@code null} without a length
     * @param buckets           presses made while it was running, by the point of the timeline in
     *                          {@value DeviceUsageStatsDto#TIMELINE_BUCKETS} equal parts
     */
    public record Show(
            String showHash,
            Integer timelineId,
            String timelineName,
            Integer durationMs,
            int starts,
            int completed,
            int pressesDuringShow,
            Integer bucketMs,
            List<Integer> buckets) {
    }
}
