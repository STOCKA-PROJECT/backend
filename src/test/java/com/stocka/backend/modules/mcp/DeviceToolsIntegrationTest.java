package com.stocka.backend.modules.mcp;

import static com.stocka.backend.modules.organizations.IntegrationTestSupport.ADMIN_EMAIL;
import static com.stocka.backend.modules.organizations.IntegrationTestSupport.ADMIN_PASSWORD;
import static com.stocka.backend.modules.organizations.IntegrationTestSupport.buildMockMvc;
import static com.stocka.backend.modules.organizations.IntegrationTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.WebApplicationContext;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stocka.backend.modules.oauth.OAuthTestClient;
import com.stocka.backend.modules.organizations.IntegrationTestSupport;

import tools.jackson.databind.JsonNode;

/** The player tools of the MCP server: the registered devices and the usage of their push button. */
@SpringBootTest
@DisplayName("MCP device tools")
class DeviceToolsIntegrationTest {

    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    private static final String UUID = "6f1c2a9e-4b7d-4e21-9c3a-0d5e8f7b1a42";
    private static final String SHOW = "\"show\":\"sha256:6e46887d\",\"durationMs\":100000";
    private static final String PERIOD = "\"from\":\"2026-12-18\",\"to\":\"2026-12-20\"";

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final ObjectMapper om = new ObjectMapper();

    private MockMvc mockMvc;
    private OAuthTestClient oauth;
    private String token;
    private String spaToken;
    private int deviceId;
    private String deviceToken;
    private long seq;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc = buildMockMvc(context);
        IntegrationTestSupport.cleanDatabase(jdbcTemplate);
        seq = 0;
        oauth = new OAuthTestClient(mockMvc);
        spaToken = login(mockMvc, om, ADMIN_EMAIL, ADMIN_PASSWORD);
        createOrg("Acme", "acme");
        com.fasterxml.jackson.databind.JsonNode created = om.readTree(mockMvc.perform(post("/organizations/acme/devices")
                        .header("Authorization", "Bearer " + spaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Pessebre\",\"pin\":\"123456\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
        deviceId = created.get("device").get("id").asInt();
        deviceToken = created.get("heartbeatToken").asText();
        token = oauth.connectWithAllScopes().accessToken();
    }

    @Nested
    @DisplayName("tools/list")
    class Listing {

        @Test
        @DisplayName("publishes both tools as read-only")
        void published() throws Exception {
            JsonNode tools = oauth.mcp(token, "tools/list", "{}").path("result").path("tools");
            List<String> readOnly = new ArrayList<>();
            for (JsonNode tool : tools) {
                if (tool.path("annotations").path("readOnlyHint").asBoolean()) {
                    readOnly.add(tool.path("name").asText());
                }
            }

            assertThat(readOnly).contains("devices_list", "device_usage_stats");
        }
    }

    @Nested
    @DisplayName("devices_list")
    class DevicesList {

        @Test
        @DisplayName("lists the players of the organization without their PIN")
        void lists() throws Exception {
            JsonNode devices = oauth.ok(token, "devices_list", "{\"org\":\"acme\"}").path("items");

            assertThat(devices.size()).isEqualTo(1);
            assertThat(devices.get(0).path("id").asInt()).isEqualTo(deviceId);
            assertThat(devices.get(0).path("name").asText()).isEqualTo("Pessebre");
            assertThat(devices.get(0).path("online").asBoolean()).isFalse();
            assertThat(devices.get(0).path("hasPin").asBoolean()).isTrue();
            assertThat(devices.get(0).path("pin").isMissingNode() || devices.get(0).path("pin").isNull()).isTrue();
            assertThat(devices.toString()).doesNotContain("123456").doesNotContain(deviceToken);
        }

        @Test
        @DisplayName("an unknown organization is an error")
        void unknownOrg() throws Exception {
            JsonNode error = oauth.error(token, "devices_list", "{\"org\":\"nope\"}");

            assertThat(error.path("error").asText()).isEqualTo("organizations.not_found");
        }
    }

    @Nested
    @DisplayName("device_usage_stats")
    class UsageStats {

        @Test
        @DisplayName("counts the presses, the shows and the presses made while the show was running")
        void totals() throws Exception {
            upload();

            JsonNode stats = oauth.ok(token, "device_usage_stats", "{\"org\":\"acme\",\"deviceId\":" + deviceId + "," + PERIOD + "}");

            assertThat(stats.path("from").asText()).isEqualTo("2026-12-18");
            assertThat(stats.path("zone").asText()).isEqualTo("Europe/Madrid");
            assertThat(stats.path("visitGapSeconds").asInt()).isEqualTo(20);
            assertThat(stats.path("totals").path("presses").asInt()).isEqualTo(3);
            assertThat(stats.path("totals").path("started").asInt()).isEqualTo(1);
            assertThat(stats.path("totals").path("duringShow").asInt()).isEqualTo(1);
            assertThat(stats.path("days").size()).isEqualTo(3);
            assertThat(stats.path("hours").get(18).path("presses").asInt()).isEqualTo(3);
        }

        @Test
        @DisplayName("a period without events answers zeros, not an error")
        void empty() throws Exception {
            JsonNode stats = oauth.ok(token, "device_usage_stats", "{\"org\":\"acme\",\"deviceId\":" + deviceId + "," + PERIOD + "}");

            assertThat(stats.path("totals").path("presses").asInt()).isZero();
            assertThat(stats.path("days").size()).isEqualTo(3);
        }

        @Test
        @DisplayName("the zone and the visit gap of the call are applied")
        void options() throws Exception {
            upload();

            JsonNode stats = oauth.ok(token, "device_usage_stats", "{\"org\":\"acme\",\"deviceId\":" + deviceId + "," + PERIOD
                    + ",\"zone\":\"UTC\",\"visitGapSeconds\":600}");

            assertThat(stats.path("zone").asText()).isEqualTo("UTC");
            assertThat(stats.path("visitGapSeconds").asInt()).isEqualTo(600);
            assertThat(stats.path("hours").get(17).path("presses").asInt()).isEqualTo(3);
        }

        @Test
        @DisplayName("a period that ends before it starts is devices.usage_range_invalid")
        void badRange() throws Exception {
            JsonNode error = oauth.error(token, "device_usage_stats",
                    "{\"org\":\"acme\",\"deviceId\":" + deviceId + ",\"from\":\"2026-12-20\",\"to\":\"2026-12-18\"}");

            assertThat(error.path("error").asText()).isEqualTo("devices.usage_range_invalid");
        }

        @Test
        @DisplayName("a date that is not a date is devices.usage_range_invalid")
        void badDate() throws Exception {
            JsonNode error = oauth.error(token, "device_usage_stats",
                    "{\"org\":\"acme\",\"deviceId\":" + deviceId + ",\"from\":\"ahir\"}");

            assertThat(error.path("error").asText()).isEqualTo("devices.usage_range_invalid");
        }

        @Test
        @DisplayName("an unknown zone is devices.usage_zone_invalid")
        void badZone() throws Exception {
            JsonNode error = oauth.error(token, "device_usage_stats",
                    "{\"org\":\"acme\",\"deviceId\":" + deviceId + ",\"zone\":\"Mart/Olympus\"}");

            assertThat(error.path("error").asText()).isEqualTo("devices.usage_zone_invalid");
        }

        @Test
        @DisplayName("a visit gap out of range is devices.usage_gap_invalid")
        void badGap() throws Exception {
            JsonNode error = oauth.error(token, "device_usage_stats",
                    "{\"org\":\"acme\",\"deviceId\":" + deviceId + ",\"visitGapSeconds\":0}");

            assertThat(error.path("error").asText()).isEqualTo("devices.usage_gap_invalid");
        }

        @Test
        @DisplayName("a device of another organization is devices.not_found")
        void otherOrg() throws Exception {
            createOrg("Beta", "beta");

            JsonNode error = oauth.error(token, "device_usage_stats", "{\"org\":\"beta\",\"deviceId\":" + deviceId + "}");

            assertThat(error.path("error").asText()).isEqualTo("devices.not_found");
        }
    }

    // ---------- helpers ----------

    /** One show started by the button and pressed once more while it ran, then a press when idle again. */
    private void upload() throws Exception {
        mockMvc.perform(post("/player/heartbeat")
                        .header("Authorization", "Device " + deviceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"" + UUID + "\",\"state\":\"IDLE\"}"))
                .andExpect(status().isNoContent());
        String text = line("2026-12-19T18:00:00.300", "press", "\"sensor\":\"Polsador\",\"heldMs\":300,\"outcome\":\"started\",\"state\":\"IDLE\"," + SHOW)
                + line("2026-12-19T18:00:00.300", "show_start", "\"origin\":\"sensor\",\"sensor\":\"Polsador\"," + SHOW)
                + line("2026-12-19T18:00:30.100", "press", "\"sensor\":\"Polsador\",\"heldMs\":100,\"outcome\":\"ignored_playing\",\"state\":\"PLAYING\",\"cycle\":1,\"showT\":30000," + SHOW)
                + line("2026-12-19T18:01:40.300", "show_end", "\"reason\":\"completed\",\"cycle\":1,\"playedMs\":100000," + SHOW)
                + line("2026-12-19T18:05:00.200", "press", "\"sensor\":\"Polsador\",\"heldMs\":200,\"outcome\":\"ignored_schedule\",\"state\":\"IDLE\"," + SHOW);
        mockMvc.perform(post("/player/logs").param("file", "usage-2026-12-19.log").param("from", "0")
                        .header("Authorization", "Device " + deviceToken)
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(text.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());
    }

    private String line(String writtenAt, String type, String extra) {
        seq++;
        long at = LocalDateTime.parse(writtenAt).atZone(MADRID).toInstant().toEpochMilli();
        return "{\"v\":1,\"boot\":\"boot-a\",\"seq\":" + seq + ",\"mono\":" + seq * 1_000 + ",\"at\":" + at
                + ",\"reliable\":true,\"type\":\"" + type + "\"," + extra + "}\n";
    }

    private void createOrg(String name, String slug) throws Exception {
        mockMvc.perform(post("/organizations")
                        .header("Authorization", "Bearer " + spaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"slug\":\"" + slug + "\"}"))
                .andExpect(status().isOk());
    }
}
