package no.seime.openhab.binding.esphome.internal.message;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.type.ChannelKind;
import org.openhab.core.thing.type.ChannelType;
import org.openhab.core.types.Command;
import org.openhab.core.types.CommandDescription;
import org.openhab.core.types.CommandDescriptionBuilder;
import org.openhab.core.types.CommandOption;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.esphome.api.AlarmControlPanelCommandRequest;
import io.esphome.api.AlarmControlPanelState;
import io.esphome.api.AlarmControlPanelStateCommand;
import io.esphome.api.AlarmControlPanelStateResponse;
import io.esphome.api.ListEntitiesAlarmControlPanelResponse;
import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.EntityTypes;
import no.seime.openhab.binding.esphome.internal.comm.ProtocolAPIError;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

/**
 * ESPHome alarm control panels. A read-only {@code state} channel shows the panel state, and a {@code command} channel
 * takes {@code <COMMAND>[:<code>]}, e.g. {@code ARM_AWAY} or {@code DISARM:1234}. Without a code in the command, the
 * {@code code} parameter of the command channel is used.
 */
public class AlarmControlPanelMessageHandler
        extends AbstractMessageHandler<ListEntitiesAlarmControlPanelResponse, AlarmControlPanelStateResponse> {

    public static final String CHANNEL_STATE = "state";
    public static final String CHANNEL_COMMAND = "command";
    public static final String CONFIG_CODE = "code";

    static final URI COMMAND_CONFIG_URI = URI.create("channel-type:esphome:alarm-control-panel-command");

    // esphome/components/alarm_control_panel/alarm_control_panel_state.h, AlarmControlPanelFeature
    static final int FEATURE_ARM_HOME = 1;
    static final int FEATURE_ARM_AWAY = 1 << 1;
    static final int FEATURE_ARM_NIGHT = 1 << 2;
    static final int FEATURE_TRIGGER = 1 << 3;
    static final int FEATURE_ARM_CUSTOM_BYPASS = 1 << 4;
    static final int FEATURE_ARM_VACATION = 1 << 5;

    private static final String STATE_PREFIX = "ALARM_STATE_";
    private static final String COMMAND_PREFIX = "ALARM_CONTROL_PANEL_";

    private final Logger logger = LoggerFactory.getLogger(AlarmControlPanelMessageHandler.class);

    public AlarmControlPanelMessageHandler(ESPHomeHandler handler) {
        super(handler);
    }

    static String stateName(AlarmControlPanelState state) {
        return state.name().substring(STATE_PREFIX.length());
    }

    static String commandName(AlarmControlPanelStateCommand command) {
        return command.name().substring(COMMAND_PREFIX.length());
    }

    /**
     * The commands the panel supports: DISARM always, the others by feature flag.
     */
    static List<AlarmControlPanelStateCommand> supportedCommands(int features) {
        List<AlarmControlPanelStateCommand> commands = new ArrayList<>();
        commands.add(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_DISARM);
        if ((features & FEATURE_ARM_AWAY) != 0) {
            commands.add(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_ARM_AWAY);
        }
        if ((features & FEATURE_ARM_HOME) != 0) {
            commands.add(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_ARM_HOME);
        }
        if ((features & FEATURE_ARM_NIGHT) != 0) {
            commands.add(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_ARM_NIGHT);
        }
        if ((features & FEATURE_ARM_VACATION) != 0) {
            commands.add(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_ARM_VACATION);
        }
        if ((features & FEATURE_ARM_CUSTOM_BYPASS) != 0) {
            commands.add(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_ARM_CUSTOM_BYPASS);
        }
        if ((features & FEATURE_TRIGGER) != 0) {
            commands.add(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_TRIGGER);
        }
        return commands;
    }

    private static String label(String name) {
        String words = name.replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    @Override
    public void buildChannels(ListEntitiesAlarmControlPanelResponse rsp) {
        int key = rsp.getKey();
        String name = rsp.getName();
        String icon = getChannelIcon(rsp.getIcon(), "alarm");

        ChannelType stateType = addChannelType(name + " State", CoreItemFactory.STRING, Set.of("Status", "Alarm"), icon,
                rsp.getEntityCategory(), rsp.getDisabledByDefault());
        Channel state = ChannelBuilder.create(createChannelUID(name, EntityTypes.ALARM_CONTROL_PANEL, CHANNEL_STATE))
                .withLabel(createChannelLabel(name, "State")).withKind(ChannelKind.STATE).withType(stateType.getUID())
                .withAcceptedItemType(CoreItemFactory.STRING)
                .withConfiguration(configuration(EntityTypes.ALARM_CONTROL_PANEL, key, CHANNEL_STATE)).build();
        registerChannel(state, stateType,
                optionListStateDescription(Arrays.stream(AlarmControlPanelState.values())
                        .filter(s -> s != AlarmControlPanelState.UNRECOGNIZED)
                        .map(AlarmControlPanelMessageHandler::stateName).toList(), true));

        ChannelType commandType = addChannelType(name + " Command", CoreItemFactory.STRING, Set.of("Control"), icon,
                rsp.getEntityCategory(), rsp.getDisabledByDefault(), COMMAND_CONFIG_URI);
        ChannelUID commandUID = createChannelUID(name, EntityTypes.ALARM_CONTROL_PANEL, CHANNEL_COMMAND);
        Configuration configuration = configuration(EntityTypes.ALARM_CONTROL_PANEL, key, CHANNEL_COMMAND);
        // channels are rebuilt when the firmware changes; keep the code the user set
        String existingCode = existingCode(commandUID);
        if (existingCode != null) {
            configuration.put(CONFIG_CODE, existingCode);
        }
        String requirement = rsp.getRequiresCode()
                ? (rsp.getRequiresCodeToArm() ? " The panel requires a code for all commands."
                        : " The panel requires a code to disarm.")
                : "";
        Channel command = ChannelBuilder.create(commandUID).withLabel(createChannelLabel(name, "Command"))
                .withDescription("Send a command, optionally with a code: ARM_AWAY or DISARM:1234." + requirement)
                .withKind(ChannelKind.STATE).withType(commandType.getUID()).withAcceptedItemType(CoreItemFactory.STRING)
                .withConfiguration(configuration).build();
        CommandDescriptionBuilder commandDescription = CommandDescriptionBuilder.create();
        supportedCommands(rsp.getSupportedFeatures()).stream().map(AlarmControlPanelMessageHandler::commandName)
                .forEach(c -> commandDescription.withCommandOption(new CommandOption(c, label(c))));
        CommandDescription description = commandDescription.build();
        registerChannel(command, commandType, null, description);
    }

    private @Nullable String existingCode(ChannelUID uid) {
        return handler.getThing().getChannels().stream().filter(c -> c.getUID().equals(uid)).findFirst()
                .map(c -> c.getConfiguration().get(CONFIG_CODE)).filter(String.class::isInstance)
                .map(String.class::cast).filter(code -> !code.isBlank()).orElse(null);
    }

    @Override
    public void handleCommand(Channel channel, Command command, int key) throws ProtocolAPIError {
        if (!CHANNEL_COMMAND
                .equals(channel.getConfiguration().get(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_FIELD))) {
            logger.warn("[{}] Channel {} is read-only, send alarm panel commands to its command channel",
                    handler.getLogPrefix(), channel.getUID());
            return;
        }
        if (!(command instanceof StringType)) {
            logger.warn("[{}] Unsupported command type {} for channel {}, send e.g. ARM_AWAY or DISARM:<code>",
                    handler.getLogPrefix(), command.getClass().getSimpleName(), channel.getUID());
            return;
        }
        String text = command.toString().trim();
        int colon = text.indexOf(':');
        String name = (colon >= 0 ? text.substring(0, colon) : text).trim().toUpperCase(Locale.ROOT);
        String code = colon >= 0 ? text.substring(colon + 1).trim() : null;
        if (code == null || code.isEmpty()) {
            Object configured = channel.getConfiguration().get(CONFIG_CODE);
            code = configured instanceof String s && !s.isBlank() ? s : null;
        }

        AlarmControlPanelStateCommand panelCommand;
        try {
            panelCommand = AlarmControlPanelStateCommand.valueOf(COMMAND_PREFIX + name);
        } catch (IllegalArgumentException e) {
            // never log the command text: it may contain the code, or be the code
            logger.warn(
                    "[{}] Unknown alarm panel command for channel {}, expected one of DISARM, ARM_AWAY, ARM_HOME, "
                            + "ARM_NIGHT, ARM_VACATION, ARM_CUSTOM_BYPASS or TRIGGER, optionally followed by :<code>",
                    handler.getLogPrefix(), channel.getUID());
            return;
        }

        AlarmControlPanelCommandRequest.Builder request = AlarmControlPanelCommandRequest.newBuilder().setKey(key)
                .setCommand(panelCommand);
        if (code != null) {
            request.setCode(code);
        }
        logger.debug("[{}] Sending alarm panel command {} {} code", handler.getLogPrefix(), name,
                code != null ? "with" : "without");
        handler.sendMessage(request.build());
    }

    @Override
    public void handleState(AlarmControlPanelStateResponse rsp) {
        findChannelByKeyAndField(rsp.getKey(), CHANNEL_STATE).ifPresent(channel -> handler.updateState(channel.getUID(),
                rsp.getState() == AlarmControlPanelState.UNRECOGNIZED ? UnDefType.UNDEF
                        : new StringType(stateName(rsp.getState()))));
    }
}
