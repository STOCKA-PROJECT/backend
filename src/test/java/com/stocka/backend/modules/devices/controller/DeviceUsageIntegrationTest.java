package com.stocka.backend.modules.devices.controller;

import static com.stocka.backend.modules.organizations.IntegrationTestSupport.ADMIN_EMAIL;
import static com.stocka.backend.modules.organizations.IntegrationTestSupport.ADMIN_PASSWORD;
import static com.stocka.backend.modules.organizations.IntegrationTestSupport.buildMockMvc;
import static com.stocka.backend.modules.organizations.IntegrationTestSupport.login;
import static com.stocka.backend.modules.organizations.IntegrationTestSupport.signupAndLogin;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;

import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.context.WebApplicationContext;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stocka.backend.modules.devices.report.UsageReportLayout;
import com.stocka.backend.modules.devices.service.DeviceLogService;
import com.stocka.backend.modules.organizations.IntegrationTestSupport;

/**
 * End-to-end coverage of the usage statistics of a player: its usage file arrives through the log
 * upload ({@code /player/logs} or the belén app at {@code /devices/{uuid}/logs}), becomes events
 * and is read back as statistics ({@code GET .../usage}) and as an Excel report
 * ({@code GET .../usage/export}).
 *
 * <p>Fixture: the seeded global admin owns "Acme" with one registered device bound to {@link #UUID};
 * Acme also has a USER and a SPECTATOR member, and an outsider owns "Beta". The usage file is the
 * weekend of {@code UsageFixtures}: Saturday 19 December 2026, seven presses, two shows.
 */
@SpringBootTest
@DisplayName("Device usage statistics (integration)")
class DeviceUsageIntegrationTest {

    private static final String UUID = "6f1c2a9e-4b7d-4e21-9c3a-0d5e8f7b1a42";
    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    private static final String FILE = "usage-2026-12-19.log";
    private static final String SUNDAY_FILE = "usage-2026-12-20.log";
    private static final String SHOW = "\"show\":\"sha256:6e46887d\",\"timelineId\":7,\"durationMs\":100000";
    private static final String PERIOD = "?from=2026-12-18&to=2026-12-20";

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DeviceLogService logService;

    private final ObjectMapper om = new ObjectMapper();

    private MockMvc mockMvc;
    private String adminToken;
    private String userToken;
    private String spectatorToken;
    private String outsiderToken;
    private String acmeSlug;
    private Integer deviceRowId;
    private String deviceToken;
    private long seq;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc = buildMockMvc(context);
        IntegrationTestSupport.cleanDatabase(jdbcTemplate);
        seq = 0;

        adminToken = login(mockMvc, om, ADMIN_EMAIL, ADMIN_PASSWORD);
        acmeSlug = createOrg(adminToken, "Acme", "acme");
        JsonNode created = createDevice(adminToken, acmeSlug, "Pessebre parròquia");
        deviceRowId = created.get("device").get("id").asInt();
        deviceToken = created.get("heartbeatToken").asText();
        mockMvc.perform(post("/player/heartbeat")
                        .header("Authorization", "Device " + deviceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(Map.of("deviceId", UUID, "state", "IDLE"))))
                .andExpect(status().isNoContent());

        outsiderToken = signupAndLogin(mockMvc, om, jdbcTemplate, "out@test.com", "outsider");
        createOrg(outsiderToken, "Beta", "beta");
        userToken = signupAndLogin(mockMvc, om, jdbcTemplate, "user@test.com", "user");
        spectatorToken = signupAndLogin(mockMvc, om, jdbcTemplate, "spectator@test.com", "spectator");
        Integer acmeId = jdbcTemplate.queryForObject("SELECT id FROM organizations WHERE slug = ?", Integer.class, "acme");
        addMember(acmeId, userIdOf("user@test.com"), "USER");
        addMember(acmeId, userIdOf("spectator@test.com"), "SPECTATOR");
    }

    @Nested
    @DisplayName("the usage file becomes events")
    class Ingest {

        @Test
        @DisplayName("each line the player uploads is one event; the piece is stored like any log")
        void playerUploads() throws Exception {
            String saturday = saturday();

            playerAppend(FILE, 0, saturday).andExpect(status().isOk())
                    .andExpect(jsonPath("$.end").value(bytes(saturday)))
                    .andExpect(jsonPath("$.stored").value(bytes(saturday)));

            assertThat(eventCount()).isEqualTo(10);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM device_usage_events WHERE type = 'PRESS'", Integer.class)).isEqualTo(6);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM device_log_chunks WHERE file_name = ?", Integer.class, FILE)).isEqualTo(1);
            mockMvc.perform(get("/player/logs/cursor").header("Authorization", "Device " + deviceToken))
                    .andExpect(jsonPath("$.files['" + FILE + "']").value(bytes(saturday)));
        }

        @Test
        @DisplayName("a press is stored in UTC, starting when the button went down")
        void pressTime() throws Exception {
            playerAppend(FILE, 0, saturday()).andExpect(status().isOk());

            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT occurred_at, recorded_at, held_ms, outcome, sensor, show_t_ms FROM device_usage_events WHERE seq = 4");
            assertThat(((java.sql.Timestamp) row.get("occurred_at")).toLocalDateTime()).isEqualTo(LocalDateTime.parse("2026-12-19T17:01:15"));
            assertThat(((java.sql.Timestamp) row.get("recorded_at")).toLocalDateTime()).isEqualTo(LocalDateTime.parse("2026-12-19T17:01:16.500"));
            assertThat(row.get("held_ms")).isEqualTo(1500);
            assertThat(row.get("outcome")).isEqualTo("ignored_playing");
            assertThat(row.get("sensor")).isEqualTo("Polsador");
            assertThat(row.get("show_t_ms")).isEqualTo(75000);
        }

        @Test
        @DisplayName("uploading a piece again, whole or overlapping, never duplicates an event")
        void idempotent() throws Exception {
            String saturday = saturday();
            int half = saturday.indexOf('\n', saturday.length() / 2) + 1;
            playerAppend(FILE, 0, saturday.substring(0, half)).andExpect(status().isOk());

            playerAppend(FILE, 0, saturday).andExpect(status().isOk())
                    .andExpect(jsonPath("$.stored").value(bytes(saturday.substring(half))));
            playerAppend(FILE, 0, saturday).andExpect(status().isOk()).andExpect(jsonPath("$.stored").value(0));

            assertThat(eventCount()).isEqualTo(10);
        }

        @Test
        @DisplayName("the same lines in another file (a renamed copy) are not stored twice either")
        void sameEventsInAnotherFile() throws Exception {
            playerAppend(FILE, 0, saturday()).andExpect(status().isOk());
            seq = 0;

            playerAppend("usage-copy.log", 0, saturday()).andExpect(status().isOk());

            assertThat(eventCount()).isEqualTo(10);
        }

        @Test
        @DisplayName("the belén app carries the file by the player's uuid, and shares it with the player")
        void appCarries() throws Exception {
            String saturday = saturday();
            int half = saturday.indexOf('\n', saturday.length() / 2) + 1;
            playerAppend(FILE, 0, saturday.substring(0, half)).andExpect(status().isOk());

            relayAppend(userToken, FILE, half, saturday.substring(half)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.end").value(bytes(saturday)));

            assertThat(eventCount()).isEqualTo(10);
            stats(adminToken, PERIOD).andExpect(jsonPath("$.totals.presses").value(6));
        }

        @Test
        @DisplayName("broken lines and types a newer player invents are skipped without refusing the piece")
        void tolerant() throws Exception {
            String text = line("2026-12-19T18:00:00", true, "press", "\"heldMs\":100,\"outcome\":\"started\"")
                    + "not json at all\n"
                    + "{\"v\":2,\"boot\":\"boot-a\",\"seq\":99,\"mono\":5,\"at\":1,\"reliable\":true,\"type\":\"hologram\"}\n"
                    + line("2026-12-19T18:05:00", true, "press", "\"heldMs\":100,\"outcome\":\"started\"");

            playerAppend(FILE, 0, text).andExpect(status().isOk()).andExpect(jsonPath("$.stored").value(bytes(text)));

            assertThat(eventCount()).isEqualTo(2);
        }

        @Test
        @DisplayName("an ordinary log file creates no events")
        void plainLogIsNotUsage() throws Exception {
            playerAppend("system-2026-12-19.log", 0, saturday()).andExpect(status().isOk());

            assertThat(eventCount()).isZero();
        }

        @Test
        @DisplayName("usage files are not listed as log files, but the plain ones still are")
        void hiddenFromTheLogList() throws Exception {
            playerAppend(FILE, 0, saturday()).andExpect(status().isOk());
            playerAppend("system-2026-12-19.log", 0, "2026-12-19 18:00:00 | core | INFO     | arrencada\n").andExpect(status().isOk());

            mockMvc.perform(get(devicePath() + "/logs").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(1)))
                    .andExpect(jsonPath("$[0].file").value("system-2026-12-19.log"));
        }

        @Test
        @DisplayName("the nightly cleanup keeps the usage pieces, so the cursor never forgets them")
        void purgeKeepsUsage() throws Exception {
            String oldDay = LocalDate.now().minusDays(400).toString();
            String oldUsage = "usage-" + oldDay + ".log";
            String oldLog = "system-" + oldDay + ".log";
            playerAppend(oldUsage, 0, saturday()).andExpect(status().isOk());
            playerAppend(oldLog, 0, "2025-01-01 10:00:00 | core | INFO     | vell\n").andExpect(status().isOk());

            assertThat(logService.purgeExpired()).isEqualTo(1);

            mockMvc.perform(get("/player/logs/cursor").header("Authorization", "Device " + deviceToken))
                    .andExpect(jsonPath("$.files['" + oldUsage + "']").value(bytes(saturdayAgain())))
                    .andExpect(jsonPath("$.files['" + oldLog + "']").doesNotExist());
            assertThat(eventCount()).isEqualTo(10);
        }

        /** The Saturday file with the sequence numbers it had the first time. */
        private String saturdayAgain() {
            seq = 0;
            return saturday();
        }
    }

    @Nested
    @DisplayName("events written before the player knew the time")
    class Clock {

        @Test
        @DisplayName("they are left out until a reliable event of the boot arrives, then they take their real time")
        void retimedLater() throws Exception {
            // the player thinks it is 9 December: presses 60 s and 30 s before the app gives it the time
            String stale = line("b2", 1, 1_000, "2026-12-09T03:00:00", false, "press", "\"heldMs\":200,\"outcome\":\"started\"")
                    + line("b2", 2, 31_000, "2026-12-09T03:00:30", false, "press", "\"heldMs\":200,\"outcome\":\"ignored_playing\",\"showT\":28000,\"durationMs\":100000");
            playerAppend("usage-2026-12-09.log", 0, stale).andExpect(status().isOk());

            stats(adminToken, "?from=2026-12-01&to=2026-12-20")
                    .andExpect(jsonPath("$.totals.presses").value(0))
                    .andExpect(jsonPath("$.totals.unplacedPresses").value(2));

            playerAppend(FILE, 0, line("b2", 3, 61_000, "2026-12-19T18:00:00", true, "clock", "\"offsetMs\":900000000")).andExpect(status().isOk());

            stats(adminToken, "?from=2026-12-01&to=2026-12-20")
                    .andExpect(jsonPath("$.totals.presses").value(2))
                    .andExpect(jsonPath("$.totals.unplacedPresses").value(0))
                    .andExpect(jsonPath("$.totals.firstAt").value("2026-12-19T17:58:59.8"))
                    .andExpect(jsonPath("$.days[18].day").value("2026-12-19"))
                    .andExpect(jsonPath("$.days[18].presses").value(2))
                    .andExpect(jsonPath("$.days[8].presses").value(0));
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM device_usage_events WHERE time_corrected = TRUE", Integer.class)).isEqualTo(2);
        }
    }

    @Nested
    @DisplayName("GET /usage")
    class Stats {

        @BeforeEach
        void upload() throws Exception {
            playerAppend(FILE, 0, saturday()).andExpect(status().isOk());
            playerAppend(SUNDAY_FILE, 0, line("2026-12-20T10:15:00.400", true, "press", "\"sensor\":\"Polsador\",\"heldMs\":400,\"outcome\":\"started\"," + SHOW))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("the weekend gives its totals, days, hours, histograms and shows")
        void weekend() throws Exception {
            stats(adminToken, PERIOD)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.from").value("2026-12-18"))
                    .andExpect(jsonPath("$.to").value("2026-12-20"))
                    .andExpect(jsonPath("$.zone").value("Europe/Madrid"))
                    .andExpect(jsonPath("$.visitGapSeconds").value(20))
                    .andExpect(jsonPath("$.totals.presses").value(7))
                    .andExpect(jsonPath("$.totals.started").value(3))
                    .andExpect(jsonPath("$.totals.duringShow").value(2))
                    .andExpect(jsonPath("$.totals.outOfSchedule").value(1))
                    .andExpect(jsonPath("$.totals.ignoredOther").value(1))
                    .andExpect(jsonPath("$.totals.shows").value(2))
                    .andExpect(jsonPath("$.totals.showsCompleted").value(1))
                    .andExpect(jsonPath("$.totals.showsInterrupted").value(1))
                    .andExpect(jsonPath("$.totals.visits").value(4))
                    .andExpect(jsonPath("$.totals.pressesPerVisit").value(1.75))
                    .andExpect(jsonPath("$.totals.medianHeldMs").value(400))
                    .andExpect(jsonPath("$.totals.medianWaitAfterShowMs").value(7350))
                    .andExpect(jsonPath("$.totals.activeDays").value(2))
                    .andExpect(jsonPath("$.totals.unplacedPresses").value(0))
                    .andExpect(jsonPath("$.totals.firstAt").value("2026-12-19T18:00:00"))
                    .andExpect(jsonPath("$.days", hasSize(3)))
                    .andExpect(jsonPath("$.days[1].presses").value(6))
                    .andExpect(jsonPath("$.days[1].visits").value(3))
                    .andExpect(jsonPath("$.days[2].presses").value(1))
                    .andExpect(jsonPath("$.hours", hasSize(24)))
                    .andExpect(jsonPath("$.hours[18].presses").value(6))
                    .andExpect(jsonPath("$.heatmap", hasSize(7)))
                    .andExpect(jsonPath("$.heatmap[5][18]").value(6))
                    .andExpect(jsonPath("$.heatmap[6][10]").value(1))
                    .andExpect(jsonPath("$.heldMs", hasSize(6)))
                    .andExpect(jsonPath("$.heldMs[1].count").value(3))
                    .andExpect(jsonPath("$.heldMs[5].toMs").doesNotExist())
                    .andExpect(jsonPath("$.waitAfterShowMs[0].count").value(2))
                    .andExpect(jsonPath("$.outcomes.started").value(3))
                    .andExpect(jsonPath("$.outcomes.ignored_playing").value(2))
                    .andExpect(jsonPath("$.showEnds.completed").value(1))
                    .andExpect(jsonPath("$.showEnds.stopped").value(1))
                    .andExpect(jsonPath("$.timelinePercent", hasSize(20)))
                    .andExpect(jsonPath("$.timelinePercent[6]").value(1))
                    .andExpect(jsonPath("$.timelinePercent[15]").value(1))
                    .andExpect(jsonPath("$.shows", hasSize(1)))
                    .andExpect(jsonPath("$.shows[0].showHash").value("sha256:6e46887d"))
                    .andExpect(jsonPath("$.shows[0].timelineId").value(7))
                    .andExpect(jsonPath("$.shows[0].durationMs").value(100000))
                    .andExpect(jsonPath("$.shows[0].bucketMs").value(5000))
                    .andExpect(jsonPath("$.shows[0].starts").value(2))
                    .andExpect(jsonPath("$.shows[0].completed").value(1))
                    .andExpect(jsonPath("$.shows[0].pressesDuringShow").value(2))
                    .andExpect(jsonPath("$.shows[0].buckets[6]").value(1));
        }

        @Test
        @DisplayName("the period decides what is counted")
        void period() throws Exception {
            stats(adminToken, "?from=2026-12-20&to=2026-12-20")
                    .andExpect(jsonPath("$.totals.presses").value(1))
                    .andExpect(jsonPath("$.days", hasSize(1)));
            stats(adminToken, "?from=2026-11-01&to=2026-11-30")
                    .andExpect(jsonPath("$.totals.presses").value(0))
                    .andExpect(jsonPath("$.shows").isEmpty());
        }

        @Test
        @DisplayName("without parameters it is the last 30 days")
        void defaults() throws Exception {
            LocalDate today = LocalDate.now(MADRID);

            stats(adminToken, "")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.to").value(today.toString()))
                    .andExpect(jsonPath("$.from").value(today.minusDays(29).toString()))
                    .andExpect(jsonPath("$.days", hasSize(30)));
        }

        @Test
        @DisplayName("another zone moves the hours, and a wider gap merges the visits")
        void zoneAndGap() throws Exception {
            stats(adminToken, PERIOD + "&zone=UTC&visitGap=60")
                    .andExpect(jsonPath("$.zone").value("UTC"))
                    .andExpect(jsonPath("$.visitGapSeconds").value(60))
                    .andExpect(jsonPath("$.hours[17].presses").value(6))
                    .andExpect(jsonPath("$.totals.visits").value(2));
        }

        @Test
        @DisplayName("bad parameters are 400 with their code")
        void badParameters() throws Exception {
            stats(adminToken, "?from=2026-12-20&to=2026-12-18").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("devices.usage_range_invalid"))
                    .andExpect(jsonPath("$.params.maxDays").value(400));
            stats(adminToken, "?from=2025-01-01&to=2026-12-18").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("devices.usage_range_invalid"));
            stats(adminToken, "?zone=Mars/Olympus").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("devices.usage_zone_invalid"));
            stats(adminToken, "?visitGap=0").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("devices.usage_gap_invalid"))
                    .andExpect(jsonPath("$.params.max").value(3600));
            stats(adminToken, "?from=yesterday").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("devices.usage_range_invalid"));
            stats(adminToken, "?visitGap=soon").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("devices.usage_gap_invalid"));
        }

        @Test
        @DisplayName("every member reads it, also a SPECTATOR")
        void members() throws Exception {
            stats(userToken, PERIOD).andExpect(status().isOk()).andExpect(jsonPath("$.totals.presses").value(7));
            stats(spectatorToken, PERIOD).andExpect(status().isOk()).andExpect(jsonPath("$.totals.presses").value(7));
        }

        @Test
        @DisplayName("outsiders are 403, anonymous 401 and an unknown device 404")
        void access() throws Exception {
            stats(outsiderToken, PERIOD).andExpect(status().isForbidden());
            mockMvc.perform(get(devicePath() + "/usage")).andExpect(status().isUnauthorized());
            mockMvc.perform(get("/organizations/" + acmeSlug + "/devices/999999/usage").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("devices.not_found"));
            mockMvc.perform(get("/organizations/beta/devices/" + deviceRowId + "/usage").header("Authorization", "Bearer " + outsiderToken))
                    .andExpect(status().isForbidden());
        }

        @Test
        @DisplayName("the device token is not a credential for the statistics")
        void deviceTokenRefused() throws Exception {
            mockMvc.perform(get(devicePath() + "/usage").header("Authorization", "Device " + deviceToken))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("a device without usage answers zeros")
        void otherDeviceIsEmpty() throws Exception {
            Integer other = createDevice(adminToken, acmeSlug, "Segon pessebre").get("device").get("id").asInt();

            mockMvc.perform(get("/organizations/" + acmeSlug + "/devices/" + other + "/usage" + PERIOD).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totals.presses").value(0))
                    .andExpect(jsonPath("$.totals.firstAt").doesNotExist());
        }
    }

    @Nested
    @DisplayName("GET /usage/export")
    class Export {

        @BeforeEach
        void upload() throws Exception {
            playerAppend(FILE, 0, saturday()).andExpect(status().isOk());
        }

        @Test
        @DisplayName("it downloads an .xlsx named after the device and the period, with figures, log and charts")
        void workbook() throws Exception {
            MvcResult started = mockMvc.perform(get(devicePath() + "/usage/export" + PERIOD).header("Authorization", "Bearer " + spectatorToken))
                    .andExpect(request().asyncStarted()).andReturn();
            MvcResult done = mockMvc.perform(asyncDispatch(started))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .andExpect(header().string("Content-Disposition", containsString("attachment")))
                    .andExpect(header().string("Content-Disposition", containsString("-us-2026-12-18_2026-12-20.xlsx")))
                    .andReturn();

            try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(done.getResponse().getContentAsByteArray()))) {
                XSSFSheet summary = workbook.getSheet(UsageReportLayout.SHEET_SUMMARY);
                assertThat(summary.getRow(UsageReportLayout.SUMMARY_DEVICE_ROW).getCell(UsageReportLayout.SUMMARY_VALUE_COL).getStringCellValue())
                        .isEqualTo("Pessebre parròquia");
                assertThat(summary.getRow(UsageReportLayout.SUMMARY_TOTALS_ROW).getCell(UsageReportLayout.SUMMARY_VALUE_COL).getNumericCellValue())
                        .isEqualTo(6);
                assertThat(summary.getDrawingPatriarch().getCharts()).hasSize(7);
                XSSFSheet log = workbook.getSheet(UsageReportLayout.SHEET_LOG);
                assertThat(log.getLastRowNum()).isEqualTo(10);
                assertThat(log.getRow(1).getCell(3).getStringCellValue()).isEqualTo("Pulsació");
                assertThat(log.getRow(1).getCell(10).getStringCellValue()).as("timeline 7 does not exist in Acme").isEqualTo("Timeline 7");
                assertThat(workbook.getSheet(UsageReportLayout.SHEET_DAYS).getLastRowNum()).isEqualTo(3);
            }
        }

        @Test
        @DisplayName("bad parameters and missing permissions are refused before anything is written")
        void refused() throws Exception {
            mockMvc.perform(get(devicePath() + "/usage/export?from=2026-12-20&to=2026-12-18").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("devices.usage_range_invalid"));
            mockMvc.perform(get(devicePath() + "/usage/export" + PERIOD).header("Authorization", "Bearer " + outsiderToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(devicePath() + "/usage/export" + PERIOD)).andExpect(status().isUnauthorized());
            mockMvc.perform(get("/organizations/" + acmeSlug + "/devices/999999/usage/export").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isNotFound());
        }
    }

    // ---------- fixture ----------

    /** Saturday of {@code UsageFixtures} as the player writes it: ten lines of boot {@code boot-a}. */
    private String saturday() {
        return line("2026-12-19T18:00:00.300", true, "press", "\"sensor\":\"Polsador\",\"heldMs\":300,\"outcome\":\"started\",\"state\":\"IDLE\"," + SHOW)
                + line("2026-12-19T18:00:00.300", true, "show_start", "\"origin\":\"sensor\",\"sensor\":\"Polsador\",\"cyclesTarget\":1," + SHOW)
                + line("2026-12-19T18:00:30.100", true, "press", "\"sensor\":\"Polsador\",\"heldMs\":100,\"outcome\":\"ignored_playing\",\"state\":\"PLAYING\",\"cycle\":1,\"showT\":30000," + SHOW)
                + line("2026-12-19T18:01:16.500", true, "press", "\"sensor\":\"Polsador\",\"heldMs\":1500,\"outcome\":\"ignored_playing\",\"state\":\"PLAYING\",\"cycle\":1,\"showT\":75000," + SHOW)
                + line("2026-12-19T18:01:40.300", true, "show_end", "\"reason\":\"completed\",\"cycle\":1,\"playedMs\":100000," + SHOW)
                + line("2026-12-19T18:01:50.600", true, "press", "\"sensor\":\"Polsador\",\"heldMs\":600,\"outcome\":\"started\",\"state\":\"IDLE\"," + SHOW)
                + line("2026-12-19T18:01:50.600", true, "show_start", "\"origin\":\"sensor\",\"sensor\":\"Polsador\"," + SHOW)
                + line("2026-12-19T18:02:20", true, "show_end", "\"reason\":\"stopped\",\"cycle\":1,\"playedMs\":29400,\"showT\":29400," + SHOW)
                + line("2026-12-19T18:02:25.250", true, "press", "\"sensor\":\"Polsador\",\"heldMs\":250,\"outcome\":\"ignored_schedule\",\"state\":\"IDLE\"," + SHOW)
                + line("2026-12-19T18:02:36", true, "press", "\"sensor\":\"Polsador\",\"heldMs\":6000,\"outcome\":\"ignored_other\",\"state\":\"SAFE\"," + SHOW);
    }

    /** A line of boot {@code boot-a} written at a Europe/Madrid local time, with the next sequence number. */
    private String line(String writtenAt, boolean reliable, String type, String extra) {
        seq++;
        return line("boot-a", seq, seq * 1_000, writtenAt, reliable, type, extra);
    }

    private static String line(String boot, long seq, long mono, String writtenAt, boolean reliable, String type, String extra) {
        long at = LocalDateTime.parse(writtenAt).atZone(MADRID).toInstant().toEpochMilli();
        return "{\"v\":1,\"boot\":\"" + boot + "\",\"seq\":" + seq + ",\"mono\":" + mono + ",\"at\":" + at
                + ",\"reliable\":" + reliable + ",\"type\":\"" + type + "\"," + extra + "}\n";
    }

    // ---------- helpers ----------

    private ResultActions stats(String token, String query) throws Exception {
        return mockMvc.perform(get(devicePath() + "/usage" + query).header("Authorization", "Bearer " + token));
    }

    private static long bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    private int eventCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM device_usage_events", Integer.class);
    }

    private ResultActions playerAppend(String file, long from, String text) throws Exception {
        return mockMvc.perform(post("/player/logs").param("file", file).param("from", String.valueOf(from))
                .header("Authorization", "Device " + deviceToken)
                .contentType(MediaType.TEXT_PLAIN)
                .content(text.getBytes(StandardCharsets.UTF_8)));
    }

    private ResultActions relayAppend(String token, String file, long from, String text) throws Exception {
        return mockMvc.perform(post("/devices/" + UUID + "/logs").param("file", file).param("from", String.valueOf(from))
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.TEXT_PLAIN)
                .content(text.getBytes(StandardCharsets.UTF_8)));
    }

    private String devicePath() {
        return "/organizations/" + acmeSlug + "/devices/" + deviceRowId;
    }

    private JsonNode createDevice(String token, String slug, String name) throws Exception {
        MvcResult r = mockMvc.perform(post("/organizations/" + slug + "/devices")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(Map.of("name", name))))
                .andExpect(status().isCreated())
                .andReturn();
        return om.readTree(r.getResponse().getContentAsString());
    }

    private String createOrg(String token, String name, String slug) throws Exception {
        MvcResult r = mockMvc.perform(post("/organizations")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(Map.of("name", name, "slug", slug))))
                .andExpect(status().isOk())
                .andReturn();
        return (String) om.readValue(r.getResponse().getContentAsString(), Map.class).get("slug");
    }

    private Integer userIdOf(String email) {
        return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Integer.class, email);
    }

    private void addMember(Integer orgId, Integer userId, String role) {
        Long nextId = jdbcTemplate.queryForObject("SELECT COALESCE(MAX(id), 0) + 1 FROM organization_members", Long.class);
        jdbcTemplate.update("INSERT INTO organization_members (id, user_id, organization_id, role, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)", nextId, userId, orgId, role);
    }
}
