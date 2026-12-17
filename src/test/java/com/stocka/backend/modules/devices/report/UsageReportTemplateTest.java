package com.stocka.backend.modules.devices.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import org.apache.poi.xssf.usermodel.XSSFChart;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * The Excel template of the usage report kept in the resources. Run with
 * {@code -Dusage.template.write=true} to rebuild it from {@link UsageReportTemplateGenerator}.
 */
@DisplayName("Usage report template")
class UsageReportTemplateTest {

    @Test
    @DisplayName("the generator builds a workbook with every sheet and the seven charts")
    void generatorBuildsTheTemplate() throws IOException {
        if (Boolean.getBoolean("usage.template.write")) {
            UsageReportTemplateGenerator.writeTemplate();
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        UsageReportTemplateGenerator.build(buffer);
        try (XSSFWorkbook workbook = new XSSFWorkbook(new java.io.ByteArrayInputStream(buffer.toByteArray()))) {
            assertSheetsAndCharts(workbook);
        }
    }

    @Test
    @DisplayName("the template in the resources has the sheets and charts the writer expects")
    void resourceMatchesTheLayout() throws IOException {
        try (InputStream in = new ClassPathResource(UsageReportLayout.TEMPLATE).getInputStream();
             XSSFWorkbook workbook = new XSSFWorkbook(in)) {
            assertSheetsAndCharts(workbook);
            assertThat(workbook.getSheet(UsageReportLayout.SHEET_LOG).getRow(UsageReportLayout.FIRST_DATA_ROW).getLastCellNum())
                    .as("sample row of the log sheet").isEqualTo((short) UsageReportLayout.LOG_COLUMNS);
        }
    }

    private static void assertSheetsAndCharts(XSSFWorkbook workbook) {
        List<String> names = new java.util.ArrayList<>();
        workbook.forEach(sheet -> names.add(sheet.getSheetName()));
        assertThat(names).containsExactly(
                UsageReportLayout.SHEET_SUMMARY, UsageReportLayout.SHEET_DAYS, UsageReportLayout.SHEET_HOURS, UsageReportLayout.SHEET_WEEK,
                UsageReportLayout.SHEET_DISTRIBUTIONS, UsageReportLayout.SHEET_TIMELINE, UsageReportLayout.SHEET_LOG);
        List<XSSFChart> charts = workbook.getSheet(UsageReportLayout.SHEET_SUMMARY).getDrawingPatriarch().getCharts();
        assertThat(charts).hasSize(7);
        assertThat(charts).allSatisfy(chart -> assertThat(chart.getChartSeries()).isNotEmpty());
    }
}
