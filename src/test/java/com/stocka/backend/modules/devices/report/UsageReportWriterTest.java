package com.stocka.backend.modules.devices.report;

import static com.stocka.backend.modules.devices.service.UsageFixtures.MADRID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.xddf.usermodel.chart.XDDFChartData;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFChart;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.stocka.backend.modules.devices.config.DevicesProperties;
import com.stocka.backend.modules.devices.entity.Device;
import com.stocka.backend.modules.devices.entity.DeviceUsageEvent;
import com.stocka.backend.modules.devices.entity.DeviceUsageEvent.Type;
import com.stocka.backend.modules.devices.repository.DeviceUsageEventRepository;
import com.stocka.backend.modules.devices.service.DeviceUsageService;
import com.stocka.backend.modules.devices.service.DeviceUsageService.Query;
import com.stocka.backend.modules.devices.service.DeviceUsageService.Report;
import com.stocka.backend.modules.devices.service.UsageFixtures;
import com.stocka.backend.modules.organizations.entity.Organization;
import com.stocka.backend.modules.timelines.entity.Timeline;
import com.stocka.backend.modules.timelines.repository.TimelineRepository;

@DisplayName("UsageReportWriter")
class UsageReportWriterTest {
    private static final LocalDate FRIDAY = LocalDate.of(2026, 12, 18);
    private static final LocalDate SUNDAY = LocalDate.of(2026, 12, 20);
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-12-21T09:30:00");

    private final UsageReportWriter writer = new UsageReportWriter();
    private DeviceUsageEventRepository repository;
    private TimelineRepository timelineRepository;
    private DeviceUsageService service;
    private Device device;
    private Organization organization;
    private XSSFWorkbook workbook;

    @BeforeEach
    void setUp() {
        repository = mock(DeviceUsageEventRepository.class);
        timelineRepository = mock(TimelineRepository.class);
        service = new DeviceUsageService(repository, timelineRepository, new DevicesProperties());
        organization = mock(Organization.class);
        when(organization.getId()).thenReturn(3);
        device = mock(Device.class);
        when(device.getId()).thenReturn(1);
        when(device.getName()).thenReturn("Pessebre parròquia");
        when(device.getOrganization()).thenReturn(organization);
    }

    @AfterEach
    void close() throws IOException {
        if (workbook != null) {
            workbook.close();
        }
    }

    private XSSFWorkbook write(List<DeviceUsageEvent> events, LocalDate from, LocalDate to) throws IOException {
        when(repository.countReliableInPeriod(eq(1), any(), any())).thenReturn((long) events.size());
        when(repository.findReliableInPeriod(eq(1), any(), any())).thenReturn(events);
        Report report = service.report(device, new Query(from, to, MADRID, 20));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writer.write(report, NOW, out);
        workbook = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()));
        return workbook;
    }

    private static String text(XSSFSheet sheet, int row, int col) {
        return sheet.getRow(row).getCell(col).getStringCellValue();
    }

    private static double number(XSSFSheet sheet, int row, int col) {
        return sheet.getRow(row).getCell(col).getNumericCellValue();
    }

    private static List<String> ranges(XSSFWorkbook workbook) {
        List<String> out = new ArrayList<>();
        for (XSSFChart chart : workbook.getSheet(UsageReportLayout.SHEET_SUMMARY).getDrawingPatriarch().getCharts()) {
            for (XDDFChartData data : chart.getChartSeries()) {
                for (int i = 0; i < data.getSeriesCount(); i++) {
                    out.add(data.getSeries(i).getCategoryData().getDataRangeReference());
                    out.add(data.getSeries(i).getValuesData().getDataRangeReference());
                }
            }
        }
        return out;
    }

    @Nested
    @DisplayName("a weekend of usage")
    class Weekend {

        @BeforeEach
        void write() throws IOException {
            Timeline timeline = mock(Timeline.class);
            when(timeline.getId()).thenReturn(UsageFixtures.TIMELINE_ID);
            when(timeline.getName()).thenReturn("Pessebre 2026");
            when(timeline.getOrganization()).thenReturn(organization);
            when(timelineRepository.findAllById(any())).thenReturn(List.of(timeline));
            when(repository.countByDeviceRowIdAndTypeAndTimeReliableFalse(1, Type.PRESS)).thenReturn(3L);
            UsageReportWriterTest.this.write(UsageFixtures.weekend(), FRIDAY, SUNDAY);
        }

        @Test
        @DisplayName("the summary names the device, the period, the zone and when it was generated")
        void header() {
            XSSFSheet sheet = workbook.getSheet(UsageReportLayout.SHEET_SUMMARY);
            int col = UsageReportLayout.SUMMARY_VALUE_COL;

            assertThat(text(sheet, UsageReportLayout.SUMMARY_DEVICE_ROW, col)).isEqualTo("Pessebre parròquia");
            assertThat(text(sheet, UsageReportLayout.SUMMARY_PERIOD_ROW, col)).isEqualTo("18/12/2026 – 20/12/2026");
            assertThat(text(sheet, UsageReportLayout.SUMMARY_ZONE_ROW, col)).isEqualTo("Europe/Madrid");
            assertThat(number(sheet, UsageReportLayout.SUMMARY_GAP_ROW, col)).isEqualTo(20);
            assertThat(text(sheet, UsageReportLayout.SUMMARY_GENERATED_ROW, col)).isEqualTo("21/12/2026 09:30");
        }

        @Test
        @DisplayName("the totals follow the labels of the template, durations in seconds")
        void totals() {
            XSSFSheet sheet = workbook.getSheet(UsageReportLayout.SHEET_SUMMARY);
            double[] expected = {7, 3, 2, 1, 1, 2, 1, 1, 4, 1.75, 0.4, 1.3, 7.4, 2, 3};

            for (int i = 0; i < expected.length; i++) {
                assertThat(number(sheet, UsageReportLayout.SUMMARY_TOTALS_ROW + i, UsageReportLayout.SUMMARY_VALUE_COL))
                        .as(text(sheet, UsageReportLayout.SUMMARY_TOTALS_ROW + i, 0)).isEqualTo(expected[i]);
            }
            assertThat(expected).hasSize(UsageReportLayout.SUMMARY_TOTALS);
            assertThat(text(sheet, UsageReportLayout.SUMMARY_TOTALS_ROW, 0)).isEqualTo("Pulsacions");
        }

        @Test
        @DisplayName("the day sheet has one row per day with the style of the template")
        void days() {
            XSSFSheet sheet = workbook.getSheet(UsageReportLayout.SHEET_DAYS);

            assertThat(sheet.getLastRowNum()).isEqualTo(3);
            assertThat(text(sheet, 1, 0)).isEqualTo("18/12/26");
            assertThat(text(sheet, 2, 0)).isEqualTo("19/12/26");
            assertThat(number(sheet, 2, 1)).isEqualTo(6);
            assertThat(number(sheet, 2, 2)).isEqualTo(2);
            assertThat(number(sheet, 2, 3)).isEqualTo(2);
            assertThat(number(sheet, 2, 4)).isEqualTo(2);
            assertThat(number(sheet, 2, 5)).isEqualTo(3);
            assertThat(number(sheet, 3, 1)).isEqualTo(1);
            assertThat(sheet.getRow(3).getCell(1).getCellStyle().getIndex()).isEqualTo(sheet.getRow(1).getCell(1).getCellStyle().getIndex());
        }

        @Test
        @DisplayName("hours and weekdays land in their cells, with the total of each weekday")
        void hoursAndWeek() {
            XSSFSheet hours = workbook.getSheet(UsageReportLayout.SHEET_HOURS);
            assertThat(text(hours, 19, 0)).isEqualTo("18 h");
            assertThat(number(hours, 19, 1)).isEqualTo(6);
            assertThat(number(hours, 19, 2)).isEqualTo(2);
            assertThat(number(hours, 19, 3)).isEqualTo(2);
            assertThat(number(hours, 11, 1)).isEqualTo(1);

            XSSFSheet week = workbook.getSheet(UsageReportLayout.SHEET_WEEK);
            assertThat(text(week, 6, 0)).isEqualTo("Dissabte");
            assertThat(number(week, 6, UsageReportLayout.WEEK_FIRST_HOUR_COL + 18)).isEqualTo(6);
            assertThat(number(week, 6, UsageReportLayout.WEEK_TOTAL_COL)).isEqualTo(6);
            assertThat(number(week, 7, UsageReportLayout.WEEK_FIRST_HOUR_COL + 10)).isEqualTo(1);
            assertThat(number(week, 7, UsageReportLayout.WEEK_TOTAL_COL)).isEqualTo(1);
            assertThat(number(week, 1, UsageReportLayout.WEEK_TOTAL_COL)).isZero();
        }

        @Test
        @DisplayName("the distributions fill the four tables in the order of their labels")
        void distributions() {
            XSSFSheet sheet = workbook.getSheet(UsageReportLayout.SHEET_DISTRIBUTIONS);

            assertThat(List.of(1, 2, 3, 4, 5, 6)).extracting(row -> number(sheet, row, UsageReportLayout.DIST_HELD_COL + 1))
                    .containsExactly(1.0, 3.0, 1.0, 1.0, 0.0, 1.0);
            assertThat(number(sheet, 1, UsageReportLayout.DIST_WAIT_COL + 1)).isEqualTo(2);
            assertThat(text(sheet, 1, UsageReportLayout.DIST_OUTCOME_COL)).isEqualTo("Inicia el show");
            assertThat(List.of(1, 2, 3, 4, 5)).extracting(row -> number(sheet, row, UsageReportLayout.DIST_OUTCOME_COL + 1))
                    .containsExactly(3.0, 2.0, 1.0, 0.0, 1.0);
            assertThat(text(sheet, 2, UsageReportLayout.DIST_END_COL)).isEqualTo("Aturat");
            assertThat(List.of(1, 2, 3, 4, 5)).extracting(row -> number(sheet, row, UsageReportLayout.DIST_END_COL + 1))
                    .containsExactly(1.0, 1.0, 0.0, 0.0, 0.0);
        }

        @Test
        @DisplayName("the timeline sheet shows the most pressed show in seconds and lists the shows")
        void timeline() {
            XSSFSheet sheet = workbook.getSheet(UsageReportLayout.SHEET_TIMELINE);

            assertThat(text(sheet, UsageReportLayout.TIMELINE_SHOW_NAME_ROW, UsageReportLayout.TIMELINE_SHOW_NAME_COL)).isEqualTo("Pessebre 2026");
            assertThat(number(sheet, 7, UsageReportLayout.TIMELINE_PERCENT_COL + 1)).isEqualTo(1);
            assertThat(text(sheet, 7, UsageReportLayout.TIMELINE_SHOW_COL)).isEqualTo("30–35 s");
            assertThat(number(sheet, 7, UsageReportLayout.TIMELINE_SHOW_COL + 1)).isEqualTo(1);
            assertThat(text(sheet, 20, UsageReportLayout.TIMELINE_SHOW_COL)).isEqualTo("95–100 s");
            int row = UsageReportLayout.TIMELINE_SHOWS_ROW;
            assertThat(text(sheet, row, 0)).isEqualTo("Pessebre 2026");
            assertThat(number(sheet, row, 1)).isEqualTo(100.0);
            assertThat(number(sheet, row, 2)).isEqualTo(2);
            assertThat(number(sheet, row, 3)).isEqualTo(1);
            assertThat(number(sheet, row, 4)).isEqualTo(2);
        }

        @Test
        @DisplayName("the log has one formatted row per event under the header, with a filter over all of them")
        void log() {
            XSSFSheet sheet = workbook.getSheet(UsageReportLayout.SHEET_LOG);

            assertThat(sheet.getLastRowNum()).isEqualTo(11);
            assertThat(text(sheet, 0, 0)).isEqualTo("Data");
            XSSFCell day = sheet.getRow(1).getCell(0);
            assertThat(DateUtil.isCellDateFormatted(day)).isTrue();
            assertThat(day.getLocalDateTimeCellValue()).isEqualTo(LocalDateTime.parse("2026-12-19T00:00:00"));
            assertThat(number(sheet, 1, 1)).as("18:00:00 as a fraction of the day").isEqualTo(0.75);
            assertThat(text(sheet, 1, 2)).isEqualTo("Dissabte");
            assertThat(text(sheet, 1, 3)).isEqualTo("Pulsació");
            assertThat(text(sheet, 1, 4)).isEqualTo("Polsador");
            assertThat(number(sheet, 1, 5)).isEqualTo(0.3);
            assertThat(text(sheet, 1, 6)).isEqualTo("Inicia el show");
            assertThat(text(sheet, 1, 7)).isEqualTo("En repòs");
            assertThat(sheet.getRow(1).getCell(8).getCellType()).isEqualTo(CellType.BLANK);
            assertThat(text(sheet, 1, 10)).isEqualTo("Pessebre 2026");
            assertThat(text(sheet, 1, 14)).isEqualTo("No");

            assertThat(text(sheet, 2, 3)).isEqualTo("Inici del show");
            assertThat(text(sheet, 2, 11)).isEqualTo("Polsador");
            assertThat(number(sheet, 3, 8)).as("press at 30 s of the show").isEqualTo(30.0);
            assertThat(number(sheet, 3, 9)).isEqualTo(1);
            assertThat(text(sheet, 3, 7)).isEqualTo("Reproduint");
            assertThat(text(sheet, 5, 3)).isEqualTo("Final del show");
            assertThat(text(sheet, 5, 12)).isEqualTo("Complet");
            assertThat(number(sheet, 5, 13)).isEqualTo(100.0);
            assertThat(text(sheet, 11, 2)).isEqualTo("Diumenge");
            assertThat(sheet.getCTWorksheet().getAutoFilter().getRef()).isEqualTo("A1:O12");
        }

        @Test
        @DisplayName("the chart of days reads exactly the days of the period; the others keep their tables")
        void charts() {
            List<String> ranges = ranges(workbook);

            assertThat(ranges).hasSize(16);
            assertThat(ranges).contains("'Per dia'!$A$2:$A$4", "'Per dia'!$B$2:$B$4", "'Per dia'!$C$2:$C$4");
            assertThat(ranges).contains("'Per hora'!$A$2:$A$25", "'Per hora'!$B$2:$B$25", "Setmana!$Z$2:$Z$8",
                    "Distribucions!$B$2:$B$7", "Distribucions!$E$2:$E$7", "Distribucions!$H$2:$H$6",
                    "'Moment del show'!$D$2:$D$21", "'Moment del show'!$E$2:$E$21");
        }

        @Test
        @DisplayName("the charts carry the figures just written, so they show right on opening")
        void chartCaches() {
            XSSFChart perDay = workbook.getSheet(UsageReportLayout.SHEET_SUMMARY).getDrawingPatriarch().getCharts().get(0);
            XDDFChartData.Series presses = perDay.getChartSeries().get(0).getSeries(0);

            assertThat(presses.getCategoryData().getPointCount()).isEqualTo(3);
            assertThat(presses.getCategoryData().getPointAt(1)).isEqualTo("19/12/26");
            assertThat(presses.getValuesData().getPointAt(1)).isEqualTo(6.0);
        }
    }

    @Nested
    @DisplayName("edge cases")
    class Edges {

        @Test
        @DisplayName("a period without events is a valid workbook with zeros and an empty log")
        void empty() throws IOException {
            write(List.of(), FRIDAY, SUNDAY);

            XSSFSheet summary = workbook.getSheet(UsageReportLayout.SHEET_SUMMARY);
            assertThat(number(summary, UsageReportLayout.SUMMARY_TOTALS_ROW, UsageReportLayout.SUMMARY_VALUE_COL)).isZero();
            assertThat(summary.getRow(UsageReportLayout.SUMMARY_TOTALS_ROW + 10).getCell(UsageReportLayout.SUMMARY_VALUE_COL).getCellType())
                    .as("no median without presses").isEqualTo(CellType.BLANK);
            XSSFSheet log = workbook.getSheet(UsageReportLayout.SHEET_LOG);
            assertThat(log.getLastRowNum()).isZero();
            assertThat(text(workbook.getSheet(UsageReportLayout.SHEET_TIMELINE), UsageReportLayout.TIMELINE_SHOW_NAME_ROW,
                    UsageReportLayout.TIMELINE_SHOW_NAME_COL)).isEqualTo("Tots els shows (en % de la durada)");
            assertThat(text(workbook.getSheet(UsageReportLayout.SHEET_TIMELINE), 1, UsageReportLayout.TIMELINE_SHOW_COL)).isEqualTo("0–5 %");
            assertThat(ranges(workbook)).contains("'Per dia'!$A$2:$A$4");
        }

        @Test
        @DisplayName("a single day keeps a chart of one point")
        void singleDay() throws IOException {
            write(List.of(), SUNDAY, SUNDAY);

            assertThat(ranges(workbook)).as("a range of one cell is written as that cell").contains("'Per dia'!$A$2", "'Per dia'!$B$2");
            assertThat(workbook.getSheet(UsageReportLayout.SHEET_DAYS).getLastRowNum()).isEqualTo(1);
        }

        @Test
        @DisplayName("a long period grows the day sheet and its chart past the rows of the template")
        void longPeriod() throws IOException {
            write(List.of(), SUNDAY.minusDays(89), SUNDAY);

            assertThat(workbook.getSheet(UsageReportLayout.SHEET_DAYS).getLastRowNum()).isEqualTo(90);
            assertThat(ranges(workbook)).contains("'Per dia'!$A$2:$A$91");
        }

        @Test
        @DisplayName("a show without timeline is named by its hash, and unknown labels are written as they come")
        void unnamedShowAndUnknownLabels() throws IOException {
            DeviceUsageEvent press = UsageFixtures.press(1, "2026-12-19T12:00:00", 100, "ignored_maintenance", 5_000)
                    .setTimelineId(null).setPlayerState("UPDATING");
            DeviceUsageEvent end = UsageFixtures.event(2, Type.SHOW_END, "2026-12-19T12:01:00").setTimelineId(null).setReason("power_cut");

            write(List.of(press, end), FRIDAY, SUNDAY);

            XSSFSheet log = workbook.getSheet(UsageReportLayout.SHEET_LOG);
            assertThat(text(log, 1, 6)).isEqualTo("ignored_maintenance");
            assertThat(text(log, 1, 7)).isEqualTo("UPDATING");
            assertThat(text(log, 1, 10)).isEqualTo("Show 6e46887d");
            assertThat(text(log, 2, 12)).isEqualTo("power_cut");
        }

        @Test
        @DisplayName("a show known only by its timeline id is named after it, and a corrected time is flagged")
        void timelineIdOnly() throws IOException {
            DeviceUsageEvent press = UsageFixtures.press(1, "2026-12-19T12:00:00", 100, DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, 5_000)
                    .setTimeCorrected(true);

            write(List.of(press), FRIDAY, SUNDAY);

            XSSFSheet log = workbook.getSheet(UsageReportLayout.SHEET_LOG);
            assertThat(text(log, 1, 10)).isEqualTo("Timeline 7");
            assertThat(text(log, 1, 14)).isEqualTo("Sí");
        }

        @Test
        @DisplayName("more events than the streaming window are all written")
        void manyEvents() throws IOException {
            List<DeviceUsageEvent> events = new ArrayList<>();
            for (int i = 0; i < 650; i++) {
                events.add(UsageFixtures.press(i + 1, "2026-12-19T12:00:00", 100, DeviceUsageEvent.OUTCOME_IGNORED_OTHER, null)
                        .setOccurredAt(UsageFixtures.utc("2026-12-19T12:00:00").plusSeconds(i)));
            }

            write(events, FRIDAY, SUNDAY);

            XSSFSheet log = workbook.getSheet(UsageReportLayout.SHEET_LOG);
            assertThat(log.getLastRowNum()).isEqualTo(650);
            assertThat(text(log, 650, 3)).isEqualTo("Pulsació");
            assertThat(log.getCTWorksheet().getAutoFilter().getRef()).isEqualTo("A1:O651");
        }
    }
}
