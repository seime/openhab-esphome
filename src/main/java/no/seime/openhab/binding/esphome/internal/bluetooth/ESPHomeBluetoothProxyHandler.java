package no.seime.openhab.binding.esphome.internal.bluetooth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.bluetooth.AbstractBluetoothBridgeHandler;
import org.openhab.binding.bluetooth.BaseBluetoothDevice;
import org.openhab.binding.bluetooth.BluetoothAddress;
import org.openhab.binding.bluetooth.BluetoothCompanyIdentifiers;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.thing.*;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.type.ChannelTypeUID;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.protobuf.GeneratedMessage;
import com.neovisionaries.bluetooth.ble.advertising.ADManufacturerSpecific;
import com.neovisionaries.bluetooth.ble.advertising.ADPayloadParser;
import com.neovisionaries.bluetooth.ble.advertising.ADStructure;
import com.neovisionaries.bluetooth.ble.advertising.LocalName;

import io.esphome.api.*;
import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.MonitoredCompositeExecutorService;
import no.seime.openhab.binding.esphome.internal.bluetooth.BluetoothConnectionHistory.EventType;
import no.seime.openhab.binding.esphome.internal.bluetooth.web.BluetoothStatusPage;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

@NonNullByDefault
public class ESPHomeBluetoothProxyHandler extends AbstractBluetoothBridgeHandler<ESPHomeBluetoothDevice> {

    /**
     * Messages from an ESPHome device that are forwarded to {@link #handleBluetoothMessage}.
     */
    public static final Set<Class<? extends GeneratedMessage>> BLUETOOTH_MESSAGE_TYPES = Set.of(
            BluetoothLEAdvertisementResponse.class, BluetoothLERawAdvertisementsResponse.class,
            BluetoothDeviceConnectionResponse.class, BluetoothGATTGetServicesResponse.class,
            BluetoothGATTGetServicesDoneResponse.class, BluetoothGATTReadResponse.class,
            BluetoothGATTNotifyDataResponse.class, BluetoothConnectionsFreeResponse.class,
            BluetoothGATTErrorResponse.class, BluetoothGATTWriteResponse.class, BluetoothGATTNotifyResponse.class,
            BluetoothDevicePairingResponse.class, BluetoothDeviceUnpairingResponse.class,
            BluetoothDeviceClearCacheResponse.class, BluetoothScannerStateResponse.class);

    /** Thing property with the path of the Bluetooth status page. */
    public static final String PROPERTY_STATUS_PAGE = "statusPage";

    /** Channel with the number of ESPHome devices in use as Bluetooth proxies. */
    public static final String CHANNEL_PROXY_COUNT = "proxyCount";
    private static final ChannelTypeUID CHANNEL_TYPE_PROXY_COUNT = new ChannelTypeUID("bluetooth",
            "esphome-proxy-count");

    private final ThingRegistry thingRegistry;

    @Nullable
    private ScheduledFuture<?> registrationFuture;

    private final Logger logger = LoggerFactory.getLogger(ESPHomeBluetoothProxyHandler.class);

    private final List<ESPHomeHandler> espHomeHandlers = new ArrayList<>();

    // Deprecated, used by older firmware
    private final LoadingCache<Long, Optional<BluetoothLEAdvertisementResponse>> singleAdvertisementPerPacketCache;

    // Deprecated, used by older firmware
    private final LoadingCache<Long, Optional<BluetoothLERawAdvertisement>> multipleAdvertisementPerPacketCache;

    private final Map<Long, SortedSet<DeviceAndRSSI>> knownDevices = new ConcurrentHashMap<>();

    /**
     * Candidate proxies for a connection must hear the device at most this much weaker than the strongest proxy.
     */
    static final int MAX_RSSI_SPREAD_DB = 10;
    /** Candidate proxies other than the strongest must hear the device at least this strongly. */
    static final int MIN_CANDIDATE_RSSI_DBM = -90;
    /** RSSI readings older than this are ignored, unless no proxy has a newer one. */
    static final Duration MAX_RSSI_AGE = Duration.ofMinutes(5);
    /**
     * A "no free slot" state that the ESP has not confirmed with a newer report is trusted this long, after which the
     * proxy counts as unknown again.
     */
    static final Duration FULL_STATE_VALIDITY = Duration.ofSeconds(30);

    /** After this many failed connects in a row to a device, an ESPHome device is only tried after the others. */
    static final int MAX_CONNECT_FAILURES = 3;
    /** How long after its last failed connect to a device an ESPHome device is only tried after the others. */
    static final Duration CONNECT_FAILURE_PENALTY = Duration.ofMinutes(5);

    /** Failed connects in a row per Bluetooth device and ESPHome device, since the ESP's API connection was made. */
    private final Map<ConnectPath, ConnectFailures> connectFailures = new ConcurrentHashMap<>();

    /** Last known free connection slots per ESPHome device. */
    private final Map<ThingUID, ConnectionSlots> connectionSlots = new ConcurrentHashMap<>();

    /** Last reported Bluetooth scanner state per ESPHome device. */
    private final Map<ThingUID, ScannerState> scannerStates = new ConcurrentHashMap<>();
    /** True between {@link #scanStart()} and {@link #scanStop()}, while openHAB scans for new devices. */
    private volatile boolean discoveryScanActive;
    /**
     * ESPHome devices switched to active scanning for a discovery scan, to be returned to their configured mode
     * afterwards. Kept across reconnects, so an ESP that was offline when the scan stopped is returned when it is back.
     */
    private final Set<ThingUID> activatedForScan = ConcurrentHashMap.newKeySet();

    /**
     * Devices shown on the status page: heard within this time, or with a connection event within
     * {@link #HISTORY_WINDOW}.
     */
    static final Duration STATUS_SIGHTING_WINDOW = Duration.ofMinutes(10);
    static final Duration HISTORY_WINDOW = Duration.ofHours(24);

    private final BluetoothConnectionHistory connectionHistory;
    private Clock clock = Clock.systemUTC();

    /** How long the bridge stays UNKNOWN after initialization while no ESPHome device has registered. */
    static final Duration STARTUP_GRACE = Duration.ofSeconds(60);

    /**
     * Until this time the bridge stays UNKNOWN while no ESPHome device has registered. Null once an ESPHome device
     * has registered or the grace period is over.
     */
    private @Nullable Instant startupDeadline;

    /**
     * Devices currently locked to a specific ESPHome proxy handler. Keyed by BLE address (as long) for
     * O(1) routing of incoming GATT responses.
     */
    private final Map<Long, ESPHomeBluetoothDevice> connectedDevices = new ConcurrentHashMap<>();
    private final Map<Long, DeviceLink> deviceLinks = new ConcurrentHashMap<>();

    /**
     * The ESPHome handler a BLE device is linked through, and the handler's connection generation at that time.
     * Stored as one value, so a reader never sees a handler without its generation.
     */
    private record DeviceLink(ESPHomeHandler handler, long generation) {
    }

    private final MonitoredCompositeExecutorService executor;

    /**
     * Creates a new instance of this class for the {@link Thing}.
     *
     * @param bridge the thing that should be handled, not null
     * @param thingRegistry
     * @param executor
     */
    public ESPHomeBluetoothProxyHandler(Bridge bridge, ThingRegistry thingRegistry,
            MonitoredCompositeExecutorService executor) {
        super(bridge);
        this.thingRegistry = thingRegistry;
        this.executor = executor;
        this.connectionHistory = new BluetoothConnectionHistory();

        // Deprecated
        CacheLoader<Long, Optional<BluetoothLEAdvertisementResponse>> deprecatedLoader = new CacheLoader<>() {
            @Override
            public Optional<BluetoothLEAdvertisementResponse> load(Long key) {
                return Optional.empty();
            }
        };

        // Deprecated
        singleAdvertisementPerPacketCache = CacheBuilder.newBuilder().expireAfterAccess(5, TimeUnit.SECONDS)
                .maximumSize(1000).build(deprecatedLoader);

        CacheLoader<Long, Optional<BluetoothLERawAdvertisement>> loader = new CacheLoader<>() {
            @Override
            public Optional<BluetoothLERawAdvertisement> load(Long key) {
                return Optional.empty();
            }
        };

        // Deprecated
        multipleAdvertisementPerPacketCache = CacheBuilder.newBuilder().expireAfterAccess(5, TimeUnit.SECONDS)
                .maximumSize(1000).build(loader);
    }

    @Override
    public void initialize() {
        super.initialize();
        updateProperty(PROPERTY_STATUS_PAGE, BluetoothStatusPage.PATH + "/");
        addProxyCountChannelIfMissing();
        startupDeadline = clock.instant().plus(STARTUP_GRACE);
        updateStatus(ThingStatus.UNKNOWN, ThingStatusDetail.NONE, "Looking for BLE enabled ESPHome devices");

        registrationFuture = executor.scheduleWithFixedDelay(this::updateESPHomeDeviceList, 0, 5, TimeUnit.SECONDS);
    }

    @Override
    public void dispose() {
        registrationFuture.cancel(true);
        espHomeHandlers.forEach(ESPHomeHandler::stopListeningForBLEAdvertisements);
        espHomeHandlers.clear();
        super.dispose();
    }

    private synchronized void updateESPHomeDeviceList() {

        // Get all ESPHome devices
        // For each device, check if it has BLE enabled, is enabled and ONLINE
        // If so, enable registration of BLE advertisements
        // If not, remove from list of devices

        // First clean up any disposed handlers or non-ONLINE handlers
        List<ESPHomeHandler> inactiveHandlers = espHomeHandlers.stream()
                .filter(handler -> handler.isDisposed() || !handler.getThing().getStatus().equals(ThingStatus.ONLINE))
                .toList();
        logger.debug("Found {} inactive handlers to remove", inactiveHandlers.size());
        espHomeHandlers.removeAll(inactiveHandlers);
        inactiveHandlers.forEach(handler -> {
            try {
                handler.stopListeningForBLEAdvertisements();
            } catch (Exception e) {
                // Swallow
            }
            notifyDevicesOfLostHandler(handler, Long.MAX_VALUE);
        });

        List<Thing> esphomeThings = thingRegistry.stream()
                .filter(thing -> thing.getThingTypeUID().equals(BindingConstants.THING_TYPE_DEVICE)).toList();
        for (Thing esphomeThing : esphomeThings) {
            if (esphomeThing.isEnabled() && esphomeThing.getStatus().equals(ThingStatus.ONLINE)) {
                if (esphomeThing.getConfiguration().get("enableBluetoothProxy") == Boolean.TRUE) {
                    // Enable registration of BLE advertisements

                    ESPHomeHandler handler = (ESPHomeHandler) esphomeThing.getHandler();
                    if (handler != null) {
                        // Only a subscribed handler is listed: an unlisted one is tried again on the next poll
                        if (!espHomeHandlers.contains(handler) && handler.listenForBLEAdvertisements(this)) {
                            espHomeHandlers.add(handler);
                            if (discoveryScanActive) {
                                activateForScan(handler);
                            } else if (activatedForScan.contains(handler.getThing().getUID())) {
                                restoreScannerMode(handler);
                            }
                        }

                    }

                }
            }
        }

        Instant deadline = startupDeadline;
        if (!espHomeHandlers.isEmpty()) {
            startupDeadline = null;
            updateStatus(ThingStatus.ONLINE);
        } else if (deadline != null && clock.instant().isBefore(deadline)) {
            logger.debug("No ESPHome devices registered yet, staying UNKNOWN until {}", deadline);
        } else {
            startupDeadline = null;
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.NONE,
                    "Found no ESPHome devices configured for Bluetooth proxy support. Make sure your ESPHome things are online and have the 'enableBluetoothProxy' option set to 'true'");
        }
        updateProxyCount();
        logger.debug("List of {} ESPHome devices: {}", espHomeHandlers.size(),
                espHomeHandlers.stream().map(e -> e.getThing().getUID()).toList());
    }

    /**
     * Called by an ESPHome device handler when its API connection to the ESP is lost. The ESP's BLE connections and
     * advertisement subscription are gone with it, even if the device reconnects before the next poll of
     * {@link #updateESPHomeDeviceList()} would notice that it was offline. The handler is therefore removed from the
     * list right away, so the next poll after it is ONLINE again subscribes to advertisements anew, and BLE devices
     * connected through it are released so their things can reconnect.
     * <p>
     * This runs after the disconnect, possibly after the ESP has reconnected and been subscribed again. Only what
     * belongs to the lost connection is cleaned up: the handler stays listed if it is subscribed again, and BLE devices
     * linked through a newer connection keep their link.
     *
     * @param lostGeneration the handler's connection generation after the disconnect
     */
    public void handleESPHomeHandlerDisconnected(ESPHomeHandler handler, long lostGeneration) {
        synchronized (this) {
            // Subscribing only happens in updateESPHomeDeviceList, under the same lock
            if (!handler.isBluetoothProxyStarted()) {
                espHomeHandlers.remove(handler);
            }
        }
        notifyDevicesOfLostHandler(handler, lostGeneration);
    }

    /**
     * Releases the BLE devices linked through the handler up to the given connection generation.
     */
    private void notifyDevicesOfLostHandler(ESPHomeHandler handler, long upToGeneration) {
        if (handler.getConnectionGeneration() <= upToGeneration) {
            // No newer connection has reported its slots
            connectionSlots.remove(handler.getThing().getUID());
            scannerStates.remove(handler.getThing().getUID());
        }
        connectFailures.entrySet().removeIf(entry -> entry.getKey().esp().equals(handler.getThing().getUID())
                && entry.getValue().generation() <= upToGeneration);
        List<Long> lostAddresses = deviceLinks.entrySet().stream().filter(
                entry -> entry.getValue().handler() == handler && entry.getValue().generation() <= upToGeneration)
                .map(Map.Entry::getKey).toList();
        for (Long address : lostAddresses) {
            ESPHomeBluetoothDevice device = connectedDevices.get(address);
            if (device != null) {
                // The device checks under its own lock that it is still linked through this connection, as it may
                // have been released and linked anew since the snapshot above, and unlinks itself
                device.handleESPHomeHandlerLost(handler, upToGeneration);
            }
        }
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        if (command instanceof RefreshType && CHANNEL_PROXY_COUNT.equals(channelUID.getId())) {
            updateProxyCount();
        }
    }

    private synchronized void updateProxyCount() {
        updateState(CHANNEL_PROXY_COUNT, new DecimalType(espHomeHandlers.size()));
    }

    /**
     * Adds the proxy count channel to bridges created before the channel existed.
     */
    private void addProxyCountChannelIfMissing() {
        ChannelUID channelUID = new ChannelUID(getThing().getUID(), CHANNEL_PROXY_COUNT);
        if (getThing().getChannel(channelUID) == null) {
            Channel channel = ChannelBuilder.create(channelUID, "Number").withType(CHANNEL_TYPE_PROXY_COUNT)
                    .withLabel("Bluetooth Proxies").build();
            updateThing(editThing().withChannel(channel).build());
        }
    }

    /**
     * Called when openHAB starts scanning for new Bluetooth devices, e.g. from the inbox. Switches the ESPs to active
     * scanning, so devices also send their scan response, which often holds the name and more service data.
     */
    @Override
    public void scanStart() {
        super.scanStart();
        synchronized (this) {
            discoveryScanActive = true;
            espHomeHandlers.forEach(this::activateForScan);
        }
    }

    /**
     * Called when openHAB stops scanning for new Bluetooth devices. Returns the ESPs switched to active scanning to
     * their configured mode.
     */
    @Override
    public void scanStop() {
        super.scanStop();
        synchronized (this) {
            discoveryScanActive = false;
            espHomeHandlers.stream().filter(handler -> activatedForScan.contains(handler.getThing().getUID()))
                    .forEach(this::restoreScannerMode);
        }
    }

    /**
     * Switches the ESP to active scanning, unless its firmware cannot or it already scans actively by configuration.
     */
    private void activateForScan(ESPHomeHandler handler) {
        ThingUID uid = handler.getThing().getUID();
        ScannerState state = scannerStates.get(uid);
        if (!handler.supportsBluetoothScannerMode()
                || state != null && state.configuredMode() == BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_ACTIVE) {
            return;
        }
        logger.debug("[{}] Switching Bluetooth scanner to active for discovery", uid);
        activatedForScan.add(uid);
        handler.sendBluetoothCommand(BluetoothScannerSetModeRequest.newBuilder()
                .setMode(BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_ACTIVE).build());
    }

    /**
     * Returns an ESP switched to active scanning for discovery to its configured mode, passive if that is unknown.
     */
    private void restoreScannerMode(ESPHomeHandler handler) {
        ThingUID uid = handler.getThing().getUID();
        ScannerState state = scannerStates.get(uid);
        BluetoothScannerMode mode = state == null ? BluetoothScannerMode.BLUETOOTH_SCANNER_MODE_PASSIVE
                : state.configuredMode();
        logger.debug("[{}] Returning Bluetooth scanner to configured mode {}", uid, mode);
        activatedForScan.remove(uid);
        handler.sendBluetoothCommand(BluetoothScannerSetModeRequest.newBuilder().setMode(mode).build());
    }

    @Override
    protected ESPHomeBluetoothDevice createDevice(BluetoothAddress address) {
        return new ESPHomeBluetoothDevice(this, address);
    }

    public void handleBluetoothMessage(@NonNull GeneratedMessage message, ESPHomeHandler handler) {

        // Update RSSi list

        if (message instanceof BluetoothLEAdvertisementResponse advertisementResponse) {
            updateDeviceLocation(advertisementResponse.getAddress(), advertisementResponse.getRssi(), handler);
            handleAdvertisement(advertisementResponse, handler);
        } else if (message instanceof BluetoothLERawAdvertisementsResponse rawAdvertisementsResponse) {
            rawAdvertisementsResponse.getAdvertisementsList().forEach(advertisement -> {
                updateDeviceLocation(advertisement.getAddress(), advertisement.getRssi(), handler);
            });
            handleRawAdvertisement(rawAdvertisementsResponse, handler);
        } else if (message instanceof BluetoothDeviceConnectionResponse rsp) {
            routeToDevice(rsp.getAddress(), "connection", device -> device.handleConnectionsMessage(rsp, handler));
        } else if (message instanceof BluetoothGATTGetServicesResponse rsp) {
            routeToDevice(rsp.getAddress(), "gatt services", device -> device.handleGattServicesMessage(rsp));
        } else if (message instanceof BluetoothGATTGetServicesDoneResponse rsp) {
            routeToDevice(rsp.getAddress(), "gatt services done", device -> device.handleGattServicesDoneMessage(rsp));
        } else if (message instanceof BluetoothGATTReadResponse rsp) {
            routeToDevice(rsp.getAddress(), "gatt read", device -> device.handleReadResponse(rsp));
        } else if (message instanceof BluetoothGATTWriteResponse rsp) {
            routeToDevice(rsp.getAddress(), "gatt write", device -> device.handleWriteResponse(rsp));
        } else if (message instanceof BluetoothGATTNotifyResponse rsp) {
            routeToDevice(rsp.getAddress(), "gatt notify", device -> device.handleNotifyResponse(rsp));
        } else if (message instanceof BluetoothGATTNotifyDataResponse rsp) {
            routeToDevice(rsp.getAddress(), "gatt notify data", device -> device.handleNotifyDataResponse(rsp));
        } else if (message instanceof BluetoothGATTErrorResponse rsp) {
            routeToDevice(rsp.getAddress(), "gatt error", device -> device.handleErrorResponse(rsp));
        } else if (message instanceof BluetoothConnectionsFreeResponse rsp) {
            logger.debug("[{}] {} of {} BLE connections free on ESP", handler.getThing().getUID(), rsp.getFree(),
                    rsp.getLimit());
            connectionSlots.put(handler.getThing().getUID(), new ConnectionSlots(rsp.getFree(), rsp.getLimit(),
                    clock.instant(), rsp.getAllocatedList().stream().filter(a -> a != 0).toList()));
        } else if (message instanceof BluetoothScannerStateResponse rsp) {
            logger.debug("[{}] Bluetooth scanner {}, mode {}, configured mode {}", handler.getThing().getUID(),
                    rsp.getState(), rsp.getMode(), rsp.getConfiguredMode());
            if (rsp.getState() == BluetoothScannerState.BLUETOOTH_SCANNER_STATE_FAILED) {
                logger.warn("[{}] Bluetooth scanner on the ESP failed", handler.getThing().getUID());
            }
            scannerStates.put(handler.getThing().getUID(),
                    new ScannerState(rsp.getState(), rsp.getMode(), rsp.getConfiguredMode(), clock.instant()));
            if (!discoveryScanActive && rsp.getMode() != rsp.getConfiguredMode()) {
                // The ESP keeps a mode set over the API until it reboots, also after openHAB restarted during a scan.
                // Only the subscribed API client receives the scanner state, so no other client's choice is undone.
                restoreScannerMode(handler);
            }
        } else if (message instanceof BluetoothDevicePairingResponse rsp) {
            logger.debug("[{}] Pairing response for {}: error={}", handler.getThing().getUID(), rsp.getAddress(),
                    rsp.getError());
        } else if (message instanceof BluetoothDeviceUnpairingResponse rsp) {
            logger.debug("[{}] Unpairing response for {}: error={}", handler.getThing().getUID(), rsp.getAddress(),
                    rsp.getError());
        } else if (message instanceof BluetoothDeviceClearCacheResponse rsp) {
            logger.debug("[{}] Clear cache response for {}: error={}", handler.getThing().getUID(), rsp.getAddress(),
                    rsp.getError());
        } else {
            logger.warn("Received unhandled Bluetooth packet type: {} from {}", message.getClass().getSimpleName(),
                    handler.getThing().getUID());
        }
    }

    private void routeToDevice(long address, String description,
            java.util.function.Consumer<ESPHomeBluetoothDevice> action) {
        ESPHomeBluetoothDevice device = connectedDevices.get(address);
        if (device != null) {
            action.accept(device);
        } else {
            logger.debug("Received {} response for unknown/not-connected address {}", description, address);
        }
    }

    // Now legacy after ESPHome 2025.9 (approx)
    private void handleAdvertisement(BluetoothLEAdvertisementResponse rsp, ESPHomeHandler handler) {
        try {
            Optional<BluetoothLEAdvertisementResponse> cachedAdvertisement = singleAdvertisementPerPacketCache
                    .get(rsp.getAddress());
            if (cachedAdvertisement.isPresent() && equalsExceptRssi(rsp, cachedAdvertisement.get())) {
                logger.debug("Received duplicate BLE advertisement from device {} via {}", rsp.getAddress(),
                        handler.getThing().getUID());
                return;
            } else {
                singleAdvertisementPerPacketCache.put(rsp.getAddress(), Optional.of(rsp));
            }
        } catch (ExecutionException e) {
            throw new RuntimeException(e);
        }

        try {
            BluetoothAddress address = BluetoothAddressUtil.createAddress(rsp.getAddress());
            ESPHomeBluetoothDevice device = getDevice(address);

            logger.debug("Received BLE advertisement from device {} via {}", address, handler.getThing().getUID());
            device.setAddressType(rsp.getAddressType());
            device.setName(rsp.getName().toStringUtf8());
            device.setRssi(rsp.getRssi());

            rsp.getManufacturerDataList().stream().findFirst().ifPresent(manufacturerData -> {
                String uuid = manufacturerData.getUuid();
                int manufacturerId = parseManufacturerIdToInt(uuid);
                device.setManufacturerId(manufacturerId);
            });

            deviceDiscovered(device);

            device.handleAdvertisementPacket(rsp);

        } catch (Exception e) {
            logger.warn("Error handling BLE advertisement", e);
        }
    }

    private void handleRawAdvertisement(BluetoothLERawAdvertisementsResponse rsp, ESPHomeHandler handler) {
        rsp.getAdvertisementsList().forEach(advertisement -> {
            try {
                Optional<BluetoothLERawAdvertisement> cachedAdvertisement = multipleAdvertisementPerPacketCache
                        .get(advertisement.getAddress());
                if (cachedAdvertisement.isPresent() && equalsExceptRssi(advertisement, cachedAdvertisement.get())) {
                    logger.trace("Received duplicate BLE advertisement from device {} via {}",
                            advertisement.getAddress(), handler.getThing().getUID());
                    return;
                } else {
                    multipleAdvertisementPerPacketCache.put(advertisement.getAddress(), Optional.of(advertisement));
                }
            } catch (ExecutionException e) {
                throw new RuntimeException(e);
            }

            try {
                BluetoothAddress address = BluetoothAddressUtil.createAddress(advertisement.getAddress());
                ESPHomeBluetoothDevice device = getDevice(address);

                logger.debug("Received BLE advertisement from device {}/{} via {}", address, advertisement.getAddress(),
                        handler.getThing().getUID());
                device.setAddressType(advertisement.getAddressType());
                device.setRssi(advertisement.getRssi());

                List<ADStructure> advertisementStructures = ADPayloadParser.getInstance()
                        .parse(advertisement.getData().toByteArray());

                for (ADStructure structure : advertisementStructures) {
                    if (structure instanceof LocalName part) {
                        device.setName(part.getLocalName());
                    } else if (structure instanceof ADManufacturerSpecific part) {
                        device.setManufacturerId(part.getCompanyId());
                    }
                }

                deviceDiscovered(device);

                device.handleAdvertisementPacket(advertisement, advertisementStructures);

            } catch (Exception e) {
                logger.warn("Error handling BLE advertisement", e);
            }

        });
    }

    /**
     * Returns the ESPHome devices that may connect to a Bluetooth device, strongest signal first: devices with a
     * running Bluetooth proxy that heard the device recently, at most {@link #MAX_RSSI_SPREAD_DB} weaker than the
     * strongest and not weaker than {@link #MIN_CANDIDATE_RSSI_DBM} (the strongest is always included).
     * <p>
     * ESPHome devices that repeatedly failed to connect to the device come last, and are left out when finding the
     * strongest of the others, so a weaker one can take over from an ESP that hears the device well but cannot connect.
     *
     * @param address the Bluetooth device address
     * @return the candidates with their free connection slots, possibly empty
     */
    public List<ConnectionCandidate> getConnectionCandidates(long address) {
        SortedSet<DeviceAndRSSI> deviceAndRSSIS = knownDevices.get(address);
        if (deviceAndRSSIS == null || deviceAndRSSIS.isEmpty()) {
            return List.of();
        }
        Instant now = clock.instant();
        // Sightings outlive the API connection, so leave out ESPs that are offline or not subscribed yet
        List<DeviceAndRSSI> sightings = deviceAndRSSIS.stream().filter(e -> {
            ESPHomeHandler handler = getESPHomeHandler(e.device());
            return handler != null && handler.isBluetoothProxyStarted();
        }).toList();
        List<DeviceAndRSSI> recent = sightings.stream()
                .filter(e -> Duration.between(e.lastSeen(), now).compareTo(MAX_RSSI_AGE) <= 0).toList();
        if (!recent.isEmpty()) {
            sightings = recent;
        }
        Set<DeviceAndRSSI> selected = new LinkedHashSet<>(withinRssiSpread(
                sightings.stream().filter(e -> !isFailingRepeatedly(address, e.device(), now)).toList()));
        selected.addAll(withinRssiSpread(sightings));

        List<ConnectionCandidate> candidates = new ArrayList<>();
        for (DeviceAndRSSI sighting : selected) {
            ESPHomeHandler handler = getESPHomeHandler(sighting.device());
            if (handler != null) {
                candidates.add(new ConnectionCandidate(handler, sighting.rssi(), freeSlots(sighting.device(), now)));
            }
        }
        return candidates;
    }

    /**
     * @param sightings sightings of one Bluetooth device, strongest first
     * @return the strongest sighting and those close enough to it, strongest first
     */
    private static List<DeviceAndRSSI> withinRssiSpread(List<DeviceAndRSSI> sightings) {
        if (sightings.isEmpty()) {
            return List.of();
        }
        DeviceAndRSSI strongest = sightings.get(0);
        int weakestAllowed = Math.max(strongest.rssi() - MAX_RSSI_SPREAD_DB, MIN_CANDIDATE_RSSI_DBM);
        return sightings.stream().filter(e -> e.equals(strongest) || e.rssi() >= weakestAllowed).toList();
    }

    private @Nullable ESPHomeHandler getESPHomeHandler(ThingUID device) {
        Thing thing = thingRegistry.get(device);
        return thing != null && thing.getHandler() instanceof ESPHomeHandler handler ? handler : null;
    }

    private boolean isFailingRepeatedly(long address, ThingUID device, Instant now) {
        ConnectFailures failures = connectFailures.get(new ConnectPath(address, device));
        ESPHomeHandler handler = getESPHomeHandler(device);
        // Failures on an earlier API connection don't count, even before they are cleaned up: the ESP may have been
        // restarted since, which clears a stuck Bluetooth stack
        return failures != null && handler != null && failures.generation() == handler.getConnectionGeneration()
                && failures.count() >= MAX_CONNECT_FAILURES
                && Duration.between(failures.last(), now).compareTo(CONNECT_FAILURE_PENALTY) < 0;
    }

    /**
     * Records that an ESPHome device failed to connect to a Bluetooth device, or did not answer the connect. Not to be
     * used when it refused for lack of a free slot, see {@link #markNoFreeConnectionSlot}.
     *
     * @param address the Bluetooth device address
     * @param handler the ESPHome device
     * @param linkGeneration the handler's connection generation the connect was sent on, see {@link #linkDevice}
     */
    public void recordConnectFailure(long address, ESPHomeHandler handler, long linkGeneration) {
        if (linkGeneration != handler.getConnectionGeneration()) {
            return; // Says nothing about the ESP's current API connection
        }
        ThingUID esp = handler.getThing().getUID();
        ConnectFailures failures = connectFailures.merge(new ConnectPath(address, esp),
                new ConnectFailures(1, clock.instant(), linkGeneration),
                (previous, latest) -> previous.generation() == linkGeneration
                        ? new ConnectFailures(previous.count() + 1, latest.last(), linkGeneration)
                        : latest);
        if (failures.count() == MAX_CONNECT_FAILURES) {
            logger.info(
                    "ESPHome device {} failed to connect to Bluetooth device {} {} times in a row, trying other ESPHome devices first",
                    esp, BluetoothAddressUtil.createAddress(address), failures.count());
        }
    }

    /**
     * Records that an ESPHome device connected to a Bluetooth device.
     *
     * @param address the Bluetooth device address
     * @param handler the ESPHome device
     */
    public void recordConnectSuccess(long address, ESPHomeHandler handler) {
        connectFailures.remove(new ConnectPath(address, handler.getThing().getUID()));
    }

    /**
     * @return the free connection slots, or {@link ConnectionCandidate#UNKNOWN_FREE_SLOTS}
     */
    private int freeSlots(ThingUID device, Instant now) {
        ConnectionSlots slots = connectionSlots.get(device);
        if (slots == null) {
            return ConnectionCandidate.UNKNOWN_FREE_SLOTS;
        }
        if (slots.free() == 0 && Duration.between(slots.updated(), now).compareTo(FULL_STATE_VALIDITY) > 0) {
            return ConnectionCandidate.UNKNOWN_FREE_SLOTS;
        }
        return slots.free();
    }

    /**
     * Counts a connection slot of an ESPHome device as taken until the ESP reports its free slots again, so that
     * concurrent connects spread over several ESPs.
     *
     * @param handler the ESPHome device a connect was sent to
     */
    public void reserveConnectionSlot(ESPHomeHandler handler) {
        connectionSlots.computeIfPresent(handler.getThing().getUID(),
                (uid, slots) -> slots.free() > 0
                        ? new ConnectionSlots(slots.free() - 1, slots.limit(), clock.instant(), slots.allocated())
                        : slots);
    }

    /**
     * Records that an ESPHome device refused a connect for lack of free slots.
     *
     * @param handler the ESPHome device
     */
    public void markNoFreeConnectionSlot(ESPHomeHandler handler) {
        connectionSlots.compute(handler.getThing().getUID(), (uid, slots) -> new ConnectionSlots(0,
                slots == null ? 0 : slots.limit(), clock.instant(), slots == null ? List.of() : slots.allocated()));
    }

    void updateDeviceLocation(long address, int rssi, ESPHomeHandler handler) {
        SortedSet<DeviceAndRSSI> deviceAndRSSIS = knownDevices.computeIfAbsent(address,
                k -> new ConcurrentSkipListSet<>());
        deviceAndRSSIS.removeIf(e -> e.device.equals(handler.getThing().getUID())); // Remove previous entry for this
        // esphome device
        deviceAndRSSIS.add(new DeviceAndRSSI(handler.getThing().getUID(), rssi, clock.instant()));
    }

    private boolean equalsExceptRssi(BluetoothLEAdvertisementResponse rsp1, BluetoothLEAdvertisementResponse rsp2) {
        return rsp1.getAddress() == rsp2.getAddress() && rsp1.getName().equals(rsp2.getName())
                && rsp1.getManufacturerDataList().equals(rsp2.getManufacturerDataList())
                && rsp1.getServiceDataList().equals(rsp2.getServiceDataList())
                && rsp1.getServiceUuidsList().equals(rsp2.getServiceUuidsList())
                && rsp1.getAddressType() == rsp2.getAddressType();
    }

    private boolean equalsExceptRssi(BluetoothLERawAdvertisement rsp1, BluetoothLERawAdvertisement rsp2) {
        return rsp1.getAddress() == rsp2.getAddress() && rsp1.getData().equals(rsp2.getData())
                && rsp1.getAddressType() == rsp2.getAddressType();
    }

    private int parseManufacturerIdToInt(String uuid) {
        byte[] bytes = HexFormat.of().parseHex(uuid.substring(2));
        int manufacturerId = (bytes[0] & 0xFF) << 8 | (bytes[1] & 0xFF);
        logger.debug("Manufacturer UUID: {} -> {}", uuid, manufacturerId);
        return manufacturerId;
    }

    @Override
    public @Nullable BluetoothAddress getAddress() {
        return null;
    }

    public ScheduledExecutorService getScheduler() {
        return executor;
    }

    /**
     * @return the handler's connection generation the device is linked through
     */
    public long linkDevice(ESPHomeBluetoothDevice device, ESPHomeHandler lockToHandler) {
        long address = device.getAddressAsLong();
        long generation = lockToHandler.getConnectionGeneration();
        connectedDevices.put(address, device);
        deviceLinks.put(address, new DeviceLink(lockToHandler, generation));
        return generation;
    }

    public void unlinkDevice(ESPHomeBluetoothDevice device) {
        long address = device.getAddressAsLong();
        connectedDevices.remove(address, device);
        deviceLinks.remove(address);
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    /**
     * Records a connection event of a device behind this proxy for the status page.
     *
     * @param address device MAC address
     * @param esp the ESPHome device involved, or {@code null}
     * @param type event type
     * @param detail extra information, or {@code null}
     */
    public void recordConnectionEvent(String address, @Nullable ESPHomeHandler esp, EventType type,
            @Nullable String detail) {
        connectionHistory.record(address, esp == null ? null : esp.getThing().getUID().getAsString(), type, detail);
    }

    /**
     * Builds the status page view of this proxy: ESPs with their connection slots, recently seen or connected
     * devices with their signal strength per ESP, and the connection history.
     *
     * @return the snapshot
     */
    public ProxyStatusSnapshot getStatusSnapshot() {
        Instant now = clock.instant();
        long sightingsSince = now.minus(STATUS_SIGHTING_WINDOW).toEpochMilli();
        long historySince = now.minus(HISTORY_WINDOW).toEpochMilli();

        // Things using devices behind this proxy
        Map<String, Thing> thingsByAddress = new HashMap<>();
        ThingUID proxyUid = getThing().getUID();
        for (Thing thing : thingRegistry.getAll()) {
            Object configuredAddress = thing.getConfiguration().get("address");
            if (proxyUid.equals(thing.getBridgeUID()) && configuredAddress != null) {
                thingsByAddress.put(configuredAddress.toString().toUpperCase(Locale.ROOT), thing);
            }
        }

        // Recent sightings per device address
        Map<String, List<ProxyStatusSnapshot.Sighting>> sightingsByAddress = new HashMap<>();
        Map<String, Integer> devicesHeard = new HashMap<>();
        knownDevices.forEach((longAddress, sightings) -> {
            List<ProxyStatusSnapshot.Sighting> recent = sightings.stream()
                    .filter(e -> e.lastSeen().toEpochMilli() >= sightingsSince)
                    .map(e -> new ProxyStatusSnapshot.Sighting(e.device().getAsString(), e.rssi(),
                            e.lastSeen().toEpochMilli()))
                    .toList();
            if (!recent.isEmpty()) {
                sightingsByAddress.put(BluetoothAddressUtil.createAddress(longAddress).toString(), recent);
                recent.forEach(sighting -> devicesHeard.merge(sighting.esp(), 1, Integer::sum));
            }
        });

        List<BluetoothConnectionHistory.Summary> connections = connectionHistory.getSummaries(historySince);
        Set<String> addresses = new TreeSet<>(sightingsByAddress.keySet());
        connections.forEach(summary -> addresses.add(summary.address()));
        connectedDevices.values().forEach(device -> addresses.add(device.getAddress().toString()));

        List<ProxyStatusSnapshot.DeviceStatus> devices = new ArrayList<>();
        for (String address : addresses) {
            // Every advertising device already exists in the bridge; getDevice() is only called for those, so the
            // snapshot does not create devices. Devices known only from the history have no device object.
            long longAddress = BluetoothAddressUtil.convertAddressToLong(new BluetoothAddress(address));
            ESPHomeBluetoothDevice connected = connectedDevices.get(longAddress);
            BaseBluetoothDevice device = connected != null ? connected
                    : sightingsByAddress.containsKey(address) ? getDevice(new BluetoothAddress(address)) : null;
            Thing thing = thingsByAddress.get(address);
            DeviceLink link = deviceLinks.get(longAddress);
            ESPHomeHandler via = link == null ? null : link.handler();
            Integer manufacturerId = device == null ? null : device.getManufacturerId();
            String manufacturer = BluetoothCompanyIdentifiers.get(manufacturerId);
            String name = device == null ? null : device.getName();
            devices.add(new ProxyStatusSnapshot.DeviceStatus(address, name == null ? "" : name,
                    manufacturerId == null ? -1 : manufacturerId, manufacturer == null ? "" : manufacturer,
                    thing == null ? "" : thing.getUID().getAsString(),
                    thing == null ? "" : Objects.requireNonNullElse(thing.getLabel(), ""),
                    thing == null ? "" : thing.getStatus().toString(),
                    device == null ? "" : device.getConnectionState().toString(),
                    via == null ? "" : via.getThing().getUID().getAsString(),
                    sightingsByAddress.getOrDefault(address, List.of())));
        }

        // ESPHome devices with Bluetooth proxy enabled, including offline ones
        Set<ThingUID> activeEsps = new HashSet<>();
        synchronized (this) {
            espHomeHandlers.forEach(handler -> activeEsps.add(handler.getThing().getUID()));
        }
        List<ProxyStatusSnapshot.EspStatus> esps = new ArrayList<>();
        thingRegistry.stream().filter(thing -> BindingConstants.THING_TYPE_DEVICE.equals(thing.getThingTypeUID()))
                .filter(thing -> Boolean.TRUE
                        .equals(thing.getConfiguration().get(BindingConstants.CONFIG_ENABLE_BLUETOOTH_PROXY)))
                .sorted(Comparator.comparing(thing -> thing.getUID().getAsString())).forEach(thing -> {
                    ConnectionSlots slots = connectionSlots.get(thing.getUID());
                    ScannerState scanner = scannerStates.get(thing.getUID());
                    String uid = thing.getUID().getAsString();
                    esps.add(new ProxyStatusSnapshot.EspStatus(uid, Objects.requireNonNullElse(thing.getLabel(), uid),
                            thing.getStatus().toString(), activeEsps.contains(thing.getUID()),
                            slots == null ? ConnectionCandidate.UNKNOWN_FREE_SLOTS : freeSlots(thing.getUID(), now),
                            slots == null ? 0 : slots.limit(), slots == null ? 0 : slots.updated().toEpochMilli(),
                            slots == null ? List.of()
                                    : slots.allocated().stream()
                                            .map(a -> BluetoothAddressUtil.createAddress(a).toString()).toList(),
                            devicesHeard.getOrDefault(uid, 0), scanner == null ? "" : scannerStateName(scanner.state()),
                            scanner == null ? "" : scannerModeName(scanner.mode()),
                            scanner == null ? "" : scannerModeName(scanner.configuredMode())));
                });

        return new ProxyStatusSnapshot(proxyUid.getAsString(),
                Objects.requireNonNullElse(getThing().getLabel(), proxyUid.getAsString()),
                getThing().getStatus().toString(), now.toEpochMilli(), esps, devices, connections,
                connectionHistory.getEvents());
    }

    /** @return e.g. "running" for {@code BLUETOOTH_SCANNER_STATE_RUNNING} */
    private static String scannerStateName(BluetoothScannerState state) {
        return state.name().replace("BLUETOOTH_SCANNER_STATE_", "").toLowerCase(Locale.ROOT);
    }

    /** @return "active" or "passive" */
    private static String scannerModeName(BluetoothScannerMode mode) {
        return mode.name().replace("BLUETOOTH_SCANNER_MODE_", "").toLowerCase(Locale.ROOT);
    }

    /**
     * Bluetooth scanner state as last reported by an ESP.
     *
     * @param state whether the scanner runs, has failed, ...
     * @param mode the mode the scanner uses now
     * @param configuredMode the mode set in the ESP's configuration
     * @param updated when the state was reported
     */
    record ScannerState(BluetoothScannerState state, BluetoothScannerMode mode, BluetoothScannerMode configuredMode,
            Instant updated) {
    }

    /**
     * An ESPHome device that may connect to a Bluetooth device.
     *
     * @param handler the ESPHome device
     * @param rssi the signal strength at which it hears the Bluetooth device
     * @param freeSlots free connection slots, or {@link #UNKNOWN_FREE_SLOTS}
     */
    public record ConnectionCandidate(ESPHomeHandler handler, int rssi, int freeSlots) {

        public static final int UNKNOWN_FREE_SLOTS = -1;

        /**
         * @return false only if the ESP is known to have no free connection slot
         */
        public boolean mayHaveFreeSlot() {
            return freeSlots != 0;
        }
    }

    private record ConnectionSlots(int free, int limit, Instant updated, List<Long> allocated) {
    }

    private record ConnectPath(long address, ThingUID esp) {
    }

    private record ConnectFailures(int count, Instant last, long generation) {
    }

    private record DeviceAndRSSI(ThingUID device, int rssi, Instant lastSeen) implements Comparable<DeviceAndRSSI> {

        @Override
        public int compareTo(DeviceAndRSSI o) {
            int byRssi = Integer.compare(o.rssi, rssi);
            // Tie-break on the device, otherwise two ESPs with the same RSSI count as one entry of the sorted set
            return byRssi != 0 ? byRssi : device.getAsString().compareTo(o.device.getAsString());
        }
    }
}
