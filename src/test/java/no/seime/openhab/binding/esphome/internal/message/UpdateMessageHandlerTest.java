package no.seime.openhab.binding.esphome.internal.message;

import static no.seime.openhab.binding.esphome.internal.message.UpdateMessageHandler.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.types.UnDefType;

import io.esphome.api.ListEntitiesUpdateResponse;
import io.esphome.api.UpdateCommand;
import io.esphome.api.UpdateCommandRequest;
import io.esphome.api.UpdateStateResponse;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

class UpdateMessageHandlerTest {

    private static final int KEY = 7;

    private final ESPHomeHandler handler = mock(ESPHomeHandler.class);
    private final List<Channel> channels = new ArrayList<>();
    private UpdateMessageHandler updateHandler;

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
        updateHandler = new UpdateMessageHandler(handler);
        updateHandler.buildChannels(ListEntitiesUpdateResponse.newBuilder().setKey(KEY).setName("Firmware").build());
    }

    private Channel channel(String field) {
        return channels.stream().filter(c -> c.getUID().getId().equals("firmware#" + field)).findFirst().orElseThrow();
    }

    @Test
    void createsStateAndCommandChannels() {
        assertEquals(9, channels.size());
        assertEquals("Contact", channel(CHANNEL_UPDATE_AVAILABLE).getAcceptedItemType());
        assertEquals("Number:Dimensionless", channel(CHANNEL_PROGRESS).getAcceptedItemType());
        assertEquals("String", channel(CHANNEL_COMMAND).getAcceptedItemType());
    }

    @Test
    void mapsStateWithNewerVersionInProgress() {
        updateHandler.handleState(UpdateStateResponse.newBuilder().setKey(KEY).setCurrentVersion("26.9.0")
                .setLatestVersion("26.11.0").setInProgress(true).setHasProgress(true).setProgress(42.5f)
                .setTitle("Voice PE").setReleaseSummary("Fixes").setReleaseUrl("https://example.com/r").build());

        verify(handler).updateState(channel(CHANNEL_UPDATE_AVAILABLE).getUID(), OpenClosedType.OPEN);
        verify(handler).updateState(channel(CHANNEL_CURRENT_VERSION).getUID(), new StringType("26.9.0"));
        verify(handler).updateState(channel(CHANNEL_LATEST_VERSION).getUID(), new StringType("26.11.0"));
        verify(handler).updateState(channel(CHANNEL_IN_PROGRESS).getUID(), OnOffType.ON);
        verify(handler).updateState(channel(CHANNEL_PROGRESS).getUID(), new QuantityType<>(42.5f, Units.PERCENT));
        verify(handler).updateState(channel(CHANNEL_TITLE).getUID(), new StringType("Voice PE"));
        verify(handler).updateState(channel(CHANNEL_RELEASE_SUMMARY).getUID(), new StringType("Fixes"));
        verify(handler).updateState(channel(CHANNEL_RELEASE_URL).getUID(), new StringType("https://example.com/r"));
    }

    @Test
    void upToDateWithoutProgressIsClosedAndUndef() {
        updateHandler.handleState(UpdateStateResponse.newBuilder().setKey(KEY).setCurrentVersion("26.11.0")
                .setLatestVersion("26.11.0").build());

        verify(handler).updateState(channel(CHANNEL_UPDATE_AVAILABLE).getUID(), OpenClosedType.CLOSED);
        verify(handler).updateState(channel(CHANNEL_IN_PROGRESS).getUID(), OnOffType.OFF);
        verify(handler).updateState(channel(CHANNEL_PROGRESS).getUID(), UnDefType.UNDEF);
        verify(handler).updateState(channel(CHANNEL_RELEASE_URL).getUID(), UnDefType.UNDEF);
    }

    @Test
    void missingStateIsUndef() {
        updateHandler.handleState(UpdateStateResponse.newBuilder().setKey(KEY).setMissingState(true)
                .setCurrentVersion("26.11.0").build());

        verify(handler).updateState(channel(CHANNEL_UPDATE_AVAILABLE).getUID(), UnDefType.UNDEF);
        verify(handler).updateState(channel(CHANNEL_CURRENT_VERSION).getUID(), UnDefType.UNDEF);
        verify(handler).updateState(channel(CHANNEL_IN_PROGRESS).getUID(), UnDefType.UNDEF);
    }

    @Test
    void commandChannelSendsUpdateAndCheck() throws Exception {
        updateHandler.handleCommand(channel(CHANNEL_COMMAND), new StringType("UPDATE"), KEY);
        updateHandler.handleCommand(channel(CHANNEL_COMMAND), new StringType("check"), KEY);

        verify(handler).sendMessage(
                UpdateCommandRequest.newBuilder().setKey(KEY).setCommand(UpdateCommand.UPDATE_COMMAND_UPDATE).build());
        verify(handler).sendMessage(
                UpdateCommandRequest.newBuilder().setKey(KEY).setCommand(UpdateCommand.UPDATE_COMMAND_CHECK).build());
    }

    @Test
    void ignoresUnknownCommandsAndReadOnlyChannels() throws Exception {
        updateHandler.handleCommand(channel(CHANNEL_COMMAND), new StringType("INSTALL"), KEY);
        updateHandler.handleCommand(channel(CHANNEL_LATEST_VERSION), new StringType("UPDATE"), KEY);

        verify(handler, never()).sendMessage(any());
    }
}
