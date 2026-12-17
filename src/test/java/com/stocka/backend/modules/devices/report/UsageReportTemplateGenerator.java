package com.stocka.backend.modules.devices.report;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xddf.usermodel.PresetLineDash;
import org.apache.poi.xddf.usermodel.XDDFColor;
import org.apache.poi.xddf.usermodel.XDDFLineProperties;
import org.apache.poi.xddf.usermodel.XDDFNoFillProperties;
import org.apache.poi.xddf.usermodel.XDDFShapeProperties;
import org.apache.poi.xddf.usermodel.XDDFSolidFillProperties;
import org.apache.poi.xddf.usermodel.chart.AxisCrossBetween;
import org.apache.poi.xddf.usermodel.chart.AxisCrosses;
import org.apache.poi.xddf.usermodel.chart.AxisPosition;
import org.apache.poi.xddf.usermodel.chart.BarDirection;
import org.apache.poi.xddf.usermodel.chart.ChartTypes;
import org.apache.poi.xddf.usermodel.chart.LegendPosition;
import org.apache.poi.xddf.usermodel.chart.MarkerStyle;
import org.apache.poi.xddf.usermodel.chart.XDDFBarChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFCategoryAxis;
import org.apache.poi.xddf.usermodel.chart.XDDFChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory;
import org.apache.poi.xddf.usermodel.chart.XDDFLineChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFValueAxis;
import org.apache.poi.xssf.usermodel.DefaultIndexedColorMap;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFChart;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFConditionalFormattingRule;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import com.stocka.backend.modules.devices.dto.DeviceUsageStatsDto;

/**
 * Builds the Excel template of the usage report ({@value UsageReportLayout#TEMPLATE}): the sheets,
 * their formatting and the charts, without figures. The template is a resource kept in the
 * repository; run this to rebuild it after changing {@link UsageReportLayout}:
 *
 * <pre>{@code ./mvnw test -Dtest=UsageReportTemplateTest -Dusage.template.write=true}</pre>
 *
 * <p>The template may also be opened and restyled in Excel: {@link UsageReportWriter} only needs the
 * sheets to keep their names and the tables their place.
 */
final class UsageReportTemplateGenerator {
    static final Path TARGET = Path.of("src/main/resources", UsageReportLayout.TEMPLATE);

    private static final String BRAND = "0B5A66";
    private static final String BRAND_SOFT = "DDEEF0";
    private static final String AMBER = "F0A63A";
    private static final String INK = "16212B";
    private static final String INK_SOFT = "5F6C78";
    private static final String LINE = "C5CCD2";
    private static final String ZEBRA = "F4F6F7";
    private static final String WHITE = "FFFFFF";
    private static final String FONT = "Calibri";

    private static final String[] WEEKDAYS = {"Dilluns", "Dimarts", "Dimecres", "Dijous", "Divendres", "Dissabte", "Diumenge"};
    private static final String[] TOTALS = {
            "Pulsacions",
            "Pulsacions que inicien el show",
            "Pulsacions amb el show en marxa",
            "Pulsacions fora d'horari",
            "Altres pulsacions ignorades",
            "Shows iniciats",
            "Shows complets",
            "Shows interromputs",
            "Visites (estimació)",
            "Pulsacions per visita",
            "Durada mediana de la pulsació (s)",
            "Durada mitjana de la pulsació (s)",
            "Espera mediana després d'un show (s)",
            "Dies amb activitat",
            "Pulsacions sense hora fiable (no comptades)",
    };
    private static final String[] HELD = {"< 0,2 s", "0,2–0,5 s", "0,5–1 s", "1–2 s", "2–5 s", "> 5 s"};
    private static final String[] WAIT = {"< 10 s", "10–30 s", "30–60 s", "1–5 min", "5–15 min", "> 15 min"};
    private static final String[] OUTCOMES = {"Inicia el show", "Show en marxa", "Fora d'horari", "Assaig des de l'editor", "Altres"};
    private static final String[] ENDS = {"Complet", "Aturat", "Sensor d'aturada", "Pànic", "Error"};
    private static final String[] LOG = {
            "Data", "Hora", "Dia", "Esdeveniment", "Sensor", "Durada de la pulsació (s)", "Resultat", "Estat del reproductor",
            "Moment del show (s)", "Cicle", "Show", "Origen", "Final del show", "Temps reproduït (s)", "Hora corregida",
    };
    private static final int[] LOG_WIDTHS = {12, 10, 12, 24, 22, 14, 30, 16, 14, 8, 28, 20, 18, 14, 10};

    private final XSSFWorkbook workbook = new XSSFWorkbook();
    private final XSSFCellStyle title = style(18, true, BRAND, null, null, false);
    private final XSSFCellStyle subtitle = style(11, false, INK_SOFT, null, null, false);
    private final XSSFCellStyle label = style(11, false, INK, null, null, true);
    private final XSSFCellStyle value = style(11, true, INK, null, null, true);
    private final XSSFCellStyle number = style(11, true, INK, null, "#,##0.##", true);
    private final XSSFCellStyle header = style(11, true, WHITE, BRAND, null, true);
    private final XSSFCellStyle text = style(11, false, INK, null, null, true);
    private final XSSFCellStyle count = style(11, false, INK, null, "#,##0", true);
    private final XSSFCellStyle decimal = style(11, false, INK, null, "0.0", true);
    private final XSSFCellStyle date = style(11, false, INK, null, "dd/mm/yyyy", true);
    private final XSSFCellStyle time = style(11, false, INK, null, "hh:mm:ss", true);
    private final XSSFCellStyle note = style(10, false, INK_SOFT, null, null, false);

    private UsageReportTemplateGenerator() {
        header.setAlignment(HorizontalAlignment.CENTER);
        header.setVerticalAlignment(VerticalAlignment.CENTER);
        header.setWrapText(true);
        note.setWrapText(true);
        note.setVerticalAlignment(VerticalAlignment.TOP);
    }

    /**
     * Writes the template to {@link #TARGET}.
     *
     * @throws IOException when the file cannot be written
     */
    static void writeTemplate() throws IOException {
        Files.createDirectories(TARGET.getParent());
        try (OutputStream out = Files.newOutputStream(TARGET)) {
            build(out);
        }
    }

    /**
     * Writes the template to a stream.
     *
     * @param out where to write
     * @throws IOException when writing fails
     */
    static void build(OutputStream out) throws IOException {
        UsageReportTemplateGenerator generator = new UsageReportTemplateGenerator();
        try (XSSFWorkbook workbook = generator.workbook) {
            XSSFSheet summary = generator.summary();
            XSSFSheet days = generator.days();
            XSSFSheet hours = generator.hours();
            XSSFSheet week = generator.week();
            XSSFSheet distributions = generator.distributions();
            XSSFSheet timeline = generator.timeline();
            generator.log();
            generator.charts(summary, days, hours, week, distributions, timeline);
            workbook.setActiveSheet(0);
            workbook.write(out);
        }
    }

    // ------------------------------------------------------------------ sheets

    private XSSFSheet summary() {
        XSSFSheet sheet = workbook.createSheet(UsageReportLayout.SHEET_SUMMARY);
        sheet.setDisplayGridlines(false);
        sheet.setColumnWidth(0, 44 * 256);
        sheet.setColumnWidth(1, 26 * 256);
        sheet.setColumnWidth(2, 3 * 256);
        cell(sheet, 0, 0, "Ús del polsador", title);
        sheet.getRow(0).setHeightInPoints(30);
        cell(sheet, 1, 0, "Què fa el públic amb el polsador del pessebre i com van els shows.", subtitle);
        String[] head = {"Dispositiu", "Període", "Zona horària", "Pausa que separa dues visites (s)", "Informe generat"};
        for (int i = 0; i < head.length; i++) {
            cell(sheet, UsageReportLayout.SUMMARY_DEVICE_ROW + i, 0, head[i], label);
            cell(sheet, UsageReportLayout.SUMMARY_DEVICE_ROW + i, UsageReportLayout.SUMMARY_VALUE_COL, null, value);
        }
        for (int i = 0; i < TOTALS.length; i++) {
            cell(sheet, UsageReportLayout.SUMMARY_TOTALS_ROW + i, 0, TOTALS[i], label);
            cell(sheet, UsageReportLayout.SUMMARY_TOTALS_ROW + i, UsageReportLayout.SUMMARY_VALUE_COL, null, number);
        }
        int noteRow = UsageReportLayout.SUMMARY_TOTALS_ROW + TOTALS.length + 1;
        cell(sheet, noteRow, 0, "Un polsador no distingeix persones: una «visita» és un grup de pulsacions seguides, amb menys pausa "
                + "entre elles que la indicada; les que es fan durant un show iniciat pel polsador compten dins la visita que el va "
                + "engegar. Les pulsacions fetes abans que el reproductor sabés l'hora no es poden situar en cap dia.", note);
        sheet.addMergedRegion(new CellRangeAddress(noteRow, noteRow + 4, 0, 1));
        return sheet;
    }

    private XSSFSheet days() {
        XSSFSheet sheet = table(UsageReportLayout.SHEET_DAYS, 0,
                new String[] {"Dia", "Pulsacions", "Inicien el show", "Amb el show en marxa", "Shows", "Visites"}, new int[] {12, 13, 16, 20, 10, 10});
        sample(sheet, UsageReportLayout.FIRST_DATA_ROW, text, count, count, count, count, count);
        return sheet;
    }

    private XSSFSheet hours() {
        XSSFSheet sheet = table(UsageReportLayout.SHEET_HOURS, 0,
                new String[] {"Hora", "Pulsacions", "Inicien el show", "Amb el show en marxa"}, new int[] {10, 13, 16, 20});
        for (int hour = 0; hour < 24; hour++) {
            int row = UsageReportLayout.FIRST_DATA_ROW + hour;
            cell(sheet, row, 0, String.format("%02d h", hour), text);
            for (int col = 1; col < UsageReportLayout.HOURS_COLUMNS; col++) {
                cell(sheet, row, col, 0, count);
            }
        }
        return sheet;
    }

    private XSSFSheet week() {
        XSSFSheet sheet = workbook.createSheet(UsageReportLayout.SHEET_WEEK);
        sheet.setColumnWidth(0, 14 * 256);
        cell(sheet, 0, 0, "Dia / hora", header);
        for (int hour = 0; hour < 24; hour++) {
            sheet.setColumnWidth(UsageReportLayout.WEEK_FIRST_HOUR_COL + hour, 6 * 256);
            cell(sheet, 0, UsageReportLayout.WEEK_FIRST_HOUR_COL + hour, String.format("%02d h", hour), header);
        }
        sheet.setColumnWidth(UsageReportLayout.WEEK_TOTAL_COL, 10 * 256);
        cell(sheet, 0, UsageReportLayout.WEEK_TOTAL_COL, "Total", header);
        for (int day = 0; day < WEEKDAYS.length; day++) {
            int row = UsageReportLayout.FIRST_DATA_ROW + day;
            cell(sheet, row, 0, WEEKDAYS[day], text);
            for (int hour = 0; hour < 24; hour++) {
                cell(sheet, row, UsageReportLayout.WEEK_FIRST_HOUR_COL + hour, 0, count);
            }
            cell(sheet, row, UsageReportLayout.WEEK_TOTAL_COL, 0, number);
        }
        // the hours with more presses get a darker cell
        XSSFConditionalFormattingRule scale = sheet.getSheetConditionalFormatting().createConditionalFormattingColorScaleRule();
        scale.getColorScaleFormatting().setNumControlPoints(2);
        scale.getColorScaleFormatting().getThresholds()[0].setRangeType(org.apache.poi.ss.usermodel.ConditionalFormattingThreshold.RangeType.MIN);
        scale.getColorScaleFormatting().getThresholds()[1].setRangeType(org.apache.poi.ss.usermodel.ConditionalFormattingThreshold.RangeType.MAX);
        scale.getColorScaleFormatting().setColors(new XSSFColor[] {color(WHITE), color(AMBER)});
        sheet.getSheetConditionalFormatting().addConditionalFormatting(new CellRangeAddress[] {new CellRangeAddress(
                UsageReportLayout.FIRST_DATA_ROW, UsageReportLayout.FIRST_DATA_ROW + WEEKDAYS.length - 1,
                UsageReportLayout.WEEK_FIRST_HOUR_COL, UsageReportLayout.WEEK_FIRST_HOUR_COL + 23)}, scale);
        sheet.createFreezePane(1, 1);
        return sheet;
    }

    private XSSFSheet distributions() {
        XSSFSheet sheet = workbook.createSheet(UsageReportLayout.SHEET_DISTRIBUTIONS);
        pairs(sheet, UsageReportLayout.DIST_HELD_COL, "Durada de la pulsació", HELD, 24);
        pairs(sheet, UsageReportLayout.DIST_WAIT_COL, "Espera després d'un show", WAIT, 24);
        pairs(sheet, UsageReportLayout.DIST_OUTCOME_COL, "Resultat de la pulsació", OUTCOMES, 24);
        pairs(sheet, UsageReportLayout.DIST_END_COL, "Final del show", ENDS, 20);
        return sheet;
    }

    private XSSFSheet timeline() {
        XSSFSheet sheet = workbook.createSheet(UsageReportLayout.SHEET_TIMELINE);
        int parts = DeviceUsageStatsDto.TIMELINE_BUCKETS;
        String[] percent = new String[parts];
        String[] blank = new String[parts];
        for (int i = 0; i < parts; i++) {
            percent[i] = (i * 100 / parts) + "–" + ((i + 1) * 100 / parts) + " %";
            blank[i] = "";
        }
        pairs(sheet, UsageReportLayout.TIMELINE_PERCENT_COL, "Tram del show (tots els shows)", percent, 30);
        pairs(sheet, UsageReportLayout.TIMELINE_SHOW_COL, "Tram del show més premut", blank, 26);
        sheet.setColumnWidth(UsageReportLayout.TIMELINE_SHOW_NAME_COL - 1, 10 * 256);
        sheet.setColumnWidth(UsageReportLayout.TIMELINE_SHOW_NAME_COL, 40 * 256);
        cell(sheet, UsageReportLayout.TIMELINE_SHOW_NAME_ROW, UsageReportLayout.TIMELINE_SHOW_NAME_COL - 1, "Show", header);
        cell(sheet, UsageReportLayout.TIMELINE_SHOW_NAME_ROW, UsageReportLayout.TIMELINE_SHOW_NAME_COL, null, value);
        String[] shows = {"Show", "Durada (s)", "Inicis", "Complets", "Pulsacions amb el show en marxa"};
        for (int col = 0; col < shows.length; col++) {
            cell(sheet, UsageReportLayout.TIMELINE_SHOWS_ROW - 1, col, shows[col], header);
        }
        sheet.getRow(UsageReportLayout.TIMELINE_SHOWS_ROW - 1).setHeightInPoints(32);
        sample(sheet, UsageReportLayout.TIMELINE_SHOWS_ROW, text, decimal, count, count, count);
        return sheet;
    }

    private void log() {
        XSSFSheet sheet = table(UsageReportLayout.SHEET_LOG, 0, LOG, LOG_WIDTHS);
        sheet.getRow(0).setHeightInPoints(32);
        sample(sheet, UsageReportLayout.FIRST_DATA_ROW, date, time, text, text, text, decimal, text, text, decimal, count, text, text, text, decimal, text);
        sheet.setAutoFilter(new CellRangeAddress(0, UsageReportLayout.FIRST_DATA_ROW, 0, LOG.length - 1));
    }

    // ------------------------------------------------------------------ charts

    private void charts(XSSFSheet summary, XSSFSheet days, XSSFSheet hours, XSSFSheet week, XSSFSheet distributions, XSSFSheet timeline) {
        XSSFDrawing drawing = summary.createDrawingPatriarch();
        int first = UsageReportLayout.FIRST_DATA_ROW;

        XSSFChart perDay = chart(drawing, 3, 0, 15, 17, "Pulsacions per dia");
        XDDFCategoryAxis dayAxis = perDay.createCategoryAxis(AxisPosition.BOTTOM);
        XDDFValueAxis dayValues = valueAxis(perDay);
        XDDFLineChartData lines = (XDDFLineChartData) perDay.createData(ChartTypes.LINE, dayAxis, dayValues);
        lines.setVaryColors(false);
        line(lines, days, first, first + 29, 1, "Pulsacions", BRAND);
        line(lines, days, first, first + 29, 2, "Inicien el show", AMBER);
        perDay.plot(lines);
        perDay.getOrAddLegend().setPosition(LegendPosition.BOTTOM);

        bar(chart(drawing, 3, 18, 15, 34, "Pulsacions per hora del dia"), hours, first, first + 23, 0, 1, BRAND);
        bar(chart(drawing, 16, 0, 28, 17, "Pulsacions per dia de la setmana"), week, first, first + 6, 0, UsageReportLayout.WEEK_TOTAL_COL, BRAND);
        bar(chart(drawing, 16, 18, 28, 34, "Quanta estona es prem el polsador"), distributions, first, first + HELD.length - 1,
                UsageReportLayout.DIST_HELD_COL, UsageReportLayout.DIST_HELD_COL + 1, BRAND);
        bar(chart(drawing, 3, 35, 15, 51, "En quin moment del show es torna a prémer"), timeline, first, first + DeviceUsageStatsDto.TIMELINE_BUCKETS - 1,
                UsageReportLayout.TIMELINE_SHOW_COL, UsageReportLayout.TIMELINE_SHOW_COL + 1, AMBER);
        bar(chart(drawing, 16, 35, 28, 51, "Quant es triga a tornar a prémer després d'un show"), distributions, first, first + WAIT.length - 1,
                UsageReportLayout.DIST_WAIT_COL, UsageReportLayout.DIST_WAIT_COL + 1, BRAND);

        XSSFChart outcome = chart(drawing, 3, 52, 15, 68, "Què passa quan es prem");
        XDDFChartData pie = outcome.createData(ChartTypes.PIE, null, null);
        pie.setVaryColors(true);
        pie.addSeries(
                XDDFDataSourcesFactory.fromStringCellRange(distributions, range(first, first + OUTCOMES.length - 1, UsageReportLayout.DIST_OUTCOME_COL)),
                XDDFDataSourcesFactory.fromNumericCellRange(distributions, range(first, first + OUTCOMES.length - 1, UsageReportLayout.DIST_OUTCOME_COL + 1)))
                .setTitle("Pulsacions", null);
        outcome.plot(pie);
        outcome.getOrAddLegend().setPosition(LegendPosition.RIGHT);
    }

    private static XSSFChart chart(XSSFDrawing drawing, int col1, int row1, int col2, int row2, String title) {
        XSSFChart chart = drawing.createChart(drawing.createAnchor(0, 0, 0, 0, col1, row1, col2, row2));
        chart.setTitleText(title);
        chart.setTitleOverlay(false);
        return chart;
    }

    private static XDDFValueAxis valueAxis(XSSFChart chart) {
        XDDFValueAxis axis = chart.createValueAxis(AxisPosition.LEFT);
        axis.setCrosses(AxisCrosses.AUTO_ZERO);
        axis.setCrossBetween(AxisCrossBetween.BETWEEN);
        axis.setMinimum(0);
        XDDFShapeProperties grid = axis.getOrAddMajorGridProperties();
        XDDFLineProperties gridLine = new XDDFLineProperties(new XDDFSolidFillProperties(XDDFColor.from(rgb(LINE))));
        gridLine.setPresetDash(new org.apache.poi.xddf.usermodel.XDDFPresetLineDash(PresetLineDash.SOLID));
        gridLine.setWidth(0.5);
        grid.setLineProperties(gridLine);
        return axis;
    }

    private static void bar(XSSFChart chart, XSSFSheet data, int firstRow, int lastRow, int labelCol, int valueCol, String hex) {
        XDDFCategoryAxis categories = chart.createCategoryAxis(AxisPosition.BOTTOM);
        XDDFBarChartData bars = (XDDFBarChartData) chart.createData(ChartTypes.BAR, categories, valueAxis(chart));
        bars.setBarDirection(BarDirection.COL);
        bars.setVaryColors(false);
        bars.setGapWidth(60);
        XDDFChartData.Series series = bars.addSeries(
                XDDFDataSourcesFactory.fromStringCellRange(data, range(firstRow, lastRow, labelCol)),
                XDDFDataSourcesFactory.fromNumericCellRange(data, range(firstRow, lastRow, valueCol)));
        series.setTitle("Pulsacions", null);
        XDDFShapeProperties shape = new XDDFShapeProperties();
        shape.setFillProperties(new XDDFSolidFillProperties(XDDFColor.from(rgb(hex))));
        series.setShapeProperties(shape);
        chart.plot(bars);
    }

    private static void line(XDDFLineChartData lines, XSSFSheet data, int firstRow, int lastRow, int valueCol, String title, String hex) {
        XDDFLineChartData.Series series = (XDDFLineChartData.Series) lines.addSeries(
                XDDFDataSourcesFactory.fromStringCellRange(data, range(firstRow, lastRow, 0)),
                XDDFDataSourcesFactory.fromNumericCellRange(data, range(firstRow, lastRow, valueCol)));
        series.setTitle(title, null);
        series.setSmooth(false);
        series.setMarkerStyle(MarkerStyle.CIRCLE);
        XDDFLineProperties stroke = new XDDFLineProperties(new XDDFSolidFillProperties(XDDFColor.from(rgb(hex))));
        stroke.setWidth(2.25);
        XDDFShapeProperties shape = new XDDFShapeProperties();
        shape.setLineProperties(stroke);
        shape.setFillProperties(new XDDFNoFillProperties());
        series.setShapeProperties(shape);
    }

    private static CellRangeAddress range(int firstRow, int lastRow, int col) {
        return new CellRangeAddress(firstRow, lastRow, col, col);
    }

    // ------------------------------------------------------------------ cells and styles

    /** A sheet with a header row, frozen, and its column widths. */
    private XSSFSheet table(String name, int firstCol, String[] headers, int[] widths) {
        XSSFSheet sheet = workbook.createSheet(name);
        for (int i = 0; i < headers.length; i++) {
            sheet.setColumnWidth(firstCol + i, widths[i] * 256);
            cell(sheet, 0, firstCol + i, headers[i], header);
        }
        sheet.createFreezePane(0, 1);
        return sheet;
    }

    /** A two-column table: labels with their counts, starting at zero. */
    private void pairs(XSSFSheet sheet, int labelCol, String title, String[] labels, int width) {
        sheet.setColumnWidth(labelCol, width * 256);
        sheet.setColumnWidth(labelCol + 1, 13 * 256);
        cell(sheet, 0, labelCol, title, header);
        cell(sheet, 0, labelCol + 1, "Pulsacions", header);
        for (int i = 0; i < labels.length; i++) {
            cell(sheet, UsageReportLayout.FIRST_DATA_ROW + i, labelCol, labels[i], text);
            cell(sheet, UsageReportLayout.FIRST_DATA_ROW + i, labelCol + 1, 0, count);
        }
    }

    /** An empty row whose cells carry the styles the writer gives to every row of the table. */
    private void sample(XSSFSheet sheet, int rowIndex, XSSFCellStyle... styles) {
        for (int col = 0; col < styles.length; col++) {
            cell(sheet, rowIndex, col, null, styles[col]);
        }
    }

    private void cell(XSSFSheet sheet, int rowIndex, int col, Object content, XSSFCellStyle style) {
        XSSFRow row = sheet.getRow(rowIndex);
        if (row == null) {
            row = sheet.createRow(rowIndex);
        }
        XSSFCell cell = row.createCell(col);
        cell.setCellStyle(style);
        if (content instanceof Number number) {
            cell.setCellValue(number.doubleValue());
        } else if (content != null) {
            cell.setCellValue(content.toString());
        }
    }

    private XSSFCellStyle style(int size, boolean bold, String fontHex, String fillHex, String format, boolean bordered) {
        XSSFFont font = workbook.createFont();
        font.setFontName(FONT);
        font.setFontHeightInPoints((short) size);
        font.setBold(bold);
        font.setColor(color(fontHex));
        XSSFCellStyle style = workbook.createCellStyle();
        style.setFont(font);
        if (fillHex != null) {
            style.setFillForegroundColor(color(fillHex));
            style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }
        if (format != null) {
            style.setDataFormat(workbook.createDataFormat().getFormat(format));
        }
        if (bordered) {
            style.setBorderBottom(BorderStyle.THIN);
            style.setBottomBorderColor(color(LINE));
        }
        return style;
    }

    private static XSSFColor color(String hex) {
        return new XSSFColor(rgb(hex), new DefaultIndexedColorMap());
    }

    private static byte[] rgb(String hex) {
        return new byte[] {(byte) Integer.parseInt(hex.substring(0, 2), 16), (byte) Integer.parseInt(hex.substring(2, 4), 16),
                (byte) Integer.parseInt(hex.substring(4, 6), 16)};
    }
}
