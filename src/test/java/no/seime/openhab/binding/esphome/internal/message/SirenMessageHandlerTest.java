package no.seime.openhab.binding.esphome.internal.message;

import static no.seime.openhab.binding.esphome.internal.message.SirenMessageHandler.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;

import io.esphome.api.ListEntitiesSirenResponse;
import io.esphome.api.SirenCommandRequest;
import io.esphome.api.SirenStateResponse;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

class SirenMessageHandlerTest {

    private static final int KEY = 5;

    private final ESPHomeHandler handler = mock(ESPHomeHandler.class);
    private final List<Channel> channels = new ArrayList<>();
    private SirenMessageHandler sirenHandler;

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
        sirenHandler = new SirenMessageHandler(handler);
    }

    private void buildFull() {
        sirenHandler.buildChannels(ListEntitiesSirenResponse.newBuilder().setKey(KEY).setName("Alarm")
                .addAllTones(List.of("beep", "wail")).setSupportsDuration(true).setSupportsVolume(true).build());
    }

    private Channel channel(String field) {
        return channels.stream().filter(c -> c.getUID().getId().equals("alarm#" + field)).findFirst().orElseThrow();
    }

    @Test
    void basicSirenGetsOnlyStateChannel() {
        sirenHandler.buildChannels(ListEntitiesSirenResponse.newBuilder().setKey(KEY).setName("Alarm").build());
        assertEquals(1, channels.size());
        assertEquals("Switch", channel(CHANNEL_STATE).getAcceptedItemType());
    }

    @Test
    void fullSirenGetsAllChannels() {
        buildFull();
        assertEquals(4, channels.size());
        assertEquals("String", channel(CHANNEL_TONE).getAcceptedItemType());
        assertEquals("Number:Time", channel(CHANNEL_DURATION).getAcceptedItemType());
        assertEquals("Dimmer", channel(CHANNEL_VOLUME).getAcceptedItemType());
    }

    @Test
    void onWithoutSettingsSendsStateOnly() throws Exception {
        buildFull();
        sirenHandler.handleCommand(channel(CHANNEL_STATE), OnOffType.ON, KEY);
        verify(handler)
                .sendMessage(SirenCommandRequest.newBuilder().setKey(KEY).setHasState(true).setState(true).build());
    }

    @Test
    void settingsAreSentWithNextOn() throws Exception {
        buildFull();
        sirenHandler.handleCommand(channel(CHANNEL_TONE), new StringType("wail"), KEY);
        sirenHandler.handleCommand(channel(CHANNEL_DURATION), new QuantityType<>(2, Units.MINUTE), KEY);
        sirenHandler.handleCommand(channel(CHANNEL_VOLUME), new PercentType(40), KEY);
        verify(handler, never()).sendMessage(any());
        verify(handler).updateState(channel(CHANNEL_DURATION).getUID(), new QuantityType<>(120, Units.SECOND));
        verify(handler).updateState(channel(CHANNEL_VOLUME).getUID(), new PercentType(40));

        sirenHandler.handleCommand(channel(CHANNEL_STATE), OnOffType.ON, KEY);
        verify(handler).sendMessage(SirenCommandRequest.newBuilder().setKey(KEY).setHasState(true).setState(true)
                .setHasTone(true).setTone("wail").setHasDuration(true).setDuration(120).setHasVolume(true)
                .setVolume(0.4f).build());
    }

    @Test
    void offSendsNoSettings() throws Exception {
        buildFull();
        sirenHandler.handleCommand(channel(CHANNEL_TONE), new StringType("beep"), KEY);
        sirenHandler.handleCommand(channel(CHANNEL_STATE), OnOffType.OFF, KEY);
        verify(handler)
                .sendMessage(SirenCommandRequest.newBuilder().setKey(KEY).setHasState(true).setState(false).build());
    }

    @Test
    void plainNumberDurationIsSeconds() throws Exception {
        buildFull();
        sirenHandler.handleCommand(channel(CHANNEL_DURATION), new DecimalType(30), KEY);
        sirenHandler.handleCommand(channel(CHANNEL_STATE), OnOffType.ON, KEY);
        verify(handler).sendMessage(SirenCommandRequest.newBuilder().setKey(KEY).setHasState(true).setState(true)
                .setHasDuration(true).setDuration(30).build());
    }

    @Test
    void invalidCommandsAreIgnored() throws Exception {
        buildFull();
        sirenHandler.handleCommand(channel(CHANNEL_STATE), new StringType("ON"), KEY);
        sirenHandler.handleCommand(channel(CHANNEL_DURATION), new DecimalType(-1), KEY);
        sirenHandler.handleCommand(channel(CHANNEL_TONE), OnOffType.ON, KEY);
        verify(handler, never()).sendMessage(any());
        verify(handler, never()).updateState(any(), any());
    }

    @Test
    void rejectsDurationAboveIntRange() throws Exception {
        buildFull();
        sirenHandler.handleCommand(channel(CHANNEL_DURATION), new DecimalType(2147483648L), KEY);
        sirenHandler.handleCommand(channel(CHANNEL_DURATION), new DecimalType(4294967296L), KEY);
        verify(handler, never()).updateState(any(), any());
        sirenHandler.handleCommand(channel(CHANNEL_STATE), OnOffType.ON, KEY);
        verify(handler)
                .sendMessage(SirenCommandRequest.newBuilder().setKey(KEY).setHasState(true).setState(true).build());
    }

    @Test
    void stateRepublishesStoredSettings() throws Exception {
        buildFull();
        sirenHandler.handleCommand(channel(CHANNEL_TONE), new StringType("wail"), KEY);
        sirenHandler.handleCommand(channel(CHANNEL_DURATION), new DecimalType(30), KEY);
        sirenHandler.handleCommand(channel(CHANNEL_VOLUME), new PercentType(40), KEY);
        clearInvocations(handler);

        // after a reconnect every channel is UNDEF until the device resends its state
        sirenHandler.handleState(SirenStateResponse.newBuilder().setKey(KEY).setState(false).build());
        verify(handler).updateState(channel(CHANNEL_STATE).getUID(), OnOffType.OFF);
        verify(handler).updateState(channel(CHANNEL_TONE).getUID(), new StringType("wail"));
        verify(handler).updateState(channel(CHANNEL_DURATION).getUID(), new QuantityType<>(30, Units.SECOND));
        verify(handler).updateState(channel(CHANNEL_VOLUME).getUID(), new PercentType(40));
    }

    @Test
    void stateWithoutStoredSettingsOnlyUpdatesSwitch() {
        buildFull();
        sirenHandler.handleState(SirenStateResponse.newBuilder().setKey(KEY).setState(true).build());
        verify(handler, times(1)).updateState(any(), any());
    }

    @Test
    void stateUpdatesSwitch() {
        buildFull();
        sirenHandler.handleState(SirenStateResponse.newBuilder().setKey(KEY).setState(true).build());
        verify(handler).updateState(channel(CHANNEL_STATE).getUID(), OnOffType.ON);
    }
}
