package com.stocka.backend.modules.devices.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import com.stocka.backend.modules.devices.entity.DeviceUsageEvent;
import com.stocka.backend.modules.devices.entity.DeviceUsageEvent.Type;
import com.stocka.backend.modules.devices.repository.DeviceUsageEventRepository;

import tools.jackson.databind.ObjectMapper;

@DisplayName("DeviceUsageIngestor")
class DeviceUsageIngestorTest {
    /** 19 December 2026, 17:00:00 UTC. */
    private static final long T0 = Instant.parse("2026-12-19T17:00:00Z").toEpochMilli();
    private static final LocalDateTime T0_UTC = LocalDateTime.parse("2026-12-19T17:00:00");

    private DeviceUsageEventRepository repository;
    private DeviceUsageIngestor ingestor;
    private List<DeviceUsageEvent> stored;

    @BeforeEach
    void setUp() {
        repository = mock(DeviceUsageEventRepository.class);
        ingestor = new DeviceUsageIngestor(repository, new ObjectMapper());
        stored = new ArrayList<>();
        when(repository.findOfBoots(eq(1), any())).thenAnswer(call -> {
            Collection<String> boots = call.getArgument(1);
            return stored.stream().filter(e -> boots.contains(e.getBootId())).toList();
        });
    }

    /** Ingests and returns what was saved. */
    private List<DeviceUsageEvent> ingest(String text) {
        ingestor.ingest(1, text);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Iterable<DeviceUsageEvent>> saved = ArgumentCaptor.forClass(Iterable.class);
        verify(repository).saveAll(saved.capture());
        List<DeviceUsageEvent> out = new ArrayList<>();
        saved.getValue().forEach(out::add);
        return out;
    }

    private static String line(String boot, long seq, long mono, long at, boolean reliable, String type, String extra) {
        return "{\"v\":1,\"boot\":\"" + boot + "\",\"seq\":" + seq + ",\"mono\":" + mono + ",\"at\":" + at
                + ",\"reliable\":" + reliable + ",\"type\":\"" + type + "\"" + (extra.isEmpty() ? "" : "," + extra) + "}\n";
    }

    @Nested
    @DisplayName("file names")
    class FileNames {

        @ParameterizedTest(name = "{0} -> {1}")
        @CsvSource({"usage-2026-12-19.log,true", "usage-.log,true", "system-2026-12-19.log,false", "my-usage-2026.log,false"})
        @DisplayName("only files that start with usage- are usage files")
        void prefix(String name, boolean expected) {
            assertThat(DeviceUsageIngestor.isUsageFile(name)).isEqualTo(expected);
        }

        @Test
        @DisplayName("null is not a usage file")
        void nullName() {
            assertThat(DeviceUsageIngestor.isUsageFile(null)).isFalse();
        }
    }

    @Nested
    @DisplayName("parsing")
    class Parsing {

        @Test
        @DisplayName("a press keeps every field and begins heldMs before it was written")
        void press() {
            String extra = "\"sensor\":\"Polsador\",\"heldMs\":1500,\"outcome\":\"ignored_playing\",\"state\":\"PLAYING\","
                    + "\"show\":\"sha256:abc\",\"timelineId\":7,\"durationMs\":100000,\"cycle\":2,\"showT\":30000";

            List<DeviceUsageEvent> saved = ingest(line("b1", 4, 9_000, T0, true, "press", extra));

            assertThat(saved).hasSize(1);
            DeviceUsageEvent e = saved.get(0);
            assertThat(e.getDeviceRowId()).isEqualTo(1);
            assertThat(e.getBootId()).isEqualTo("b1");
            assertThat(e.getSeq()).isEqualTo(4);
            assertThat(e.getType()).isEqualTo(Type.PRESS);
            assertThat(e.getMonoMs()).isEqualTo(9_000);
            assertThat(e.getRecordedAt()).isEqualTo(T0_UTC);
            assertThat(e.getOccurredAt()).isEqualTo(T0_UTC.minusNanos(1_500_000_000L));
            assertThat(e.isTimeReliable()).isTrue();
            assertThat(e.isTimeCorrected()).isFalse();
            assertThat(e.getSensor()).isEqualTo("Polsador");
            assertThat(e.getHeldMs()).isEqualTo(1_500);
            assertThat(e.getOutcome()).isEqualTo("ignored_playing");
            assertThat(e.getPlayerState()).isEqualTo("PLAYING");
            assertThat(e.getShowHash()).isEqualTo("sha256:abc");
            assertThat(e.getTimelineId()).isEqualTo(7);
            assertThat(e.getDurationMs()).isEqualTo(100_000);
            assertThat(e.getCycle()).isEqualTo(2);
            assertThat(e.getShowTMs()).isEqualTo(30_000);
        }

        @Test
        @DisplayName("show_start, show_end, boot and clock map to their types with their fields")
        void otherTypes() {
            String text = line("b1", 1, 0, T0, true, "boot", "\"version\":\"1.4\"")
                    + line("b1", 2, 10, T0 + 10, true, "show_start", "\"origin\":\"sensor\",\"sensor\":\"Polsador\"")
                    + line("b1", 3, 20, T0 + 20, true, "show_end", "\"reason\":\"stopped\",\"playedMs\":29400,\"showT\":29400")
                    + line("b1", 4, 30, T0 + 30, true, "clock", "\"offsetMs\":120");

            List<DeviceUsageEvent> saved = ingest(text);

            assertThat(saved).extracting(DeviceUsageEvent::getType).containsExactly(Type.BOOT, Type.SHOW_START, Type.SHOW_END, Type.CLOCK);
            assertThat(saved.get(1).getOrigin()).isEqualTo("sensor");
            assertThat(saved.get(2).getReason()).isEqualTo("stopped");
            assertThat(saved.get(2).getPlayedMs()).isEqualTo(29_400L);
            assertThat(saved.get(2).getOccurredAt()).as("only a press is moved back").isEqualTo(saved.get(2).getRecordedAt());
        }

        @Test
        @DisplayName("a line without the optional fields leaves them null")
        void minimal() {
            DeviceUsageEvent e = ingest(line("b1", 1, 0, T0, false, "press", "")).get(0);

            assertThat(e.getSensor()).isNull();
            assertThat(e.getHeldMs()).isNull();
            assertThat(e.getOutcome()).isNull();
            assertThat(e.getShowTMs()).isNull();
            assertThat(e.getPlayedMs()).isNull();
            assertThat(e.isTimeReliable()).isFalse();
            assertThat(e.getOccurredAt()).isEqualTo(T0_UTC);
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = {
                "this is not JSON\n",
                "[1,2,3]\n",
                "\"just a string\"\n",
                "{\"boot\":\"b1\",\"seq\":1,\"mono\":0,\"at\":1,\"type\":\"teleport\"}\n",
                "{\"seq\":1,\"mono\":0,\"at\":1,\"type\":\"press\"}\n",
                "{\"boot\":\"  \",\"seq\":1,\"mono\":0,\"at\":1,\"type\":\"press\"}\n",
                "{\"boot\":\"b1\",\"mono\":0,\"at\":1,\"type\":\"press\"}\n",
                "{\"boot\":\"b1\",\"seq\":\"1\",\"mono\":0,\"at\":1,\"type\":\"press\"}\n",
                "{\"boot\":\"b1\",\"seq\":1.5,\"mono\":0,\"at\":1,\"type\":\"press\"}\n",
                "{\"boot\":\"b1\",\"seq\":1,\"at\":1,\"type\":\"press\"}\n",
                "{\"boot\":\"b1\",\"seq\":1,\"mono\":0,\"type\":\"press\"}\n",
                "{\"boot\":\"b1\",\"seq\":1,\"mono\":0,\"at\":\"now\",\"type\":\"press\"}\n",
                "{\"boot\":\"b1\",\"seq\":1,\"mono\":0,\"at\":1}\n",
                "{\"boot\":\"b1\",\"seq\":1,\"mono\":0,\"at\":1,\"type\":\"press\"\n",
                "\n\n   \n",
                "",
        })
        @DisplayName("a line that is not a usable event is skipped and nothing is saved")
        void skipped(String text) {
            assertThat(ingestor.ingest(1, text)).isZero();

            verify(repository, never()).saveAll(any());
        }

        @Test
        @DisplayName("a boot id longer than the column is skipped")
        void longBoot() {
            assertThat(ingestor.ingest(1, line("b".repeat(41), 1, 0, T0, true, "press", ""))).isZero();
        }

        @Test
        @DisplayName("good lines around a broken one are still stored")
        void brokenLineBetweenGoodOnes() {
            String text = line("b1", 1, 0, T0, true, "press", "") + "garbage\n" + line("b1", 2, 5, T0 + 5, true, "press", "");

            assertThat(ingest(text)).extracting(DeviceUsageEvent::getSeq).containsExactly(1L, 2L);
        }

        @Test
        @DisplayName("texts longer than their column are cut, and odd values become null")
        void sanitized() {
            String extra = "\"sensor\":\"" + "s".repeat(200) + "\",\"heldMs\":-5,\"outcome\":7,\"showT\":\"soon\",\"state\":\"\","
                    + "\"timelineId\":99999999999,\"playedMs\":-3";

            DeviceUsageEvent e = ingest(line("b1", 1, 0, T0, true, "press", extra)).get(0);

            assertThat(e.getSensor()).hasSize(120);
            assertThat(e.getHeldMs()).isNull();
            assertThat(e.getOutcome()).isNull();
            assertThat(e.getShowTMs()).isNull();
            assertThat(e.getPlayerState()).isNull();
            assertThat(e.getTimelineId()).isNull();
            assertThat(e.getPlayedMs()).isZero();
        }

        @Test
        @DisplayName("the last line may come without its newline")
        void noTrailingNewline() {
            String text = line("b1", 1, 0, T0, true, "press", "").stripTrailing();

            assertThat(ingestor.ingest(1, text)).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("events already stored")
    class Duplicates {

        @Test
        @DisplayName("a line whose boot and sequence are stored is not saved again")
        void storedLine() {
            stored.add(UsageFixtures.event(1, Type.PRESS, "2026-12-19T18:00:00").setBootId("b1"));
            String text = line("b1", 1, 0, T0, true, "press", "") + line("b1", 2, 5, T0 + 5, true, "press", "");

            assertThat(ingest(text)).extracting(DeviceUsageEvent::getSeq).containsExactly(2L);
        }

        @Test
        @DisplayName("the same line twice in one piece is saved once")
        void repeatedInPiece() {
            String one = line("b1", 1, 0, T0, true, "press", "");

            assertThat(ingestor.ingest(1, one + one)).isEqualTo(1);
        }

        @Test
        @DisplayName("the same sequence in another boot is another event")
        void otherBoot() {
            String text = line("b1", 1, 0, T0, true, "press", "") + line("b2", 1, 0, T0 + 5, true, "press", "");

            assertThat(ingestor.ingest(1, text)).isEqualTo(2);
        }

        @Test
        @DisplayName("a piece with nothing new saves nothing new")
        void nothingNew() {
            stored.add(UsageFixtures.event(1, Type.PRESS, "2026-12-19T18:00:00").setBootId("b1"));

            assertThat(ingestor.ingest(1, line("b1", 1, 0, T0, true, "press", ""))).isZero();
        }
    }

    @Nested
    @DisplayName("events written before the player knew the time")
    class Retiming {
        /** The wrong clock of the player: ten days behind. */
        private static final long STALE = T0 - 10L * 86_400_000L;

        @Test
        @DisplayName("they get their real time when a reliable event of the boot comes in the same piece")
        void samePiece() {
            String text = line("b1", 1, 1_000, STALE, false, "boot", "")
                    + line("b1", 2, 61_000, STALE + 60_000, false, "press", "\"heldMs\":500")
                    + line("b1", 3, 121_000, T0, true, "clock", "");

            List<DeviceUsageEvent> saved = ingest(text);

            DeviceUsageEvent boot = saved.get(0);
            assertThat(boot.isTimeReliable()).isTrue();
            assertThat(boot.isTimeCorrected()).isTrue();
            assertThat(boot.getOccurredAt()).as("120 s before the clock event").isEqualTo(T0_UTC.minusSeconds(120));
            assertThat(boot.getRecordedAt()).as("what the player wrote is kept").isEqualTo(LocalDateTime.ofEpochSecond(STALE / 1000, 0, ZoneOffset.UTC));
            DeviceUsageEvent press = saved.get(1);
            assertThat(press.getOccurredAt()).as("written 60 s before, begun 0.5 s earlier").isEqualTo(T0_UTC.minusSeconds(60).minusNanos(500_000_000L));
            assertThat(saved.get(2).isTimeCorrected()).isFalse();
        }

        @Test
        @DisplayName("they get it too when the reliable event arrives in a later piece")
        void laterPiece() {
            DeviceUsageEvent waiting = UsageFixtures.event(1, Type.PRESS, "2026-12-09T18:00:00").setBootId("b1")
                    .setMonoMs(1_000).setTimeReliable(false).setHeldMs(0);
            stored.add(waiting);

            List<DeviceUsageEvent> saved = ingest(line("b1", 2, 11_000, T0, true, "clock", ""));

            assertThat(saved).contains(waiting);
            assertThat(waiting.isTimeReliable()).isTrue();
            assertThat(waiting.isTimeCorrected()).isTrue();
            assertThat(waiting.getOccurredAt()).isEqualTo(T0_UTC.minusSeconds(10));
        }

        @Test
        @DisplayName("and when they arrive after the reliable event is stored (an older file uploaded later)")
        void referenceAlreadyStored() {
            stored.add(UsageFixtures.event(5, Type.CLOCK, "2026-12-19T18:00:00").setBootId("b1").setMonoMs(50_000));

            DeviceUsageEvent late = ingest(line("b1", 2, 20_000, STALE, false, "press", "")).get(0);

            assertThat(late.isTimeCorrected()).isTrue();
            assertThat(late.getOccurredAt()).isEqualTo(T0_UTC.minusSeconds(30));
        }

        @Test
        @DisplayName("without a reliable event in the boot they stay unreliable")
        void noReference() {
            DeviceUsageEvent e = ingest(line("b1", 1, 1_000, STALE, false, "press", "")).get(0);

            assertThat(e.isTimeReliable()).isFalse();
            assertThat(e.isTimeCorrected()).isFalse();
        }

        @Test
        @DisplayName("a reliable event of another boot does not help: each start has its own clock")
        void otherBootDoesNotHelp() {
            String text = line("b1", 1, 1_000, STALE, false, "press", "") + line("b2", 1, 1_000, T0, true, "clock", "");

            List<DeviceUsageEvent> saved = ingest(text);

            assertThat(saved.get(0).isTimeReliable()).isFalse();
        }

        @Test
        @DisplayName("the first reliable event of the boot is the reference, not a later one")
        void firstReliableIsReference() {
            String text = line("b1", 1, 0, STALE, false, "boot", "")
                    + line("b1", 3, 20_000, T0 + 99_000, true, "press", "")
                    + line("b1", 2, 10_000, T0, true, "clock", "");

            assertThat(ingest(text).get(0).getOccurredAt()).isEqualTo(T0_UTC.minusSeconds(10));
        }

        @Test
        @DisplayName("an event already corrected is not used as a reference nor corrected again")
        void correctedIsNotReference() {
            DeviceUsageEvent corrected = UsageFixtures.event(1, Type.PRESS, "2026-12-19T18:00:00").setBootId("b1").setTimeCorrected(true);
            DeviceUsageEvent waiting = UsageFixtures.event(2, Type.PRESS, "2026-12-09T18:00:00").setBootId("b1").setTimeReliable(false);

            assertThat(DeviceUsageIngestor.retime(List.of(corrected, waiting))).isEmpty();
            assertThat(waiting.isTimeReliable()).isFalse();
        }

        @Test
        @DisplayName("events that were reliable keep the time the player gave them")
        void reliableUntouched() {
            String text = line("b1", 1, 0, T0, true, "press", "") + line("b1", 2, 5_000, T0 + 99_000, true, "press", "");

            List<DeviceUsageEvent> saved = ingest(text);

            assertThat(saved.get(1).getOccurredAt()).isEqualTo(T0_UTC.plusSeconds(99));
            assertThat(saved).noneMatch(DeviceUsageEvent::isTimeCorrected);
        }
    }
}
