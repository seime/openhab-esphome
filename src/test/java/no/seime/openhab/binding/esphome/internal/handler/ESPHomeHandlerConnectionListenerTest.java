package no.seime.openhab.binding.esphome.internal.handler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import com.google.protobuf.ByteString;

import io.esphome.api.HomeassistantActionRequest;
import io.esphome.api.PingRequest;
import io.esphome.api.PingResponse;
import io.esphome.api.SerialProxyDataReceived;
import io.esphome.api.SerialProxyWriteRequest;
import io.esphome.api.SubscribeHomeAssistantStateResponse;
import no.seime.openhab.binding.esphome.internal.*;
import no.seime.openhab.binding.esphome.internal.comm.CommunicationError;
import no.seime.openhab.binding.esphome.internal.comm.ConnectionClosedError;
import no.seime.openhab.binding.esphome.internal.comm.ProtocolAPIError;

class ESPHomeHandlerConnectionListenerTest extends AbstractESPHomeHandlerTest {

    @Test
    void closedBootstrapCallbacksCannotAffectReplacementConnection() throws Exception {
        setConnected();
        setField("provisioningConnection", true);
        CommunicationListener stale = (CommunicationListener) invokeMethod("createConnectionListener",
                new Class<?>[] { long.class }, getField("connectionGeneration"));
        handler.onEndOfStream("bootstrap closed");
        invokeMethod("cancelConnectFuture", new Class<?>[0]);
        setConnected();
        setField("provisioningConnection", false);
        setField("frameHelper", frameHelper);
        clearInvocations(frameHelper, callback, eventSubscriber);

        stale.onConnect();
        stale.onPacket(HomeassistantActionRequest.newBuilder().setService("test.event").setIsEvent(true).build());
        stale.onPacket(SubscribeHomeAssistantStateResponse.getDefaultInstance());
        stale.onPacket(PingRequest.getDefaultInstance());
        stale.onEndOfStream("stale EOF");
        stale.onParseError(CommunicationError.PACKET_ERROR);

        verifyNoInteractions(frameHelper, callback, eventSubscriber, eventPublisher);
        CommunicationListener current = (CommunicationListener) invokeMethod("createConnectionListener",
                new Class<?>[] { long.class }, getField("connectionGeneration"));
        current.onPacket(PingRequest.getDefaultInstance());
        verify(frameHelper).send(PingResponse.getDefaultInstance());
    }

    @Test
    void sendsWhileAPacketIsBeingHandled() throws Exception {
        setConnected();
        CountDownLatch handling = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            handling.countDown();
            release.await();
            return null;
        }).when(serialPortProvider).handleData(any(), any());
        Thread packetThread = new Thread(() -> handler.onPacket(SerialProxyDataReceived.getDefaultInstance()));
        packetThread.setDaemon(true);
        packetThread.start();
        SerialProxyWriteRequest write = SerialProxyWriteRequest.newBuilder().setInstance(0)
                .setData(ByteString.copyFromUtf8("AT\r")).build();
        try {
            assertTrue(handling.await(5, TimeUnit.SECONDS));
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> handler.sendMessage(write));
        } finally {
            release.countDown();
            packetThread.join(5000);
        }
        assertFalse(packetThread.isAlive());
        verify(frameHelper).send(write);
    }

    @Test
    void sendOnHelperClosedByARacingDisconnectReportsNotConnected() throws Exception {
        setConnected();
        doThrow(new ConnectionClosedError("Connection is closed")).when(frameHelper).send(any());

        ProtocolAPIError e = assertThrows(ProtocolAPIError.class,
                () -> handler.sendMessage(PingRequest.getDefaultInstance()));

        assertFalse(e instanceof ConnectionClosedError);
        assertTrue(e.getMessage().contains("Device is not connected"), e.getMessage());
    }

    @Test
    void replacedConnectionCallbacksAreIgnoredEvenWithoutDisconnect() throws Exception {
        CommunicationListener stale = (CommunicationListener) invokeMethod("createConnectionListener",
                new Class<?>[] { long.class }, getField("connectionGeneration"));
        setField("connectionGeneration", (long) getField("connectionGeneration") + 1);
        setConnected();
        stale.onConnect();
        stale.onPacket(PingRequest.getDefaultInstance());
        stale.onEndOfStream("stale EOF");
        stale.onParseError(CommunicationError.PACKET_ERROR);
        verifyNoInteractions(frameHelper, callback);
    }

    @Test
    void disconnectResponseInvalidatesConnectionCallbacks() throws Exception {
        setConnected();
        ESPHomeConfiguration configuration = new ESPHomeConfiguration();
        configuration.deepSleep = true;
        configuration.deepSleepTimeoutSeconds = 60;
        setField("config", configuration);
        CommunicationListener listener = (CommunicationListener) invokeMethod("createConnectionListener",
                new Class<?>[] { long.class }, getField("connectionGeneration"));
        listener.onPacket(io.esphome.api.DisconnectResponse.getDefaultInstance());
        verify(frameHelper).close();
        assertEquals("UNINITIALIZED", getField("connectionState").toString());
        assertNull(getField("frameHelper"));
        verify(eventSubscriber).removeEventSubscriptions(handler);
        assertNotNull(getField("deepSleepWatchdogFuture"));
        clearInvocations(frameHelper, callback);
        listener.onConnect();
        listener.onPacket(PingRequest.getDefaultInstance());
        listener.onParseError(CommunicationError.PACKET_ERROR);
        listener.onEndOfStream("closed");
        verifyNoInteractions(frameHelper, callback);

        MonitoredCompositeExecutorService monitoredExecutor = spy(executor);
        setField("executorService", monitoredExecutor);
        doReturn(mock(java.util.concurrent.ScheduledFuture.class)).when(monitoredExecutor).schedule(any(Runnable.class),
                eq(0L), eq(java.util.concurrent.TimeUnit.SECONDS), contains("Connect"), eq(7000L));
        handler.onDeviceReappeared();
        verify(monitoredExecutor).schedule(any(Runnable.class), eq(0L), eq(java.util.concurrent.TimeUnit.SECONDS),
                contains("Connect"), eq(7000L));
    }
}
