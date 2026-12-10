package no.seime.openhab.binding.esphome.internal.message;

import static no.seime.openhab.binding.esphome.internal.message.WaterHeaterMessageHandler.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.ImperialUnits;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.UnDefType;

import io.esphome.api.ListEntitiesWaterHeaterResponse;
import io.esphome.api.TemperatureUnit;
import io.esphome.api.WaterHeaterCommandHasField;
import io.esphome.api.WaterHeaterCommandRequest;
import io.esphome.api.WaterHeaterMode;
import io.esphome.api.WaterHeaterStateResponse;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

class WaterHeaterMessageHandlerTest {

    private static final int KEY = 9;
    private static final int ALL_SINGLE_POINT = SUPPORTS_CURRENT_TEMPERATURE | SUPPORTS_TARGET_TEMPERATURE
            | SUPPORTS_OPERATION_MODE | SUPPORTS_AWAY_MODE | SUPPORTS_ON_OFF;

    private final ESPHomeHandler handler = mock(ESPHomeHandler.class);
    private final List<Channel> channels = new ArrayList<>();
    private WaterHeaterMessageHandler whHandler;

    @BeforeEach
    void setUp() {
        Thing thing = mock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID("esphome", "device", "test"));
        when(thing.getProperties()).thenReturn(Map.of());
        when(thing.getChannels()).thenReturn(channels);
        when(handler.getThing()).thenReturn(thing);
        when(handler.getDynamicChannels()).thenReturn(channels);
        when(handler.getLogPrefix()).thenReturn("test");
        doAnswer(invocation -> channels.add(invocation.getArgument(0))).when(handler).addChannel(any());
        whHandler = new WaterHeaterMessageHandler(handler);
    }

    private void build(int features, TemperatureUnit unit) {
        whHandler.buildChannels(ListEntitiesWaterHeaterResponse.newBuilder().setKey(KEY).setName("Boiler")
                .setSupportedFeatures(features).setTemperatureUnit(unit).setMinTemperature(30).setMaxTemperature(80)
                .setTargetTemperatureStep(0.5f)
                .addAllSupportedModes(
                        List.of(WaterHeaterMode.WATER_HEATER_MODE_ECO, WaterHeaterMode.WATER_HEATER_MODE_HEAT_PUMP))
                .build());
    }

    private Channel channel(String field) {
        return channels.stream().filter(c -> c.getUID().getId().equals("boiler#" + field)).findFirst().orElseThrow();
    }

    private boolean hasChannel(String field) {
        return channels.stream().anyMatch(c -> c.getUID().getId().equals("boiler#" + field));
    }

    @Test
    void channelsFollowFeatureFlags() {
        build(ALL_SINGLE_POINT, TemperatureUnit.TEMPERATURE_UNIT_CELSIUS);
        assertEquals(5, channels.size());
        assertEquals("Number:Temperature", channel(CHANNEL_CURRENT_TEMPERATURE).getAcceptedItemType());
        assertEquals("Number:Temperature", channel(CHANNEL_TARGET_TEMPERATURE).getAcceptedItemType());
        assertEquals("String", channel(CHANNEL_MODE).getAcceptedItemType());
        assertEquals("Switch", channel(CHANNEL_AWAY).getAcceptedItemType());
        assertEquals("Switch", channel(CHANNEL_ON).getAcceptedItemType());
    }

    @Test
    void twoPointReplacesSingleTarget() {
        build(SUPPORTS_TARGET_TEMPERATURE | SUPPORTS_TWO_POINT_TARGET_TEMPERATURE,
                TemperatureUnit.TEMPERATURE_UNIT_CELSIUS);
        assertEquals(2, channels.size());
        assertTrue(hasChannel(CHANNEL_TARGET_TEMPERATURE_LOW));
        assertTrue(hasChannel(CHANNEL_TARGET_TEMPERATURE_HIGH));
        assertFalse(hasChannel(CHANNEL_TARGET_TEMPERATURE));
    }

    @Test
    void unknownModeIsSkipped() {
        whHandler.buildChannels(ListEntitiesWaterHeaterResponse.newBuilder().setKey(KEY).setName("Boiler")
                .setSupportedFeatures(SUPPORTS_OPERATION_MODE | SUPPORTS_ON_OFF)
                .addSupportedModes(WaterHeaterMode.WATER_HEATER_MODE_ECO).addSupportedModesValue(42).build());
        assertTrue(hasChannel(CHANNEL_MODE));
        assertTrue(hasChannel(CHANNEL_ON));
        ArgumentCaptor<StateDescription> description = ArgumentCaptor.forClass(StateDescription.class);
        verify(handler).addDescription(eq(channel(CHANNEL_MODE).getUID()), description.capture());
        assertEquals(List.of("ECO"), description.getValue().getOptions().stream().map(o -> o.getValue()).toList());
    }

    @Test
    void targetPatternUsesDeviceUnit() {
        build(SUPPORTS_TARGET_TEMPERATURE, TemperatureUnit.TEMPERATURE_UNIT_FAHRENHEIT);
        ArgumentCaptor<StateDescription> description = ArgumentCaptor.forClass(StateDescription.class);
        verify(handler).addDescription(eq(channel(CHANNEL_TARGET_TEMPERATURE).getUID()), description.capture());
        assertEquals("%.1f °F", description.getValue().getPattern());
        assertEquals(30, Objects.requireNonNull(description.getValue().getMinimum()).intValue());
    }

    @Test
    void noFeaturesNoChannels() {
        build(0, TemperatureUnit.TEMPERATURE_UNIT_CELSIUS);
        assertTrue(channels.isEmpty());
    }

    @Test
    void stateIsMappedInDeviceUnit() {
        build(ALL_SINGLE_POINT, TemperatureUnit.TEMPERATURE_UNIT_FAHRENHEIT);
        whHandler.handleState(
                WaterHeaterStateResponse.newBuilder().setKey(KEY).setCurrentTemperature(120).setTargetTemperature(130)
                        .setMode(WaterHeaterMode.WATER_HEATER_MODE_HEAT_PUMP).setState(STATE_ON).build());
        verify(handler).updateState(channel(CHANNEL_CURRENT_TEMPERATURE).getUID(),
                new QuantityType<>(120, ImperialUnits.FAHRENHEIT));
        verify(handler).updateState(channel(CHANNEL_TARGET_TEMPERATURE).getUID(),
                new QuantityType<>(130, ImperialUnits.FAHRENHEIT));
        verify(handler).updateState(channel(CHANNEL_MODE).getUID(), new StringType("HEAT_PUMP"));
        verify(handler).updateState(channel(CHANNEL_ON).getUID(), OnOffType.ON);
        verify(handler).updateState(channel(CHANNEL_AWAY).getUID(), OnOffType.OFF);
    }

    @Test
    void missingStateIsUndef() {
        build(ALL_SINGLE_POINT, TemperatureUnit.TEMPERATURE_UNIT_CELSIUS);
        whHandler.handleState(WaterHeaterStateResponse.newBuilder().setKey(KEY).setMissingState(true).build());
        verify(handler).updateState(channel(CHANNEL_CURRENT_TEMPERATURE).getUID(), UnDefType.UNDEF);
        verify(handler).updateState(channel(CHANNEL_MODE).getUID(), UnDefType.UNDEF);
        verify(handler).updateState(channel(CHANNEL_ON).getUID(), UnDefType.UNDEF);
    }

    @Test
    void targetTemperatureIsConvertedToDeviceUnit() throws Exception {
        build(ALL_SINGLE_POINT, TemperatureUnit.TEMPERATURE_UNIT_FAHRENHEIT);
        whHandler.handleCommand(channel(CHANNEL_TARGET_TEMPERATURE), new QuantityType<>(50, SIUnits.CELSIUS), KEY);
        verify(handler).sendMessage(WaterHeaterCommandRequest.newBuilder().setKey(KEY).setTargetTemperature(122f)
                .setHasFields(WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_TARGET_TEMPERATURE_VALUE).build());
    }

    @Test
    void plainNumberIsDeviceUnit() throws Exception {
        build(SUPPORTS_TARGET_TEMPERATURE | SUPPORTS_TWO_POINT_TARGET_TEMPERATURE,
                TemperatureUnit.TEMPERATURE_UNIT_CELSIUS);
        whHandler.handleCommand(channel(CHANNEL_TARGET_TEMPERATURE_HIGH), new DecimalType(70), KEY);
        verify(handler).sendMessage(WaterHeaterCommandRequest.newBuilder().setKey(KEY).setTargetTemperatureHigh(70f)
                .setHasFields(WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_TARGET_TEMPERATURE_HIGH_VALUE)
                .build());
    }

    @Test
    void modeCommand() throws Exception {
        build(ALL_SINGLE_POINT, TemperatureUnit.TEMPERATURE_UNIT_CELSIUS);
        whHandler.handleCommand(channel(CHANNEL_MODE), new StringType("heat_pump"), KEY);
        verify(handler).sendMessage(
                WaterHeaterCommandRequest.newBuilder().setKey(KEY).setMode(WaterHeaterMode.WATER_HEATER_MODE_HEAT_PUMP)
                        .setHasFields(WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_MODE_VALUE).build());
    }

    @Test
    void awayAndOnUseTheirOwnFlags() throws Exception {
        build(ALL_SINGLE_POINT, TemperatureUnit.TEMPERATURE_UNIT_CELSIUS);
        whHandler.handleCommand(channel(CHANNEL_AWAY), OnOffType.ON, KEY);
        verify(handler).sendMessage(WaterHeaterCommandRequest.newBuilder().setKey(KEY).setState(STATE_AWAY)
                .setHasFields(WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_AWAY_STATE_VALUE).build());
        whHandler.handleCommand(channel(CHANNEL_ON), OnOffType.OFF, KEY);
        verify(handler).sendMessage(WaterHeaterCommandRequest.newBuilder().setKey(KEY).setState(0)
                .setHasFields(WaterHeaterCommandHasField.WATER_HEATER_COMMAND_HAS_ON_STATE_VALUE).build());
    }

    @Test
    void invalidCommandsAreNotSent() throws Exception {
        build(ALL_SINGLE_POINT, TemperatureUnit.TEMPERATURE_UNIT_CELSIUS);
        whHandler.handleCommand(channel(CHANNEL_MODE), new StringType("TURBO"), KEY);
        whHandler.handleCommand(channel(CHANNEL_TARGET_TEMPERATURE), new StringType("hot"), KEY);
        whHandler.handleCommand(channel(CHANNEL_ON), new StringType("ON"), KEY);
        whHandler.handleCommand(channel(CHANNEL_CURRENT_TEMPERATURE), new DecimalType(50), KEY);
        verify(handler, never()).sendMessage(any());
    }
}
