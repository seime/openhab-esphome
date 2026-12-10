package no.seime.openhab.binding.esphome.internal.message;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.type.ChannelKind;
import org.openhab.core.thing.type.ChannelType;
import org.openhab.core.types.Command;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.esphome.api.InfraredRFReceiveEvent;
import io.esphome.api.InfraredRFTransmitRawTimingsRequest;
import io.esphome.api.ListEntitiesInfraredResponse;
import no.seime.openhab.binding.esphome.internal.EntityTypes;
import no.seime.openhab.binding.esphome.internal.comm.ProtocolAPIError;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

/**
 * ESPHome infrared entities (platform {@code ir_rf_proxy}). A transmitter gets a String channel that takes raw timings
 * to send, a receiver gets a trigger channel that fires the raw timings it received. Timings are signed microseconds:
 * positive is a mark (carrier on), negative a space (carrier off).
 */
public class InfraredMessageHandler
        extends AbstractMessageHandler<ListEntitiesInfraredResponse, InfraredRFReceiveEvent> {

    public static final String CHANNEL_TRANSMIT = "transmit";
    public static final String CHANNEL_RECEIVE = "receive";

    static final int CAPABILITY_TRANSMITTER = 1;
    static final int CAPABILITY_RECEIVER = 1 << 1;

    static final int DEFAULT_CARRIER_FREQUENCY = 38000;
    static final int MAX_TIMING_US = 500000;

    static final String FORMAT = "[<carrier Hz>:]<timing>,<timing>,...[x<repeat>], e.g. 38000:9000,-4500,560,-560x2";

    private final Logger logger = LoggerFactory.getLogger(InfraredMessageHandler.class);

    public InfraredMessageHandler(ESPHomeHandler handler) {
        super(handler);
    }

    @Override
    public void buildChannels(ListEntitiesInfraredResponse rsp) {
        int capabilities = rsp.getCapabilities();
        if ((capabilities & (CAPABILITY_TRANSMITTER | CAPABILITY_RECEIVER)) == 0) {
            logger.debug("[{}] Infrared entity '{}' is neither transmitter nor receiver, no channels created",
                    handler.getLogPrefix(), rsp.getName());
            return;
        }
        String icon = getChannelIcon(rsp.getIcon(), "remotecontrol");
        String itemType = CoreItemFactory.STRING;

        if ((capabilities & CAPABILITY_TRANSMITTER) != 0) {
            ChannelType channelType = addChannelType(rsp.getName() + " Transmit", itemType, Set.of("Control"), icon,
                    rsp.getEntityCategory(), rsp.getDisabledByDefault());
            Channel channel = ChannelBuilder
                    .create(createChannelUID(rsp.getName(), EntityTypes.INFRARED, CHANNEL_TRANSMIT))
                    .withLabel(createChannelLabel(rsp.getName(), "Transmit"))
                    .withDescription("Raw infrared timings to send: " + FORMAT).withKind(ChannelKind.STATE)
                    .withType(channelType.getUID()).withAcceptedItemType(itemType)
                    .withConfiguration(configuration(EntityTypes.INFRARED, rsp.getKey(), CHANNEL_TRANSMIT)).build();
            super.registerChannel(channel, channelType);
        }

        if ((capabilities & CAPABILITY_RECEIVER) != 0) {
            ChannelType channelType = addChannelType(rsp.getName() + " Receive", itemType, Set.of("Status"), icon,
                    rsp.getEntityCategory(), rsp.getDisabledByDefault());
            String description = "Fires the raw infrared timings received, comma separated";
            if (rsp.getReceiverFrequency() > 0) {
                description += " (receiver frequency " + rsp.getReceiverFrequency() + " Hz)";
            }
            Channel channel = ChannelBuilder
                    .create(createChannelUID(rsp.getName(), EntityTypes.INFRARED, CHANNEL_RECEIVE))
                    .withLabel(createChannelLabel(rsp.getName(), "Receive")).withDescription(description)
                    .withKind(ChannelKind.TRIGGER).withType(channelType.getUID()).withAcceptedItemType(itemType)
                    .withConfiguration(configuration(EntityTypes.INFRARED, rsp.getKey(), CHANNEL_RECEIVE)).build();
            super.registerChannel(channel, channelType);
        }
    }

    @Override
    public void handleCommand(Channel channel, Command command, int key) throws ProtocolAPIError {
        if (!(command instanceof StringType)) {
            logger.warn("[{}] Unsupported command {} for channel {}, send a string: {}", handler.getLogPrefix(),
                    command, channel.getUID(), FORMAT);
            return;
        }
        Transmission transmission = parse(command.toString());
        if (transmission == null) {
            logger.warn("[{}] Invalid infrared command '{}' for channel {}, expected {}", handler.getLogPrefix(),
                    command, channel.getUID(), FORMAT);
            return;
        }
        logger.debug("[{}] Sending {} infrared timings at {} Hz, {} time(s)", handler.getLogPrefix(),
                transmission.timings().size(), transmission.carrierFrequency(), transmission.repeatCount());
        handler.sendMessage(InfraredRFTransmitRawTimingsRequest.newBuilder().setKey(key)
                .setCarrierFrequency(transmission.carrierFrequency()).setRepeatCount(transmission.repeatCount())
                .addAllTimings(transmission.timings()).build());
    }

    @Override
    public void handleState(InfraredRFReceiveEvent rsp) {
        findChannelByKeyAndField(rsp.getKey(), CHANNEL_RECEIVE).ifPresentOrElse(
                channel -> handler.triggerChannel(channel.getUID(), format(rsp.getTimingsList())),
                () -> logger.debug("[{}] Infrared event for key {} without a receive channel, ignored",
                        handler.getLogPrefix(), rsp.getKey()));
    }

    static String format(List<Integer> timings) {
        return timings.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    /**
     * Parses {@code [<carrier Hz>:]<timing>,<timing>,...[x<repeat>]}. Returns null if the text is not valid.
     */
    static @Nullable Transmission parse(String text) {
        String s = text.replaceAll("\\s", "");
        int carrier = DEFAULT_CARRIER_FREQUENCY;
        int repeat = 1;
        try {
            int colon = s.indexOf(':');
            if (colon >= 0) {
                carrier = Integer.parseInt(s.substring(0, colon));
                s = s.substring(colon + 1);
            }
            int x = s.toLowerCase().indexOf('x');
            if (x >= 0) {
                repeat = Integer.parseInt(s.substring(x + 1));
                s = s.substring(0, x);
            }
            if (carrier < 0 || repeat < 1 || s.isEmpty()) {
                return null;
            }
            List<Integer> timings = new ArrayList<>();
            for (String part : s.split(",", -1)) {
                int timing = Integer.parseInt(part);
                if (timing == 0 || Math.abs(timing) > MAX_TIMING_US) {
                    return null;
                }
                timings.add(timing);
            }
            return new Transmission(carrier, repeat, timings);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    record Transmission(int carrierFrequency, int repeatCount, List<Integer> timings) {
    }
}
