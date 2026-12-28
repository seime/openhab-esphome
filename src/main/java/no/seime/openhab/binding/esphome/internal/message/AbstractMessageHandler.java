package no.seime.openhab.binding.esphome.internal.message;

import static org.openhab.core.library.CoreItemFactory.DATETIME;
import static org.openhab.core.library.CoreItemFactory.NUMBER;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.stream.Collectors;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.type.*;
import org.openhab.core.types.*;
import org.openhab.core.types.util.UnitUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.protobuf.GeneratedMessage;

import io.esphome.api.EntityCategory;
import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.EntityIds;
import no.seime.openhab.binding.esphome.internal.comm.ProtocolAPIError;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;
import no.seime.openhab.binding.esphome.internal.message.deviceclass.DeviceClass;
import no.seime.openhab.binding.esphome.internal.message.deviceclass.SensorNumberDeviceClass;
import no.seime.openhab.binding.esphome.internal.util.Debug;

@NonNullByDefault
public abstract class AbstractMessageHandler<S extends @Nullable GeneratedMessage, T extends @Nullable GeneratedMessage> {

    private final Logger logger = LoggerFactory.getLogger(AbstractMessageHandler.class);
    protected final ESPHomeHandler handler;

    protected AbstractMessageHandler(ESPHomeHandler handler) {
        this.handler = handler;
    }

    protected ChannelType addChannelType(final String entityName, final String itemType,
            @Nullable final Set<String> tags, @Nullable String category, EntityCategory entityCategory,
            boolean disabledByDefault) {
        return addChannelType(entityName, itemType, tags, category, entityCategory, disabledByDefault, null);
    }

    /**
     * As {@link #addChannelType(String, String, Set, String, EntityCategory, boolean)}, with a config description for
     * the channel's own parameters.
     */
    protected ChannelType addChannelType(final String entityName, final String itemType,
            @Nullable final Set<String> tags, @Nullable String category, EntityCategory entityCategory,
            boolean disabledByDefault, @Nullable URI configDescriptionURI) {

        String label = createChannelLabel(entityName);
        boolean advanced = disabledByDefault || entityCategory != EntityCategory.ENTITY_CATEGORY_NONE;
        List<@Nullable String> properties = new ArrayList<>(
                Arrays.asList(label, itemType, category, Boolean.toString(advanced)));
        if (tags != null) {
            // sort tags because their order is immaterial.
            properties.addAll(new TreeSet<>(tags));
        }
        if (configDescriptionURI != null) {
            // only added when set, so existing channel type ids stay the same
            properties.add(configDescriptionURI.toString());
        }
        // Length-prefix each value to avoid ambiguous concatenations.
        String key = properties.stream().map(value -> value == null ? "-1:" : value.length() + ":" + value)
                .collect(Collectors.joining());
        final ChannelTypeUID channelTypeUID = new ChannelTypeUID(BindingConstants.BINDING_ID,
                UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString());

        final StateChannelTypeBuilder channelTypeBuilder = ChannelTypeBuilder.state(channelTypeUID, label, itemType);
        if (tags != null && !tags.isEmpty()) {
            channelTypeBuilder.withTags(tags);
        }

        if (category != null) {
            channelTypeBuilder.withCategory(category);
        }

        if (configDescriptionURI != null) {
            channelTypeBuilder.withConfigDescriptionURI(configDescriptionURI);
        }

        channelTypeBuilder.withAutoUpdatePolicy(AutoUpdatePolicy.VETO);
        channelTypeBuilder.isAdvanced(advanced);

        ChannelType channelType = channelTypeBuilder.build();

        logger.trace("[{}] Created new channel type {}", handler.getLogPrefix(), channelType.getUID());

        return channelType;
    }

    /**
     * Creates a channel type for a {@code TRIGGER} channel. The type id is derived from the same properties as for
     * state channel types, prefixed so a trigger type never shares an id with a state type.
     */
    protected ChannelType addTriggerChannelType(final String entityName, @Nullable String category,
            EntityCategory entityCategory, boolean disabledByDefault) {
        String label = createChannelLabel(entityName);
        boolean advanced = disabledByDefault || entityCategory != EntityCategory.ENTITY_CATEGORY_NONE;
        List<@Nullable String> properties = Arrays.asList("trigger", label, category, Boolean.toString(advanced));
        String key = properties.stream().map(value -> value == null ? "-1:" : value.length() + ":" + value)
                .collect(Collectors.joining());
        ChannelTypeUID channelTypeUID = new ChannelTypeUID(BindingConstants.BINDING_ID,
                UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString());
        TriggerChannelTypeBuilder builder = ChannelTypeBuilder.trigger(channelTypeUID, label).isAdvanced(advanced);
        if (category != null) {
            builder.withCategory(category);
        }
        return builder.build();
    }

    protected static StateDescription readOnlyStateDescription() {
        return Objects.requireNonNull(
                StateDescriptionFragmentBuilder.create().withReadOnly(true).build().toStateDescription());
    }

    protected static StateDescription patternStateDescription(String pattern) {
        return patternStateDescription(pattern, false);
    }

    protected static StateDescription patternStateDescription(String pattern, boolean readOnly) {
        return Objects.requireNonNull(StateDescriptionFragmentBuilder.create().withPattern(pattern)
                .withReadOnly(readOnly).build().toStateDescription());
    }

    protected static StateDescription numericStateDescription(@Nullable String pattern, @Nullable BigDecimal step,
            @Nullable BigDecimal min, @Nullable BigDecimal max) {
        return numericStateDescription(pattern, step, min, max, false);
    }

    protected static StateDescription numericStateDescription(@Nullable String pattern, @Nullable BigDecimal step,
            @Nullable BigDecimal min, @Nullable BigDecimal max, boolean readOnly) {
        StateDescriptionFragmentBuilder builder = StateDescriptionFragmentBuilder.create().withReadOnly(readOnly);

        if (pattern != null) {
            builder.withPattern(pattern);
        }

        if (step != null) {
            builder.withStep(step);
        }

        if (min != null) {
            builder.withMinimum(min);
        }

        if (max != null) {
            builder.withMaximum(max);
        }

        return Objects.requireNonNull(builder.build().toStateDescription());
    }

    protected static StateDescription optionListStateDescription(final Collection<?> options) {
        return optionListStateDescription(options, false);
    }

    protected static StateDescription optionListStateDescription(final Collection<?> options, boolean readOnly) {

        StateDescriptionFragmentBuilder builder = StateDescriptionFragmentBuilder.create().withPattern("%s")
                .withReadOnly(readOnly);

        final List<StateOption> stateOptions = options.stream().map(e -> new StateOption(e.toString(), e.toString()))
                .collect(Collectors.toList());
        builder.withOptions(stateOptions);

        return Objects.requireNonNull(builder.build().toStateDescription());
    }

    protected static CommandDescription optionListCommandDescription(Collection<?> options) {
        CommandDescriptionBuilder builder = CommandDescriptionBuilder.create();

        final List<CommandOption> commandOptions = options.stream()
                .map(e -> new CommandOption(e.toString(), e.toString())).collect(Collectors.toList());
        builder.withCommandOptions(commandOptions);

        return builder.build();
    }

    protected Configuration configuration(@Nullable String entityType, int entityKey, @Nullable String entityField) {
        Configuration configuration = new Configuration();
        configuration.put(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_KEY, entityKey);
        if (entityField != null) {
            configuration.put(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_FIELD, entityField);
        }

        if (entityType != null) {
            configuration.put(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_TYPE, entityType);
        }

        return configuration;
    }

    public abstract void handleCommand(Channel channel, Command command, int key) throws ProtocolAPIError;

    public abstract void buildChannels(S rsp);

    protected String resolveNumericItemType(String unit, String name, DeviceClass deviceClass,
            Configuration configuration) {
        // Guard against special "no unit" values before attempting to parse or validate
        if (unit == null || "None".equals(unit) || unit.isEmpty()) {
            return CoreItemFactory.NUMBER;
        }
        if (UnitUtils.parseUnit(unit) == null) {
            logger.info(
                    "[{}] Unit of measurement '{}' is not supported by openHAB, ignoring and using plain 'Number' for entity '{}'",
                    handler.getLogPrefix(), unit, name);
            return CoreItemFactory.NUMBER;
        }

        configuration.put("unit", unit);

        String itemTypeFromUnit = getItemTypeBaseOnUnit(unit);
        String itemTypeToUse;

        if (itemTypeFromUnit != null && deviceClass != null) {
            if (!deviceClass.getItemType().equals(itemTypeFromUnit)) {
                // Verify that unit matches device_class as well
                itemTypeToUse = itemTypeFromUnit;
                if (!deviceClass.isDefault()) {
                    logger.warn(
                            "[{}] Unexpected combination of device_class '{}' and unit '{}' for entity '{}'. Returning item type '{}' based on unit",
                            handler.getLogPrefix(), deviceClass.getDeviceClass(), unit, name, itemTypeToUse);
                }
            } else {
                itemTypeToUse = deviceClass.getItemType();
                logger.debug("[{}] Using item type '{}' based on device_class '{}' and unit '{}'",
                        handler.getLogPrefix(), itemTypeToUse, deviceClass.getDeviceClass(), unit);
            }

        } else if (itemTypeFromUnit != null) {
            itemTypeToUse = itemTypeFromUnit;
            logger.debug(
                    "[{}] Using item type '{}' based on unit '{}' for entity '{}' since device_class is either missing from ESPHome device configuration or openhab mapping is incomplete",
                    handler.getLogPrefix(), itemTypeToUse, unit, name);
        } else {
            itemTypeToUse = deviceClass.getItemType();
            logger.debug("[{}] Using item type '{}' based on device_class '{}' ", handler.getLogPrefix(), itemTypeToUse,
                    deviceClass.getDeviceClass());
        }
        return itemTypeToUse;
    }

    private @Nullable String getItemTypeBaseOnUnit(String unitOfMeasurement) {

        unitOfMeasurement = transformUnit(unitOfMeasurement);

        Unit<?> unit = UnitUtils.parseUnit(unitOfMeasurement);
        if (unit != null) {
            String dimension = UnitUtils.getDimensionName(unit);
            if (dimension != null) {
                return String.format("%s:%s", NUMBER, dimension);
            }
        }
        return null;
    }

    protected String transformUnit(String unitOfMeasurement) {
        return switch (unitOfMeasurement) {
            case "seconds" -> "s";
            default -> unitOfMeasurement;
        };
    }

    public abstract void handleState(T rsp);

    protected void registerChannel(Channel channel, ChannelType channelType) {
        registerChannel(channel, channelType, null, null);
    }

    protected void registerChannel(Channel channel, ChannelType channelType, StateDescription stateDescription) {
        registerChannel(channel, channelType, stateDescription, null);
    }

    protected void registerChannel(Channel channel, ChannelType channelType,
            @Nullable StateDescription stateDescription, @Nullable CommandDescription commandDescription) {
        if (logger.isDebugEnabled()) {
            logger.debug("[{}] Registering channel {} with channel type {}", handler.getLogPrefix(), channel.getUID(),
                    channelType.getUID());
        }
        if (logger.isTraceEnabled()) {
            logger.trace("[{}] Registering channel: {}", handler.getLogPrefix(), Debug.channelToString(channel));
            logger.trace("[{}] Channel type:        {}", handler.getLogPrefix(),
                    Debug.channelTypeToString(channelType));
        }
        handler.addChannelType(channelType);
        handler.addChannel(channel);
        if (stateDescription != null) {
            handler.addDescription(channel.getUID(), stateDescription);
        }
        if (commandDescription != null) {
            handler.addDescription(channel.getUID(), commandDescription);
        }
    }

    protected State toNumericState(Channel channel, float state, boolean missingState) {
        if (missingState) {
            return UnDefType.NULL;
        } else if (Float.isNaN(state)) {
            return UnDefType.UNDEF;
        } else {
            Configuration configuration = channel.getConfiguration();
            String deviceClass = (String) configuration.get("deviceClass");
            if (deviceClass != null) {
                SensorNumberDeviceClass sensorDeviceClass = SensorNumberDeviceClass.fromDeviceClass(deviceClass);
                if (sensorDeviceClass != null) {
                    if (sensorDeviceClass.getItemType().startsWith(NUMBER)) {
                        return toNumericState(channel, state);
                    } else if (sensorDeviceClass.getItemType().startsWith(DATETIME)) {
                        return toDateTimeState((int) state, missingState);
                    } else {
                        logger.warn(
                                "[{}] Expected SensorNumberDeviceClass '{}' to be of item type Number[:Dimension]. Returning undef",
                                handler.getLogPrefix(), deviceClass);
                        return UnDefType.UNDEF;
                    }
                } else {
                    return toNumericState(channel, state);
                }
            } else {
                return toNumericState(channel, state);
            }
        }
    }

    private State toNumericState(Channel channel, float state) {

        Configuration configuration = channel.getConfiguration();
        String unitString = (String) configuration.get("unit");
        if (unitString != null) {
            /*
             * if ("%".equals(unitString)) {
             * // TODO PercentType does not seem to work well
             * return new DecimalType(state);
             * }
             */
            unitString = transformUnit(unitString);
            Unit<?> unit = UnitUtils.parseUnit(unitString);
            if (unit != null) {
                return new QuantityType<>(state, unit);
            } else {
                return new DecimalType(state);
            }
        } else {
            return new DecimalType(state);
        }
    }

    public Optional<Channel> findChannelByKey(int key) {
        return handler.getThing().getChannels().stream()
                .filter(e -> BigDecimal.valueOf(key)
                        .equals(e.getConfiguration().get(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_KEY)))
                .findFirst();
    }

    public Optional<Channel> findChannelByKeyAndField(int key, String field) {
        return handler.getThing().getChannels().stream().filter(channel -> BigDecimal.valueOf(key)
                .equals(channel.getConfiguration().get(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_KEY))
                && field.equals(channel.getConfiguration().get(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_FIELD)))
                .findFirst();
    }

    public void handleMessage(GeneratedMessage message) {
        if (message.getClass().getSimpleName().startsWith("ListEntities")) {
            buildChannels((S) message);
        } else {

            try {
                handleState((T) message);
            } catch (Exception e) {
                logger.warn("[{}] Error updating OH state", handler.getLogPrefix(), e);
            }
        }
    }

    protected @Nullable String getChannelIcon(String icon, @Nullable String defaultCategoryIcon) {
        if (icon.isEmpty()) {
            return defaultCategoryIcon;
        } else {
            return "if:" + icon;
        }
    }

    protected String createChannelLabel(String entityName, String channelName) {
        return String.format("%s %s", createChannelLabel(entityName), channelName).trim();
    }

    protected String createChannelLabel(String entityName) {
        if (entityName != null && !entityName.isEmpty()) {
            return entityName;
        } else {
            return "None";
        }
    }

    protected ChannelUID createChannelUID(String entityName, String entityType, String channelName) {
        String id = sanitizeObjectId(entityName, entityType, "#" + channelName);
        return new ChannelUID(handler.getThing().getUID(), String.format("%s#%s", id, channelName));
    }

    protected ChannelUID createChannelUID(String entityName, String entityType) {
        String id = sanitizeObjectId(entityName, entityType, "");
        return new ChannelUID(handler.getThing().getUID(), id);
    }

    private String sanitizeObjectId(String entityName, String entityType, String channelSuffix) {
        String idFromName = entityName == null ? "" : EntityIds.fromName(entityName);
        String objectId = idFromName.isEmpty() ? "none" : idFromName;
        String uid = objectId;
        if (objectId.equals(handler.getThing().getProperties().get("name"))) {
            // Happens if entity has no name, and then provides the objectId as the name. Then we need to ensure unique
            // id based on entity type as only 1 entity of each type can have no name.
            uid = String.format("%s_%s", objectId, entityType.toLowerCase());
        } else if (handler.getDynamicChannels().stream().map(channel -> channel.getUID().getId())
                .anyMatch(id -> id.equals(objectId) || id.equals(objectId + channelSuffix))) {
            // Happens if multiple entities have same name. Then we need to ensure unique id based on entity type.
            uid = String.format("%s_%s", objectId, entityType.toLowerCase());
        }

        return uid;
    }

    protected State toDateTimeState(int epochSeconds, boolean missingState) {
        if (missingState) {
            return UnDefType.NULL;
        } else {
            return new DateTimeType(
                    ZonedDateTime.ofInstant(Instant.ofEpochSecond(epochSeconds), ZoneId.systemDefault()));
        }
    }

    protected DeviceClass resolveDeviceClassAndSetInConfiguration(@Nullable Configuration configuration,
            @Nullable DeviceClass deviceClass, DeviceClass defaultDeviceClass, String rawDeviceClass, String entity,
            String documentationLink) {

        if (deviceClass == null) {
            logger.warn(
                    "[{}] Device class '{}' unknown, using 'None' for entity '{}'. To get rid of this log message, set 'device_class' attribute to '' or a value from this list: {}",
                    handler.getLogPrefix(), rawDeviceClass, entity, documentationLink);
            deviceClass = defaultDeviceClass;
        }
        if (configuration != null) {
            configuration.put("deviceClass", deviceClass.getDeviceClass());
        }
        return deviceClass;
    }

    protected Set<String> createSemanticTags(String point, DeviceClass deviceClass) {
        Set<String> semanticTags = new HashSet<>();
        semanticTags.add(point);
        String semanticType = deviceClass.getSemanticType();
        if (semanticType != null) {
            semanticTags.add(semanticType);
        }

        return semanticTags;
    }
}
