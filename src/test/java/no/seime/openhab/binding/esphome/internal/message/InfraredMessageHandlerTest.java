package no.seime.openhab.binding.esphome.internal.message;

import static no.seime.openhab.binding.esphome.internal.message.InfraredMessageHandler.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.type.ChannelKind;

import io.esphome.api.InfraredRFReceiveEvent;
import io.esphome.api.InfraredRFTransmitRawTimingsRequest;
import io.esphome.api.ListEntitiesInfraredResponse;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

class InfraredMessageHandlerTest {

    private static final int KEY = 11;

    private final ESPHomeHandler handler = mock(ESPHomeHandler.class);
    private final List<Channel> channels = new ArrayList<>();
    private InfraredMessageHandler irHandler;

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
        irHandler = new InfraredMessageHandler(handler);
    }

    private void build(int capabilities) {
        irHandler.buildChannels(ListEntitiesInfraredResponse.newBuilder().setKey(KEY).setName("IR Proxy")
                .setCapabilities(capabilities).setReceiverFrequency(38000).build());
    }

    private Channel channel(String field) {
        return channels.stream().filter(c -> c.getUID().getId().equals("ir_proxy#" + field)).findFirst().orElseThrow();
    }

    @Test
    void transmitterGetsStringChannel() {
        build(CAPABILITY_TRANSMITTER);
        assertEquals(1, channels.size());
        assertEquals("String", channel(CHANNEL_TRANSMIT).getAcceptedItemType());
        assertEquals(ChannelKind.STATE, channel(CHANNEL_TRANSMIT).getKind());
    }

    @Test
    void receiverGetsTriggerChannel() {
        build(CAPABILITY_RECEIVER);
        assertEquals(1, channels.size());
        assertEquals(ChannelKind.TRIGGER, channel(CHANNEL_RECEIVE).getKind());
        assertNull(channel(CHANNEL_RECEIVE).getAcceptedItemType());
        verify(handler)
                .addChannelType(argThat(type -> type.getUID().equals(channel(CHANNEL_RECEIVE).getChannelTypeUID())
                        && type.getKind() == ChannelKind.TRIGGER));
        assertTrue(channel(CHANNEL_RECEIVE).getDescription().contains("38000 Hz"));
    }

    @Test
    void transceiverGetsBothChannels() {
        build(CAPABILITY_TRANSMITTER | CAPABILITY_RECEIVER);
        assertEquals(2, channels.size());
    }

    @Test
    void noCapabilitiesNoChannels() {
        build(0);
        assertTrue(channels.isEmpty());
    }

    @Test
    void sendsFullCommand() throws Exception {
        build(CAPABILITY_TRANSMITTER);
        irHandler.handleCommand(channel(CHANNEL_TRANSMIT), new StringType("36000: 9000, -4500,560,-560 x3"), KEY);
        verify(handler).sendMessage(InfraredRFTransmitRawTimingsRequest.newBuilder().setKey(KEY)
                .setCarrierFrequency(36000).setRepeatCount(3).addAllTimings(List.of(9000, -4500, 560, -560)).build());
    }

    @Test
    void sendsWithDefaults() throws Exception {
        build(CAPABILITY_TRANSMITTER);
        irHandler.handleCommand(channel(CHANNEL_TRANSMIT), new StringType("9000,-4500,560"), KEY);
        verify(handler).sendMessage(InfraredRFTransmitRawTimingsRequest.newBuilder().setKey(KEY)
                .setCarrierFrequency(DEFAULT_CARRIER_FREQUENCY).setRepeatCount(1)
                .addAllTimings(List.of(9000, -4500, 560)).build());
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "abc", "9000,0,560", "9000,-500001", "9000,,560", "38000:", "9000x0", "-1:9000",
            "9000,-2147483648" })
    void rejectsInvalidCommand(String text) throws Exception {
        build(CAPABILITY_TRANSMITTER);
        irHandler.handleCommand(channel(CHANNEL_TRANSMIT), new StringType(text), KEY);
        verify(handler, never()).sendMessage(any());
    }

    @Test
    void rejectsNonStringCommand() throws Exception {
        build(CAPABILITY_TRANSMITTER);
        irHandler.handleCommand(channel(CHANNEL_TRANSMIT), OnOffType.ON, KEY);
        verify(handler, never()).sendMessage(any());
    }

    @Test
    void receivedTimingsTriggerChannelInTransmitFormat() {
        build(CAPABILITY_TRANSMITTER | CAPABILITY_RECEIVER);
        irHandler.handleState(
                InfraredRFReceiveEvent.newBuilder().setKey(KEY).addAllTimings(List.of(9000, -4500, 560, -560)).build());
        verify(handler).triggerChannel(channel(CHANNEL_RECEIVE).getUID(), "9000,-4500,560,-560");
        assertNotNull(InfraredMessageHandler.parse("9000,-4500,560,-560"));
    }

    @Test
    void eventForUnknownKeyIsIgnored() {
        build(CAPABILITY_RECEIVER);
        irHandler.handleState(InfraredRFReceiveEvent.newBuilder().setKey(KEY + 1).addTimings(9000).build());
        verify(handler, never()).triggerChannel(any(), any());
    }
}
