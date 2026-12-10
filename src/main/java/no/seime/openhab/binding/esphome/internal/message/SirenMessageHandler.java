package no.seime.openhab.binding.esphome.internal.message;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.type.ChannelKind;
import org.openhab.core.thing.type.ChannelType;
import org.openhab.core.types.Command;
import org.openhab.core.types.State;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.esphome.api.ListEntitiesSirenResponse;
import io.esphome.api.SirenCommandRequest;
import io.esphome.api.SirenStateResponse;
import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.EntityTypes;
import no.seime.openhab.binding.esphome.internal.comm.ProtocolAPIError;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

/**
 * ESPHome siren entities. The {@code state} channel turns the siren on and off. Tone, duration and volume are
 * settings the device does not report back: the binding keeps the last value commanded on each and sends them along
 * the next time the siren is turned on.
 */
public class SirenMessageHandler extends AbstractMessageHandler<ListEntitiesSirenResponse, SirenStateResponse> {

    public static final String CHANNEL_STATE = "state";
    public static final String CHANNEL_TONE = "tone";
    public static final String CHANNEL_DURATION = "duration";
    public static final String CHANNEL_VOLUME = "volume";

    private static final String NUMBER_TIME = CoreItemFactory.NUMBER + ":Time";

    private static final BigDecimal MAX_DURATION_SECONDS = BigDecimal.valueOf(Integer.MAX_VALUE);

    private final Logger logger = LoggerFactory.getLogger(SirenMessageHandler.class);

    private final Map<Integer, Settings> settings = new ConcurrentHashMap<>();

    public SirenMessageHandler(ESPHomeHandler handler) {
        super(handler);
    }

    @Override
    public void buildChannels(ListEntitiesSirenResponse rsp) {
        int key = rsp.getKey();
        String name = rsp.getName();
        String icon = getChannelIcon(rsp.getIcon(), "siren");

        ChannelType stateType = addChannelType(name, CoreItemFactory.SWITCH, Set.of("Alarm"), icon,
                rsp.getEntityCategory(), rsp.getDisabledByDefault());
        registerChannel(channel(name, key, CHANNEL_STATE, "", CoreItemFactory.SWITCH, stateType), stateType);

        if (rsp.getTonesCount() > 0) {
            ChannelType toneType = addChannelType(name + " Tone", CoreItemFactory.STRING, Set.of("Control"), icon,
                    rsp.getEntityCategory(), rsp.getDisabledByDefault());
            registerChannel(channel(name, key, CHANNEL_TONE, "Tone", CoreItemFactory.STRING, toneType), toneType,
                    optionListStateDescription(rsp.getTonesList()));
        }
        if (rsp.getSupportsDuration()) {
            ChannelType durationType = addChannelType(name + " Duration", NUMBER_TIME, Set.of("Control", "Duration"),
                    "time", rsp.getEntityCategory(), rsp.getDisabledByDefault());
            registerChannel(channel(name, key, CHANNEL_DURATION, "Duration", NUMBER_TIME, durationType), durationType,
                    numericStateDescription("%d s", BigDecimal.ONE, BigDecimal.ZERO, null));
        }
        if (rsp.getSupportsVolume()) {
            ChannelType volumeType = addChannelType(name + " Volume", CoreItemFactory.DIMMER,
                    Set.of("Control", "SoundVolume"), "soundvolume", rsp.getEntityCategory(),
                    rsp.getDisabledByDefault());
            registerChannel(channel(name, key, CHANNEL_VOLUME, "Volume", CoreItemFactory.DIMMER, volumeType),
                    volumeType);
        }
    }

    private Channel channel(String name, int key, String field, String label, String itemType,
            ChannelType channelType) {
        return ChannelBuilder.create(createChannelUID(name, EntityTypes.SIREN, field))
                .withLabel(createChannelLabel(name, label)).withKind(ChannelKind.STATE).withType(channelType.getUID())
                .withAcceptedItemType(itemType).withConfiguration(configuration(EntityTypes.SIREN, key, field)).build();
    }

    @Override
    public void handleCommand(Channel channel, Command command, int key) throws ProtocolAPIError {
        String field = (String) channel.getConfiguration().get(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_FIELD);
        Settings current = settings.computeIfAbsent(key, k -> new Settings());
        if (field == null || CHANNEL_STATE.equals(field)) {
            if (command instanceof OnOffType onOff) {
                handler.sendMessage(buildCommand(key, onOff == OnOffType.ON, current));
            } else {
                unsupported(channel, command, "ON or OFF");
            }
            return;
        }
        State echo;
        switch (field) {
            case CHANNEL_TONE -> {
                if (command instanceof StringType tone) {
                    current.tone = tone.toString();
                    echo = tone;
                } else {
                    unsupported(channel, command, "one of the tones");
                    return;
                }
            }
            case CHANNEL_DURATION -> {
                Integer seconds = toSeconds(command);
                if (seconds == null) {
                    unsupported(channel, command, "a duration from 0 to " + MAX_DURATION_SECONDS + " seconds");
                    return;
                }
                current.duration = seconds;
                echo = new QuantityType<>(seconds, Units.SECOND);
            }
            case CHANNEL_VOLUME -> {
                PercentType percent = command instanceof OnOffType onOff
                        ? (onOff == OnOffType.ON ? PercentType.HUNDRED : PercentType.ZERO)
                        : command instanceof PercentType p ? p : null;
                if (percent != null) {
                    current.volume = percent.floatValue() / 100f;
                    echo = percent;
                } else {
                    unsupported(channel, command, "a percentage");
                    return;
                }
            }
            default -> {
                logger.warn("[{}] Unknown siren channel {}", handler.getLogPrefix(), channel.getUID());
                return;
            }
        }
        // the device does not report these settings, so show what will be used the next time the siren turns on
        handler.updateState(channel.getUID(), echo);
    }

    static SirenCommandRequest buildCommand(int key, boolean on, Settings settings) {
        SirenCommandRequest.Builder builder = SirenCommandRequest.newBuilder().setKey(key).setHasState(true)
                .setState(on);
        if (on) {
            if (settings.tone != null) {
                builder.setHasTone(true).setTone(settings.tone);
            }
            if (settings.duration != null) {
                builder.setHasDuration(true).setDuration(settings.duration);
            }
            if (settings.volume != null) {
                builder.setHasVolume(true).setVolume(settings.volume);
            }
        }
        return builder.build();
    }

    private static @Nullable Integer toSeconds(Command command) {
        BigDecimal seconds = null;
        if (command instanceof QuantityType<?> quantity) {
            QuantityType<?> inSeconds = quantity.toUnit(Units.SECOND);
            if (inSeconds != null) {
                seconds = inSeconds.toBigDecimal();
            }
        } else if (command instanceof DecimalType decimal) {
            seconds = decimal.toBigDecimal();
        }
        if (seconds == null || seconds.signum() < 0 || seconds.compareTo(MAX_DURATION_SECONDS) > 0) {
            return null;
        }
        return seconds.intValue();
    }

    private void unsupported(Channel channel, Command command, String expected) {
        logger.warn("[{}] Unsupported command {} for channel {}, expected {}", handler.getLogPrefix(), command,
                channel.getUID(), expected);
    }

    @Override
    public void handleState(SirenStateResponse rsp) {
        int key = rsp.getKey();
        findChannelByKeyAndField(key, CHANNEL_STATE)
                .ifPresent(channel -> handler.updateState(channel.getUID(), OnOffType.from(rsp.getState())));
        // The device resends its state after every (re)connect, when all channels were set to UNDEF. Show the
        // stored settings again, as they are what the next ON will send.
        Settings stored = settings.get(key);
        if (stored != null) {
            String tone = stored.tone;
            Integer duration = stored.duration;
            Float volume = stored.volume;
            if (tone != null) {
                updateSetting(key, CHANNEL_TONE, new StringType(tone));
            }
            if (duration != null) {
                updateSetting(key, CHANNEL_DURATION, new QuantityType<>(duration, Units.SECOND));
            }
            if (volume != null) {
                updateSetting(key, CHANNEL_VOLUME, new PercentType(Math.round(volume * 100)));
            }
        }
    }

    private void updateSetting(int key, String field, State state) {
        findChannelByKeyAndField(key, field).ifPresent(channel -> handler.updateState(channel.getUID(), state));
    }

    static class Settings {
        @Nullable
        String tone;
        @Nullable
        Integer duration;
        @Nullable
        Float volume;
    }
}
