package com.stocka.backend.modules.devices.report;

import static com.stocka.backend.modules.devices.service.UsageFixtures.MADRID;
import static com.stocka.backend.modules.devices.service.UsageFixtures.event;
import static com.stocka.backend.modules.devices.service.UsageFixtures.press;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.stocka.backend.modules.devices.config.DevicesProperties;
import com.stocka.backend.modules.devices.entity.Device;
import com.stocka.backend.modules.devices.entity.DeviceUsageEvent;
import com.stocka.backend.modules.devices.entity.DeviceUsageEvent.Type;
import com.stocka.backend.modules.devices.repository.DeviceUsageEventRepository;
import com.stocka.backend.modules.devices.service.DeviceUsageService;
import com.stocka.backend.modules.devices.service.DeviceUsageService.Query;
import com.stocka.backend.modules.organizations.entity.Organization;
import com.stocka.backend.modules.timelines.repository.TimelineRepository;

/**
 * Writes a report with three weeks of invented Christmas usage to
 * {@code target/device-usage-sample.xlsx}, to look at the template with real-looking figures:
 * {@code ./mvnw test -Dtest=UsageReportSampleTest -Dusage.sample.write=true}. The data is simulated
 * with a fixed seed; nothing here is a measurement.
 */
@DisplayName("UsageReportWriter sample")
class UsageReportSampleTest {

    private static final LocalDate FROM = LocalDate.of(2026, 12, 6);
    private static final LocalDate TO = LocalDate.of(2026, 12, 27);
    private static final int SHOW_MS = 100_000;

    @Test
    @EnabledIfSystemProperty(named = "usage.sample.write", matches = "true")
    @DisplayName("writes target/device-usage-sample.xlsx")
    void writesSample() throws IOException {
        List<DeviceUsageEvent> events = simulate();
        DeviceUsageEventRepository repository = mock(DeviceUsageEventRepository.class);
        when(repository.countReliableInPeriod(eq(1), any(), any())).thenReturn((long) events.size());
        when(repository.findReliableInPeriod(eq(1), any(), any())).thenReturn(events);
        DeviceUsageService service = new DeviceUsageService(repository, mock(TimelineRepository.class), new DevicesProperties());
        Organization organization = mock(Organization.class);
        when(organization.getId()).thenReturn(3);
        Device device = mock(Device.class);
        when(device.getId()).thenReturn(1);
        when(device.getName()).thenReturn("Pessebre parròquia (dades simulades)");
        when(device.getOrganization()).thenReturn(organization);
        Path target = Path.of("target", "device-usage-sample.xlsx");

        try (OutputStream out = Files.newOutputStream(target)) {
            new UsageReportWriter().write(service.report(device, new Query(FROM, TO, MADRID, 20)), TO.atTime(22, 0), out);
        }

        assertThat(Files.size(target)).isPositive();
    }

    /** Visits between 10 h and 21 h, busier in the evening and at weekends; some press again during the show. */
    private static List<DeviceUsageEvent> simulate() {
        Random random = new Random(2026);
        List<DeviceUsageEvent> events = new ArrayList<>();
        int seq = 0;
        for (LocalDate day = FROM; !day.isAfter(TO); day = day.plusDays(1)) {
            boolean weekend = day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY;
            LocalDateTime cursor = day.atTime(10, 0);
            LocalDateTime close = day.atTime(21, 0);
            while (true) {
                int hour = cursor.getHour();
                double busy = (hour >= 17 && hour < 20 ? 3.0 : hour >= 11 && hour < 14 ? 1.6 : 1.0) * (weekend ? 2.2 : 1.0);
                cursor = cursor.plusSeconds((long) (-Math.log(1 - random.nextDouble()) * 1500 / busy) + 5);
                if (!cursor.isBefore(close)) {
                    break;
                }
                LocalDateTime start = cursor;
                events.add(press(++seq, start.toString(), held(random), DeviceUsageEvent.OUTCOME_STARTED, null));
                events.add(event(++seq, Type.SHOW_START, start.toString()).setOrigin("sensor").setSensor("Polsador"));
                int again = random.nextDouble() < 0.45 ? 1 + random.nextInt(3) : 0;
                List<Integer> moments = new ArrayList<>();
                for (int i = 0; i < again; i++) {
                    // impatient presses cluster right after the start and near the quiet middle of the show
                    double where = random.nextDouble() < 0.5 ? random.nextDouble() * 0.2 : 0.45 + random.nextGaussian() * 0.12;
                    moments.add((int) (Math.clamp(where, 0.02, 0.98) * SHOW_MS));
                }
                moments.sort(null);
                for (int showT : moments) {
                    events.add(press(++seq, start.plusNanos(showT * 1_000_000L).toString(), held(random),
                            DeviceUsageEvent.OUTCOME_IGNORED_PLAYING, showT));
                }
                LocalDateTime end = start.plusNanos(SHOW_MS * 1_000_000L);
                events.add(event(++seq, Type.SHOW_END, end.toString()).setReason(DeviceUsageEvent.REASON_COMPLETED)
                        .setCycle(1).setPlayedMs((long) SHOW_MS));
                cursor = end;
                if (random.nextDouble() < 0.3) {
                    cursor = end.plusSeconds(2 + random.nextInt(40));
                    if (cursor.isBefore(close)) {
                        cursor = cursor.minusSeconds(1);
                    }
                }
            }
        }
        return events;
    }

    private static int held(Random random) {
        return random.nextDouble() < 0.08 ? 1_500 + random.nextInt(4_000) : 80 + random.nextInt(600);
    }
}
