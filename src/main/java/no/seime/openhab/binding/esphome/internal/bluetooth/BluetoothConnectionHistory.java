package no.seime.openhab.binding.esphome.internal.bluetooth;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Recent BLE connection events of the devices behind one proxy bridge, for the status page. Keeps the last
 * {@link #MAX_EVENTS} events and a summary per device address. Thread-safe.
 */
@NonNullByDefault
public class BluetoothConnectionHistory {

    static final int MAX_EVENTS = 200;

    public enum EventType {
        /** A connect was sent to an ESP. */
        CONNECTING,
        /** The ESP reports the device connected. */
        CONNECTED,
        /** The ESP refused the connect for lack of a free slot. */
        REFUSED_NO_SLOT,
        /** The ESP could not connect to the device. */
        FAILED,
        /** Every candidate ESP was full; waiting for a free slot. */
        WAITING_FOR_SLOT,
        /** The connect finally failed. */
        GAVE_UP,
        /** The device was disconnected. */
        DISCONNECTED
    }

    /**
     * @param timestamp epoch milliseconds
     * @param address device MAC address
     * @param esp ESPHome device UID, or empty
     * @param type event type
     * @param detail extra information, or empty
     */
    public record Event(long timestamp, String address, String esp, EventType type, String detail) {
    }

    /**
     * @param address device MAC address
     * @param state last event type
     * @param esp ESP of the last event, or empty
     * @param lastEvent epoch milliseconds of the last event
     * @param lastConnected epoch milliseconds of the last connect, 0 if never
     * @param lastDisconnected epoch milliseconds of the last disconnect, 0 if never
     * @param connectCount number of successful connects
     * @param failureCount number of refused or failed connects
     * @param lastError detail of the last failure, or empty
     */
    public record Summary(String address, EventType state, String esp, long lastEvent, long lastConnected,
            long lastDisconnected, int connectCount, int failureCount, String lastError) {
    }

    private final Clock clock;
    private final Deque<Event> events = new ArrayDeque<>();
    private final Map<String, Summary> summaries = new HashMap<>();

    public BluetoothConnectionHistory() {
        this(Clock.systemUTC());
    }

    BluetoothConnectionHistory(Clock clock) {
        this.clock = clock;
    }

    /**
     * Records an event.
     *
     * @param address device MAC address
     * @param esp ESPHome device UID, or {@code null}
     * @param type event type
     * @param detail extra information, or {@code null}
     */
    public synchronized void record(String address, @Nullable String esp, EventType type, @Nullable String detail) {
        long now = clock.millis();
        String espText = esp == null ? "" : esp;
        String detailText = detail == null ? "" : detail;
        events.addFirst(new Event(now, address, espText, type, detailText));
        while (events.size() > MAX_EVENTS) {
            events.removeLast();
        }

        Summary previous = summaries.get(address);
        long lastConnected = previous == null ? 0 : previous.lastConnected();
        long lastDisconnected = previous == null ? 0 : previous.lastDisconnected();
        int connectCount = previous == null ? 0 : previous.connectCount();
        int failureCount = previous == null ? 0 : previous.failureCount();
        String lastError = previous == null ? "" : previous.lastError();
        switch (type) {
            case CONNECTED -> {
                lastConnected = now;
                connectCount++;
            }
            case DISCONNECTED -> lastDisconnected = now;
            case REFUSED_NO_SLOT, FAILED, GAVE_UP -> {
                failureCount++;
                lastError = detailText.isEmpty() ? type.name() : detailText;
            }
            default -> {
                // no counters
            }
        }
        String summaryEsp = espText.isEmpty() && previous != null ? previous.esp() : espText;
        summaries.put(address, new Summary(address, type, summaryEsp, now, lastConnected, lastDisconnected,
                connectCount, failureCount, lastError));
    }

    /**
     * @return the recent events, newest first
     */
    public synchronized List<Event> getEvents() {
        return new ArrayList<>(events);
    }

    /**
     * @param sinceMillis epoch milliseconds
     * @return the summaries of devices with an event since the given time, most recent first
     */
    public synchronized List<Summary> getSummaries(long sinceMillis) {
        return summaries.values().stream().filter(s -> s.lastEvent() >= sinceMillis)
                .sorted((a, b) -> Long.compare(b.lastEvent(), a.lastEvent())).toList();
    }

    /**
     * @param address device MAC address
     * @return the summary, or {@code null}
     */
    public synchronized @Nullable Summary getSummary(String address) {
        return summaries.get(address);
    }
}
