package no.seime.openhab.binding.esphome.internal.message;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.type.ChannelKind;
import org.openhab.core.thing.type.ChannelType;

import io.esphome.api.EventResponse;
import io.esphome.api.ListEntitiesEventResponse;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

class EventMessageHandlerTest {

    private static final int KEY = 3;

    private final ESPHomeHandler handler = mock(ESPHomeHandler.class);
    private final List<Channel> channels = new ArrayList<>();
    private EventMessageHandler eventHandler;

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
        eventHandler = new EventMessageHandler(handler);
        eventHandler.buildChannels(ListEntitiesEventResponse.newBuilder().setKey(KEY).setName("Doorbell")
                .addEventTypes("pressed").build());
    }

    @Test
    void eventChannelHasTriggerChannelType() {
        assertEquals(1, channels.size());
        Channel channel = channels.get(0);
        assertEquals(ChannelKind.TRIGGER, channel.getKind());
        assertNull(channel.getAcceptedItemType());

        ArgumentCaptor<ChannelType> type = ArgumentCaptor.forClass(ChannelType.class);
        verify(handler).addChannelType(type.capture());
        assertEquals(channel.getChannelTypeUID(), type.getValue().getUID());
        assertEquals(ChannelKind.TRIGGER, type.getValue().getKind());
        assertNull(type.getValue().getItemType());
    }

    @Test
    void eventTriggersChannel() {
        eventHandler.handleState(EventResponse.newBuilder().setKey(KEY).setEventType("pressed").build());
        verify(handler).triggerChannel(channels.get(0).getUID(), "pressed");
    }
}
