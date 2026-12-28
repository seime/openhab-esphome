/**
 * Copyright (c) 2023 Contributors to the Seime Openhab Addons project
 * <p>
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 * <p>
 * SPDX-License-Identifier: EPL-2.0
 */
package no.seime.openhab.binding.esphome.internal.handler;

import static no.seime.openhab.binding.esphome.internal.BindingConstants.*;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.audio.AudioHTTPServer;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.thing.*;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.thing.binding.ThingActions;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.type.ChannelType;
import org.openhab.core.thing.type.ChannelTypeUID;
import org.openhab.core.types.*;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.protobuf.ByteString;
import com.google.protobuf.GeneratedMessage;
import com.jano7.executor.KeySequentialExecutor;

import io.esphome.api.*;
import no.seime.openhab.binding.esphome.internal.*;
import no.seime.openhab.binding.esphome.internal.audio.DeviceAudioManager;
import no.seime.openhab.binding.esphome.internal.audio.VoiceLocationResolver;
import no.seime.openhab.binding.esphome.internal.bluetooth.ESPHomeBluetoothProxyHandler;
import no.seime.openhab.binding.esphome.internal.comm.*;
import no.seime.openhab.binding.esphome.internal.comm.ConnectionTargetResolver.ResolvedConnectionTarget;
import no.seime.openhab.binding.esphome.internal.discovery.ESPHomeMDNSHostnameResolver;
import no.seime.openhab.binding.esphome.internal.handler.EncryptionKeyProvisioning.AdoptionFailedException;
import no.seime.openhab.binding.esphome.internal.handler.action.DynamicThingActionsGenerator;
import no.seime.openhab.binding.esphome.internal.handler.action.ESPHomeThingActions;
import no.seime.openhab.binding.esphome.internal.message.*;
import no.seime.openhab.binding.esphome.internal.message.statesubscription.ESPHomeEventSubscriber;
import no.seime.openhab.binding.esphome.internal.message.statesubscription.EventSubscription;
import no.seime.openhab.binding.esphome.internal.serial.ESPHomeSerialPortProvider;

/**
 * The {@link ESPHomeHandler} is responsible for handling commands, which are
 * sent to one of the channels.
 *
 * @author Arne Seime - Initial contribution
 */
@NonNullByDefault
public class ESPHomeHandler extends BaseThingHandler
        implements CommunicationListener, ESPHomeVersionListener, BindingConfiguration.Listener {

    private static final int API_VERSION_MAJOR = 1;
    private static final int API_VERSION_MINOR = 14;
    private static final String DEVICE_LOGGER_NAME = "ESPHOMEDEVICE";

    private final Logger logger = LoggerFactory.getLogger(ESPHomeHandler.class);
    private final Logger deviceLogger = LoggerFactory.getLogger(DEVICE_LOGGER_NAME);

    private final @Nullable ManagedThingProvider managedThingProvider;
    private volatile boolean provisioningConnection;
    private boolean provisioningKeyPending;
    // The bootstrap session sends the binding default key instead of a generated key saved to the Thing
    private boolean provisioningBindingKey;
    // The device rejected the binding default key; try the bootstrap key on the next connect
    private boolean bootstrapFallbackPending;
    // the binding default encryption key when the last connection attempt chose its key
    private @Nullable String defaultEncryptionKeyInUse;
    // Written under connectionStateLock, read without it by the Bluetooth proxy
    private volatile long connectionGeneration;
    private long connectionTimeoutGeneration;

    private final ConnectionSelector connectionSelector;
    private final ESPChannelTypeProvider dynamicChannelTypeProvider;
    private final ESPStateDescriptionProvider stateDescriptionProvider;
    private final EntityMessageHandlers entityMessageHandlers;
    private final Map<Class<? extends GeneratedMessage>, MessageConsumer<GeneratedMessage>> controlMessageHandlers = new HashMap<>();
    private final List<Channel> dynamicChannels = new CopyOnWriteArrayList<>();
    private final ESPHomeEventSubscriber eventSubscriber;
    private final MonitoredCompositeExecutorService executorService;
    private final KeySequentialExecutor packetProcessor;
    private final HomeAssistantBridge homeAssistantBridge;
    private final BindingConfiguration bindingConfiguration;
    private final BundleContext bundleContext;
    private final ESPHomeVersionService versionService;
    private final FirmwareUpgradeService firmwareUpgradeService;
    private final ConnectionTargetResolver connectionTargetResolver;
    private final ESPHomeSerialPortProvider serialPortProvider;
    private @Nullable ESPHomeConfiguration config;
    private volatile @Nullable EncryptedFrameHelper frameHelper;
    @Nullable
    private ScheduledFuture<?> pingWatchdogFuture;
    @Nullable
    private ScheduledFuture<?> deepSleepWatchdogFuture;
    @Nullable
    private ScheduledFuture<?> connectionTimeoutFuture;
    private Instant lastMessageReceived = Instant.now();
    @Nullable
    private ScheduledFuture<?> connectFuture;
    private final Object connectionStateLock = new Object();
    private volatile ConnectionState connectionState = ConnectionState.UNINITIALIZED;
    private boolean disposed = false;
    private boolean interrogated;
    // Compilation time of the firmware the current channels, channel types and thing actions were created from
    @Nullable
    private String interrogatedCompilationTime;
    @Nullable
    private String pendingCompilationTime;
    // Written under connectionStateLock; volatile so the Bluetooth proxy can read it while holding its own locks
    private volatile boolean bluetoothProxyStarted = false;

    /** ESPHome {@code BluetoothProxyFeature::FEATURE_ACTIVE_CONNECTIONS} (bluetooth_proxy.h). */
    static final int BLUETOOTH_PROXY_FEATURE_ACTIVE_CONNECTIONS = 1 << 1;
    /** ESPHome {@code BluetoothProxyFeature::FEATURE_STATE_AND_MODE} (bluetooth_proxy.h). */
    static final int BLUETOOTH_PROXY_FEATURE_STATE_AND_MODE = 1 << 6;
    /** Bluetooth proxy feature flags from the device info; 0 until it is received. */
    private volatile int bluetoothProxyFeatureFlags;
    /**
     * True when the device info of the current connection says the firmware includes the Bluetooth proxy.
     * Advertisements
     * are only subscribed when it is.
     */
    private boolean bluetoothProxySupported = false;
    /** Whether the firmware supported the Bluetooth proxy when that was last logged; null if not logged yet. */
    @Nullable
    private Boolean loggedBluetoothProxySupport;
    // default is not used initialized in initialize()
    private ExponentialBackoff exponentialBackoff = new ExponentialBackoff(10, 500);
    @Nullable
    private String resolvedIpAddressForCurrentConnection;

    private final Set<ServiceRegistration<?>> thingActionServiceRegistrations = new HashSet<>();
    // User-defined actions (api.actions) received during the current interrogation
    private final List<ListEntitiesServicesResponse> deviceActions = new ArrayList<>();
    private final DeviceAudioManager audioManager;
    private final VoiceLocationResolver voiceLocationResolver;

    private String logPrefix;
    @Nullable
    private ESPHomeBluetoothProxyHandler espHomeBluetoothProxyHandler;
    private @Nullable String espHomeDeviceName;

    @Nullable
    private ClassLoader thingActionClassLoader;

    public ESPHomeHandler(Thing thing, ConnectionSelector connectionSelector,
            ESPChannelTypeProvider dynamicChannelTypeProvider, ESPStateDescriptionProvider stateDescriptionProvider,
            ESPHomeEventSubscriber eventSubscriber, MonitoredCompositeExecutorService executorService,
            KeySequentialExecutor packetProcessor, EventPublisher eventPublisher,
            BindingConfiguration bindingConfiguration, BundleContext bundleContext,
            ESPHomeVersionService versionService, FirmwareUpgradeService firmwareUpgradeService,
            ESPHomeMDNSHostnameResolver mdnsHostnameResolver, AudioHTTPServer audioHTTPServer,
            NetworkAddressService networkAddressService, @Nullable ManagedThingProvider managedThingProvider,
            ESPHomeSerialPortProvider serialPortProvider, VoiceLocationResolver voiceLocationResolver) {
        super(thing);
        this.managedThingProvider = managedThingProvider;
        this.voiceLocationResolver = voiceLocationResolver;
        this.connectionSelector = connectionSelector;
        this.dynamicChannelTypeProvider = dynamicChannelTypeProvider;
        this.stateDescriptionProvider = stateDescriptionProvider;
        logPrefix = thing.getUID().getId();
        this.eventSubscriber = eventSubscriber;
        this.executorService = executorService;
        this.packetProcessor = packetProcessor;
        this.homeAssistantBridge = new HomeAssistantBridge(this, eventPublisher, eventSubscriber);
        this.bindingConfiguration = bindingConfiguration;
        this.bundleContext = bundleContext;
        this.versionService = versionService;
        this.firmwareUpgradeService = firmwareUpgradeService;
        this.connectionTargetResolver = new ConnectionTargetResolver(mdnsHostnameResolver);
        this.serialPortProvider = serialPortProvider;
        this.audioManager = new DeviceAudioManager(this, bundleContext, audioHTTPServer, networkAddressService,
                bindingConfiguration, () -> config != null && config.voiceDialog, this::voiceLocationItem,
                this::runIfConnected);

        this.entityMessageHandlers = new EntityMessageHandlers(this);
        registerControlMessageHandlers();
    }

    @Override
    public void initialize() {
        disposed = false;

        logger.debug("[{}] Initializing ESPHome handler", thing.getUID());
        config = getConfigAs(ESPHomeConfiguration.class);
        loggedBluetoothProxySupport = null;

        // Use configured logprefix instead of default thingId
        logPrefix = thing.getUID().getId();
        if (config.logPrefix != null && !config.logPrefix.isEmpty()) {
            logPrefix = String.format("%s", config.logPrefix); // To avoid nullness warning
        }

        defaultEncryptionKeyInUse = bindingConfiguration.getDefaultEncryptionKey();
        versionService.addListener(this);
        bindingConfiguration.addListener(this);

        if (config.deepSleep) {
            if (config.deepSleepAssumeOnline) {
                logger.debug("[{}] Deep sleep assume online", logPrefix);
                updateStatus(ThingStatus.ONLINE);
                scheduleDeepSleepWatchdog();
            } else {
                updateStatus(ThingStatus.UNKNOWN, ThingStatusDetail.NONE,
                        "Waiting for device to wake up from deep sleep");
            }
        } else {
            exponentialBackoff = new ExponentialBackoff(config.reconnectInterval, config.maxReconnectInterval);
            if (config.hostname != null && !config.hostname.isEmpty()) {
                scheduleConnect(0);
            } else {
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, "No hostname configured");
            }
        }
    }

    @Override
    public void dispose() {
        synchronized (connectionStateLock) {
            disposed = true;
            connectionGeneration++;
            versionService.removeListener(this);
            bindingConfiguration.removeListener(this);
            eventSubscriber.removeEventSubscriptions(this);
            stateDescriptionProvider.removeDescriptionsForThing(thing.getUID());
            setUndefToAllChannels();
            cancelConnectFuture();
            cancelPingWatchdog();
            cancelConnectionTimeoutWatchdog();
            cancelDeepSleepWatchdog();
            audioManager.dispose();
            clearThingActions();
            unregisterSerialProxies();

            if (frameHelper != null) {
                if (connectionState == ConnectionState.CONNECTED) {
                    try {
                        frameHelper.send(DisconnectRequest.getDefaultInstance());
                    } catch (ProtocolAPIError e) {
                        // Quietly ignore
                    }
                }
                // ALWAYS close the connection to ensure the socket and I/O threads
                // are terminated and resources are released.
                frameHelper.close();
                frameHelper = null;
            }

            connectionState = ConnectionState.UNINITIALIZED;

            thingActionClassLoader = null;
            interrogatedCompilationTime = null;
            pendingCompilationTime = null;
        }
        dynamicChannelTypeProvider.discardPendingTypes(thing.getUID());
        super.dispose();
    }

    private void clearThingActions() {
        thingActionServiceRegistrations.stream().filter(e -> e != null).forEach(ServiceRegistration::unregister);
        thingActionServiceRegistrations.clear();
    }

    @Override
    public void handleRemoval() {
        dynamicChannelTypeProvider.removeChannelTypesForThing(thing.getUID());

        super.handleRemoval();
    }

    @Override
    public void onBindingConfigurationChanged() {
        // handle off the configuration thread, connecting holds the connection lock
        executorService.execute(() -> {
            reconnectIfDefaultEncryptionKeyChanged();
            // a changed audio base URL may allow or prevent registering audio sinks
            runIfConnected(this::refreshAudioServices);
        });
    }

    /**
     * Reconnects with the changed binding default encryption key if the Thing does not configure its own key.
     */
    private void reconnectIfDefaultEncryptionKeyChanged() {
        synchronized (connectionStateLock) {
            String defaultEncryptionKey = bindingConfiguration.getDefaultEncryptionKey();
            if (disposed || StringUtils.isNotBlank(config.encryptionKey)
                    || Objects.equals(defaultEncryptionKey, defaultEncryptionKeyInUse)) {
                return;
            }
            if (provisioningKeyPending) {
                // adoption reconnects once the device confirms the key
                logger.debug("[{}] Binding default encryption key changed during adoption, not reconnecting",
                        logPrefix);
                return;
            }
            logger.info("[{}] Binding default encryption key changed, reconnecting", logPrefix);
            defaultEncryptionKeyInUse = defaultEncryptionKey;
            handleDisconnection(ThingStatusDetail.NONE, "Binding default encryption key changed");
            exponentialBackoff.reset();
            scheduleConnect(0);
        }
    }

    private void refreshAudioServices() {
        audioManager.refresh(interrogated && !disposed && connectionState == ConnectionState.CONNECTED);
    }

    private void runIfConnected(Runnable task) {
        synchronized (connectionStateLock) {
            if (!disposed && interrogated && connectionState == ConnectionState.CONNECTED) {
                task.run();
            }
        }
    }

    private void unregisterSerialProxies() {
        serialPortProvider.unregister(this);
    }

    private void connect() {
        synchronized (connectionStateLock) {
            try {
                if (disposed) {
                    return;
                }
                long generation = ++connectionGeneration;
                connectionState = ConnectionState.CONNECTING;

                String hostname = config.hostname;
                int port = config.port;
                ResolvedConnectionTarget connectionTarget = connectionTargetResolver.resolve(hostname,
                        thing.getProperties().get(PROPERTY_LAST_KNOWN_IP_ADDRESS), logPrefix);
                resolvedIpAddressForCurrentConnection = connectionTarget.cacheLastKnownIpAddress()
                        ? connectionTarget.ipAddress()
                        : null;
                applyLastKnownIpAddressPolicy(connectionTarget);

                logger.info("[{}] Trying to connect to {}:{}", logPrefix, connectionTarget.logTarget(), port);
                if (config.deepSleep && getThing().getStatus() != ThingStatus.ONLINE) {
                    updateStatus(ThingStatus.UNKNOWN, ThingStatusDetail.NONE,
                            String.format("Connecting to %s:%d", connectionTarget.statusTarget(), port));
                }

                provisioningConnection = false;
                provisioningKeyPending = false;
                provisioningBindingKey = false;
                boolean tryBootstrap = bootstrapFallbackPending;
                bootstrapFallbackPending = false;
                String encryptionKey = config.encryptionKey;
                defaultEncryptionKeyInUse = bindingConfiguration.getDefaultEncryptionKey();
                if (StringUtils.isBlank(encryptionKey)) {
                    encryptionKey = StringUtils.defaultString(bindingConfiguration.getDefaultEncryptionKey());
                    if (tryBootstrap && StringUtils.isNotBlank(encryptionKey)) {
                        EncryptionKeyProvisioning.rejectProvisioningKey(encryptionKey);
                        logger.info(
                                "[{}] Device rejected the binding default encryption key, trying to adopt it with the bootstrap key",
                                logPrefix);
                        encryptionKey = EncryptionKeyProvisioning.PROVISIONING_KEY;
                        provisioningConnection = true;
                        provisioningBindingKey = true;
                    }
                }
                if (StringUtils.isBlank(encryptionKey)) {
                    if (managedThingProvider == null || managedThingProvider.get(thing.getUID()) == null) {
                        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                                "No encryption key configured. Automatic adoption requires an editable Thing; configure encryptionKey manually");
                        return;
                    }
                    encryptionKey = EncryptionKeyProvisioning.PROVISIONING_KEY;
                    provisioningConnection = true;
                } else if (!provisioningBindingKey) {
                    EncryptionKeyProvisioning.rejectProvisioningKey(Objects.requireNonNull(encryptionKey));
                }

                frameHelper = new EncryptedFrameHelper(connectionSelector, createConnectionListener(generation),
                        encryptionKey, config.deviceId, logPrefix, packetProcessor);

                frameHelper.connect(connectionTarget.connectHost(), port);

                scheduleConnectionTimeoutWatchdog("Connection watchdog", "Connection attempt timed out");

            } catch (ProtocolException e) {
                connectionGeneration++;
                Throwable cause = e.getCause();
                String message = e.getMessage();
                if (cause != null) {
                    if (message == null) {
                        message = cause.getMessage();
                    } else {
                        String causeMessage = cause.getMessage();
                        if (causeMessage != null) {
                            message += " (" + cause.getMessage() + ")";
                        }
                    }
                }
                if (logger.isDebugEnabled()) {
                    logger.warn("[{}] Error initial connection: {}", logPrefix, message, e);
                } else {
                    logger.warn("[{}] Error initial connection: {}", logPrefix, message);
                }
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, message);
                connectionState = ConnectionState.UNINITIALIZED;
                resolvedIpAddressForCurrentConnection = null;

                if (config.deepSleep) {
                    if (logger.isDebugEnabled()) {
                        logger.info("[{}] Error connecting to device in deep sleep mode. Will wait for next wakeup: {}",
                                logPrefix, message, e);
                    } else {
                        logger.info("[{}] Error connecting to device in deep sleep mode. Will wait for next wakeup: {}",
                                logPrefix, message);
                    }
                } else {
                    scheduleConnect(exponentialBackoff.getNextDelay());
                }
            }
        }
    }

    private CommunicationListener createConnectionListener(long generation) {
        return new CommunicationListener() {
            @Override
            public void onConnect() throws ProtocolAPIError {
                synchronized (connectionStateLock) {
                    if (!disposed && generation == connectionGeneration) {
                        ESPHomeHandler.this.onConnect();
                    }
                }
            }

            @Override
            public void onPacket(GeneratedMessage message) {
                synchronized (connectionStateLock) {
                    if (!disposed && generation == connectionGeneration) {
                        ESPHomeHandler.this.onPacket(message);
                    }
                }
            }

            @Override
            public void onEndOfStream(String message) {
                synchronized (connectionStateLock) {
                    if (!disposed && generation == connectionGeneration) {
                        ESPHomeHandler.this.onEndOfStream(message);
                    }
                }
            }

            @Override
            public void onParseError(CommunicationError error) {
                synchronized (connectionStateLock) {
                    if (!disposed && generation == connectionGeneration) {
                        ESPHomeHandler.this.onParseError(error);
                    }
                }
            }
        };
    }

    public void sendMessage(GeneratedMessage message) throws ProtocolAPIError {
        // Read the helper before the state. connect() changes the state before it sets a new helper, so this never
        // sends on a new helper that isn't connected yet.
        EncryptedFrameHelper helper = frameHelper;
        if (provisioningConnection) {
            throw new ProtocolAPIError("Device adoption is in progress; commands require the saved encryption key");
        }
        if (helper == null || connectionState != ConnectionState.CONNECTED) {
            throw new ProtocolAPIError(String.format("[%s] Device is not connected", logPrefix));
        }
        try {
            helper.send(message);
        } catch (ConnectionClosedError e) {
            // A disconnect closed this helper after the checks above, possibly with a reconnect already done
            throw new ProtocolAPIError(String.format("[%s] Device is not connected", logPrefix), e);
        }
    }

    public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
        return executorService.schedule(command, delay, unit);
    }

    private void setUndefToAllChannels() {
        // Update all channels to UNDEF to avoid stale values
        getThing().getChannels().forEach(channel -> updateState(channel.getUID(), UnDefType.UNDEF));
    }

    /**
     * The command as it may be logged: commands to an alarm control panel can carry its code. A channel declared in a
     * .things file has no entity type until the device has been listed, so text commands to such a channel are
     * redacted too.
     */
    Object loggableCommand(ChannelUID channelUID, Command command) {
        Channel channel = getThing().getChannel(channelUID);
        Object entityType = channel == null ? null
                : channel.getConfiguration().get(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_TYPE);
        if (EntityTypes.ALARM_CONTROL_PANEL.equals(entityType)
                || (entityType == null && command instanceof StringType)) {
            return LogRedaction.REDACTED;
        }
        return command;
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        synchronized (connectionStateLock) {
            if (connectionState != ConnectionState.CONNECTED || provisioningConnection) {
                logger.warn("[{}] Not connected, ignoring command {} to channel {}", logPrefix,
                        loggableCommand(channelUID, command), channelUID);
                return;
            }

            if (command == RefreshType.REFRESH) {
                if (channelUID.getId().equals(BindingConstants.CHANNEL_LATEST_FIRMWARE_VERSION)
                        || channelUID.getId().equals(BindingConstants.CHANNEL_FIRMWARE_UPDATE_AVAILABLE)) {
                    updateVersionChannels(thing.getProperties().get(Thing.PROPERTY_FIRMWARE_VERSION),
                            versionService.getLatestVersion());
                    return;
                }
                if (channelUID.getId().equals(BindingConstants.CHANNEL_VOICE_ASSISTANT)) {
                    audioManager.reportVoiceAssistantState();
                    return;
                }

                try {
                    frameHelper.send(SubscribeStatesRequest.getDefaultInstance());
                } catch (ProtocolAPIError e) {
                    logger.error("[{}] Error sending command {} to channel {}: {}", logPrefix, command, channelUID,
                            e.getMessage());
                }
                return;
            }

            Optional<Channel> optionalChannel = thing.getChannels().stream().filter(e -> e.getUID().equals(channelUID))
                    .findFirst();
            optionalChannel.ifPresent(channel -> {
                try {
                    String entityType = (String) channel.getConfiguration()
                            .get(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_TYPE);
                    if (entityType == null) {
                        logger.warn("[{}] No entity type configuration found for channel {}", logPrefix, channelUID);
                        return;
                    }

                    AbstractMessageHandler<? extends GeneratedMessage, ? extends GeneratedMessage> abstractMessageHandler = entityMessageHandlers
                            .forEntityType(entityType);
                    if (abstractMessageHandler == null) {
                        logger.warn("[{}] No message handler for entity type {}", logPrefix, entityType);
                    } else {
                        int key = ((BigDecimal) channel.getConfiguration()
                                .get(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_KEY)).intValue();
                        abstractMessageHandler.handleCommand(channel, command, key);
                    }

                } catch (Exception e) {
                    logger.error("[{}] Error sending command {} to channel {}: {}", logPrefix,
                            loggableCommand(channelUID, command), channelUID, e.getMessage(), e);
                }
            });
        }
    }

    @Override
    public void onConnect() throws ProtocolAPIError {
        synchronized (connectionStateLock) {
            if (!provisioningConnection) {
                cancelConnectionTimeoutWatchdog();
            }
            exponentialBackoff.reset();
            logger.debug("[{}] Encrypted connection established. Starting API handshake.", logPrefix);
            HelloRequest helloRequest = HelloRequest.newBuilder().setClientInfo("openHAB")
                    .setApiVersionMajor(API_VERSION_MAJOR).setApiVersionMinor(API_VERSION_MINOR).build();
            connectionState = ConnectionState.HELLO_SENT;
            frameHelper.send(helloRequest);
            // Send this at the same time; no need to wait
            frameHelper.send(AuthenticationRequest.getDefaultInstance());
        }
    }

    @Override
    public void onPacket(@NonNull GeneratedMessage message) {
        synchronized (connectionStateLock) {
            try {
                switch (connectionState) {
                    case UNINITIALIZED -> logger.debug(
                            "[{}] Received packet {} while uninitialized, this can happen when the socket is closed while unprocessed packets exists. Ignoring",
                            logPrefix, message.getClass().getSimpleName());
                    case CONNECTING -> // We are still connecting, so we ignore any packets
                        logger.debug("[{}] Received packet {} while connecting, ignoring", logPrefix,
                                message.getClass().getSimpleName());
                    case HELLO_SENT -> handleHelloResponse(message);
                    case CONNECTED -> handleConnected(message);
                }
            } catch (ProtocolAPIError e) {
                logger.warn("[{}] Error parsing packet", logPrefix, e);
                onParseError(CommunicationError.PACKET_ERROR);
            }
        }
    }

    @Override
    public void onEndOfStream(String message) {
        String reason = "ESPHome device abruptly closed connection: " + message;
        handleDisconnection(ThingStatusDetail.COMMUNICATION_ERROR, reason);
    }

    @Override
    public void onParseError(CommunicationError error) {
        synchronized (connectionStateLock) {
            if (error == CommunicationError.ENCRYPTION_KEY_INVALID && !provisioningConnection
                    && StringUtils.isBlank(config.encryptionKey)
                    && StringUtils.isNotBlank(bindingConfiguration.getDefaultEncryptionKey())) {
                // The device may be unprovisioned; offer it the binding default key on the next attempt
                bootstrapFallbackPending = true;
                handleDisconnection(ThingStatusDetail.COMMUNICATION_ERROR,
                        error + ". Trying to adopt the device with the binding default encryption key");
                return;
            }
            handleDisconnection(ThingStatusDetail.COMMUNICATION_ERROR, error.toString());
        }
    }

    private void remoteDisconnect() {
        if (config.deepSleep && !provisioningConnection) {
            logger.info("[{}] Disconnecting from device in deep sleep mode", logPrefix);
            updateStatus(ThingStatus.ONLINE, ThingStatusDetail.NONE, "Deep sleep");
            scheduleDeepSleepWatchdog();
        }
        String reason = "ESPHome device requested disconnect";
        handleDisconnection(ThingStatusDetail.NONE, reason);
    }

    private void handleDisconnection(ThingStatusDetail detail, String message) {
        synchronized (connectionStateLock) {
            if (connectionState == ConnectionState.UNINITIALIZED || disposed) {
                return;
            }

            connectionGeneration++;
            eventSubscriber.removeEventSubscriptions(this);
            cancelPingWatchdog();
            cancelConnectionTimeoutWatchdog();
            audioManager.disconnect();
            unregisterSerialProxies();

            if (frameHelper != null) {
                frameHelper.close();
                frameHelper = null;
            }

            connectionState = ConnectionState.UNINITIALIZED;
            resolvedIpAddressForCurrentConnection = null;

            // The advertisement subscription and all BLE connections end with the API connection. Tell the proxy now:
            // a reconnect within its poll interval would otherwise go unnoticed, leaving BLE devices bound to
            // connections that no longer exist and the ESP without an advertisement subscription. Asynchronously,
            // because the proxy notifies Bluetooth thing handlers, which must not run under connectionStateLock.
            // The generation is passed on so a late cleanup leaves BLE connections made after a reconnect alone.
            bluetoothProxyStarted = false;
            bluetoothProxySupported = false;
            ESPHomeBluetoothProxyHandler proxyHandler = espHomeBluetoothProxyHandler;
            if (proxyHandler != null) {
                long lostGeneration = connectionGeneration;
                executorService.execute(() -> proxyHandler.handleESPHomeHandlerDisconnected(this, lostGeneration));
            }

            if (!config.deepSleep || (provisioningConnection && hasEffectiveKey())) {
                setUndefToAllChannels();

                int nextDelay = exponentialBackoff.getNextDelay();
                String finalMessage = String.format("%s. Will reconnect in %d seconds", message, nextDelay);

                logger.warn("[{}] Disconnecting. Reason: {}", logPrefix, finalMessage);
                updateStatus(ThingStatus.OFFLINE, detail, finalMessage);

                scheduleConnect(nextDelay);
            } else if (provisioningConnection) {
                updateStatus(ThingStatus.OFFLINE, detail, message);
            }
        }
    }

    private boolean hasEffectiveKey() {
        return StringUtils.isNotBlank(config.encryptionKey)
                || (provisioningBindingKey && StringUtils.isNotBlank(defaultEncryptionKeyInUse));
    }

    private void handleConnected(GeneratedMessage message) throws ProtocolAPIError {
        cancelDeepSleepWatchdog();

        if (logger.isTraceEnabled()) {
            // ToString method costs a bit
            logger.trace("[{}] Received message type {} with content '{}'", logPrefix,
                    message.getClass().getSimpleName(), StringUtils.trimToEmpty(message.toString()));
        }
        if (disposed) {
            return;
        }

        lastMessageReceived = Instant.now();

        if (provisioningConnection && !EncryptionKeyProvisioning.isAllowedDuringProvisioning(message)) {
            return;
        }

        MessageConsumer<GeneratedMessage> controlMessageHandler = controlMessageHandlers.get(message.getClass());
        if (controlMessageHandler != null) {
            controlMessageHandler.accept(message);
        } else {
            handleEntityMessage(message);
        }
    }

    /**
     * Messages other than entity list and state messages; entity messages go to {@link EntityMessageHandlers}.
     */
    private void registerControlMessageHandlers() {
        on(AuthenticationResponse.class, this::onAuthenticationResponse);
        on(NoiseEncryptionSetKeyResponse.class, this::onNoiseEncryptionSetKeyResponse);
        on(DeviceInfoResponse.class, this::onDeviceInfo);
        on(ListEntitiesDoneResponse.class, m -> onListEntitiesDone());
        on(ListEntitiesServicesResponse.class, this::onListEntitiesServices);
        on(ListEntitiesMediaPlayerResponse.class, m -> {
            audioManager.onMediaPlayerEntity(m);
            handleEntityMessage(m);
        });
        on(MediaPlayerStateResponse.class, m -> {
            audioManager.onMediaPlayerState(m);
            handleEntityMessage(m);
        });
        on(PingRequest.class, m -> {
            logger.debug("[{}] Responding to ping request", logPrefix);
            frameHelper.send(PingResponse.getDefaultInstance());
        });
        on(PingResponse.class, m -> logger.debug("[{}] Received ping response", logPrefix));
        on(DisconnectRequest.class, m -> {
            frameHelper.send(DisconnectResponse.getDefaultInstance());
            remoteDisconnect();
        });
        on(DisconnectResponse.class, m -> remoteDisconnect());
        on(GetTimeRequest.class, m -> {
            logger.debug("[{}] Received time sync request", logPrefix);
            frameHelper.send(
                    GetTimeResponse.newBuilder().setEpochSeconds((int) (System.currentTimeMillis() / 1000)).build());
        });
        on(SubscribeLogsResponse.class, m -> deviceLogger.info("[{}] {}", logPrefix, m.getMessage().toStringUtf8()));
        on(VoiceAssistantRequest.class, m -> audioManager.onVoiceAssistantRequest(m));
        on(VoiceAssistantAudio.class, m -> audioManager.onVoiceAssistantAudio(m));
        // the media player state already shows when a reply has played
        on(VoiceAssistantAnnounceFinished.class,
                m -> logger.debug("[{}] Device finished playing a voice assistant reply", logPrefix));
        on(HomeassistantActionRequest.class, m -> homeAssistantBridge.onActionRequest(m, config.deviceId));
        on(SubscribeHomeAssistantStateResponse.class, m -> sendStateToDevice(homeAssistantBridge.subscribe(m)));
        on(SerialProxyDataReceived.class, m -> serialPortProvider.handleData(this, m));
        on(SerialProxyGetModemPinsResponse.class, m -> serialPortProvider.handleModemPins(this, m));
        on(InfraredRFTransmitCompleteResponse.class, m -> {
            if (m.getSuccess()) {
                logger.debug("[{}] Infrared transmit for key {} completed", logPrefix, m.getKey());
            } else {
                logger.warn("[{}] Infrared transmit for key {} was refused or not sent", logPrefix, m.getKey());
            }
        });
        ESPHomeBluetoothProxyHandler.BLUETOOTH_MESSAGE_TYPES.forEach(type -> on(type, this::onBluetoothMessage));
    }

    private <T extends GeneratedMessage> void on(Class<T> type, MessageConsumer<T> consumer) {
        controlMessageHandlers.put(type, message -> consumer.accept(type.cast(message)));
    }

    private void handleEntityMessage(GeneratedMessage message) {
        AbstractMessageHandler<? extends GeneratedMessage, ? extends GeneratedMessage> messageHandler = entityMessageHandlers
                .forMessage(message);
        if (messageHandler != null) {
            messageHandler.handleMessage(message);
        } else {
            logger.warn("[{}] Unhandled message of type {}. This is lack of support in the binding. Content: '{}'.",
                    logPrefix, message.getClass().getName(), message);
        }
    }

    private void onAuthenticationResponse(AuthenticationResponse response) {
        if (response.getInvalidPassword()) {
            logger.trace("[{}] Received login response {}", logPrefix, response);
            handleDisconnection(ThingStatusDetail.CONFIGURATION_ERROR, "Invalid password");
        }
    }

    private void onNoiseEncryptionSetKeyResponse(NoiseEncryptionSetKeyResponse response) {
        if (!provisioningKeyPending) {
            handleEntityMessage(response);
            return;
        }
        provisioningKeyPending = false;
        if (!response.getSuccess()) {
            handleDisconnection(ThingStatusDetail.CONFIGURATION_ERROR, provisioningBindingKey
                    ? "Device rejected the binding default encryption key"
                    : "Device rejected the encryption key. The generated key remains in the Thing configuration");
        } else {
            logger.info("[{}] Device encryption key provisioned", logPrefix);
            handleDisconnection(ThingStatusDetail.NONE, "Encryption key provisioned; reconnecting");
        }
    }

    private void onDeviceInfo(DeviceInfoResponse rsp) throws ProtocolAPIError {
        if (provisioningConnection) {
            provisionEncryptionKey(rsp);
            return;
        }
        Map<String, String> props = new HashMap<>(thing.getProperties());
        props.put(Thing.PROPERTY_FIRMWARE_VERSION, rsp.getEsphomeVersion());
        props.put(Thing.PROPERTY_MAC_ADDRESS, rsp.getMacAddress());
        props.put(Thing.PROPERTY_MODEL_ID, rsp.getModel());
        props.put("name", rsp.getName());
        props.put(Thing.PROPERTY_VENDOR, rsp.getManufacturer());
        props.put("compilationTime", rsp.getCompilationTime());
        espHomeDeviceName = rsp.getName();
        if (!rsp.getProjectName().isEmpty()) {
            props.put("projectName", rsp.getProjectName());
        } else {
            props.remove("projectName");
        }
        if (!rsp.getProjectVersion().isEmpty()) {
            props.put("projectVersion", rsp.getProjectVersion());
        } else {
            props.remove("projectVersion");
        }
        if (!rsp.getHasDeepSleep() && config.deepSleep) {
            logger.warn(
                    "[{}] Thing is configured with deep sleep, but the ESPHome device does not support it. Disabling deep sleep mode",
                    logPrefix);
            config.deepSleep = false;
        }

        audioManager.setVoiceAssistantFeatureFlags(rsp.getVoiceAssistantFeatureFlags());

        bluetoothProxyFeatureFlags = rsp.getBluetoothProxyFeatureFlags();
        boolean proxySupported = bluetoothProxyFeatureFlags != 0 || rsp.getLegacyBluetoothProxyVersion() != 0;
        logger.debug("[{}] Bluetooth proxy feature flags: {}", logPrefix,
                Integer.toBinaryString(bluetoothProxyFeatureFlags));
        logBluetoothProxySupport(proxySupported);
        synchronized (connectionStateLock) {
            // The Bluetooth proxy bridge subscribes to advertisements on its next poll
            bluetoothProxySupported = proxySupported;
        }

        serialPortProvider.register(this, rsp.getSerialProxiesList());

        updateThing(editThing().withProperties(props).build());

        String compilationTime = rsp.getCompilationTime();
        if (!compilationTime.isEmpty() && compilationTime.equals(interrogatedCompilationTime)) {
            logger.debug(
                    "[{}] Firmware compilation time '{}' unchanged since last interrogation, reusing existing channels and actions",
                    logPrefix, compilationTime);
            frameHelper.send(SubscribeHomeAssistantStatesRequest.getDefaultInstance());
            frameHelper.send(SubscribeStatesRequest.getDefaultInstance());
            updateVersionChannels(thing.getProperties().get(Thing.PROPERTY_FIRMWARE_VERSION),
                    versionService.getLatestVersion());
            refreshAudioServices();
        } else {
            logger.debug("[{}] Firmware compilation time changed from '{}' to '{}', starting device interrogation",
                    logPrefix, interrogatedCompilationTime, compilationTime);
            startInterrogation(compilationTime);
        }
    }

    private void onListEntitiesDone() throws ProtocolAPIError {
        addVoiceAssistantChannel();
        addFirmwareChannels();

        boolean thingActionsComplete = registerThingActions();

        updateThing(editThing().withChannels(dynamicChannels).build());
        sweepOrphanedChannelTypes();
        logger.debug("[{}] Device interrogation complete, done updating thing channels", logPrefix);
        interrogated = true;
        // If the device's actions could not be generated, interrogate again on the next connection instead of
        // reusing the incomplete Thing actions
        interrogatedCompilationTime = thingActionsComplete ? pendingCompilationTime : null;
        refreshAudioServices();
        frameHelper.send(SubscribeStatesRequest.getDefaultInstance());

        updateVersionChannels(thing.getProperties().get(Thing.PROPERTY_FIRMWARE_VERSION),
                versionService.getLatestVersion());
    }

    private void onListEntitiesServices(ListEntitiesServicesResponse response) {
        logger.debug("[{}] Received list entities services response {}", logPrefix, response);
        deviceActions.add(response);
    }

    /**
     * Registers a single Thing actions instance with the firmware upgrade action and all device actions, see
     * {@link ESPHomeThingActions}.
     *
     * @return false if the device's actions could not be generated, so only the firmware upgrade is registered
     */
    private boolean registerThingActions() {
        ESPHomeThingActions thingActions = new ESPHomeThingActions(this);
        boolean complete = true;
        ClassLoader classLoader = thingActionClassLoader;
        if (!deviceActions.isEmpty() && classLoader != null) {
            try {
                thingActions = DynamicThingActionsGenerator.generateThingActions(List.copyOf(deviceActions), this,
                        classLoader);
            } catch (Exception e) {
                logger.warn("[{}] Error generating dynamic actions from device: {}", logPrefix, e.getMessage(), e);
                complete = false;
            }
        }
        thingActionServiceRegistrations
                .add(bundleContext.registerService(ThingActions.class, thingActions, new Hashtable<>()));
        return complete;
    }

    private void onBluetoothMessage(GeneratedMessage message) {
        ESPHomeBluetoothProxyHandler proxyHandler = espHomeBluetoothProxyHandler;
        if (proxyHandler != null) {
            proxyHandler.handleBluetoothMessage(message, this);
        }
    }

    private void addFirmwareChannels() {
        dynamicChannels.add(0, versionService.createFirmwareUpdateAvailableChannel(thing.getUID()));
        dynamicChannels.add(0, versionService.createLatestFirmwareVersionChannel(thing.getUID()));
    }

    private void addVoiceAssistantChannel() {
        ESPHomeConfiguration config = this.config;
        if (config != null && config.voiceDialog && audioManager.supportsVoiceAssistantApiAudio()) {
            dynamicChannels.add(0,
                    ChannelBuilder
                            .create(new ChannelUID(thing.getUID(), CHANNEL_VOICE_ASSISTANT), CoreItemFactory.STRING)
                            .withType(new ChannelTypeUID(BINDING_ID, CHANNEL_VOICE_ASSISTANT)).build());
        }
    }

    /**
     * @return the configured Location item, else the Location of the items linked to the voice assistant channel
     */
    private @Nullable String voiceLocationItem() {
        ESPHomeConfiguration config = this.config;
        String configured = config != null ? StringUtils.trimToNull(config.voiceLocationItem) : null;
        return configured != null ? configured
                : voiceLocationResolver.resolve(new ChannelUID(thing.getUID(), CHANNEL_VOICE_ASSISTANT));
    }

    public void updateVoiceAssistantState(String state) {
        updateState(new ChannelUID(thing.getUID(), CHANNEL_VOICE_ASSISTANT), new StringType(state));
    }

    public void clearVoiceAssistantState() {
        updateState(new ChannelUID(thing.getUID(), CHANNEL_VOICE_ASSISTANT), UnDefType.UNDEF);
    }

    @Override
    public void channelLinked(ChannelUID channelUID) {
        super.channelLinked(channelUID);
        onChannelLinksChanged(channelUID);
    }

    @Override
    public void channelUnlinked(ChannelUID channelUID) {
        super.channelUnlinked(channelUID);
        onChannelLinksChanged(channelUID);
    }

    private void onChannelLinksChanged(ChannelUID channelUID) {
        if (CHANNEL_VOICE_ASSISTANT.equals(channelUID.getId())) {
            // the dialog gets its location when it starts
            audioManager.scheduleVoiceLocationCheck();
        }
    }

    private void sweepOrphanedChannelTypes() {
        Set<ChannelTypeUID> stillReferenced = new HashSet<>();
        for (Channel channel : thing.getChannels()) {
            ChannelTypeUID typeUID = channel.getChannelTypeUID();
            if (typeUID != null) {
                stillReferenced.add(typeUID);
            }
        }
        dynamicChannelTypeProvider.removeOrphanedChannelTypesForThing(thing.getUID(), stillReferenced);
    }

    public void sendBluetoothCommand(GeneratedMessage message) {
        try {
            sendMessage(message);
        } catch (ProtocolAPIError e) {
            logger.warn("[{}] Could not send bluetooth command {}: {}", logPrefix, message.getClass().getSimpleName(),
                    e.getMessage());
        }
    }

    public void handleOpenHABEvent(EventSubscription subscription, String esphomeState) {
        synchronized (connectionStateLock) {
            if (disposed || provisioningConnection || connectionState != ConnectionState.CONNECTED) {
                logger.debug("[{}] Not connected, skipping OpenHAB event for {}", logPrefix,
                        subscription.getEntityId());
                return;
            }
            sendStateToDevice(HomeAssistantBridge.stateResponse(subscription, esphomeState));
        }
    }

    private void sendStateToDevice(HomeAssistantStateResponse stateResponse) {
        try {
            frameHelper.send(stateResponse);
        } catch (ProtocolAPIError e) {
            logger.warn("[{}] Error sending OpenHAB state update to ESPHome", logPrefix, e);
        }
    }

    @Override
    public void updateState(ChannelUID channelUID, State state) {
        super.updateState(channelUID, state);
    }

    @Override
    public void triggerChannel(ChannelUID channelUID, String event) {
        ThingHandlerCallback callback = getCallback();
        if (callback != null) {
            callback.channelTriggered(thing, channelUID, event);
        }
    }

    private void provisionEncryptionKey(DeviceInfoResponse response) throws ProtocolAPIError {
        if (provisioningKeyPending) {
            return;
        }
        String encodedKey;
        String bindingKey = defaultEncryptionKeyInUse;
        if (provisioningBindingKey && bindingKey != null) {
            try {
                EncryptionKeyProvisioning.requireProvisionable(response);
            } catch (AdoptionFailedException e) {
                handleDisconnection(ThingStatusDetail.CONFIGURATION_ERROR,
                        "Device rejected the binding default encryption key and cannot be automatically adopted. Configure its existing encryptionKey manually");
                return;
            }
            // Shared key from the binding configuration; nothing is saved to the Thing
            encodedKey = bindingKey;
        } else {
            try {
                encodedKey = EncryptionKeyProvisioning.generateAndSaveKey(response, managedThingProvider,
                        thing.getUID(), this::updateConfiguration);
            } catch (AdoptionFailedException e) {
                handleDisconnection(ThingStatusDetail.CONFIGURATION_ERROR, String.valueOf(e.getMessage()));
                return;
            }
            config.encryptionKey = encodedKey;
        }
        provisioningKeyPending = true;
        // The API's bytes field carries the base64 text, not the decoded 32-byte key.
        frameHelper.send(NoiseEncryptionSetKeyRequest.newBuilder().setKey(ByteString.copyFromUtf8(encodedKey)).build());
        scheduleConnectionTimeoutWatchdog("Adoption watchdog",
                "Timed out waiting for encryption key confirmation; reconnecting with the saved key");
    }

    private void handleHelloResponse(GeneratedMessage message) throws ProtocolAPIError {
        if (message instanceof HelloResponse helloResponse) {
            synchronized (connectionStateLock) {
                logger.trace("[{}] Received hello response {}", logPrefix, helloResponse);
                logger.info("[{}] Connected successfully. Device '{}' is running '{}' on protocol version '{}.{}'",
                        logPrefix, helloResponse.getName(), helloResponse.getServerInfo(),
                        helloResponse.getApiVersionMajor(), helloResponse.getApiVersionMinor());
                connectionState = ConnectionState.CONNECTED;
                if (provisioningConnection) {
                    updateStatus(ThingStatus.UNKNOWN);
                    frameHelper.send(DeviceInfoRequest.getDefaultInstance());
                    return;
                }
                persistLastKnownIpAddress();

                if (config.allowActions) {
                    logger.debug("[{}] Requesting device to send actions and events", logPrefix);
                    frameHelper.send(SubscribeHomeassistantServicesRequest.getDefaultInstance());
                }
                if (config.deviceLogLevel != no.seime.openhab.binding.esphome.internal.LogLevel.NONE) {
                    logger.info("[{}] Starting to stream logs to logger " + DEVICE_LOGGER_NAME, logPrefix);

                    frameHelper.send(SubscribeLogsRequest.newBuilder()
                            .setLevel(io.esphome.api.LogLevel.valueOf("LOG_LEVEL_" + config.deviceLogLevel.name()))
                            .build());
                }

                updateStatus(provisioningConnection ? ThingStatus.UNKNOWN : ThingStatus.ONLINE);
                logger.debug("[{}] Device login complete, requesting device info", logPrefix);

                if (!config.deepSleep) {
                    lastMessageReceived = Instant.now();

                    pingWatchdogFuture = executorService.scheduleAtFixedRate(this::checkPingWatchdog,
                            config.pingInterval, config.pingInterval, TimeUnit.SECONDS,
                            String.format("[%s] Ping watchdog", logPrefix));
                } else {
                    scheduleDeepSleepWatchdog();
                }

                // Entity interrogation is decided upon receiving DeviceInfoResponse
                frameHelper.send(DeviceInfoRequest.getDefaultInstance());
            }
        }
    }

    private void checkPingWatchdog() {
        synchronized (connectionStateLock) {
            long timeoutSeconds = (long) config.maxPingTimeouts * config.pingInterval;
            Instant now = Instant.now();
            if (lastMessageReceived.plusSeconds(timeoutSeconds).isBefore(now)) {
                String reason = String.format("No ESPHome messages received for %d seconds",
                        Duration.between(lastMessageReceived, now).getSeconds());
                handleDisconnection(ThingStatusDetail.COMMUNICATION_ERROR, reason);
            } else if (connectionState == ConnectionState.CONNECTED) {
                try {
                    logger.debug("[{}] Sending ping", logPrefix);
                    frameHelper.send(PingRequest.getDefaultInstance());
                } catch (ProtocolAPIError e) {
                    logger.warn("[{}] Error sending ping request", logPrefix, e);
                }
            }
        }
    }

    private void startInterrogation(String compilationTime) throws ProtocolAPIError {
        pendingCompilationTime = compilationTime;
        // Clear the local list of channels; the previous set stays on the Thing (and its channel-type
        // references stay resolvable in the type provider) until updateThing() in ListEntitiesDoneResponse replaces
        // them. Orphaned types are swept later, after updateThing() has propagated, to avoid racing with
        // ThingManagerImpl.normalizeConfiguration.
        dynamicChannelTypeProvider.discardPendingTypes(thing.getUID());
        dynamicChannels.clear();

        // Clean up old actions
        clearThingActions();
        deviceActions.clear();
        audioManager.clearEntities();
        // Create a new classloader for the ThingActions generated from this device, to allow for proper
        // unloading of old classes when the device reappears with different actions after a reconnect
        thingActionClassLoader = new ClassLoader(getClass().getClassLoader()) {
        };

        frameHelper.send(ListEntitiesRequest.getDefaultInstance());
        frameHelper.send(SubscribeHomeAssistantStatesRequest.getDefaultInstance());
    }

    private void scheduleDeepSleepWatchdog() {
        cancelDeepSleepWatchdog();
        if (config.deepSleepTimeoutSeconds > 0) {
            deepSleepWatchdogFuture = executorService
                    .schedule(
                            () -> updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.GONE,
                                    String.format(
                                            "Device in deep sleep mode was not made connectable within timeout of %ds",
                                            config.deepSleepTimeoutSeconds)),
                            config.deepSleepTimeoutSeconds, TimeUnit.SECONDS);
        }
    }

    private void applyLastKnownIpAddressPolicy(ResolvedConnectionTarget connectionTarget) {
        if (!connectionTarget.cacheLastKnownIpAddress()) {
            setThingProperty(PROPERTY_LAST_KNOWN_IP_ADDRESS, null);
        }
    }

    private void persistLastKnownIpAddress() {
        String ipAddress = resolvedIpAddressForCurrentConnection;
        if (StringUtils.isNotBlank(ipAddress)) {
            setThingProperty(PROPERTY_LAST_KNOWN_IP_ADDRESS, ipAddress);
        }
    }

    private void setThingProperty(String key, @Nullable String value) {
        if (Objects.equals(thing.getProperties().get(key), value)) {
            return;
        }
        Map<String, String> props = new HashMap<>(thing.getProperties());
        if (value == null) {
            props.remove(key);
        } else {
            props.put(key, value);
        }
        updateThing(editThing().withProperties(props).build());
    }

    public void addChannelType(ChannelType channelType) {
        dynamicChannelTypeProvider.addChannelType(thing.getUID(), channelType);
    }

    public void addDescription(ChannelUID channelUID, StateDescription stateDescription) {
        stateDescriptionProvider.setDescription(channelUID, stateDescription);
    }

    public void addDescription(ChannelUID channelUID, CommandDescription commandDescription) {
        stateDescriptionProvider.setDescription(channelUID, commandDescription);
    }

    public void addChannel(Channel channel) {
        dynamicChannels.add(channel);
    }

    public boolean isDisposed() {
        return disposed;
    }

    /**
     * @return true if advertisements are subscribed on the current connection, false if they could not be, e.g.
     *         because the device is not connected
     */
    public boolean listenForBLEAdvertisements(ESPHomeBluetoothProxyHandler espHomeBluetoothProxyHandler) {
        synchronized (connectionStateLock) {
            this.espHomeBluetoothProxyHandler = espHomeBluetoothProxyHandler;
            if (config.enableBluetoothProxy && bluetoothProxySupported && !bluetoothProxyStarted
                    && connectionState == ConnectionState.CONNECTED && !provisioningConnection) {
                try {
                    logger.info("[{}] Starting BLE proxy", logPrefix);
                    frameHelper.send(SubscribeBluetoothLEAdvertisementsRequest.getDefaultInstance());
                    bluetoothProxyStarted = true;
                } catch (Exception e) {
                    logger.error("[{}] Error starting BLE proxy", logPrefix, e);
                }
                if (bluetoothProxyStarted) {
                    subscribeBluetoothConnectionsFree();
                }
            }
            return bluetoothProxyStarted;
        }
    }

    /**
     * Logs when the Thing configuration and the firmware disagree about the Bluetooth proxy: a warning if the proxy is
     * enabled but the firmware lacks it, an info message if the firmware has it but it is not enabled. Logged when
     * the firmware's support changes, not on every reconnect.
     */
    private void logBluetoothProxySupport(boolean supported) {
        if (Boolean.valueOf(supported).equals(loggedBluetoothProxySupport)) {
            return;
        }
        loggedBluetoothProxySupport = supported;
        if (config.enableBluetoothProxy && !supported) {
            logger.warn(
                    "[{}] Thing is configured with 'enableBluetoothProxy', but the ESPHome device firmware does not include 'bluetooth_proxy'. The device will not be used as a Bluetooth proxy",
                    logPrefix);
        } else if (!config.enableBluetoothProxy && supported) {
            logger.info(
                    "[{}] ESPHome device firmware includes 'bluetooth_proxy', but the Thing is not configured to use it. Set 'enableBluetoothProxy' to true to use the device as a Bluetooth proxy",
                    logPrefix);
        }
    }

    /**
     * @return true if the firmware reports its Bluetooth scanner state and lets the scanner mode be set
     */
    public boolean supportsBluetoothScannerMode() {
        return (bluetoothProxyFeatureFlags & BLUETOOTH_PROXY_FEATURE_STATE_AND_MODE) != 0;
    }

    /**
     * @return true if advertisements are subscribed on the current connection
     */
    public boolean isBluetoothProxyStarted() {
        return bluetoothProxyStarted;
    }

    /**
     * @return a number that changes on every connect and disconnect, identifying the current API connection
     */
    public long getConnectionGeneration() {
        return connectionGeneration;
    }

    /**
     * Asks a proxy that supports active connections for its free connection slots. The ESP answers with its current
     * count and afterwards reports every change, which the proxy handler uses to pick an ESP for connects. Only sent
     * when the device info announced active connections; other proxies are not sent the request. Call with
     * {@code connectionStateLock} held.
     */
    private void subscribeBluetoothConnectionsFree() {
        if ((bluetoothProxyFeatureFlags & BLUETOOTH_PROXY_FEATURE_ACTIVE_CONNECTIONS) == 0
                || connectionState != ConnectionState.CONNECTED || provisioningConnection) {
            return;
        }
        try {
            logger.debug("[{}] Subscribing to free BLE connection slots", logPrefix);
            frameHelper.send(SubscribeBluetoothConnectionsFreeRequest.getDefaultInstance());
        } catch (Exception e) {
            logger.warn("[{}] Error subscribing to free BLE connection slots", logPrefix, e);
        }
    }

    public void stopListeningForBLEAdvertisements() {
        synchronized (connectionStateLock) {
            if (connectionState == ConnectionState.CONNECTED && !provisioningConnection) {
                try {
                    logger.info("[{}] Stopping BLE proxy", logPrefix);
                    frameHelper.send(UnsubscribeBluetoothLEAdvertisementsRequest.getDefaultInstance());
                } catch (Exception e) {
                    logger.warn("[{}] Error stopping BLE proxy", logPrefix, e);
                }
            }

            bluetoothProxyStarted = false;
            espHomeBluetoothProxyHandler = null;
        }
    }

    public void executeAPIAction(ExecuteServiceRequest cmd) {
        synchronized (connectionStateLock) {
            if (disposed || provisioningConnection || connectionState != ConnectionState.CONNECTED) {
                logger.warn("[{}] Not connected, cannot execute API action {}", logPrefix, cmd.getKey());
            } else {
                try {
                    frameHelper.send(cmd);
                } catch (ProtocolAPIError e) {
                    logger.warn("[{}] Error sending API action {}", logPrefix, e.getMessage(), e);
                }
            }
        }
    }

    private void cancelPingWatchdog() {
        if (pingWatchdogFuture != null) {
            pingWatchdogFuture.cancel(true);
            pingWatchdogFuture = null;
        }
    }

    private void cancelDeepSleepWatchdog() {
        if (deepSleepWatchdogFuture != null) {
            deepSleepWatchdogFuture.cancel(true);
            deepSleepWatchdogFuture = null;
        }
    }

    private void cancelConnectFuture() {
        if (connectFuture != null) {
            connectFuture.cancel(true);
            connectFuture = null;
        }
    }

    private void scheduleConnectionTimeoutWatchdog(String name, String message) {
        synchronized (connectionStateLock) {
            cancelConnectionTimeoutWatchdog();
            long generation = connectionGeneration;
            long timeoutGeneration = connectionTimeoutGeneration;
            connectionTimeoutFuture = executorService.schedule(() -> {
                synchronized (connectionStateLock) {
                    // Cancellation cannot stop a task already waiting for this lock.
                    if (!disposed && generation == connectionGeneration
                            && timeoutGeneration == connectionTimeoutGeneration) {
                        handleDisconnection(ThingStatusDetail.COMMUNICATION_ERROR, message);
                    }
                }
            }, config.connectTimeout, TimeUnit.SECONDS, String.format("[%s] %s", logPrefix, name));
        }
    }

    private void cancelConnectionTimeoutWatchdog() {
        connectionTimeoutGeneration++;
        if (connectionTimeoutFuture != null) {
            connectionTimeoutFuture.cancel(true);
            connectionTimeoutFuture = null;
        }
    }

    private void scheduleConnect(int delaySeconds) {
        synchronized (connectionStateLock) {
            cancelConnectFuture();
            connectFuture = executorService.schedule(this::connect, delaySeconds, TimeUnit.SECONDS,
                    String.format("[%s] Connect", logPrefix), 7000);
        }
    }

    public boolean isInterrogated() {
        return interrogated;
    }

    public List<Channel> getDynamicChannels() {
        return dynamicChannels;
    }

    public String getLogPrefix() {
        return logPrefix;
    }

    public void onDeviceReappeared() {
        logger.debug("[{}] Device reappeared via mDNS, connection state {}", logPrefix, connectionState);
        synchronized (connectionStateLock) {
            ScheduledFuture<?> cF = connectFuture;
            if (connectionState == ConnectionState.UNINITIALIZED
                    && (cF == null || cF.getDelay(TimeUnit.SECONDS) > 0 || config.deepSleep)) {
                logger.info("[{}] Device reappeared via mDNS, triggering immediate reconnect", logPrefix);
                exponentialBackoff.reset();
                scheduleConnect(0);
            }
        }
    }

    public @Nullable String getDeviceId() {
        return config != null ? config.deviceId : null;
    }

    @Override
    public void onVersionUpdate(String version) {
        String currentVersion = thing.getProperties().get(Thing.PROPERTY_FIRMWARE_VERSION);
        updateVersionChannels(currentVersion, version);
    }

    private void updateVersionChannels(@Nullable String currentVersion, @Nullable String latestVersion) {
        if (latestVersion != null) {
            updateState(new ChannelUID(thing.getUID(), BindingConstants.CHANNEL_LATEST_FIRMWARE_VERSION),
                    new StringType(latestVersion));
            if (currentVersion != null) {
                boolean updateAvailable = ESPHomeVersionService.isVersionNewer(latestVersion, currentVersion,
                        logPrefix);
                updateState(new ChannelUID(thing.getUID(), BindingConstants.CHANNEL_FIRMWARE_UPDATE_AVAILABLE),
                        updateAvailable ? OpenClosedType.OPEN : OpenClosedType.CLOSED);
            }
        }
    }

    public @Nullable String getHostname() {
        return config != null ? config.hostname : null;
    }

    /**
     * Serial port open, close and modem pin changes use the connection lock, so they can't overlap a disconnect or an
     * incoming packet.
     */
    public Object getSerialProxyLock() {
        return connectionStateLock;
    }

    /**
     * The voice assistant source uses the connection lock, so its state can't change while a packet or disconnect is
     * being handled.
     */
    public Object getAudioLock() {
        return connectionStateLock;
    }

    public @Nullable String getResolvedIpAddress() {
        return resolvedIpAddressForCurrentConnection;
    }

    public int getPort() {
        return config != null ? config.port : 6053;
    }

    public @Nullable String getEspHomeDeviceName() {
        return espHomeDeviceName;
    }

    @FunctionalInterface
    private interface MessageConsumer<T extends GeneratedMessage> {
        void accept(T message) throws ProtocolAPIError;
    }

    private enum ConnectionState {
        // Initial state, no connection
        UNINITIALIZED,
        // TCP connect ongoing
        CONNECTING,
        // TCP connected to ESPHome, first handshake sent
        HELLO_SENT,

        // Connection established
        CONNECTED

    }

    public FirmwareUpgradeService getFirmwareUpgradeService() {
        return firmwareUpgradeService;
    }

    public ESPHomeVersionService getVersionService() {
        return versionService;
    }
}
