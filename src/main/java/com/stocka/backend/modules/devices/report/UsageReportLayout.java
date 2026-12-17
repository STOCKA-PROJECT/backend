package com.stocka.backend.modules.devices.report;

/**
 * Where everything sits in the Excel template of the usage report
 * ({@code resources/reports/device-usage.xlsx}): sheet names and the cells the writer fills.
 * {@link UsageReportWriter} and the generator of the template share it, so the template can be
 * restyled in Excel (fonts, colours, column widths, chart types and positions) as long as the
 * sheets keep their names and the tables their place.
 *
 * <p>Rows and columns are zero-based, as POI counts them.
 */
public final class UsageReportLayout {
    /** Classpath location of the template. */
    public static final String TEMPLATE = "reports/device-usage.xlsx";

    /** Sheet with the header, the totals and every chart. */
    public static final String SHEET_SUMMARY = "Resum";
    /** Sheet with one row per day. */
    public static final String SHEET_DAYS = "Per dia";
    /** Sheet with one row per hour of the day. */
    public static final String SHEET_HOURS = "Per hora";
    /** Sheet with the weekday by hour table. */
    public static final String SHEET_WEEK = "Setmana";
    /** Sheet with the histograms and the outcome tables. */
    public static final String SHEET_DISTRIBUTIONS = "Distribucions";
    /** Sheet with the presses by point of the timeline and the table of shows. */
    public static final String SHEET_TIMELINE = "Moment del show";
    /** Sheet with every event of the period. */
    public static final String SHEET_LOG = "Registre";

    /** Column of the values of the summary sheet (labels are in the column before). */
    public static final int SUMMARY_VALUE_COL = 1;
    /** Rows of the header of the summary: device, period, time zone, visit gap, generated at. */
    public static final int SUMMARY_DEVICE_ROW = 2;
    public static final int SUMMARY_PERIOD_ROW = 3;
    public static final int SUMMARY_ZONE_ROW = 4;
    public static final int SUMMARY_GAP_ROW = 5;
    public static final int SUMMARY_GENERATED_ROW = 6;
    /** First row of the totals, one per row in the order of {@link UsageReportWriter}. */
    public static final int SUMMARY_TOTALS_ROW = 8;
    /** How many totals the summary lists. */
    public static final int SUMMARY_TOTALS = 15;

    /** First data row of the tables that start under a one-row header. */
    public static final int FIRST_DATA_ROW = 1;

    /** Columns of the day sheet: day, presses, started, during the show, shows, visits. */
    public static final int DAYS_COLUMNS = 6;
    /** Columns of the hour sheet: hour, presses, started, during the show. */
    public static final int HOURS_COLUMNS = 4;

    /** Column of the first hour of the weekday table; the weekday names are in the column before. */
    public static final int WEEK_FIRST_HOUR_COL = 1;
    /** Column of the total of each weekday. */
    public static final int WEEK_TOTAL_COL = 25;

    /** Label columns of the tables of the distributions sheet; each value is in the next column. */
    public static final int DIST_HELD_COL = 0;
    public static final int DIST_WAIT_COL = 3;
    public static final int DIST_OUTCOME_COL = 6;
    public static final int DIST_END_COL = 9;

    /** Label column of the presses by part of the timeline, every show together (in percent). */
    public static final int TIMELINE_PERCENT_COL = 0;
    /** Label column of the presses by part of the most pressed show (in seconds); it feeds the chart. */
    public static final int TIMELINE_SHOW_COL = 3;
    /** Cell with the name of the most pressed show. */
    public static final int TIMELINE_SHOW_NAME_ROW = 0;
    public static final int TIMELINE_SHOW_NAME_COL = 7;
    /** First row of the table of shows: show, length, starts, completed, presses during it. */
    public static final int TIMELINE_SHOWS_ROW = 25;
    public static final int TIMELINE_SHOWS_COLUMNS = 5;

    /** Columns of the log sheet. */
    public static final int LOG_COLUMNS = 15;

    private UsageReportLayout() {
    }
}
