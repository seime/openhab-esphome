package no.seime.openhab.binding.esphome.internal.bluetooth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.bluetooth.BluetoothDevice.ConnectionState;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.BridgeBuilder;

import io.esphome.api.BluetoothConnectionsFreeResponse;
import io.esphome.api.BluetoothDeviceConnectionResponse;
import io.esphome.api.BluetoothScannerMode;
import io.esphome.api.BluetoothScannerSetModeRequest;
import io.esphome.api.BluetoothScannerState;
import io.esphome.api.BluetoothScannerStateResponse;
import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.MonitoredCompositeExecutorService;
import no.seime.openhab.binding.esphome.internal.bluetooth.BluetoothConnectionHistory.EventType;
import no.seime.openhab.binding.esphome.internal.bluetooth.ESPHomeBluetoothProxyHandler.ConnectionCandidate;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

public class ESPHomeBluetoothProxyHandlerTest {

    private static final long ADDRESS = 0x00005E005301L;

    private final ThingRegistry thingRegistry = mock(ThingRegistry.class);
    private final Bridge bridge = mock(Bridge.class);
    private final List<Thing> things = new java.util.ArrayList<>();
    private ESPHomeBluetoothProxyHandler proxy;
    private ESPHomeHandler espA;
    private ESPHomeHandler espB;
    private ESPHomeHandler espC;

    @BeforeEach
    void setUp() {
        when(bridge.getUID()).thenReturn(new ThingUID("bluetooth:esphome:proxy"));
        when(bridge.getLabel()).thenReturn("ESPHome proxy");
        when(bridge.getStatus()).thenReturn(ThingStatus.ONLINE);
        when(thingRegistry.getAll()).thenAnswer(invocation -> things);
        when(thingRegistry.stream()).thenAnswer(invocation -> things.stream());
        proxy = new ESPHomeBluetoothProxyHandler(bridge, thingRegistry, mock(MonitoredCompositeExecutorService.class));
        espA = registerEsp("esphome:device:a");
        espB = registerEsp("esphome:device:b");
        espC = registerEsp("esphome:device:c");
    }

    private ESPHomeHandler registerEsp(String uid) {
        ThingUID thingUID = new ThingUID(uid);
        ESPHomeHandler handler = mock(ESPHomeHandler.class);
        Thing thing = mock(Thing.class);
        when(thing.getUID()).thenReturn(thingUID);
        when(thing.getHandler()).thenReturn(handler);
        when(thing.getThingTypeUID()).thenReturn(BindingConstants.THING_TYPE_DEVICE);
        when(thing.getLabel()).thenReturn("ESP " + thingUID.getId());
        when(thing.isEnabled()).thenReturn(true);
        when(thing.getStatus()).thenReturn(ThingStatus.ONLINE);
        when(thing.getConfiguration())
                .thenReturn(new Configuration(Map.of(BindingConstants.CONFIG_ENABLE_BLUETOOTH_PROXY, true)));
        when(handler.getThing()).thenReturn(thing);
        when(handler.isBluetoothProxyStarted()).thenReturn(true);
        when(thingRegistry.get(thingUID)).thenReturn(thing);
        things.add(thing);
        return handler;
    }

    private List<ESPHomeHandler> candidateHandlers() {
        return proxy.getConnectionCandidates(ADDRESS).stream().map(ConnectionCandidate::handler).toList();
    }

    private void freeSlots(ESPHomeHandler esp, int free) {
        proxy.handleBluetoothMessage(BluetoothConnectionsFreeResponse.newBuilder().setFree(free).setLimit(3).build(),
                esp);
    }

    @Test
    void candidatesAreStrongestFirstAndWithinRssiSpread() {
        proxy.updateDeviceLocation(ADDRESS, -58, espB);
        proxy.updateDeviceLocation(ADDRESS, -50, espA);
        proxy.updateDeviceLocation(ADDRESS, -65, espC);

        assertEquals(List.of(espA, espB), candidateHandlers());
    }

    @Test
    void espsHearingTheDeviceEquallyStrongAreBothCandidates() {
        proxy.updateDeviceLocation(ADDRESS, -60, espA);
        proxy.updateDeviceLocation(ADDRESS, -60, espB);

        assertEquals(2, candidateHandlers().size());
    }

    @Test
    void strongestEspIsACandidateEvenWithWeakSignal() {
        proxy.updateDeviceLocation(ADDRESS, -95, espA);
        proxy.updateDeviceLocation(ADDRESS, -97, espB);

        assertEquals(List.of(espA), candidateHandlers());
    }

    @Test
    void espWithoutRunningProxyIsNoCandidate() {
        proxy.updateDeviceLocation(ADDRESS, -50, espA);
        proxy.updateDeviceLocation(ADDRESS, -75, espB);
        when(espA.isBluetoothProxyStarted()).thenReturn(false);

        // espB is more than the allowed spread weaker than espA, but the strongest of the usable ESPs
        assertEquals(List.of(espB), candidateHandlers());

        when(espB.isBluetoothProxyStarted()).thenReturn(false);
        assertTrue(candidateHandlers().isEmpty());

        when(espA.isBluetoothProxyStarted()).thenReturn(true);
        assertEquals(List.of(espA), candidateHandlers());
    }

    private void failConnects(ESPHomeHandler esp, int times) {
        for (int i = 0; i < times; i++) {
            proxy.recordConnectFailure(ADDRESS, esp, esp.getConnectionGeneration());
        }
    }

    @Test
    void repeatedlyFailingEspComesLastUntilThePenaltyIsOver() {
        Instant start = Instant.parse("2026-12-27T20:00:00Z");
        proxy.setClock(Clock.fixed(start, ZoneOffset.UTC));
        proxy.updateDeviceLocation(ADDRESS, -50, espA);
        proxy.updateDeviceLocation(ADDRESS, -55, espB);

        failConnects(espA, ESPHomeBluetoothProxyHandler.MAX_CONNECT_FAILURES - 1);
        assertEquals(List.of(espA, espB), candidateHandlers());

        failConnects(espA, 1);
        assertEquals(List.of(espB, espA), candidateHandlers());

        proxy.setClock(Clock.fixed(start.plus(ESPHomeBluetoothProxyHandler.CONNECT_FAILURE_PENALTY), ZoneOffset.UTC));
        assertEquals(List.of(espA, espB), candidateHandlers());

        // Still failing: one more failure is enough
        failConnects(espA, 1);
        assertEquals(List.of(espB, espA), candidateHandlers());
    }

    @Test
    void weakerEspTakesOverFromRepeatedlyFailingEsp() {
        proxy.updateDeviceLocation(ADDRESS, -50, espA);
        proxy.updateDeviceLocation(ADDRESS, -75, espB);
        assertEquals(List.of(espA), candidateHandlers());

        failConnects(espA, ESPHomeBluetoothProxyHandler.MAX_CONNECT_FAILURES);

        assertEquals(List.of(espB, espA), candidateHandlers());
    }

    @Test
    void onlyEspStaysACandidateWhenFailingRepeatedly() {
        proxy.updateDeviceLocation(ADDRESS, -50, espA);

        failConnects(espA, ESPHomeBluetoothProxyHandler.MAX_CONNECT_FAILURES);

        assertEquals(List.of(espA), candidateHandlers());
    }

    @Test
    void connectFailuresOnlyCountForTheDeviceThatFailed() {
        long otherAddress = 0x112233445566L;
        proxy.updateDeviceLocation(otherAddress, -50, espA);
        proxy.updateDeviceLocation(otherAddress, -55, espB);

        failConnects(espA, ESPHomeBluetoothProxyHandler.MAX_CONNECT_FAILURES);

        assertEquals(List.of(espA, espB),
                proxy.getConnectionCandidates(otherAddress).stream().map(ConnectionCandidate::handler).toList());
    }

    @Test
    void successOrNewApiConnectionClearsConnectFailures() {
        proxy.updateDeviceLocation(ADDRESS, -50, espA);
        proxy.updateDeviceLocation(ADDRESS, -55, espB);

        failConnects(espA, ESPHomeBluetoothProxyHandler.MAX_CONNECT_FAILURES);
        proxy.recordConnectSuccess(ADDRESS, espA);
        assertEquals(List.of(espA, espB), candidateHandlers());

        failConnects(espA, ESPHomeBluetoothProxyHandler.MAX_CONNECT_FAILURES);
        proxy.handleESPHomeHandlerDisconnected(espA, 2);
        assertEquals(List.of(espA, espB), candidateHandlers());
    }

    @Test
    void connectFailuresEndWithTheApiConnectionEvenBeforeItsCleanup() {
        proxy.updateDeviceLocation(ADDRESS, -50, espA);
        proxy.updateDeviceLocation(ADDRESS, -55, espB);
        when(espA.getConnectionGeneration()).thenReturn(1L);
        failConnects(espA, ESPHomeBluetoothProxyHandler.MAX_CONNECT_FAILURES);
        assertEquals(List.of(espB, espA), candidateHandlers());

        // espA lost the connection (generation 2) and reconnected (3) before the cleanup ran
        when(espA.getConnectionGeneration()).thenReturn(3L);
        assertEquals(List.of(espA, espB), candidateHandlers());

        // a connect sent on the lost connection does not count, new failures are counted from zero
        proxy.recordConnectFailure(ADDRESS, espA, 1);
        failConnects(espA, ESPHomeBluetoothProxyHandler.MAX_CONNECT_FAILURES - 1);
        assertEquals(List.of(espA, espB), candidateHandlers());
        failConnects(espA, 1);
        assertEquals(List.of(espB, espA), candidateHandlers());

        // the late cleanup keeps what belongs to the new connection
        proxy.handleESPHomeHandlerDisconnected(espA, 2);
        assertEquals(List.of(espB, espA), candidateHandlers());
    }

    @Test
    void unknownDeviceHasNoCandidates() {
        assertTrue(proxy.getConnectionCandidates(ADDRESS).isEmpty());
    }

    @Test
    void freeSlotsAreUnknownUntilTheEspReportsThem() {
        proxy.updateDeviceLocation(ADDRESS, -50, espA);

        assertEquals(ConnectionCandidate.UNKNOWN_FREE_SLOTS, proxy.getConnectionCandidates(ADDRESS).get(0).freeSlots());

        freeSlots(espA, 0);
        assertFalse(proxy.getConnectionCandidates(ADDRESS).get(0).mayHaveFreeSlot());
    }

    @Test
    void reservingASlotLowersTheFreeCount() {
        proxy.updateDeviceLocation(ADDRESS, -50, espA);
        freeSlots(espA, 1);

        proxy.reserveConnectionSlot(espA);

        assertEquals(0, proxy.getConnectionCandidates(ADDRESS).get(0).freeSlots());
    }

    @Test
    void refusedConnectMarksEspFull() {
        proxy.updateDeviceLocation(ADDRESS, -50, espA);

        proxy.markNoFreeConnectionSlot(espA);

        assertEquals(0, proxy.getConnectionCandidates(ADDRESS).get(0).freeSlots());
        freeSlots(espA, 2);
        assertEquals(2, proxy.getConnectionCandidates(ADDRESS).get(0).freeSlots());
    }

    @Test
    void disconnectedEspReleasesItsBleConnections() {
        proxy.updateDeviceLocation(ADDRESS, -50, espA);
        ESPHomeBluetoothDevice device = proxy.getDevice(BluetoothAddressUtil.createAddress(ADDRESS));
        assertTrue(device.connect());
        device.handleConnectionsMessage(BluetoothDeviceConnectionResponse.newBuilder().setAddress(ADDRESS)
                .setConnected(true).setMtu(23).build(), espA);
        assertEquals(ConnectionState.CONNECTED, device.getConnectionState());
        // while bound to espA, a connect is refused
        assertFalse(device.connect());

        proxy.handleESPHomeHandlerDisconnected(espA, 2);

        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        assertTrue(device.connect());
    }

    @Test
    void lateDisconnectCleanupKeepsConnectionsMadeAfterReconnect() {
        // espA lost connection generation 1 (now 2), reconnected (3) and the device connected through it
        when(espA.getConnectionGeneration()).thenReturn(3L);
        ESPHomeBluetoothDevice device = connectedDevice(espA);

        proxy.handleESPHomeHandlerDisconnected(espA, 2);

        assertEquals(ConnectionState.CONNECTED, device.getConnectionState());
        assertFalse(device.connect());
    }

    @Test
    void lateDisconnectCleanupKeepsResubscribedEspListed() throws Exception {
        when(espA.listenForBLEAdvertisements(proxy)).thenReturn(true);
        pollEsps();
        assertTrue(listedEsps().contains(espA));

        // espA reconnected and was subscribed again before the cleanup of the lost connection ran
        when(espA.isBluetoothProxyStarted()).thenReturn(true);
        proxy.handleESPHomeHandlerDisconnected(espA, 2);
        assertTrue(listedEsps().contains(espA));

        when(espA.isBluetoothProxyStarted()).thenReturn(false);
        proxy.handleESPHomeHandlerDisconnected(espA, 2);
        assertFalse(listedEsps().contains(espA));
    }

    @Test
    void espIsOnlyListedOnceSubscribed() throws Exception {
        // e.g. the ESP disconnected after the poll saw it ONLINE
        when(espA.listenForBLEAdvertisements(proxy)).thenReturn(false);
        pollEsps();
        assertFalse(listedEsps().contains(espA));

        when(espA.listenForBLEAdvertisements(proxy)).thenReturn(true);
        pollEsps();
        assertTrue(listedEsps().contains(espA));
    }

    private ESPHomeBluetoothDevice connectedDevice(ESPHomeHandler esp) {
        proxy.updateDeviceLocation(ADDRESS, -50, esp);
        ESPHomeBluetoothDevice device = proxy.getDevice(BluetoothAddressUtil.createAddress(ADDRESS));
        assertTrue(device.connect());
        device.handleConnectionsMessage(BluetoothDeviceConnectionResponse.newBuilder().setAddress(ADDRESS)
                .setConnected(true).setMtu(23).build(), esp);
        assertEquals(ConnectionState.CONNECTED, device.getConnectionState());
        return device;
    }

    private void pollEsps() throws Exception {
        Method poll = ESPHomeBluetoothProxyHandler.class.getDeclaredMethod("updateESPHomeDeviceList");
        poll.setAccessible(true);
        poll.invoke(proxy);
    }

    @SuppressWarnings("unchecked")
    private List<ESPHomeHandler> listedEsps() throws Exception {
        Field field = ESPHomeBluetoothProxyHandler.class.getDeclaredField("espHomeHandlers");
        field.setAccessible(true);
        return (List<ESPHomeHandler>) field.get(proxy);
    }

    private Thing bluetoothThing(String uid, String address) {
        Thing thing = mock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID(uid));
        when(thing.getBridgeUID()).thenReturn(new ThingUID("bluetooth:esphome:proxy"));
        when(thing.getLabel()).thenReturn("Geberit WC");
        when(thing.getStatus()).thenReturn(ThingStatus.ONLINE);
        when(thing.getConfiguration()).thenReturn(new Configuration(Map.of("address", address)));
        when(thing.getThingTypeUID()).thenReturn(new org.openhab.core.thing.ThingTypeUID("bluetooth:duofresh"));
        things.add(thing);
        return thing;
    }

    @Test
    void snapshotShowsSlotsSightingsAndThings() {
        proxy.updateDeviceLocation(ADDRESS, -60, espA);
        proxy.updateDeviceLocation(ADDRESS, -75, espB);
        proxy.handleBluetoothMessage(BluetoothConnectionsFreeResponse.newBuilder().setFree(2).setLimit(3)
                .addAllocated(ADDRESS).addAllocated(0).addAllocated(0).build(), espA);
        bluetoothThing("bluetooth:duofresh:proxy:wc", "00:00:5E:00:53:01");

        ProxyStatusSnapshot snapshot = proxy.getStatusSnapshot();

        assertEquals("bluetooth:esphome:proxy", snapshot.proxyUid());
        ProxyStatusSnapshot.EspStatus a = snapshot.esps().stream().filter(e -> e.uid().equals("esphome:device:a"))
                .findFirst().orElseThrow();
        assertEquals(2, a.freeSlots());
        assertEquals(3, a.slotLimit());
        assertEquals(List.of("00:00:5E:00:53:01"), a.allocated(), "empty slots (address 0) are left out");
        assertEquals(1, a.devicesHeard());
        ProxyStatusSnapshot.EspStatus c = snapshot.esps().stream().filter(e -> e.uid().equals("esphome:device:c"))
                .findFirst().orElseThrow();
        assertEquals(ConnectionCandidate.UNKNOWN_FREE_SLOTS, c.freeSlots());

        ProxyStatusSnapshot.DeviceStatus device = snapshot.devices().get(0);
        assertEquals("00:00:5E:00:53:01", device.address());
        assertEquals("bluetooth:duofresh:proxy:wc", device.thingUid());
        assertEquals("Geberit WC", device.thingLabel());
        assertEquals(List.of(-60, -75), device.sightings().stream().map(ProxyStatusSnapshot.Sighting::rssi).toList());
    }

    @Test
    void snapshotLeavesOutDevicesNotSeenRecentlyUnlessConnectedRecently() {
        Instant start = Instant.parse("2026-11-28T12:00:00Z");
        proxy.setClock(Clock.fixed(start, ZoneOffset.UTC));
        proxy.updateDeviceLocation(ADDRESS, -60, espA);
        proxy.updateDeviceLocation(0xAABBCCDDEEFFL, -70, espA);
        proxy.recordConnectionEvent("AA:BB:CC:DD:EE:FF", espA, EventType.CONNECTED, null);

        proxy.setClock(Clock.fixed(start.plus(ESPHomeBluetoothProxyHandler.STATUS_SIGHTING_WINDOW).plusSeconds(1),
                ZoneOffset.UTC));
        ProxyStatusSnapshot snapshot = proxy.getStatusSnapshot();

        assertEquals(List.of("AA:BB:CC:DD:EE:FF"),
                snapshot.devices().stream().map(ProxyStatusSnapshot.DeviceStatus::address).toList());
        assertTrue(snapshot.devices().get(0).sightings().isEmpty());
        assertEquals(1, snapshot.connections().size());
        assertEquals(EventType.CONNECTED, snapshot.events().get(0).type());
    }

    private ThingHandlerCallback startWithGraceFrom(Instant start) throws Exception {
        ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
        proxy.setCallback(callback);
        proxy.setClock(Clock.fixed(start, ZoneOffset.UTC));
        Field deadline = ESPHomeBluetoothProxyHandler.class.getDeclaredField("startupDeadline");
        deadline.setAccessible(true);
        deadline.set(proxy, start.plus(ESPHomeBluetoothProxyHandler.STARTUP_GRACE));
        return callback;
    }

    private List<ThingStatus> reportedStatuses(ThingHandlerCallback callback) {
        ArgumentCaptor<ThingStatusInfo> captor = ArgumentCaptor.forClass(ThingStatusInfo.class);
        verify(callback, atLeast(0)).statusUpdated(eq(bridge), captor.capture());
        return captor.getAllValues().stream().map(ThingStatusInfo::getStatus).toList();
    }

    @Test
    void staysUnknownWhileNoEspRegisteredWithinStartupGrace() throws Exception {
        things.clear();
        Instant start = Instant.parse("2026-12-09T12:00:00Z");
        ThingHandlerCallback callback = startWithGraceFrom(start);

        pollEsps();
        proxy.setClock(
                Clock.fixed(start.plus(ESPHomeBluetoothProxyHandler.STARTUP_GRACE).minusSeconds(1), ZoneOffset.UTC));
        pollEsps();
        assertEquals(List.of(), reportedStatuses(callback));

        proxy.setClock(Clock.fixed(start.plus(ESPHomeBluetoothProxyHandler.STARTUP_GRACE), ZoneOffset.UTC));
        pollEsps();
        assertEquals(List.of(ThingStatus.OFFLINE), reportedStatuses(callback));
    }

    @Test
    void goesOnlineWhenFirstEspRegistersAndOfflineAtOnceWhenAllAreLost() throws Exception {
        Instant start = Instant.parse("2026-12-09T12:00:00Z");
        ThingHandlerCallback callback = startWithGraceFrom(start);
        when(espA.listenForBLEAdvertisements(proxy)).thenReturn(true);
        things.removeIf(thing -> !thing.getUID().equals(espA.getThing().getUID()));

        pollEsps();
        assertEquals(List.of(ThingStatus.ONLINE), reportedStatuses(callback));
        verify(callback).stateUpdated(any(), eq(new DecimalType(1)));

        when(espA.getThing().getStatus()).thenReturn(ThingStatus.OFFLINE);
        pollEsps();
        assertEquals(List.of(ThingStatus.ONLINE, ThingStatus.OFFLINE), reportedStatuses(callback));
        verify(callback).stateUpdated(any(), eq(new DecimalType(0)));
    }

    @Test
    void initializeStartsUnknownWithChannelAndGoesOfflineWhenNoEspRegistersInTime() throws Exception {
        things.clear();
        Bridge realBridge = BridgeBuilder
                .create(BindingConstants.THING_TYPE_BLE_PROXY, new ThingUID("bluetooth:esphome:proxy")).build();
        MonitoredCompositeExecutorService executor = mock(MonitoredCompositeExecutorService.class);
        ScheduledFuture<?> registrationFuture = mock(ScheduledFuture.class);
        doReturn(registrationFuture).when(executor).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(),
                any(TimeUnit.class));
        ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
        proxy = new ESPHomeBluetoothProxyHandler(realBridge, thingRegistry, executor);
        proxy.setCallback(callback);
        Instant start = Instant.parse("2026-12-09T12:00:00Z");
        proxy.setClock(Clock.fixed(start, ZoneOffset.UTC));

        proxy.initialize();
        try {
            assertEquals(List.of(ThingStatus.UNKNOWN), statusesOf(callback));
            assertNotNull(proxy.getThing().getChannel(ESPHomeBluetoothProxyHandler.CHANNEL_PROXY_COUNT));
            verify(executor).scheduleWithFixedDelay(any(Runnable.class), eq(0L), eq(5L), eq(TimeUnit.SECONDS));

            proxy.setClock(Clock.fixed(start.plus(ESPHomeBluetoothProxyHandler.STARTUP_GRACE).minusSeconds(1),
                    ZoneOffset.UTC));
            pollEsps();
            assertEquals(List.of(ThingStatus.UNKNOWN), statusesOf(callback));

            proxy.setClock(Clock.fixed(start.plus(ESPHomeBluetoothProxyHandler.STARTUP_GRACE), ZoneOffset.UTC));
            pollEsps();
            assertEquals(List.of(ThingStatus.UNKNOWN, ThingStatus.OFFLINE), statusesOf(callback));
        } finally {
            proxy.dispose();
        }
    }

    private List<ThingStatus> statusesOf(ThingHandlerCallback callback) {
        ArgumentCaptor<ThingStatusInfo> captor = ArgumentCaptor.forClass(ThingStatusInfo.class);
        verify(callback, atLeast(0)).statusUpdated(any(), captor.capture());
        return captor.getAllValues().stream().map(ThingStatusInfo::getStatus).toList();
    }

    private static final BluetoothScannerSetModeRequest SET_ACTIVE = BluetoothScannerSetModeRequest.newBuilder()
            .setMode(BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_ACTIVE).build();
    private static final BluetoothScannerSetModeRequest SET_PASSIVE = BluetoothScannerSetModeRequest.newBuilder()
            .setMode(BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_PASSIVE).build();

    private void scanner(ESPHomeHandler esp, BluetoothScannerMode mode, BluetoothScannerMode configuredMode) {
        proxy.handleBluetoothMessage(BluetoothScannerStateResponse.newBuilder()
                .setState(BluetoothScannerState.BLUETOOTH_SCANNER_STATE_RUNNING).setMode(mode)
                .setConfiguredMode(configuredMode).build(), esp);
    }

    private void listAll() throws Exception {
        for (ESPHomeHandler esp : List.of(espA, espB, espC)) {
            when(esp.listenForBLEAdvertisements(proxy)).thenReturn(true);
        }
        pollEsps();
    }

    @Test
    void discoveryScanSwitchesPassiveEspsToActiveAndBack() throws Exception {
        when(espA.supportsBluetoothScannerMode()).thenReturn(true);
        when(espB.supportsBluetoothScannerMode()).thenReturn(true);
        listAll();
        scanner(espA, BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_PASSIVE,
                BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_PASSIVE);
        scanner(espB, BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_ACTIVE,
                BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_ACTIVE);

        proxy.scanStart();

        verify(espA).sendBluetoothCommand(SET_ACTIVE);
        verify(espB, never()).sendBluetoothCommand(any(BluetoothScannerSetModeRequest.class));
        verify(espC, never()).sendBluetoothCommand(any(BluetoothScannerSetModeRequest.class));

        proxy.scanStop();

        verify(espA).sendBluetoothCommand(SET_PASSIVE);
        verify(espB, never()).sendBluetoothCommand(any(BluetoothScannerSetModeRequest.class));
        verify(espC, never()).sendBluetoothCommand(any(BluetoothScannerSetModeRequest.class));
    }

    @Test
    void espRegisteringDuringDiscoveryScanIsSwitchedToActive() throws Exception {
        when(espA.supportsBluetoothScannerMode()).thenReturn(true);
        proxy.scanStart();

        listAll();

        verify(espA).sendBluetoothCommand(SET_ACTIVE);
    }

    @Test
    void espOfflineWhenDiscoveryScanStopsIsReturnedWhenBack() throws Exception {
        when(espA.supportsBluetoothScannerMode()).thenReturn(true);
        listAll();
        proxy.scanStart();
        verify(espA).sendBluetoothCommand(SET_ACTIVE);

        when(espA.getThing().getStatus()).thenReturn(ThingStatus.OFFLINE);
        pollEsps();
        proxy.scanStop();
        verify(espA, never()).sendBluetoothCommand(SET_PASSIVE);

        when(espA.getThing().getStatus()).thenReturn(ThingStatus.ONLINE);
        pollEsps();
        verify(espA).sendBluetoothCommand(SET_PASSIVE);

        clearInvocations(espA);
        when(espA.getThing().getStatus()).thenReturn(ThingStatus.OFFLINE);
        pollEsps();
        when(espA.getThing().getStatus()).thenReturn(ThingStatus.ONLINE);
        pollEsps();
        verify(espA, never()).sendBluetoothCommand(any(BluetoothScannerSetModeRequest.class));
    }

    @Test
    void snapshotShowsScannerState() {
        proxy.handleBluetoothMessage(BluetoothScannerStateResponse.newBuilder()
                .setState(BluetoothScannerState.BLUETOOTH_SCANNER_STATE_FAILED)
                .setMode(BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_ACTIVE)
                .setConfiguredMode(BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_PASSIVE).build(), espA);

        ProxyStatusSnapshot snapshot = proxy.getStatusSnapshot();

        ProxyStatusSnapshot.EspStatus a = snapshot.esps().stream().filter(e -> e.uid().equals("esphome:device:a"))
                .findFirst().orElseThrow();
        assertEquals("failed", a.scannerState());
        assertEquals("active", a.scannerMode());
        assertEquals("passive", a.scannerConfiguredMode());
        ProxyStatusSnapshot.EspStatus b = snapshot.esps().stream().filter(e -> e.uid().equals("esphome:device:b"))
                .findFirst().orElseThrow();
        assertEquals("", b.scannerState());
    }

    @Test
    void espLeftActiveOutsideADiscoveryScanIsReturnedToConfiguredMode() {
        scanner(espA, BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_ACTIVE,
                BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_PASSIVE);

        verify(espA).sendBluetoothCommand(SET_PASSIVE);
    }

    @Test
    void espActiveDuringADiscoveryScanIsLeftActive() {
        proxy.scanStart();

        scanner(espA, BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_ACTIVE,
                BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_PASSIVE);

        verify(espA, never()).sendBluetoothCommand(SET_PASSIVE);
    }
}
