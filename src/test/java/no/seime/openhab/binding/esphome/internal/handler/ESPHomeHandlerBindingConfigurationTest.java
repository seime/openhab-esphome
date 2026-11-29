package no.seime.openhab.binding.esphome.internal.handler;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;

import no.seime.openhab.binding.esphome.internal.ESPHomeConfiguration;
import no.seime.openhab.binding.esphome.internal.MonitoredCompositeExecutorService;

/**
 * Tests how a device handler reacts to changes of the binding configuration.
 */
class ESPHomeHandlerBindingConfigurationTest extends AbstractESPHomeHandlerTest {

    private static final String KEY = Base64.getEncoder().encodeToString(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11,
            12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32 });

    private MonitoredCompositeExecutorService monitoredExecutor;

    @BeforeEach
    void setUpExecutor() throws Exception {
        monitoredExecutor = spy(executor);
        // record connection attempts without connecting
        lenient().doReturn(mock(ScheduledFuture.class)).when(monitoredExecutor).schedule(any(Runnable.class), anyLong(),
                any(TimeUnit.class), anyString(), anyLong());
        setField("executorService", monitoredExecutor);

        ESPHomeConfiguration configuration = new ESPHomeConfiguration();
        configuration.hostname = "127.0.0.1";
        setField("config", configuration);
        // initialize() subscribes the handler, but connecting is not part of these tests
        bindingConfiguration.addListener(handler);
    }

    @Test
    void reconnectsThingWithoutKeyOnceDefaultEncryptionKeyIsConfigured() throws Exception {
        setField("frameHelper", null);
        invokeMethod("connect", new Class<?>[0]);
        verify(callback).statusUpdated(eq(thing), argThat(status -> status.getStatus() == ThingStatus.OFFLINE
                && status.getStatusDetail() == ThingStatusDetail.CONFIGURATION_ERROR));
        assertNull(getField("connectFuture"));

        bindingConfiguration.update(Map.of("defaultEncryptionKey", KEY));

        verify(monitoredExecutor, timeout(2000)).schedule(any(Runnable.class), eq(0L), eq(TimeUnit.SECONDS),
                contains("Connect"), anyLong());
        // the connection attempt itself is not run, so the Thing only leaves the configuration error
        verify(callback).statusUpdated(eq(thing),
                argThat(status -> status.getStatus() == ThingStatus.OFFLINE
                        && status.getStatusDetail() == ThingStatusDetail.NONE
                        && status.getDescription().contains("Binding default encryption key changed")));
    }

    @Test
    void reconnectsProvisioningConnectionOnceDefaultEncryptionKeyIsConfigured() throws Exception {
        setConnected();
        setField("provisioningConnection", true);

        bindingConfiguration.update(Map.of("defaultEncryptionKey", KEY));

        verify(frameHelper, timeout(2000)).close();
        verify(monitoredExecutor, timeout(2000)).schedule(any(Runnable.class), eq(0L), eq(TimeUnit.SECONDS),
                contains("Connect"), anyLong());
    }

    @Test
    void reconnectsWhenDefaultEncryptionKeyInUseChanges() throws Exception {
        // connected with the current default key
        setField("defaultEncryptionKeyInUse", KEY);
        bindingConfiguration.update(Map.of("defaultEncryptionKey", KEY));
        setConnected();

        String newKey = Base64.getEncoder().encodeToString(new byte[] { 32, 31, 30, 29, 28, 27, 26, 25, 24, 23, 22, 21,
                20, 19, 18, 17, 16, 15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1 });
        bindingConfiguration.update(Map.of("defaultEncryptionKey", newKey));

        verify(frameHelper, timeout(2000)).close();
        verify(monitoredExecutor, timeout(2000)).schedule(any(Runnable.class), eq(0L), eq(TimeUnit.SECONDS),
                contains("Connect"), anyLong());
    }

    @Test
    void doesNotReconnectWhenThingConfiguresItsOwnKey() throws Exception {
        ESPHomeConfiguration configuration = new ESPHomeConfiguration();
        configuration.hostname = "127.0.0.1";
        configuration.encryptionKey = KEY;
        setField("config", configuration);
        setConnected();

        bindingConfiguration.update(Map.of("defaultEncryptionKey", KEY));
        invokeMethod("reconnectIfDefaultEncryptionKeyChanged", new Class<?>[0]);

        verify(frameHelper, never()).close();
        verify(monitoredExecutor, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class),
                contains("Connect"), anyLong());
    }

    @Test
    void doesNotReconnectWhileAdoptionIsWritingKey() throws Exception {
        setConnected();
        setField("provisioningConnection", true);
        setField("provisioningKeyPending", true);

        bindingConfiguration.update(Map.of("defaultEncryptionKey", KEY));
        invokeMethod("reconnectIfDefaultEncryptionKeyChanged", new Class<?>[0]);

        verify(frameHelper, never()).close();
        verify(monitoredExecutor, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class),
                contains("Connect"), anyLong());
    }

    @Test
    void doesNotReconnectWhenOtherBindingConfigurationChanges() throws Exception {
        setConnected();

        bindingConfiguration.update(Map.of("audioBaseUrl", "https://proxy.example.com"));
        invokeMethod("reconnectIfDefaultEncryptionKeyChanged", new Class<?>[0]);

        verify(frameHelper, never()).close();
        verify(monitoredExecutor, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class),
                contains("Connect"), anyLong());
    }
}
