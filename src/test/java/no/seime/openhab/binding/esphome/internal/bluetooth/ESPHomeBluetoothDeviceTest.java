package no.seime.openhab.binding.esphome.internal.bluetooth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.binding.bluetooth.BluetoothAdapter;
import org.openhab.binding.bluetooth.BluetoothAddress;
import org.openhab.binding.bluetooth.BluetoothCharacteristic;
import org.openhab.binding.bluetooth.BluetoothDescriptor;
import org.openhab.binding.bluetooth.BluetoothDevice.ConnectionState;
import org.openhab.binding.bluetooth.BluetoothDeviceListener;
import org.openhab.binding.bluetooth.notification.BluetoothConnectionStatusNotification;
import org.openhab.binding.bluetooth.notification.BluetoothScanNotification;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;

import com.google.protobuf.GeneratedMessage;

import io.esphome.api.BluetoothDeviceConnectionResponse;
import io.esphome.api.BluetoothDeviceRequest;
import io.esphome.api.BluetoothDeviceRequestType;
import io.esphome.api.BluetoothGATTGetServicesDoneResponse;
import io.esphome.api.BluetoothGATTGetServicesRequest;
import no.seime.openhab.binding.esphome.internal.bluetooth.BluetoothConnectionHistory.EventType;
import no.seime.openhab.binding.esphome.internal.bluetooth.ESPHomeBluetoothProxyHandler.ConnectionCandidate;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

public class ESPHomeBluetoothDeviceTest {

    private ESPHomeBluetoothProxyHandler proxyHandler;
    private ESPHomeHandler espA;
    private ESPHomeHandler espB;
    private ESPHomeBluetoothDevice device;
    private final List<ConnectionState> notifiedStates = new ArrayList<>();
    private boolean servicesDiscovered;

    private final List<Runnable> scheduledTimeouts = new ArrayList<>();
    private final List<ScheduledFuture<?>> scheduledFutures = new ArrayList<>();
    private final List<Long> scheduledDelaysMillis = new ArrayList<>();

    @BeforeEach
    void setUp() {
        proxyHandler = mock(ESPHomeBluetoothProxyHandler.class);
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
            scheduledTimeouts.add(invocation.getArgument(0));
            scheduledDelaysMillis.add(invocation.<TimeUnit> getArgument(2).toMillis(invocation.<Long> getArgument(1)));
            ScheduledFuture<?> future = mock(ScheduledFuture.class);
            scheduledFutures.add(future);
            return future;
        });
        when(proxyHandler.getScheduler()).thenReturn(scheduler);
        espA = mockEspHandler("esphome:device:a");
        espB = mockEspHandler("esphome:device:b");
        device = new ESPHomeBluetoothDevice(proxyHandler, new BluetoothAddress("00:00:5E:00:53:03"));
        device.addListener(new RecordingListener());
    }

    private static ESPHomeHandler mockEspHandler(String uid) {
        ESPHomeHandler handler = mock(ESPHomeHandler.class);
        Thing thing = mock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID(uid));
        when(handler.getThing()).thenReturn(thing);
        when(handler.isBluetoothProxyStarted()).thenReturn(true);
        return handler;
    }

    /** Stubs the candidate ESPs, strongest first, with an unknown number of free slots. */
    private void candidates(ESPHomeHandler... esps) {
        List<ConnectionCandidate> list = new ArrayList<>();
        int rssi = -50;
        for (ESPHomeHandler esp : esps) {
            list.add(new ConnectionCandidate(esp, rssi--, ConnectionCandidate.UNKNOWN_FREE_SLOTS));
        }
        when(proxyHandler.getConnectionCandidates(anyLong())).thenReturn(list);
    }

    private void refuseConnect(ESPHomeHandler esp, int error) {
        device.handleConnectionsMessage(BluetoothDeviceConnectionResponse.newBuilder()
                .setAddress(device.getAddressAsLong()).setConnected(false).setError(error).build(), esp);
    }

    private static boolean isConnectRequest(GeneratedMessage message) {
        return message instanceof BluetoothDeviceRequest request && request
                .getRequestType() == BluetoothDeviceRequestType.BLUETOOTH_DEVICE_REQUEST_TYPE_CONNECT_V3_WITHOUT_CACHE;
    }

    private void connectVia(ESPHomeHandler esp) {
        candidates(esp);
        assertTrue(device.connect());
        device.handleConnectionsMessage(BluetoothDeviceConnectionResponse.newBuilder()
                .setAddress(device.getAddressAsLong()).setConnected(true).setMtu(247).build(), esp);
    }

    @Test
    void staysConnectedDuringServiceDiscovery() {
        connectVia(espA);
        assertEquals(ConnectionState.CONNECTED, device.getConnectionState());

        assertTrue(device.discoverServices());
        verify(espA).sendBluetoothCommand(any(BluetoothGATTGetServicesRequest.class));
        assertEquals(ConnectionState.CONNECTED, device.getConnectionState());

        device.handleGattServicesDoneMessage(BluetoothGATTGetServicesDoneResponse.getDefaultInstance());
        assertTrue(servicesDiscovered);
        assertEquals(ConnectionState.CONNECTED, device.getConnectionState());
        assertFalse(notifiedStates.contains(ConnectionState.DISCOVERING),
                "DISCOVERING must not be reported for GATT service discovery: " + notifiedStates);
    }

    @Test
    void connectIsRecordedAsSuccess() {
        connectVia(espA);

        verify(proxyHandler).recordConnectSuccess(device.getAddressAsLong(), espA);
        verify(proxyHandler, never()).recordConnectFailure(anyLong(), any(), anyLong());
    }

    @Test
    void refusesConnectWhileBoundToAnotherEsp() {
        connectVia(espA);
        device.discoverServices();

        // A different ESP is now nearest; a second connect must not open a parallel link via it.
        candidates(espB);
        assertFalse(device.connect());
        verify(espB, never()).sendBluetoothCommand(any(GeneratedMessage.class));
    }

    @Test
    void refusesConnectWhileDisconnectIsPending() {
        connectVia(espA);
        assertTrue(device.disconnect());
        assertEquals(ConnectionState.DISCONNECTING, device.getConnectionState());

        candidates(espB);
        assertFalse(device.connect());
        verify(espB, never()).sendBluetoothCommand(any(GeneratedMessage.class));
    }

    @Test
    void allowsReconnectViaAnotherEspAfterDisconnectConfirmed() {
        connectVia(espA);
        device.disconnect();
        device.handleConnectionsMessage(BluetoothDeviceConnectionResponse.newBuilder()
                .setAddress(device.getAddressAsLong()).setConnected(false).build(), espA);
        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());

        candidates(espB);
        assertTrue(device.connect());
        verify(espB).sendBluetoothCommand(BluetoothDeviceRequest.newBuilder().setAddress(device.getAddressAsLong())
                .setAddressType(0).setHasAddressType(true)
                .setRequestType(BluetoothDeviceRequestType.BLUETOOTH_DEVICE_REQUEST_TYPE_CONNECT_V3_WITHOUT_CACHE)
                .build());
    }

    @Test
    void allowsReconnectAfterEspWentOffline() {
        connectVia(espA);
        device.handleESPHomeHandlerLost(espA, 0);
        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());

        candidates(espB);
        assertTrue(device.connect());
    }

    @Test
    void lostEspOnlyReleasesALinkThroughIt() {
        connectVia(espA);

        device.handleESPHomeHandlerLost(espB, Long.MAX_VALUE);

        assertNotEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        verify(proxyHandler, never()).unlinkDevice(device);
    }

    @Test
    void lostConnectionDoesNotReleaseALinkMadeOnANewerConnection() {
        // the device was linked anew after espA reconnected, after the proxy picked it for release
        when(proxyHandler.linkDevice(device, espA)).thenReturn(3L);
        connectVia(espA);

        device.handleESPHomeHandlerLost(espA, 2);

        assertNotEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        verify(proxyHandler, never()).unlinkDevice(device);

        device.handleESPHomeHandlerLost(espA, 3);
        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        verify(proxyHandler).unlinkDevice(device);
    }

    private void fireLastTimeout() {
        assertFalse(scheduledTimeouts.isEmpty(), "no timeout was scheduled");
        scheduledTimeouts.get(scheduledTimeouts.size() - 1).run();
    }

    private static boolean isDisconnectRequest(GeneratedMessage message) {
        return message instanceof BluetoothDeviceRequest request
                && request.getRequestType() == BluetoothDeviceRequestType.BLUETOOTH_DEVICE_REQUEST_TYPE_DISCONNECT;
    }

    @Test
    void connectTimeoutUsesDefaultDelay() {
        candidates(espA);
        device.connect();
        assertEquals(List.of(ESPHomeBluetoothDevice.DEFAULT_STATE_TIMEOUT_MILLIS), scheduledDelaysMillis);
    }

    @Test
    void releasesConnectionWhenEspNeverAnswersConnect() {
        candidates(espA);
        assertTrue(device.connect());
        assertEquals(ConnectionState.CONNECTING, device.getConnectionState());

        fireLastTimeout();

        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        assertEquals(ConnectionState.DISCONNECTED, notifiedStates.get(notifiedStates.size() - 1));
        verify(espA).sendBluetoothCommand(argThat(ESPHomeBluetoothDeviceTest::isDisconnectRequest));
        verify(proxyHandler).unlinkDevice(device);
        verify(proxyHandler).recordConnectFailure(device.getAddressAsLong(), espA, 0);

        // No longer bound, so the next attempt may use another ESP.
        candidates(espB);
        assertTrue(device.connect());
    }

    @Test
    void releasesConnectionWhenEspNeverAnswersDisconnect() {
        connectVia(espA);
        assertTrue(device.disconnect());

        fireLastTimeout();

        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        candidates(espB);
        assertTrue(device.connect());
    }

    @Test
    void repeatedDisconnectsDoNotPostponeTheDisconnectTimeout() {
        connectVia(espA);
        assertTrue(device.disconnect());
        int timeoutsAfterFirstDisconnect = scheduledTimeouts.size();
        Runnable disconnectTimeout = scheduledTimeouts.get(timeoutsAfterFirstDisconnect - 1);

        // A thing handler retrying faster than the timeout calls disconnect() again after every refused connect
        candidates(espB);
        for (int i = 0; i < 5; i++) {
            assertFalse(device.connect());
            assertTrue(device.disconnect());
        }

        assertEquals(timeoutsAfterFirstDisconnect, scheduledTimeouts.size(), "the pending timeout must be kept");
        verify(espA, times(1)).sendBluetoothCommand(argThat(ESPHomeBluetoothDeviceTest::isDisconnectRequest));

        disconnectTimeout.run();

        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        assertTrue(device.connect());
    }

    @Test
    void timeoutIsCancelledAndIgnoredOnceEspAnswers() {
        connectVia(espA);
        verify(scheduledFutures.get(0)).cancel(false);

        // Even if the cancelled task still runs (race), it must not tear down the live connection.
        scheduledTimeouts.get(0).run();

        assertEquals(ConnectionState.CONNECTED, device.getConnectionState());
        verify(espA, never()).sendBluetoothCommand(argThat(ESPHomeBluetoothDeviceTest::isDisconnectRequest));
    }

    private class RecordingListener implements BluetoothDeviceListener {
        @Override
        public void onConnectionStateChange(BluetoothConnectionStatusNotification notification) {
            notifiedStates.add(notification.getConnectionState());
        }

        @Override
        public void onServicesDiscovered() {
            servicesDiscovered = true;
        }

        @Override
        public void onScanRecordReceived(BluetoothScanNotification notification) {
        }

        @Override
        public void onCharacteristicUpdate(BluetoothCharacteristic characteristic, byte[] value) {
        }

        @Override
        public void onDescriptorUpdate(BluetoothDescriptor descriptor, byte[] value) {
        }

        @Override
        public void onAdapterChanged(BluetoothAdapter adapter) {
        }
    }

    @Test
    void expands16BitShortUuidIntoBluetoothBaseUuid() {
        assertEquals(UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb"),
                ESPHomeBluetoothDevice.to128BitUUID(0x180D));
    }

    @Test
    void expands32BitShortUuidIntoBluetoothBaseUuid() {
        assertEquals(UUID.fromString("12345678-0000-1000-8000-00805f9b34fb"),
                ESPHomeBluetoothDevice.to128BitUUID(0x12345678L));
    }

    @Test
    void uuidFromProtoPrefersShortUuidWhenNonZero() {
        assertEquals(UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb"),
                ESPHomeBluetoothDevice.uuidFromProto(0x180D, List.of(0L, 0L)));
    }

    @Test
    void uuidFromProtoFallsBackToTwoLongsForFull128BitUuid() {
        long msb = 0x0011223344556677L;
        long lsb = 0x8899AABBCCDDEEFFL;
        assertEquals(new UUID(msb, lsb), ESPHomeBluetoothDevice.uuidFromProto(0, List.of(msb, lsb)));
    }

    @Test
    void connectSkipsEspKnownToHaveNoFreeSlot() {
        when(proxyHandler.getConnectionCandidates(anyLong()))
                .thenReturn(List.of(new ConnectionCandidate(espA, -50, 0), new ConnectionCandidate(espB, -55, 2)));

        assertTrue(device.connect());

        verify(espA, never()).sendBluetoothCommand(any(GeneratedMessage.class));
        verify(espB).sendBluetoothCommand(argThat(ESPHomeBluetoothDeviceTest::isConnectRequest));
        verify(proxyHandler).reserveConnectionSlot(espB);
    }

    @Test
    void refusedConnectFailsOverToNextEsp() {
        candidates(espA, espB);
        assertTrue(device.connect());
        // espA has no free slot now; the proxy handler reflects that in the next candidate list
        doAnswer(invocation -> {
            when(proxyHandler.getConnectionCandidates(anyLong()))
                    .thenReturn(List.of(new ConnectionCandidate(espA, -50, 0),
                            new ConnectionCandidate(espB, -51, ConnectionCandidate.UNKNOWN_FREE_SLOTS)));
            return null;
        }).when(proxyHandler).markNoFreeConnectionSlot(espA);

        refuseConnect(espA, 0);

        verify(proxyHandler).markNoFreeConnectionSlot(espA);
        verify(proxyHandler, never()).recordConnectFailure(anyLong(), any(), anyLong());
        verify(espB).sendBluetoothCommand(argThat(ESPHomeBluetoothDeviceTest::isConnectRequest));
        assertEquals(ConnectionState.CONNECTING, device.getConnectionState());
        assertFalse(notifiedStates.contains(ConnectionState.DISCONNECTED), "failover must not report DISCONNECTED");
    }

    @Test
    void connectErrorFailsOverToNextEspWithoutMarkingItFull() {
        candidates(espA, espB);
        assertTrue(device.connect());

        refuseConnect(espA, 133);

        verify(proxyHandler, never()).markNoFreeConnectionSlot(any());
        verify(proxyHandler).recordConnectFailure(device.getAddressAsLong(), espA, 0);
        verify(espB).sendBluetoothCommand(argThat(ESPHomeBluetoothDeviceTest::isConnectRequest));
    }

    @Test
    void lateAnswerFromAnEspGivenUpOnIsIgnored() {
        candidates(espA, espB);
        assertTrue(device.connect());
        refuseConnect(espA, 133);

        // now connecting via espB
        refuseConnect(espA, 133);
        device.handleConnectionsMessage(BluetoothDeviceConnectionResponse.newBuilder()
                .setAddress(device.getAddressAsLong()).setConnected(true).setMtu(23).build(), espA);

        assertEquals(ConnectionState.CONNECTING, device.getConnectionState());
        verify(proxyHandler, never()).recordConnectFailure(anyLong(), eq(espB), anyLong());
        verify(proxyHandler, never()).recordConnectSuccess(anyLong(), any());
        verify(scheduledFutures.get(1), never()).cancel(false);
    }

    @Test
    void answerAfterTheTimeoutDoesNotConnectAReleasedDevice() {
        candidates(espA);
        assertTrue(device.connect());
        fireLastTimeout();

        device.handleConnectionsMessage(BluetoothDeviceConnectionResponse.newBuilder()
                .setAddress(device.getAddressAsLong()).setConnected(true).setMtu(23).build(), espA);

        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        verify(proxyHandler, never()).recordConnectSuccess(anyLong(), any());
    }

    @Test
    void timeoutAfterTheAnswerIsNotRecordedAsFailure() {
        connectVia(espA);

        scheduledTimeouts.get(0).run();

        verify(proxyHandler, never()).recordConnectFailure(anyLong(), any(), anyLong());
    }

    @Test
    void espThatWentOfflineBeforeItWasLinkedIsSkipped() {
        candidates(espA, espB);
        when(espA.isBluetoothProxyStarted()).thenReturn(false);

        assertTrue(device.connect());

        verify(espA, never()).sendBluetoothCommand(any(GeneratedMessage.class));
        verify(proxyHandler).unlinkDevice(device);
        verify(proxyHandler, never()).recordConnectFailure(anyLong(), any(), anyLong());
        verify(espB).sendBluetoothCommand(argThat(ESPHomeBluetoothDeviceTest::isConnectRequest));
        assertEquals(List.of(ESPHomeBluetoothDevice.DEFAULT_STATE_TIMEOUT_MILLIS), scheduledDelaysMillis);
    }

    @Test
    void connectWaitsForFreeSlotWhenAllEspsAreFull() {
        when(proxyHandler.getConnectionCandidates(anyLong()))
                .thenReturn(List.of(new ConnectionCandidate(espA, -50, 0)));

        assertTrue(device.connect());

        assertEquals(ConnectionState.CONNECTING, device.getConnectionState());
        verify(espA, never()).sendBluetoothCommand(any(GeneratedMessage.class));
        assertEquals(List.of(ESPHomeBluetoothDevice.SLOT_POLL_INTERVAL_MILLIS), scheduledDelaysMillis);

        // A slot becomes free before the next poll
        when(proxyHandler.getConnectionCandidates(anyLong()))
                .thenReturn(List.of(new ConnectionCandidate(espA, -50, 1)));
        fireLastTimeout();

        verify(espA).sendBluetoothCommand(argThat(ESPHomeBluetoothDeviceTest::isConnectRequest));
    }

    @Test
    void connectFailsWhenNoSlotFreesUp() throws InterruptedException {
        when(proxyHandler.getConnectionCandidates(anyLong()))
                .thenReturn(List.of(new ConnectionCandidate(espA, -50, 0)));
        assertTrue(device.connect());

        for (int i = 0; i < ESPHomeBluetoothDevice.MAX_SLOT_POLLS; i++) {
            fireLastTimeout();
        }

        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        assertEquals(ConnectionState.DISCONNECTED, notifiedStates.get(notifiedStates.size() - 1));
        assertFalse(device.awaitConnection(10, TimeUnit.SECONDS), "must return at once");
    }

    @Test
    void connectFailsAfterMaxAttempts() throws InterruptedException {
        ESPHomeHandler espC = mockEspHandler("esphome:device:c");
        ESPHomeHandler espD = mockEspHandler("esphome:device:d");
        candidates(espA, espB, espC, espD);
        assertTrue(device.connect());

        for (ESPHomeHandler esp : List.of(espA, espB, espC)) {
            refuseConnect(esp, 133);
        }

        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        verify(espD, never()).sendBluetoothCommand(any(GeneratedMessage.class));
        // The last failure counts too, although no other ESP is tried
        verify(proxyHandler).recordConnectFailure(device.getAddressAsLong(), espC, 0);
        assertFalse(device.awaitConnection(10, TimeUnit.SECONDS));
    }

    @Test
    void awaitConnectionReturnsEarlyWhenConnectIsRefusedFinally() throws InterruptedException {
        candidates(espA);
        assertTrue(device.connect());
        refuseConnect(espA, 133);
        // espA failed and is the only candidate: the connect waits for slot polls; let them run out
        for (int i = 0; i < ESPHomeBluetoothDevice.MAX_SLOT_POLLS; i++) {
            fireLastTimeout();
        }

        long start = System.nanoTime();
        assertFalse(device.awaitConnection(10, TimeUnit.SECONDS));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(1), "awaitConnection waited for the timeout");
    }

    @Test
    void awaitConnectionReturnsEarlyWhenNoEspIsAvailable() throws InterruptedException {
        connectVia(espA);
        device.handleESPHomeHandlerLost(espA, 0);
        candidates();
        assertFalse(device.connect());

        long start = System.nanoTime();
        assertFalse(device.awaitConnection(10, TimeUnit.SECONDS));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(1), "awaitConnection waited for the timeout");

        // A later connect starts afresh
        connectVia(espA);
        assertTrue(device.awaitConnection(1, TimeUnit.SECONDS));
    }

    @Test
    void connectWithoutAnEspWakesAThreadAlreadyWaiting() throws InterruptedException {
        Thread waiter = new Thread(() -> {
            try {
                device.awaitConnection(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        waiter.setDaemon(true);
        waiter.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (waiter.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(Thread.State.TIMED_WAITING, waiter.getState());

        candidates();
        assertFalse(device.connect());

        waiter.join(TimeUnit.SECONDS.toMillis(2));
        assertFalse(waiter.isAlive(), "the waiting thread was not woken");
    }

    @Test
    void awaitConnectionReturnsTrueWhenConnected() throws InterruptedException {
        connectVia(espA);
        assertTrue(device.awaitConnection(1, TimeUnit.SECONDS));
    }

    @Test
    void disconnectCancelsConnectWaitingForSlot() {
        when(proxyHandler.getConnectionCandidates(anyLong()))
                .thenReturn(List.of(new ConnectionCandidate(espA, -50, 0)));
        assertTrue(device.connect());

        assertTrue(device.disconnect());

        assertEquals(ConnectionState.DISCONNECTED, device.getConnectionState());
        verify(scheduledFutures.get(0)).cancel(false);
        candidates(espA);
        assertTrue(device.connect(), "a new connect is possible");
    }

    @Test
    void connectRefusalFailoverAndDisconnectAreRecorded() {
        candidates(espA, espB);
        doAnswer(invocation -> {
            when(proxyHandler.getConnectionCandidates(anyLong()))
                    .thenReturn(List.of(new ConnectionCandidate(espA, -50, 0),
                            new ConnectionCandidate(espB, -51, ConnectionCandidate.UNKNOWN_FREE_SLOTS)));
            return null;
        }).when(proxyHandler).markNoFreeConnectionSlot(espA);
        String address = device.getAddress().toString();

        device.connect();
        refuseConnect(espA, 0);
        device.handleConnectionsMessage(BluetoothDeviceConnectionResponse.newBuilder()
                .setAddress(device.getAddressAsLong()).setConnected(true).setMtu(23).build(), espB);
        device.disconnect();
        refuseConnect(espB, 0);

        var order = inOrder(proxyHandler);
        order.verify(proxyHandler).recordConnectionEvent(address, espA, EventType.CONNECTING, "attempt 1");
        order.verify(proxyHandler).recordConnectionEvent(address, espA, EventType.REFUSED_NO_SLOT,
                "no free connection slot");
        order.verify(proxyHandler).recordConnectionEvent(address, espB, EventType.CONNECTING, "attempt 2");
        order.verify(proxyHandler).recordConnectionEvent(address, espB, EventType.CONNECTED, "mtu 23");
        order.verify(proxyHandler).recordConnectionEvent(eq(address), eq(espB), eq(EventType.DISCONNECTED), any());
    }

    @Test
    void finalConnectFailureIsRecordedAsGaveUp() {
        when(proxyHandler.getConnectionCandidates(anyLong()))
                .thenReturn(List.of(new ConnectionCandidate(espA, -50, 0)));
        device.connect();

        for (int i = 0; i < ESPHomeBluetoothDevice.MAX_SLOT_POLLS; i++) {
            fireLastTimeout();
        }

        String address = device.getAddress().toString();
        verify(proxyHandler).recordConnectionEvent(address, null, EventType.WAITING_FOR_SLOT, null);
        verify(proxyHandler).recordConnectionEvent(address, null, EventType.GAVE_UP,
                "No ESPHome proxy with a free connection slot");
    }
}
