package no.seime.openhab.binding.esphome.internal.message;

import static no.seime.openhab.binding.esphome.internal.message.AlarmControlPanelMessageHandler.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.type.ChannelType;
import org.openhab.core.types.CommandDescription;
import org.openhab.core.types.CommandOption;
import org.openhab.core.types.UnDefType;

import io.esphome.api.AlarmControlPanelCommandRequest;
import io.esphome.api.AlarmControlPanelState;
import io.esphome.api.AlarmControlPanelStateCommand;
import io.esphome.api.AlarmControlPanelStateResponse;
import io.esphome.api.ListEntitiesAlarmControlPanelResponse;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;
import no.seime.openhab.binding.esphome.internal.util.Debug;

class AlarmControlPanelMessageHandlerTest {

    private static final int KEY = 4;

    private final ESPHomeHandler handler = mock(ESPHomeHandler.class);
    private final List<Channel> thingChannels = new ArrayList<>();
    private final List<Channel> channels = new ArrayList<>();
    private AlarmControlPanelMessageHandler panelHandler;

    @BeforeEach
    void setUp() {
        Thing thing = mock(Thing.class);
        when(thing.getUID()).thenReturn(new ThingUID("esphome", "device", "test"));
        when(thing.getProperties()).thenReturn(Map.of());
        when(thing.getChannels()).thenReturn(thingChannels);
        when(handler.getThing()).thenReturn(thing);
        when(handler.getDynamicChannels()).thenReturn(channels);
        when(handler.getLogPrefix()).thenReturn("test");
        doAnswer(invocation -> channels.add(invocation.getArgument(0))).when(handler).addChannel(any());
        panelHandler = new AlarmControlPanelMessageHandler(handler);
    }

    private void build() {
        panelHandler.buildChannels(ListEntitiesAlarmControlPanelResponse.newBuilder().setKey(KEY).setName("Alarm")
                .setSupportedFeatures(FEATURE_ARM_AWAY | FEATURE_ARM_HOME | FEATURE_TRIGGER).setRequiresCode(true)
                .build());
        thingChannels.clear();
        thingChannels.addAll(channels);
    }

    private Channel channel(String field) {
        return channels.stream().filter(c -> c.getUID().getId().equals("alarm#" + field)).findFirst().orElseThrow();
    }

    private Channel commandChannelWithCode(String code) {
        Channel command = channel(CHANNEL_COMMAND);
        Configuration configuration = new Configuration(command.getConfiguration().getProperties());
        configuration.put(CONFIG_CODE, code);
        return ChannelBuilder.create(command).withConfiguration(configuration).build();
    }

    private AlarmControlPanelCommandRequest request(AlarmControlPanelStateCommand command, String code) {
        return AlarmControlPanelCommandRequest.newBuilder().setKey(KEY).setCommand(command).setCode(code).build();
    }

    @Test
    void createsStateAndCommandChannels() {
        build();
        assertEquals(2, channels.size());
        assertEquals("String", channel(CHANNEL_STATE).getAcceptedItemType());
        assertEquals("String", channel(CHANNEL_COMMAND).getAcceptedItemType());
    }

    @Test
    void commandOptionsFollowFeatures() {
        build();
        ArgumentCaptor<CommandDescription> description = ArgumentCaptor.forClass(CommandDescription.class);
        verify(handler).addDescription(eq(channel(CHANNEL_COMMAND).getUID()), description.capture());
        assertEquals(List.of("DISARM", "ARM_AWAY", "ARM_HOME", "TRIGGER"),
                description.getValue().getCommandOptions().stream().map(CommandOption::getCommand).toList());
    }

    @Test
    void commandChannelTypeHasCodeParameter() {
        build();
        ArgumentCaptor<ChannelType> types = ArgumentCaptor.forClass(ChannelType.class);
        verify(handler, times(2)).addChannelType(types.capture());
        ChannelType commandType = types.getAllValues().stream()
                .filter(t -> t.getUID().equals(channel(CHANNEL_COMMAND).getChannelTypeUID())).findFirst().orElseThrow();
        assertEquals(COMMAND_CONFIG_URI, commandType.getConfigDescriptionURI());
    }

    @Test
    void inlineCodeIsSent() throws Exception {
        build();
        panelHandler.handleCommand(channel(CHANNEL_COMMAND), new StringType("disarm:1234"), KEY);
        verify(handler).sendMessage(request(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_DISARM, "1234"));
    }

    @Test
    void withoutAnyCodeNoCodeIsSent() throws Exception {
        build();
        panelHandler.handleCommand(channel(CHANNEL_COMMAND), new StringType("ARM_AWAY"), KEY);
        verify(handler).sendMessage(AlarmControlPanelCommandRequest.newBuilder().setKey(KEY)
                .setCommand(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_ARM_AWAY).build());
    }

    @Test
    void configuredCodeIsDefault() throws Exception {
        build();
        panelHandler.handleCommand(commandChannelWithCode("9999"), new StringType("DISARM"), KEY);
        verify(handler).sendMessage(request(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_DISARM, "9999"));
    }

    @Test
    void inlineCodeOverridesConfiguredCode() throws Exception {
        build();
        panelHandler.handleCommand(commandChannelWithCode("9999"), new StringType("DISARM:1234"), KEY);
        verify(handler).sendMessage(request(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_DISARM, "1234"));
    }

    @Test
    void stateChannelIgnoresCommands() throws Exception {
        build();
        panelHandler.handleCommand(channel(CHANNEL_STATE), new StringType("DISARM:1234"), KEY);
        verify(handler, never()).sendMessage(any());
    }

    @Test
    void invalidCommandsAreNotSent() throws Exception {
        build();
        panelHandler.handleCommand(channel(CHANNEL_COMMAND), new StringType("OPEN_SESAME:1234"), KEY);
        panelHandler.handleCommand(channel(CHANNEL_COMMAND), OnOffType.ON, KEY);
        verify(handler, never()).sendMessage(any());
    }

    @Test
    void configuredCodeSurvivesChannelRebuild() {
        build();
        thingChannels.set(thingChannels.indexOf(channel(CHANNEL_COMMAND)), commandChannelWithCode("9999"));
        channels.clear();
        build();
        assertEquals("9999", channel(CHANNEL_COMMAND).getConfiguration().get(CONFIG_CODE));
    }

    @Test
    void codeFromThingsFileChannelIsUsed() {
        // a .things file declaring `String : alarm#command [ code="1234" ]` gives a channel with an item type and
        // the code, but no channel type, before the device has been listed
        thingChannels.add(ChannelBuilder
                .create(new ChannelUID(new ThingUID("esphome", "device", "test"), "alarm#command"), "String")
                .withConfiguration(new Configuration(Map.of(CONFIG_CODE, "1234"))).build());
        panelHandler.buildChannels(ListEntitiesAlarmControlPanelResponse.newBuilder().setKey(KEY).setName("Alarm")
                .setSupportedFeatures(FEATURE_ARM_AWAY).setRequiresCode(true).build());

        Channel command = channel(CHANNEL_COMMAND);
        assertEquals("1234", command.getConfiguration().get(CONFIG_CODE));
        assertNotNull(command.getChannelTypeUID());
    }

    @Test
    void stateIsMapped() {
        build();
        panelHandler.handleState(AlarmControlPanelStateResponse.newBuilder().setKey(KEY)
                .setState(AlarmControlPanelState.ALARM_STATE_ARMED_HOME).build());
        verify(handler).updateState(channel(CHANNEL_STATE).getUID(), new StringType("ARMED_HOME"));
        panelHandler.handleState(AlarmControlPanelStateResponse.newBuilder().setKey(KEY).setStateValue(42).build());
        verify(handler).updateState(channel(CHANNEL_STATE).getUID(), UnDefType.UNDEF);
    }

    @Test
    void codeIsMaskedInDebugOutput() {
        build();
        String text = Debug.channelToString(commandChannelWithCode("9999"));
        assertFalse(text.contains("9999"), text);
        assertTrue(text.contains("code=***"), text);
    }
}
