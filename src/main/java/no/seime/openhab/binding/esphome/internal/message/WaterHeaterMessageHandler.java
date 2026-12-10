package no.seime.openhab.binding.esphome.internal.message;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.measure.Unit;
import javax.measure.quantity.Temperature;

import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.ImperialUnits;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.type.ChannelKind;
import org.openhab.core.thing.type.ChannelType;
import org.openhab.core.types.Command;
import org.openhab.core.types.State;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.esphome.api.ListEntitiesWaterHeaterResponse;
import io.esphome.api.TemperatureUnit;
import io.esphome.api.WaterHeaterCommandHasField;
import io.esphome.api.WaterHeaterCommandRequest;
import io.esphome.api.WaterHeaterMode;
import io.esphome.api.WaterHeaterStateResponse;
import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.EntityTypes;
import no.seime.openhab.binding.esphome.internal.comm.ProtocolAPIError;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

/**
 * ESPHome water heater entities. Channels are created from the feature flags the device reports; temperatures are
 * sent and shown in the unit the water heater reports.
 */
public class WaterHeaterMessageHandler
        extends AbstractMessageHandler<ListEntitiesWaterHeaterResponse, WaterHeaterStateResponse> {

    public static final String CHANNEL_CURRENT_TEMPERATURE = "current_temperature";
    public static final String CHANNEL_TARGET_TEMPERATURE = "target_temperature";
    public static final String CHANNEL_TARGET_TEMPERATURE_LOW = "target_temperature_low";
    public static final String CHANNEL_TARGET_TEMPERATURE_HIGH = "target_temperature_high";
    public static final String CHANNEL_MODE = "mode";
    public static final String CHANNEL_AWAY = "away";
    public static final String CHANNEL_ON = "on";

    // esphome/components/water_heater/water_heater.h
    static final int SUPPORTS_CURRENT_TEMPERATURE = 1;
    static final int SUPPORTS_TARGET_TEMPERATURE = 1 << 1;
    static final int SUPPORTS_OPERATION_MODE = 1 << 2;
    static final int SUPPORTS_AWAY_MODE = 1 << 3;
    static final int SUPPORTS_ON_OFF = 1 << 4;
    static final int SUPPORTS_TWO_POINT_TARGET_TEMPERATURE = 1 << 5;

    static final int STATE_AWAY = 1;
    static final int STATE_ON = 1 << 1;

    private static final String ITEM_TYPE_TEMPERATURE = CoreItemFactory.NUMBER + ":Temperature";
    private static final String MODE_PREFIX = "WATER_HEATER_MODE_";

    private final Logger logger = LoggerFactory.getLogger(WaterHeaterMessageHandler.class);

    private final Map<Integer, Unit<Temperature>> units = new ConcurrentHashMap<>();

    public WaterHeaterMessageHandler(ESPHomeHandler handler) {
        super(handler);
    }

    static String modeName(WaterHeaterMode mode) {
        return mode.name().substring(MODE_PREFIX.length());
    }

    static @Nullable WaterHeaterMode toMode(String name) {
        try {
            return WaterHeaterMode.valueOf(MODE_PREFIX + name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static Unit<Temperature> toUnit(TemperatureUnit unit) {
        return switch (unit) {
            case TEMPERATURE_UNIT_FAHRENHEIT -> ImperialUnits.FAHRENHEIT;
            case TEMPERATURE_UNIT_KELVIN -> Units.KELVIN;
            default -> SIUnits.CELSIUS;
        };
    }

    @Override
    public void buildChannels(ListEntitiesWaterHeaterResponse rsp) {
        int key = rsp.getKey();
        int features = rsp.getSupportedFeatures();
        units.put(key, toUnit(rsp.getTemperatureUnit()));

        if ((features & SUPPORTS_CURRENT_TEMPERATURE) != 0) {
            ChannelType type = addChannelType(rsp.getName() + " Current temperature", ITEM_TYPE_TEMPERATURE,
                    Set.of("Measurement", "Temperature"), "temperature", rsp.getEntityCategory(),
                    rsp.getDisabledByDefault());
            register(rsp, CHANNEL_CURRENT_TEMPERATURE, "Current temperature", ITEM_TYPE_TEMPERATURE, type,
                    numericStateDescription("%.1f %unit%", null, null, null, true));
        }
        if ((features & SUPPORTS_TWO_POINT_TARGET_TEMPERATURE) != 0) {
            addTargetTemperatureChannel(rsp, CHANNEL_TARGET_TEMPERATURE_LOW, "Target temperature low");
            addTargetTemperatureChannel(rsp, CHANNEL_TARGET_TEMPERATURE_HIGH, "Target temperature high");
        } else if ((features & SUPPORTS_TARGET_TEMPERATURE) != 0) {
            addTargetTemperatureChannel(rsp, CHANNEL_TARGET_TEMPERATURE, "Target temperature");
        }
        if ((features & SUPPORTS_OPERATION_MODE) != 0 && rsp.getSupportedModesCount() > 0) {
            ChannelType type = addChannelType(rsp.getName() + " Mode", CoreItemFactory.STRING,
                    Set.of("Control", "Mode"), "heating", rsp.getEntityCategory(), rsp.getDisabledByDefault());
            List<String> modes = rsp.getSupportedModesList().stream()
                    .filter(mode -> mode != WaterHeaterMode.UNRECOGNIZED).map(WaterHeaterMessageHandler::modeName)
                    .toList();
            register(rsp, CHANNEL_MODE, "Mode", CoreItemFactory.STRING, type, optionListStateDescription(modes));
        }
        if ((features & SUPPORTS_AWAY_MODE) != 0) {
            ChannelType type = addChannelType(rsp.getName() + " Away", CoreItemFactory.SWITCH,
                    Set.of("Control", "Mode"), "presence", rsp.getEntityCategory(), rsp.getDisabledByDefault());
            register(rsp, CHANNEL_AWAY, "Away", CoreItemFactory.SWITCH, type, null);
        }
        if ((features & SUPPORTS_ON_OFF) != 0) {
            ChannelType type = addChannelType(rsp.getName() + " Power", CoreItemFactory.SWITCH,
                    Set.of("Switch", "Power"), getChannelIcon(rsp.getIcon(), "switch"), rsp.getEntityCategory(),
                    rsp.getDisabledByDefault());
            register(rsp, CHANNEL_ON, "Power", CoreItemFactory.SWITCH, type, null);
        }
    }

    private void addTargetTemperatureChannel(ListEntitiesWaterHeaterResponse rsp, String field, String label) {
        ChannelType type = addChannelType(rsp.getName() + " " + label, ITEM_TYPE_TEMPERATURE,
                Set.of("Setpoint", "Temperature"), "temperature", rsp.getEntityCategory(), rsp.getDisabledByDefault());
        BigDecimal step = rsp.getTargetTemperatureStep() > 0 ? BigDecimal.valueOf(rsp.getTargetTemperatureStep())
                : null;
        boolean hasRange = rsp.getMaxTemperature() > rsp.getMinTemperature();
        register(rsp, field, label, ITEM_TYPE_TEMPERATURE, type,
                // min, max and step are in the heater's unit, so the pattern names that unit too
                numericStateDescription("%.1f " + toUnit(rsp.getTemperatureUnit()).getSymbol(), step,
                        hasRange ? BigDecimal.valueOf(rsp.getMinTemperature()) : null,
                        hasRange ? BigDecimal.valueOf(rsp.getMaxTemperature()) : null));
    }

    private void register(ListEntitiesWaterHeaterResponse rsp, String field, String label, String itemType,
            ChannelType type, @Nullable StateDescription stateDescription) {
        Channel channel = ChannelBuilder.create(createChannelUID(rsp.getName(), EntityTypes.WATER_HEATER, field))
                .withLabel(createChannelLabel(rsp.getName(), label)).withKind(ChannelKind.STATE).withType(type.getUID())
                .withAcceptedItemType(itemType)
                .withConfiguration(configuration(EntityTypes.WATER_HEATER, rsp.getKey(), field)).build();
        registerChannel(channel, type, stateDescription, null);
    }

    @Override
    public void handleCommand(Channel channel, Command command, int key) throws ProtocolAPIError {
        String field = (String) channel.getConfiguration().get(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_FIELD);
        WaterHeaterCommandRequest.Builder builder = WaterHeaterCommandRequest.newBuilder().setKey(key);
        if (field == null) {
            logger.warn("[{}] No field configured for water heater channel {}", handler.getLogPrefix(),
                    channel.getUID());
            return;
        }
        switch (field) {
            case CHANNEL_TARGET_TEMPERATURE, CHANNEL_TARGET_TEMPERATURE_LOW, CHANNEL_TARGET_TEMPERATURE_HIGH -> {
                Float temperature = toDeviceTemperature(key, command);
                if (temperature == null) {
                    unsupported(channel, command, "a temperature");
                    return;
                }
                switch (field) {
                    case CHANNEL_TARGET_TEMPERATURE -> builder.setTargetTemperature(temperature)
                            .setHasFields(WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_TARGET_TEMPERATURE_VALUE);
                    case CHANNEL_TARGET_TEMPERATURE_LOW -> builder.setTargetTemperatureLow(temperature).setHasFields(
                            WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_TARGET_TEMPERATURE_LOW_VALUE);
                    default -> builder.setTargetTemperatureHigh(temperature).setHasFields(
                            WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_TARGET_TEMPERATURE_HIGH_VALUE);
                }
            }
            case CHANNEL_MODE -> {
                WaterHeaterMode mode = command instanceof StringType ? toMode(command.toString()) : null;
                if (mode == null) {
                    unsupported(channel, command, "one of the supported modes");
                    return;
                }
                builder.setMode(mode).setHasFields(WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_MODE_VALUE);
            }
            case CHANNEL_AWAY -> {
                if (!(command instanceof OnOffType onOff)) {
                    unsupported(channel, command, "ON or OFF");
                    return;
                }
                builder.setState(onOff == OnOffType.ON ? STATE_AWAY : 0)
                        .setHasFields(WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_AWAY_STATE_VALUE);
            }
            case CHANNEL_ON -> {
                if (!(command instanceof OnOffType onOff)) {
                    unsupported(channel, command, "ON or OFF");
                    return;
                }
                builder.setState(onOff == OnOffType.ON ? STATE_ON : 0)
                        .setHasFields(WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_ON_STATE_VALUE);
            }
            default -> {
                unsupported(channel, command, "nothing: the channel is read-only");
                return;
            }
        }
        handler.sendMessage(builder.build());
    }

    private @Nullable Float toDeviceTemperature(int key, Command command) {
        if (command instanceof QuantityType<?> quantity) {
            QuantityType<?> converted = quantity.toUnit(unit(key));
            return converted == null ? null : converted.floatValue();
        } else if (command instanceof DecimalType decimal) {
            return decimal.floatValue();
        }
        return null;
    }

    private Unit<Temperature> unit(int key) {
        return units.getOrDefault(key, SIUnits.CELSIUS);
    }

    private void unsupported(Channel channel, Command command, String expected) {
        logger.warn("[{}] Unsupported command {} for channel {}, expected {}", handler.getLogPrefix(), command,
                channel.getUID(), expected);
    }

    @Override
    public void handleState(WaterHeaterStateResponse rsp) {
        int key = rsp.getKey();
        boolean missing = rsp.getMissingState();
        update(key, CHANNEL_CURRENT_TEMPERATURE, temperature(key, rsp.getCurrentTemperature(), missing));
        update(key, CHANNEL_TARGET_TEMPERATURE, temperature(key, rsp.getTargetTemperature(), missing));
        update(key, CHANNEL_TARGET_TEMPERATURE_LOW, temperature(key, rsp.getTargetTemperatureLow(), missing));
        update(key, CHANNEL_TARGET_TEMPERATURE_HIGH, temperature(key, rsp.getTargetTemperatureHigh(), missing));
        update(key, CHANNEL_MODE, missing || rsp.getMode() == WaterHeaterMode.UNRECOGNIZED ? UnDefType.UNDEF
                : new StringType(modeName(rsp.getMode())));
        update(key, CHANNEL_AWAY, missing ? UnDefType.UNDEF : OnOffType.from((rsp.getState() & STATE_AWAY) != 0));
        update(key, CHANNEL_ON, missing ? UnDefType.UNDEF : OnOffType.from((rsp.getState() & STATE_ON) != 0));
    }

    private State temperature(int key, float value, boolean missing) {
        if (missing || Float.isNaN(value)) {
            return UnDefType.UNDEF;
        }
        return new QuantityType<>(value, unit(key));
    }

    private void update(int key, String field, State state) {
        findChannelByKeyAndField(key, field).ifPresent(channel -> handler.updateState(channel.getUID(), state));
    }
}
