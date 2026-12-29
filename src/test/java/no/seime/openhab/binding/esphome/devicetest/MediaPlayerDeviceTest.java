package no.seime.openhab.binding.esphome.devicetest;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.audio.AudioSink;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.PlayPauseType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.ChannelUID;
import org.osgi.framework.ServiceRegistration;

public class MediaPlayerDeviceTest extends AbstractESPHomeDeviceTest {

    @Override
    protected File getEspDeviceConfigurationYamlFileName() {
        return new File("src/test/resources/device_configurations/media_player.yaml");
    }

    @Test
    public void testMediaPlayerChannelsAndCommands() {
        ArgumentCaptor<AudioSink> sinks = ArgumentCaptor.forClass(AudioSink.class);
        when(bundleContext.registerService(eq(AudioSink.class), sinks.capture(), any()))
                .thenReturn(mock(ServiceRegistration.class));
        thingHandler.initialize();
        await().until(() -> thingHandler.isInterrogated());

        assertEquals(16, thingHandler.getDynamicChannels().size());

        Set<String> channelIds = thingHandler.getDynamicChannels().stream().map(channel -> channel.getUID().getId())
                .collect(Collectors.toSet());
        for (String player : List.of("player", "second_player")) {
            assertTrue(channelIds.contains(player));
            for (String field : List.of("state", "volume", "power", "clear_playlist", "mute", "repeat")) {
                assertTrue(channelIds.contains(player + "_mediaplayer#" + field));
            }
        }
        await().until(() -> sinks.getAllValues().size() == 2);
        assertEquals(Set.of("esphome:device:device:sink:player", "esphome:device:device:sink:second_player"),
                sinks.getAllValues().stream().map(AudioSink::getId).collect(Collectors.toSet()));

        ChannelUID playerChannel = channelUID("player");
        ChannelUID stateChannel = channelUID("player_mediaplayer#state");
        ChannelUID volumeChannel = channelUID("player_mediaplayer#volume");
        ChannelUID powerChannel = channelUID("player_mediaplayer#power");
        ChannelUID clearPlaylistChannel = channelUID("player_mediaplayer#clear_playlist");
        ChannelUID muteChannel = channelUID("player_mediaplayer#mute");
        ChannelUID repeatChannel = channelUID("player_mediaplayer#repeat");
        ChannelUID secondVolumeChannel = channelUID("second_player_mediaplayer#volume");

        verify(thingHandlerCallback, timeout(2000)).stateUpdated(eq(stateChannel), eq(StringType.valueOf("IDLE")));
        verify(thingHandlerCallback, timeout(2000)).stateUpdated(eq(volumeChannel), eq(new PercentType(25)));
        verify(thingHandlerCallback, timeout(2000)).stateUpdated(eq(secondVolumeChannel), eq(new PercentType(25)));
        verify(thingHandlerCallback, timeout(2000)).stateUpdated(eq(powerChannel), eq(OnOffType.ON));
        verify(thingHandlerCallback, timeout(2000)).stateUpdated(eq(muteChannel), eq(OnOffType.OFF));
        verify(thingHandlerCallback, timeout(2000)).stateUpdated(eq(repeatChannel), eq(StringType.valueOf("off")));

        reset(thingHandlerCallback);
        thingHandler.handleCommand(playerChannel, PlayPauseType.PLAY);
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(playerChannel), eq(PlayPauseType.PLAY));
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(stateChannel), eq(StringType.valueOf("PLAYING")));

        reset(thingHandlerCallback);
        thingHandler.handleCommand(playerChannel, PlayPauseType.PAUSE);
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(playerChannel), eq(PlayPauseType.PAUSE));
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(stateChannel), eq(StringType.valueOf("PAUSED")));

        reset(thingHandlerCallback);
        thingHandler.handleCommand(volumeChannel, new PercentType(65));
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(volumeChannel), eq(new PercentType(65)));

        reset(thingHandlerCallback);
        thingHandler.handleCommand(secondVolumeChannel, new PercentType(40));
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(secondVolumeChannel), eq(new PercentType(40)));
        verify(thingHandlerCallback, never()).stateUpdated(eq(volumeChannel), any());

        reset(thingHandlerCallback);
        thingHandler.handleCommand(muteChannel, OnOffType.ON);
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(muteChannel), eq(OnOffType.ON));

        reset(thingHandlerCallback);
        thingHandler.handleCommand(powerChannel, OnOffType.OFF);
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(powerChannel), eq(OnOffType.OFF));
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(stateChannel), eq(StringType.valueOf("OFF")));

        reset(thingHandlerCallback);
        thingHandler.handleCommand(repeatChannel, StringType.valueOf("one"));
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(repeatChannel), eq(StringType.valueOf("one")));

        reset(thingHandlerCallback);
        thingHandler.handleCommand(clearPlaylistChannel, StringType.valueOf("PRESS"));
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(stateChannel), eq(StringType.valueOf("IDLE")));
        verify(thingHandlerCallback, timeout(3000)).stateUpdated(eq(playerChannel), eq(PlayPauseType.PAUSE));
    }

    private ChannelUID channelUID(String channelId) {
        return new ChannelUID(thing.getUID(), channelId);
    }
}
