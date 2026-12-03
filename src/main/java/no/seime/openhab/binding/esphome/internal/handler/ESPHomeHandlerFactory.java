/**
 * Copyright (c) 2023 Contributors to the Seime Openhab Addons project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package no.seime.openhab.binding.esphome.internal.handler;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.bluetooth.BluetoothAdapter;
import org.openhab.core.audio.AudioHTTPServer;
import org.openhab.core.config.discovery.inbox.Inbox;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.thing.*;
import org.openhab.core.thing.binding.BaseThingHandlerFactory;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.thing.binding.ThingHandlerFactory;
import org.openhab.core.ui.tiles.ExternalServiceTile;
import org.openhab.core.ui.tiles.Tile;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.component.ComponentContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.jano7.executor.KeySequentialExecutor;

import no.seime.openhab.binding.esphome.internal.BindingConfiguration;
import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.ESPHomeVersionService;
import no.seime.openhab.binding.esphome.internal.FirmwareUpgradeService;
import no.seime.openhab.binding.esphome.internal.MonitoredCompositeExecutorService;
import no.seime.openhab.binding.esphome.internal.audio.VoiceLocationResolver;
import no.seime.openhab.binding.esphome.internal.bluetooth.ESPHomeBluetoothProxyHandler;
import no.seime.openhab.binding.esphome.internal.bluetooth.web.BluetoothStatusPage;
import no.seime.openhab.binding.esphome.internal.comm.ConnectionSelector;
import no.seime.openhab.binding.esphome.internal.discovery.ESPHomeMDNSHostnameResolver;
import no.seime.openhab.binding.esphome.internal.message.statesubscription.ESPHomeEventSubscriber;
import no.seime.openhab.binding.esphome.internal.serial.ESPHomeSerialPortProvider;

/**
 * The {@link ESPHomeHandlerFactory} is responsible for creating things and thing
 * handlers.
 *
 * @author Arne Seime - Initial contribution
 */
@Component(configurationPid = "binding.esphome", service = { ThingHandlerFactory.class, ESPHomeHandlerFactory.class })
public class ESPHomeHandlerFactory extends BaseThingHandlerFactory {

    private final Logger logger = LoggerFactory.getLogger(ESPHomeHandlerFactory.class);

    private static final Set<ThingTypeUID> SUPPORTED_THING_TYPES_UIDS = Set.of(BindingConstants.THING_TYPE_DEVICE,
            BindingConstants.THING_TYPE_BLE_PROXY, BindingConstants.THING_TYPE_DEVICE_BUILDER);

    private final BindingConfiguration bindingConfiguration = new BindingConfiguration();

    private static final int CORE_POOL_SIZE = 2;

    private final AtomicLong threadCounter = new AtomicLong(0);

    private final ESPChannelTypeProvider dynamicChannelTypeProvider;
    private final ESPStateDescriptionProvider stateDescriptionProvider;
    private final ESPHomeEventSubscriber eventSubscriber;
    private final ESPHomeMDNSHostnameResolver mdnsHostnameResolver;

    private final ThingRegistry thingRegistry;
    private final Inbox inbox;
    private final ManagedThingProvider managedThingProvider;
    private final EventPublisher eventPublisher;
    private final AudioHTTPServer audioHTTPServer;
    private final NetworkAddressService networkAddressService;
    private MonitoredCompositeExecutorService scheduler;
    private ThreadPoolExecutor threadPoolExecutor;
    private final ESPHomeSerialPortProvider serialPortProvider;
    private final VoiceLocationResolver voiceLocationResolver;
    private KeySequentialExecutor packetExecutor;
    private ConnectionSelector connectionSelector;
    private ESPHomeVersionService versionService;
    public final FirmwareUpgradeService firmwareUpgradeService = new FirmwareUpgradeService(bindingConfiguration);

    private final Map<ThingUID, ESPHomeHandler> esphomeHandlers = new ConcurrentHashMap<>();

    @Activate
    public ESPHomeHandlerFactory(@Reference ESPChannelTypeProvider dynamicChannelTypeProvider,
            @Reference ESPStateDescriptionProvider stateDescriptionProvider,
            @Reference ESPHomeEventSubscriber eventSubscriber, @Reference ThingRegistry thingRegistry,
            @Reference EventPublisher eventPublisher, @Reference ESPHomeMDNSHostnameResolver mdnsHostnameResolver,
            @Reference AudioHTTPServer audioHTTPServer, @Reference NetworkAddressService networkAddressService,
            @Reference Inbox inbox, @Reference ManagedThingProvider managedThingProvider,
            @Reference ESPHomeSerialPortProvider serialPortProvider,
            @Reference VoiceLocationResolver voiceLocationResolver) {

        this.dynamicChannelTypeProvider = dynamicChannelTypeProvider;
        this.stateDescriptionProvider = stateDescriptionProvider;
        this.eventSubscriber = eventSubscriber;
        this.thingRegistry = thingRegistry;
        this.inbox = inbox;
        this.eventPublisher = eventPublisher;
        this.mdnsHostnameResolver = mdnsHostnameResolver;
        this.audioHTTPServer = audioHTTPServer;
        this.networkAddressService = networkAddressService;
        this.managedThingProvider = managedThingProvider;
        this.serialPortProvider = serialPortProvider;
        this.voiceLocationResolver = voiceLocationResolver;
    }

    @Override
    protected @Nullable ThingHandler createHandler(Thing thing) {
        ThingTypeUID thingTypeUID = thing.getThingTypeUID();

        if (BindingConstants.THING_TYPE_DEVICE_BUILDER.equals(thingTypeUID)) {
            return new DeviceBuilderHandler(thing, thingRegistry, inbox);
        }
        if (BindingConstants.THING_TYPE_DEVICE.equals(thingTypeUID)) {
            ESPHomeHandler handler = new ESPHomeHandler(thing, connectionSelector, dynamicChannelTypeProvider,
                    stateDescriptionProvider, eventSubscriber, scheduler, packetExecutor, eventPublisher,
                    bindingConfiguration, getBundleContext(), versionService, firmwareUpgradeService,
                    mdnsHostnameResolver, audioHTTPServer, networkAddressService, managedThingProvider,
                    serialPortProvider, voiceLocationResolver);
            esphomeHandlers.put(thing.getUID(), handler);
            return handler;
        } else if (BindingConstants.THING_TYPE_BLE_PROXY.equals(thingTypeUID)) {
            ESPHomeBluetoothProxyHandler handler = new ESPHomeBluetoothProxyHandler((Bridge) thing, thingRegistry,
                    scheduler);
            registerBluetoothAdapter(handler);
            registerStatusTile();
            return handler;
        }

        return null;
    }

    @Override
    public boolean supportsThingType(ThingTypeUID thingTypeUID) {
        return SUPPORTED_THING_TYPES_UIDS.contains(thingTypeUID);
    }

    @Override
    protected void activate(ComponentContext componentContext) {
        super.activate(componentContext);

        Dictionary<String, Object> properties = componentContext.getProperties();

        try {

            // Thread pool setup
            ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(1, r -> {
                Thread t = new Thread(r);
                t.setDaemon(true);
                t.setName("ESPHome Thing Scheduler");
                return t;
            });

            Map<String, Object> configuration = FrameworkUtil.asMap(properties);
            threadPoolExecutor = new ThreadPoolExecutor(CORE_POOL_SIZE, parseMaxPoolSize(configuration), 120L,
                    TimeUnit.SECONDS, new LinkedBlockingQueue<>(1000), r -> {
                        long currentCount = threadCounter.incrementAndGet();
                        logger.debug("Creating new worker thread {} for scheduler", currentCount);
                        Thread t = new Thread(r);
                        t.setDaemon(true);
                        t.setName("ESPHome Thing Executor " + currentCount);
                        return t;
                    });
            threadPoolExecutor.allowCoreThreadTimeOut(true);

            scheduler = new MonitoredCompositeExecutorService(scheduledExecutorService, threadPoolExecutor, 300);

            // Other
            packetExecutor = new KeySequentialExecutor(scheduler);

            connectionSelector = new ConnectionSelector();

            versionService = new ESPHomeVersionService(scheduler);

            connectionSelector.start();
            versionService.start();

            applyConfiguration(configuration);
        } catch (IOException e) {
            throw new RuntimeException("Failed to initialize ESPHome binding", e);
        }
    }

    @Modified
    protected void modified(Map<String, Object> properties) {
        int maxPoolSize = parseMaxPoolSize(properties);
        if (maxPoolSize != threadPoolExecutor.getMaximumPoolSize()) {
            logger.debug("Changing maximum thread pool size from {} to {}", threadPoolExecutor.getMaximumPoolSize(),
                    maxPoolSize);
            threadPoolExecutor.setMaximumPoolSize(maxPoolSize);
        }
        applyConfiguration(properties);
    }

    private int parseMaxPoolSize(Map<String, ?> properties) {
        int maxPoolSize = Runtime.getRuntime().availableProcessors() * 2;
        Object property = properties.get("maxPoolSize");
        if (property != null) {
            try {
                maxPoolSize = Integer.parseInt(property.toString().trim());
            } catch (NumberFormatException e) {
                logger.warn("Invalid maxPoolSize property '{}', using default {}", property, maxPoolSize);
            }
        }
        if (maxPoolSize < CORE_POOL_SIZE) {
            logger.warn("maxPoolSize {} is below the minimum of {}, using {}", maxPoolSize, CORE_POOL_SIZE,
                    CORE_POOL_SIZE);
            maxPoolSize = CORE_POOL_SIZE;
        }
        return maxPoolSize;
    }

    private void applyConfiguration(Map<String, ?> properties) {
        bindingConfiguration.update(properties);
        if (bindingConfiguration.getDefaultEncryptionKey() != null) {
            logger.info(
                    "Found binding default encryption key for ESPHome devices, will use if not configured on thing");
        }
        if (bindingConfiguration.getAudioBaseUrl() != null) {
            logger.debug("Found binding audio base URL for ESPHome devices: {}",
                    bindingConfiguration.getAudioBaseUrl());
        }
    }

    @Override
    protected void deactivate(ComponentContext componentContext) {
        connectionSelector.stop();
        versionService.stop();
        unregisterStatusTile();
        scheduler.shutdown();

        try {
            scheduler.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            logger.warn("Scheduler did not terminate in time. This may indicate ESPs with hanging connections");
        }

        super.deactivate(componentContext);
    }

    private final Map<ThingUID, ServiceRegistration<?>> serviceRegs = new HashMap<>();
    private @Nullable ServiceRegistration<?> statusTileReg;

    private synchronized void registerBluetoothAdapter(BluetoothAdapter adapter) {
        serviceRegs.put(adapter.getUID(),
                bundleContext.registerService(BluetoothAdapter.class.getName(), adapter, new Hashtable<>()));
    }

    /**
     * Links the Bluetooth status page from MainUI's "Other apps" panel while there is a Bluetooth proxy bridge.
     */
    private synchronized void registerStatusTile() {
        if (statusTileReg == null) {
            Tile tile = new ExternalServiceTile.TileBuilder().withName(BluetoothStatusPage.TILE_NAME)
                    .withUrl(BluetoothStatusPage.PATH + "/").withImageUrl(BluetoothStatusPage.TILE_IMAGE_URL)
                    .withOverlay("").build();
            statusTileReg = bundleContext.registerService(Tile.class, tile, null);
        }
    }

    private synchronized void unregisterStatusTile() {
        ServiceRegistration<?> reg = statusTileReg;
        statusTileReg = null;
        if (reg != null) {
            try {
                reg.unregister();
            } catch (IllegalStateException e) {
                // already unregistered when the bundle stopped
            }
        }
    }

    @Override
    protected synchronized void removeHandler(ThingHandler thingHandler) {
        esphomeHandlers.remove(thingHandler.getThing().getUID());
        if (thingHandler instanceof BluetoothAdapter bluetoothAdapter) {
            UID uid = bluetoothAdapter.getUID();
            ServiceRegistration<?> serviceReg = serviceRegs.remove(uid);
            if (serviceReg != null) {
                serviceReg.unregister();
            }
            if (serviceRegs.isEmpty()) {
                unregisterStatusTile();
            }
        }
        super.removeHandler(thingHandler);
    }

    public void onDeviceReappeared(List<String> deviceIds) {
        esphomeHandlers.values().stream().filter(h -> deviceIds.contains(h.getDeviceId()))
                .forEach(ESPHomeHandler::onDeviceReappeared);
    }
}
