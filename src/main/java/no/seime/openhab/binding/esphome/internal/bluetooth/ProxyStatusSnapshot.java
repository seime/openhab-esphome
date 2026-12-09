package no.seime.openhab.binding.esphome.internal.bluetooth;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;

import no.seime.openhab.binding.esphome.internal.bluetooth.BluetoothConnectionHistory.Event;
import no.seime.openhab.binding.esphome.internal.bluetooth.BluetoothConnectionHistory.Summary;

/**
 * Point-in-time view of one ESPHome Bluetooth proxy bridge for the status page. Times are epoch milliseconds; empty
 * strings mean "unknown" or "none".
 *
 * @param proxyUid UID of the proxy bridge Thing
 * @param proxyLabel label of the proxy bridge Thing
 * @param proxyStatus status of the proxy bridge Thing
 * @param generatedAt when the snapshot was taken
 * @param esps ESPHome devices with Bluetooth proxy enabled
 * @param devices Bluetooth devices seen recently or connected recently
 * @param connections connection summaries per device, most recent first
 * @param events recent connection events, newest first
 */
@NonNullByDefault
public record ProxyStatusSnapshot(String proxyUid, String proxyLabel, String proxyStatus, long generatedAt,
        List<EspStatus> esps, List<DeviceStatus> devices, List<Summary> connections, List<Event> events) {

    /**
     * @param uid ESPHome Thing UID
     * @param label ESPHome Thing label
     * @param status ESPHome Thing status
     * @param proxyActive true if the proxy receives advertisements from this ESP
     * @param freeSlots free connection slots,
     *            {@link ESPHomeBluetoothProxyHandler.ConnectionCandidate#UNKNOWN_FREE_SLOTS}
     *            if unknown
     * @param slotLimit connection slots in total, 0 if unknown
     * @param slotsUpdated when the slot counts were last reported or changed, 0 if never
     * @param allocated addresses holding a connection slot on this ESP
     * @param devicesHeard number of devices this ESP heard recently
     * @param scannerState Bluetooth scanner state, e.g. "running" or "failed"; empty if not reported
     * @param scannerMode mode the scanner uses now, "active" or "passive"; empty if not reported
     * @param scannerConfiguredMode mode set in the ESP's configuration; empty if not reported
     */
    public record EspStatus(String uid, String label, String status, boolean proxyActive, int freeSlots, int slotLimit,
            long slotsUpdated, List<String> allocated, int devicesHeard, String scannerState, String scannerMode,
            String scannerConfiguredMode) {
    }

    /**
     * @param esp ESPHome Thing UID
     * @param rssi signal strength in dBm
     * @param lastSeen when the ESP last heard the device
     */
    public record Sighting(String esp, int rssi, long lastSeen) {
    }

    /**
     * @param address MAC address
     * @param name advertised or GATT name
     * @param manufacturerId Bluetooth company identifier, -1 if unknown
     * @param manufacturer company name
     * @param thingUid UID of the openHAB Thing using this device
     * @param thingLabel label of that Thing
     * @param thingStatus status of that Thing
     * @param connectionState openHAB connection state of the device
     * @param connectedVia ESP the device is bound to while connecting or connected
     * @param sightings signal strength per ESP, strongest first
     */
    public record DeviceStatus(String address, String name, int manufacturerId, String manufacturer, String thingUid,
            String thingLabel, String thingStatus, String connectionState, String connectedVia,
            List<Sighting> sightings) {
    }
}
