package no.seime.openhab.binding.esphome.internal.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

import java.lang.reflect.Field;
import java.util.Hashtable;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadPoolExecutor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.binding.bluetooth.BluetoothAdapter;
import org.openhab.core.audio.AudioHTTPServer;
import org.openhab.core.config.discovery.inbox.Inbox;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ManagedThingProvider;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.ui.tiles.Tile;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.component.ComponentContext;

import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.audio.VoiceLocationResolver;
import no.seime.openhab.binding.esphome.internal.bluetooth.web.BluetoothStatusPage;
import no.seime.openhab.binding.esphome.internal.discovery.ESPHomeMDNSHostnameResolver;
import no.seime.openhab.binding.esphome.internal.message.statesubscription.ESPHomeEventSubscriber;
import no.seime.openhab.binding.esphome.internal.serial.ESPHomeSerialPortProvider;

class ESPHomeHandlerFactoryTest {

    private ESPHomeHandlerFactory factory;
    private ComponentContext componentContext;
    private BundleContext bundleContext;

    @BeforeEach
    void setUp() {
        factory = new ESPHomeHandlerFactory(mock(ESPChannelTypeProvider.class), mock(ESPStateDescriptionProvider.class),
                mock(ESPHomeEventSubscriber.class), mock(ThingRegistry.class), mock(EventPublisher.class),
                mock(ESPHomeMDNSHostnameResolver.class), mock(AudioHTTPServer.class), mock(NetworkAddressService.class),
                mock(Inbox.class), mock(ManagedThingProvider.class), mock(ESPHomeSerialPortProvider.class),
                mock(VoiceLocationResolver.class));
        componentContext = mock(ComponentContext.class);
        bundleContext = mock(BundleContext.class);
        when(componentContext.getBundleContext()).thenReturn(bundleContext);
    }

    @AfterEach
    void tearDown() {
        factory.deactivate(componentContext);
    }

    @Test
    void appliesChangedMaxPoolSize() throws Exception {
        Hashtable<String, Object> properties = new Hashtable<>();
        properties.put("maxPoolSize", "4");
        when(componentContext.getProperties()).thenReturn(properties);
        factory.activate(componentContext);
        assertEquals(4, threadPoolExecutor().getMaximumPoolSize());

        factory.modified(Map.of("maxPoolSize", "8"));

        assertEquals(8, threadPoolExecutor().getMaximumPoolSize());
    }

    @Test
    void clampsMaxPoolSizeToCorePoolSize() throws Exception {
        when(componentContext.getProperties()).thenReturn(new Hashtable<>());
        factory.activate(componentContext);

        factory.modified(Map.of("maxPoolSize", "1"));

        assertEquals(2, threadPoolExecutor().getMaximumPoolSize());
    }

    @Test
    void keepsDefaultMaxPoolSizeForInvalidValue() throws Exception {
        when(componentContext.getProperties()).thenReturn(new Hashtable<>());
        factory.activate(componentContext);

        factory.modified(Map.of("maxPoolSize", "many"));

        assertEquals(Math.max(2, Runtime.getRuntime().availableProcessors() * 2),
                threadPoolExecutor().getMaximumPoolSize());
    }

    @Test
    @SuppressWarnings({ "unchecked", "rawtypes" })
    void registersStatusTileWhileAProxyBridgeExists() {
        when(componentContext.getProperties()).thenReturn(new Hashtable<>());
        factory.activate(componentContext);
        ServiceRegistration tileReg = mock(ServiceRegistration.class);
        when(bundleContext.registerService(eq(Tile.class), any(Tile.class), isNull())).thenReturn(tileReg);
        when(bundleContext.registerService(eq(BluetoothAdapter.class.getName()), any(), any()))
                .thenAnswer(invocation -> mock(ServiceRegistration.class));

        ThingHandler first = Objects.requireNonNull(factory.createHandler(proxyBridge("proxy1")));
        ThingHandler second = Objects.requireNonNull(factory.createHandler(proxyBridge("proxy2")));

        ArgumentCaptor<Tile> tile = ArgumentCaptor.forClass(Tile.class);
        verify(bundleContext, times(1)).registerService(eq(Tile.class), tile.capture(), isNull());
        assertEquals(BluetoothStatusPage.TILE_NAME, tile.getValue().getName());
        assertEquals(BluetoothStatusPage.PATH + "/", tile.getValue().getUrl());
        assertEquals(BluetoothStatusPage.TILE_IMAGE_URL, tile.getValue().getImageUrl());

        factory.removeHandler(first);
        verify(tileReg, never()).unregister();

        factory.removeHandler(second);
        verify(tileReg).unregister();
    }

    private static Bridge proxyBridge(String id) {
        Bridge bridge = mock(Bridge.class);
        when(bridge.getUID()).thenReturn(new ThingUID(BindingConstants.THING_TYPE_BLE_PROXY, id));
        when(bridge.getThingTypeUID()).thenReturn(BindingConstants.THING_TYPE_BLE_PROXY);
        return bridge;
    }

    private ThreadPoolExecutor threadPoolExecutor() throws Exception {
        Field field = ESPHomeHandlerFactory.class.getDeclaredField("threadPoolExecutor");
        field.setAccessible(true);
        return (ThreadPoolExecutor) field.get(factory);
    }
}
