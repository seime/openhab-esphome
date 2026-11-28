package no.seime.openhab.binding.esphome.internal.bluetooth;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import no.seime.openhab.binding.esphome.internal.bluetooth.BluetoothConnectionHistory.Event;
import no.seime.openhab.binding.esphome.internal.bluetooth.BluetoothConnectionHistory.EventType;
import no.seime.openhab.binding.esphome.internal.bluetooth.BluetoothConnectionHistory.Summary;

public class BluetoothConnectionHistoryTest {

    private static final String ADDRESS = "E4:85:01:04:25:9B";

    private static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-28T12:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final MutableClock clock = new MutableClock();
    private final BluetoothConnectionHistory history = new BluetoothConnectionHistory(clock);

    @Test
    void eventsAreNewestFirstAndCapped() {
        for (int i = 0; i < BluetoothConnectionHistory.MAX_EVENTS + 5; i++) {
            history.record(ADDRESS, "esphome:device:a", EventType.CONNECTING, "attempt " + i);
        }

        List<Event> events = history.getEvents();

        assertEquals(BluetoothConnectionHistory.MAX_EVENTS, events.size());
        assertEquals("attempt " + (BluetoothConnectionHistory.MAX_EVENTS + 4), events.get(0).detail());
    }

    @Test
    void summaryCountsConnectsAndFailures() {
        history.record(ADDRESS, "esphome:device:a", EventType.CONNECTING, null);
        history.record(ADDRESS, "esphome:device:a", EventType.REFUSED_NO_SLOT, "no free connection slot");
        history.record(ADDRESS, "esphome:device:b", EventType.CONNECTED, "mtu 23");
        clock.now = clock.now.plusSeconds(60);
        history.record(ADDRESS, null, EventType.DISCONNECTED, "Device disconnected");

        Summary summary = history.getSummary(ADDRESS);

        assertNotNull(summary);
        assertEquals(EventType.DISCONNECTED, summary.state());
        assertEquals("esphome:device:b", summary.esp(), "an event without ESP keeps the last ESP");
        assertEquals(1, summary.connectCount());
        assertEquals(1, summary.failureCount());
        assertEquals("no free connection slot", summary.lastError());
        assertEquals(clock.now.minusSeconds(60).toEpochMilli(), summary.lastConnected());
        assertEquals(clock.now.toEpochMilli(), summary.lastDisconnected());
    }

    @Test
    void summariesAreFilteredByTimeAndSortedByLastEvent() {
        history.record("AA:AA:AA:AA:AA:AA", null, EventType.CONNECTED, null);
        clock.now = clock.now.plusSeconds(10);
        history.record(ADDRESS, null, EventType.CONNECTED, null);

        assertEquals(List.of(ADDRESS, "AA:AA:AA:AA:AA:AA"),
                history.getSummaries(0).stream().map(Summary::address).toList());
        assertEquals(List.of(ADDRESS),
                history.getSummaries(clock.now.toEpochMilli()).stream().map(Summary::address).toList());
    }
}
