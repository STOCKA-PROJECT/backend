package com.stocka.backend.modules.devices.report;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.AreaReference;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xddf.usermodel.chart.XDDFChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory;
import org.apache.poi.xddf.usermodel.chart.XDDFNumericalDataSource;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFChart;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto.Bucket;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto.Day;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto.Hour;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto.Show;
import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto.Totals;
import com.stocka.backend.modules.devices.entity.DeviceUsageEvent;
import com.stocka.backend.modules.devices.service.DeviceUsageService;
import com.stocka.backend.modules.devices.service.DeviceUsageService.Report;

/**
 * Writes the Excel report of a player's usage from the template {@value UsageReportLayout#TEMPLATE}:
 * the template brings the formatting and the charts, this class only puts the figures in their
 * cells ({@link UsageReportLayout}) and points every chart at the rows that ended up with data.
 *
 * <p>The small tables are written on the template itself. The log sheet (one row per event, up to
 * {@code stocka.devices.usage.max-report-events}) is streamed after them so a long period does not
 * hold every row in memory; its cells take the styles of the sample row the template carries under
 * the header. The texts of the report are in Catalan, like the template.
 */
@Component
public class UsageReportWriter {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DAY_SHORT = DateTimeFormatter.ofPattern("dd/MM/yy");
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final int STREAM_WINDOW = 200;
    private static final double MS_PER_SECOND = 1000.0;
    private static final double SECONDS_PER_DAY = 86_400.0;

    private static final Map<DeviceUsageEvent.Type, String> TYPES = Map.of(
            DeviceUsageEvent.Type.BOOT, "Arrencada del reproductor",
            DeviceUsageEvent.Type.PRESS, "Pulsació",
            DeviceUsageEvent.Type.SHOW_START, "Inici del show",
            DeviceUsageEvent.Type.SHOW_END, "Final del show",
            DeviceUsageEvent.Type.CLOCK, "Hora sincronitzada");
    private static final Map<String, String> OUTCOMES = Map.of(
            DeviceUsageEvent.OUTCOME_STARTED, "Inicia el show",
            DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, "Show en marxa",
            DeviceUsageEvent.OUTCOME_IGNORED_SCHEDULE, "Fora d'horari",
            DeviceUsageEvent.OUTCOME_IGNORED_REHEARSAL, "Assaig des de l'editor",
            DeviceUsageEvent.OUTCOME_IGNORED_OTHER, "Ignorada (prova, segur o sense show)");
    private static final Map<String, String> REASONS = Map.of(
            "completed", "Complet",
            "stopped", "Aturat",
            "stop_sensor", "Sensor d'aturada",
            "panic", "Pànic",
            "error", "Error");
    private static final Map<String, String> ORIGINS = Map.of(
            "sensor", "Polsador",
            "api", "App, editor o pàgina",
            "loop", "Bucle");
    private static final Map<String, String> STATES = Map.of(
            "IDLE", "En repòs",
            "PLAYING", "Reproduint",
            "SAFE", "Segur",
            "TEST", "Prova");
    /** Order of the outcome and end tables of the template. */
    private static final List<String> OUTCOME_ORDER = List.of(
            DeviceUsageEvent.OUTCOME_STARTED, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, DeviceUsageEvent.OUTCOME_IGNORED_SCHEDULE,
            DeviceUsageEvent.OUTCOME_IGNORED_REHEARSAL, DeviceUsageEvent.OUTCOME_IGNORED_OTHER);
    private static final List<String> REASON_ORDER = List.of("completed", "stopped", "stop_sensor", "panic", "error");

    /**
     * Writes the report as an {@code .xlsx}.
     *
     * @param report statistics and events of the period
     * @param now    when the report is generated, in the zone of the report
     * @param out    where to write; not closed
     * @throws IOException when the template cannot be read or writing fails
     */
    public void write(Report report, LocalDateTime now, OutputStream out) throws IOException {
        try (InputStream template = new ClassPathResource(UsageReportLayout.TEMPLATE).getInputStream();
             XSSFWorkbook workbook = new XSSFWorkbook(template)) {
            DeviceUsageStatsDto stats = report.stats();
            summary(workbook.getSheet(UsageReportLayout.SHEET_SUMMARY), report, now);
            int dayRows = days(workbook.getSheet(UsageReportLayout.SHEET_DAYS), stats.days());
            hours(workbook.getSheet(UsageReportLayout.SHEET_HOURS), stats.hours());
            week(workbook.getSheet(UsageReportLayout.SHEET_WEEK), stats.heatmap());
            distributions(workbook.getSheet(UsageReportLayout.SHEET_DISTRIBUTIONS), stats);
            timeline(workbook.getSheet(UsageReportLayout.SHEET_TIMELINE), stats);
            refreshCharts(workbook, dayRows);

            XSSFSheet logSheet = workbook.getSheet(UsageReportLayout.SHEET_LOG);
            CellStyle[] logStyles = takeSampleStyles(logSheet, UsageReportLayout.LOG_COLUMNS);
            int lastLogRow = Math.max(UsageReportLayout.FIRST_DATA_ROW, report.events().size());
            logSheet.setAutoFilter(new CellRangeAddress(0, lastLogRow, 0, UsageReportLayout.LOG_COLUMNS - 1));
            workbook.setForceFormulaRecalculation(true);

            SXSSFWorkbook streaming = new SXSSFWorkbook(workbook, STREAM_WINDOW);
            try {
                log(streaming.getSheet(UsageReportLayout.SHEET_LOG), logStyles, report);
                streaming.write(out);
            } finally {
                streaming.dispose();
            }
        }
    }

    // ------------------------------------------------------------------ sheets

    private static void summary(XSSFSheet sheet, Report report, LocalDateTime now) {
        DeviceUsageStatsDto stats = report.stats();
        Totals totals = stats.totals();
        int col = UsageReportLayout.SUMMARY_VALUE_COL;
        set(sheet, UsageReportLayout.SUMMARY_DEVICE_ROW, col, report.device().getName());
        set(sheet, UsageReportLayout.SUMMARY_PERIOD_ROW, col, DAY.format(stats.from()) + " – " + DAY.format(stats.to()));
        set(sheet, UsageReportLayout.SUMMARY_ZONE_ROW, col, stats.zone());
        set(sheet, UsageReportLayout.SUMMARY_GAP_ROW, col, stats.visitGapSeconds());
        set(sheet, UsageReportLayout.SUMMARY_GENERATED_ROW, col, MOMENT.format(now));
        Object[] values = {
                totals.presses(),
                totals.started(),
                totals.duringShow(),
                totals.outOfSchedule(),
                totals.ignoredOther(),
                totals.shows(),
                totals.showsCompleted(),
                totals.showsInterrupted(),
                totals.visits(),
                totals.pressesPerVisit(),
                seconds(totals.medianHeldMs()),
                seconds(totals.averageHeldMs()),
                seconds(totals.medianWaitAfterShowMs()),
                totals.activeDays(),
                totals.unplacedPresses(),
        };
        for (int i = 0; i < values.length; i++) {
            set(sheet, UsageReportLayout.SUMMARY_TOTALS_ROW + i, col, values[i]);
        }
    }

    /** @return how many rows of days were written */
    private static int days(XSSFSheet sheet, List<Day> days) {
        CellStyle[] styles = styles(sheet, UsageReportLayout.FIRST_DATA_ROW, UsageReportLayout.DAYS_COLUMNS);
        int rowIndex = UsageReportLayout.FIRST_DATA_ROW;
        for (Day day : days) {
            Row row = row(sheet, rowIndex++);
            Object[] values = {DAY_SHORT.format(day.day()), day.presses(), day.started(), day.duringShow(), day.shows(), day.visits()};
            for (int col = 0; col < values.length; col++) {
                set(row, col, values[col], styles[col]);
            }
        }
        return days.size();
    }

    private static void hours(XSSFSheet sheet, List<Hour> hours) {
        for (Hour hour : hours) {
            int row = UsageReportLayout.FIRST_DATA_ROW + hour.hour();
            set(sheet, row, 1, hour.presses());
            set(sheet, row, 2, hour.started());
            set(sheet, row, 3, hour.duringShow());
        }
    }

    private static void week(XSSFSheet sheet, List<List<Integer>> heatmap) {
        for (int day = 0; day < DayOfWeek.values().length; day++) {
            int total = 0;
            for (int hour = 0; hour < 24; hour++) {
                int count = heatmap.get(day).get(hour);
                total += count;
                set(sheet, UsageReportLayout.FIRST_DATA_ROW + day, UsageReportLayout.WEEK_FIRST_HOUR_COL + hour, count);
            }
            set(sheet, UsageReportLayout.FIRST_DATA_ROW + day, UsageReportLayout.WEEK_TOTAL_COL, total);
        }
    }

    private static void distributions(XSSFSheet sheet, DeviceUsageStatsDto stats) {
        counts(sheet, UsageReportLayout.DIST_HELD_COL, stats.heldMs());
        counts(sheet, UsageReportLayout.DIST_WAIT_COL, stats.waitAfterShowMs());
        for (int i = 0; i < OUTCOME_ORDER.size(); i++) {
            set(sheet, UsageReportLayout.FIRST_DATA_ROW + i, UsageReportLayout.DIST_OUTCOME_COL + 1, stats.outcomes().getOrDefault(OUTCOME_ORDER.get(i), 0));
        }
        for (int i = 0; i < REASON_ORDER.size(); i++) {
            set(sheet, UsageReportLayout.FIRST_DATA_ROW + i, UsageReportLayout.DIST_END_COL + 1, stats.showEnds().getOrDefault(REASON_ORDER.get(i), 0));
        }
    }

    private static void counts(XSSFSheet sheet, int labelCol, List<Bucket> buckets) {
        for (int i = 0; i < buckets.size(); i++) {
            set(sheet, UsageReportLayout.FIRST_DATA_ROW + i, labelCol + 1, buckets.get(i).count());
        }
    }

    private static void timeline(XSSFSheet sheet, DeviceUsageStatsDto stats) {
        int parts = DeviceUsageStatsDto.TIMELINE_BUCKETS;
        for (int i = 0; i < parts; i++) {
            set(sheet, UsageReportLayout.FIRST_DATA_ROW + i, UsageReportLayout.TIMELINE_PERCENT_COL + 1, stats.timelinePercent().get(i));
        }
        // the chart reads the most pressed show in seconds; without a show of known length, the percent table
        Show top = stats.shows().stream().filter(show -> show.bucketMs() != null && show.pressesDuringShow() > 0).findFirst().orElse(null);
        set(sheet, UsageReportLayout.TIMELINE_SHOW_NAME_ROW, UsageReportLayout.TIMELINE_SHOW_NAME_COL,
                top == null ? "Tots els shows (en % de la durada)" : showName(top));
        for (int i = 0; i < parts; i++) {
            int row = UsageReportLayout.FIRST_DATA_ROW + i;
            String label;
            int count;
            if (top == null) {
                label = (i * 100 / parts) + "–" + ((i + 1) * 100 / parts) + " %";
                count = stats.timelinePercent().get(i);
            } else {
                long from = Math.round(i * (long) top.bucketMs() / MS_PER_SECOND);
                long to = Math.round(Math.min((i + 1L) * top.bucketMs(), top.durationMs()) / MS_PER_SECOND);
                label = from + "–" + to + " s";
                count = top.buckets().get(i);
            }
            set(sheet, row, UsageReportLayout.TIMELINE_SHOW_COL, label);
            set(sheet, row, UsageReportLayout.TIMELINE_SHOW_COL + 1, count);
        }
        CellStyle[] styles = styles(sheet, UsageReportLayout.TIMELINE_SHOWS_ROW, UsageReportLayout.TIMELINE_SHOWS_COLUMNS);
        int rowIndex = UsageReportLayout.TIMELINE_SHOWS_ROW;
        for (Show show : stats.shows()) {
            Row row = row(sheet, rowIndex++);
            Object[] values = {showName(show), seconds(show.durationMs()), show.starts(), show.completed(), show.pressesDuringShow()};
            for (int col = 0; col < values.length; col++) {
                set(row, col, values[col], styles[col]);
            }
        }
    }

    private static void log(Sheet sheet, CellStyle[] styles, Report report) {
        Map<String, String> showNames = new java.util.HashMap<>();
        report.stats().shows().forEach(show -> showNames.put(show.showHash() == null ? "" : show.showHash(), showName(show)));
        int rowIndex = UsageReportLayout.FIRST_DATA_ROW;
        for (DeviceUsageEvent event : report.events()) {
            LocalDateTime at = DeviceUsageService.local(event.getOccurredAt(), report.query().zone());
            Row row = sheet.createRow(rowIndex++);
            Object[] values = {
                    at.toLocalDate().atStartOfDay(),
                    at.toLocalTime().toNanoOfDay() / 1_000_000_000.0 / SECONDS_PER_DAY,
                    weekday(at.getDayOfWeek()),
                    TYPES.get(event.getType()),
                    event.getSensor(),
                    seconds(event.getHeldMs()),
                    label(OUTCOMES, event.getOutcome()),
                    label(STATES, event.getPlayerState()),
                    seconds(event.getShowTMs()),
                    event.getCycle(),
                    event.getShowHash() == null ? null : showNames.getOrDefault(event.getShowHash(), shortHash(event.getShowHash())),
                    label(ORIGINS, event.getOrigin()),
                    label(REASONS, event.getReason()),
                    seconds(event.getPlayedMs()),
                    event.isTimeCorrected() ? "Sí" : "No",
            };
            for (int col = 0; col < values.length; col++) {
                set(row, col, values[col], styles[col]);
            }
        }
    }

    // ------------------------------------------------------------------ charts

    /**
     * Re-plots every chart from the cells it points at, so the figures it shows on opening are the
     * ones just written; the series that read the day sheet are resized to the days of the period.
     */
    private static void refreshCharts(XSSFWorkbook workbook, int dayRows) {
        for (Sheet sheet : workbook) {
            XSSFDrawing drawing = ((XSSFSheet) sheet).getDrawingPatriarch();
            if (drawing == null) {
                continue;
            }
            for (XSSFChart chart : drawing.getCharts()) {
                for (XDDFChartData data : chart.getChartSeries()) {
                    for (int i = 0; i < data.getSeriesCount(); i++) {
                        XDDFChartData.Series series = data.getSeries(i);
                        Source categories = source(workbook, series.getCategoryData().getDataRangeReference(), dayRows);
                        Source values = source(workbook, series.getValuesData().getDataRangeReference(), dayRows);
                        if (categories == null || values == null) {
                            continue;
                        }
                        XDDFDataSource<String> category = XDDFDataSourcesFactory.fromStringCellRange(categories.sheet, categories.range);
                        XDDFNumericalDataSource<Double> value = XDDFDataSourcesFactory.fromNumericCellRange(values.sheet, values.range);
                        series.replaceData(category, value);
                    }
                    chart.plot(data);
                }
            }
        }
    }

    private record Source(XSSFSheet sheet, CellRangeAddress range) {
    }

    private static Source source(XSSFWorkbook workbook, String reference, int dayRows) {
        if (reference == null || reference.isBlank()) {
            return null;
        }
        AreaReference area;
        try {
            area = new AreaReference(reference, SpreadsheetVersion.EXCEL2007);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        CellReference first = area.getFirstCell();
        CellReference last = area.getLastCell();
        XSSFSheet sheet = first.getSheetName() == null ? null : workbook.getSheet(first.getSheetName());
        if (sheet == null) {
            return null;
        }
        int lastRow = last.getRow();
        if (UsageReportLayout.SHEET_DAYS.equals(sheet.getSheetName())) {
            lastRow = UsageReportLayout.FIRST_DATA_ROW + Math.max(1, dayRows) - 1;
        }
        return new Source(sheet, new CellRangeAddress(first.getRow(), lastRow, first.getCol(), last.getCol()));
    }

    // ------------------------------------------------------------------ cells

    /** The styles of the sample row of a streamed sheet, which is removed so rows can be appended. */
    private static CellStyle[] takeSampleStyles(XSSFSheet sheet, int columns) {
        CellStyle[] styles = styles(sheet, UsageReportLayout.FIRST_DATA_ROW, columns);
        Row sample = sheet.getRow(UsageReportLayout.FIRST_DATA_ROW);
        if (sample != null) {
            sheet.removeRow(sample);
        }
        return styles;
    }

    private static CellStyle[] styles(XSSFSheet sheet, int rowIndex, int columns) {
        CellStyle[] styles = new CellStyle[columns];
        Row row = sheet.getRow(rowIndex);
        for (int col = 0; col < columns; col++) {
            Cell cell = row == null ? null : row.getCell(col);
            styles[col] = cell == null ? null : cell.getCellStyle();
        }
        return styles;
    }

    private static Row row(XSSFSheet sheet, int rowIndex) {
        Row row = sheet.getRow(rowIndex);
        return row != null ? row : sheet.createRow(rowIndex);
    }

    /** Sets a cell of the template, keeping the style it has there. */
    private static void set(XSSFSheet sheet, int rowIndex, int col, Object value) {
        Row row = row(sheet, rowIndex);
        Cell existing = row.getCell(col);
        set(row, col, value, existing == null ? null : existing.getCellStyle());
    }

    private static void set(Row row, int col, Object value, CellStyle style) {
        Cell cell = row.getCell(col);
        if (cell == null) {
            cell = row.createCell(col);
        }
        if (style != null) {
            cell.setCellStyle(style);
        }
        switch (value) {
            case null -> cell.setBlank();
            case Number number -> cell.setCellValue(number.doubleValue());
            case LocalDateTime moment -> cell.setCellValue(moment);
            default -> cell.setCellValue(value.toString());
        }
    }

    private static Double seconds(Number ms) {
        return ms == null ? null : Math.round(ms.doubleValue() / 100.0) / 10.0;
    }

    private static String label(Map<String, String> labels, String key) {
        return key == null ? null : labels.getOrDefault(key, key);
    }

    private static String showName(Show show) {
        if (show.timelineName() != null) {
            return show.timelineName();
        }
        if (show.timelineId() != null) {
            return "Timeline " + show.timelineId();
        }
        return show.showHash() == null ? "Show desconegut" : shortHash(show.showHash());
    }

    private static String shortHash(String hash) {
        String plain = hash.startsWith("sha256:") ? hash.substring("sha256:".length()) : hash;
        return "Show " + plain.substring(0, Math.min(8, plain.length()));
    }

    private static String weekday(DayOfWeek day) {
        return switch (day) {
            case MONDAY -> "Dilluns";
            case TUESDAY -> "Dimarts";
            case WEDNESDAY -> "Dimecres";
            case THURSDAY -> "Dijous";
            case FRIDAY -> "Divendres";
            case SATURDAY -> "Dissabte";
            case SUNDAY -> "Diumenge";
        };
    }
}
