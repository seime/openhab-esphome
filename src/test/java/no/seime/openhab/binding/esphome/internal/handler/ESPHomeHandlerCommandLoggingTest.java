package no.seime.openhab.binding.esphome.internal.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.binding.builder.ChannelBuilder;

import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.EntityTypes;
import no.seime.openhab.binding.esphome.internal.comm.LogRedaction;

class ESPHomeHandlerCommandLoggingTest extends AbstractESPHomeHandlerTest {

    private Channel channel(String id, String entityType) {
        Configuration configuration = new Configuration();
        configuration.put(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_TYPE, entityType);
        return ChannelBuilder.create(new ChannelUID(thing.getUID(), id), "String").withConfiguration(configuration)
                .build();
    }

    @Test
    void alarmPanelCommandsAreRedacted() {
        Channel alarm = channel("alarm#command", EntityTypes.ALARM_CONTROL_PANEL);
        Channel relay = channel("relay", EntityTypes.SWITCH);
        thing.setChannels(List.of(alarm, relay));

        assertEquals(LogRedaction.REDACTED, handler.loggableCommand(alarm.getUID(), new StringType("DISARM:1234")));
        assertEquals(OnOffType.ON, handler.loggableCommand(relay.getUID(), OnOffType.ON));
        assertEquals(OnOffType.ON, handler.loggableCommand(new ChannelUID(thing.getUID(), "unknown"), OnOffType.ON));
    }

    @Test
    void textCommandsToChannelsWithoutEntityTypeAreRedacted() {
        // as declared in a .things file (`String : alarm#command [ code="1234" ]`), before the device is listed
        Configuration configuration = new Configuration();
        configuration.put("code", "1234");
        Channel declared = ChannelBuilder.create(new ChannelUID(thing.getUID(), "alarm#command"), "String")
                .withConfiguration(configuration).build();
        thing.setChannels(List.of(declared));

        assertEquals(LogRedaction.REDACTED, handler.loggableCommand(declared.getUID(), new StringType("DISARM:1234")));
        assertEquals(LogRedaction.REDACTED,
                handler.loggableCommand(new ChannelUID(thing.getUID(), "unknown"), new StringType("DISARM:1234")));
        assertEquals(OnOffType.ON, handler.loggableCommand(declared.getUID(), OnOffType.ON));
    }
}
