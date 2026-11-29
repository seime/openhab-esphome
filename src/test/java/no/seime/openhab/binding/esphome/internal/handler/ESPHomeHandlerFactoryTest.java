package no.seime.openhab.binding.esphome.internal.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Hashtable;
import java.util.Map;
import java.util.concurrent.ThreadPoolExecutor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.audio.AudioHTTPServer;
import org.openhab.core.config.discovery.inbox.Inbox;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.thing.ManagedThingProvider;
import org.openhab.core.thing.ThingRegistry;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.ComponentContext;

import no.seime.openhab.binding.esphome.internal.discovery.ESPHomeMDNSHostnameResolver;
import no.seime.openhab.binding.esphome.internal.message.statesubscription.ESPHomeEventSubscriber;
import no.seime.openhab.binding.esphome.internal.serial.ESPHomeSerialPortProvider;

class ESPHomeHandlerFactoryTest {

    private ESPHomeHandlerFactory factory;
    private ComponentContext componentContext;

    @BeforeEach
    void setUp() {
        factory = new ESPHomeHandlerFactory(mock(ESPChannelTypeProvider.class), mock(ESPStateDescriptionProvider.class),
                mock(ESPHomeEventSubscriber.class), mock(ThingRegistry.class), mock(EventPublisher.class),
                mock(ESPHomeMDNSHostnameResolver.class), mock(AudioHTTPServer.class), mock(NetworkAddressService.class),
                mock(Inbox.class), mock(ManagedThingProvider.class), mock(ESPHomeSerialPortProvider.class));
        componentContext = mock(ComponentContext.class);
        when(componentContext.getBundleContext()).thenReturn(mock(BundleContext.class));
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

    private ThreadPoolExecutor threadPoolExecutor() throws Exception {
        Field field = ESPHomeHandlerFactory.class.getDeclaredField("threadPoolExecutor");
        field.setAccessible(true);
        return (ThreadPoolExecutor) field.get(factory);
    }
}
