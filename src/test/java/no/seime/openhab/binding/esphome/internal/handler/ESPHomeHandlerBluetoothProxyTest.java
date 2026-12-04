package no.seime.openhab.binding.esphome.internal.handler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

import io.esphome.api.SubscribeBluetoothLEAdvertisementsRequest;
import no.seime.openhab.binding.esphome.internal.ESPHomeConfiguration;
import no.seime.openhab.binding.esphome.internal.bluetooth.ESPHomeBluetoothProxyHandler;

/**
 * A lost API connection ends the ESP's advertisement subscription and BLE connections. The handler must tell the
 * Bluetooth proxy at once and subscribe again after reconnecting, even when the reconnect is quicker than the proxy's
 * poll of the ESP status.
 */
class ESPHomeHandlerBluetoothProxyTest extends AbstractESPHomeHandlerTest {

    private final ESPHomeBluetoothProxyHandler proxy = mock(ESPHomeBluetoothProxyHandler.class);

    private void startProxy() throws Exception {
        ESPHomeConfiguration configuration = new ESPHomeConfiguration();
        configuration.enableBluetoothProxy = true;
        setField("config", configuration);
        setConnected();
        handler.listenForBLEAdvertisements(proxy);
        assertTrue((boolean) getField("bluetoothProxyStarted"));
    }

    @Test
    void lostConnectionIsReportedToTheProxy() throws Exception {
        startProxy();

        handler.onEndOfStream("No more bytes available in connection stream");

        verify(proxy, timeout(2000)).handleESPHomeHandlerDisconnected(eq(handler), anyLong());
        assertFalse((boolean) getField("bluetoothProxyStarted"));
    }

    @Test
    void advertisementsAreSubscribedAgainAfterReconnect() throws Exception {
        startProxy();
        handler.onEndOfStream("No more bytes available in connection stream");
        verify(proxy, timeout(2000)).handleESPHomeHandlerDisconnected(eq(handler), anyLong());
        clearInvocations(frameHelper);

        // the reconnect: a new connection, and the proxy registers the ESP again on its next poll
        setConnected();
        setField("frameHelper", frameHelper);
        handler.listenForBLEAdvertisements(proxy);

        verify(frameHelper).send(SubscribeBluetoothLEAdvertisementsRequest.getDefaultInstance());
    }

    @Test
    void reportsTheGenerationOfTheLostConnection() throws Exception {
        startProxy();
        long before = handler.getConnectionGeneration();

        handler.onEndOfStream("No more bytes available in connection stream");

        verify(proxy, timeout(2000)).handleESPHomeHandlerDisconnected(handler, before + 1);
    }

    @Test
    void subscribingWhileDisconnectedIsReportedAsFailed() throws Exception {
        startProxy();
        handler.onEndOfStream("No more bytes available in connection stream");

        assertFalse(handler.listenForBLEAdvertisements(proxy));
        assertFalse(handler.isBluetoothProxyStarted());
    }

    @Test
    void disconnectWithoutProxyDoesNotFail() throws Exception {
        setConnected();

        handler.onEndOfStream("No more bytes available in connection stream");

        assertEquals("UNINITIALIZED", getField("connectionState").toString());
        verifyNoInteractions(proxy);
    }
}
