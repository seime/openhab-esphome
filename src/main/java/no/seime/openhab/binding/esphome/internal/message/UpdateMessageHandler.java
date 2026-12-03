/**
 * Copyright (c) 2023 Contributors to the Seime Openhab Addons project
 * <p>
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 * <p>
 * SPDX-License-Identifier: EPL-2.0
 */
package no.seime.openhab.binding.esphome.internal.message;

import static org.openhab.core.library.CoreItemFactory.*;

import java.util.Arrays;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.type.ChannelKind;
import org.openhab.core.thing.type.ChannelType;
import org.openhab.core.types.Command;
import org.openhab.core.types.CommandDescription;
import org.openhab.core.types.State;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.esphome.api.ListEntitiesUpdateResponse;
import io.esphome.api.UpdateCommand;
import io.esphome.api.UpdateCommandRequest;
import io.esphome.api.UpdateStateResponse;
import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.EntityTypes;
import no.seime.openhab.binding.esphome.internal.comm.ProtocolAPIError;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

/**
 * Maps the ESPHome {@code update} entity (for example a firmware update available from a manifest) to read-only
 * channels for the update state, and a command channel to check for or install an update.
 *
 * @author Arne Seime - Initial contribution
 */
@NonNullByDefault
public class UpdateMessageHandler extends AbstractMessageHandler<ListEntitiesUpdateResponse, UpdateStateResponse> {

    public static final String CHANNEL_UPDATE_AVAILABLE = "update_available";
    public static final String CHANNEL_CURRENT_VERSION = "current_version";
    public static final String CHANNEL_LATEST_VERSION = "latest_version";
    public static final String CHANNEL_IN_PROGRESS = "in_progress";
    public static final String CHANNEL_PROGRESS = "progress";
    public static final String CHANNEL_TITLE = "title";
    public static final String CHANNEL_RELEASE_SUMMARY = "release_summary";
    public static final String CHANNEL_RELEASE_URL = "release_url";
    public static final String CHANNEL_COMMAND = "command";

    public static final String COMMAND_UPDATE = "UPDATE";
    public static final String COMMAND_CHECK = "CHECK";

    private final Logger logger = LoggerFactory.getLogger(UpdateMessageHandler.class);

    public UpdateMessageHandler(ESPHomeHandler handler) {
        super(handler);
    }

    @Override
    public void handleCommand(Channel channel, Command command, int key) throws ProtocolAPIError {
        if (!CHANNEL_COMMAND
                .equals(channel.getConfiguration().get(BindingConstants.CHANNEL_CONFIGURATION_ENTITY_FIELD))) {
            logger.warn("[{}] Channel {} is read-only, ignoring command {}", handler.getLogPrefix(), channel.getUID(),
                    command);
            return;
        }
        UpdateCommand updateCommand = switch (command.toString().toUpperCase()) {
            case COMMAND_UPDATE -> UpdateCommand.UPDATE_COMMAND_UPDATE;
            case COMMAND_CHECK -> UpdateCommand.UPDATE_COMMAND_CHECK;
            default -> null;
        };
        if (updateCommand == null) {
            logger.warn("[{}] Unsupported update command '{}', use {} or {}", handler.getLogPrefix(), command,
                    COMMAND_UPDATE, COMMAND_CHECK);
            return;
        }
        handler.sendMessage(UpdateCommandRequest.newBuilder().setKey(key).setCommand(updateCommand).build());
    }

    @Override
    public void buildChannels(ListEntitiesUpdateResponse rsp) {
        String icon = getChannelIcon(rsp.getIcon(), null);

        addReadOnlyChannel(rsp, CHANNEL_UPDATE_AVAILABLE, "Update available", CONTACT, "Status", icon,
                readOnlyStateDescription());
        addReadOnlyChannel(rsp, CHANNEL_CURRENT_VERSION, "Current version", STRING, "Status", icon,
                readOnlyStateDescription());
        addReadOnlyChannel(rsp, CHANNEL_LATEST_VERSION, "Latest version", STRING, "Status", icon,
                readOnlyStateDescription());
        addReadOnlyChannel(rsp, CHANNEL_IN_PROGRESS, "Update in progress", SWITCH, "Status", icon,
                readOnlyStateDescription());
        addReadOnlyChannel(rsp, CHANNEL_PROGRESS, "Update progress", NUMBER + ":Dimensionless", "Status", icon,
                patternStateDescription("%.0f %%", true));
        addReadOnlyChannel(rsp, CHANNEL_TITLE, "Release title", STRING, "Status", icon, readOnlyStateDescription());
        addReadOnlyChannel(rsp, CHANNEL_RELEASE_SUMMARY, "Release summary", STRING, "Status", icon,
                readOnlyStateDescription());
        addReadOnlyChannel(rsp, CHANNEL_RELEASE_URL, "Release URL", STRING, "Status", icon, readOnlyStateDescription());

        ChannelType commandType = addChannelType("Update command", STRING, Set.of("Control"), icon,
                rsp.getEntityCategory(), rsp.getDisabledByDefault());
        Channel commandChannel = ChannelBuilder
                .create(createChannelUID(rsp.getName(), EntityTypes.UPDATE, CHANNEL_COMMAND))
                .withLabel(createChannelLabel(rsp.getName(), "Command")).withKind(ChannelKind.STATE)
                .withType(commandType.getUID()).withAcceptedItemType(STRING)
                .withConfiguration(configuration(EntityTypes.UPDATE, rsp.getKey(), CHANNEL_COMMAND)).build();
        CommandDescription commandDescription = optionListCommandDescription(
                Arrays.asList(COMMAND_UPDATE, COMMAND_CHECK));
        registerChannel(commandChannel, commandType, null, commandDescription);
    }

    private void addReadOnlyChannel(ListEntitiesUpdateResponse rsp, String field, String label, String itemType,
            String semanticTag, @Nullable String icon, StateDescription stateDescription) {
        ChannelType channelType = addChannelType(label, itemType, Set.of(semanticTag), icon, rsp.getEntityCategory(),
                rsp.getDisabledByDefault());
        Channel channel = ChannelBuilder.create(createChannelUID(rsp.getName(), EntityTypes.UPDATE, field))
                .withLabel(createChannelLabel(rsp.getName(), label)).withKind(ChannelKind.STATE)
                .withType(channelType.getUID()).withAcceptedItemType(itemType)
                .withConfiguration(configuration(EntityTypes.UPDATE, rsp.getKey(), field)).build();
        registerChannel(channel, channelType, stateDescription);
    }

    @Override
    public void handleState(UpdateStateResponse rsp) {
        boolean missing = rsp.getMissingState();
        boolean available = !missing && !rsp.getLatestVersion().isEmpty()
                && !rsp.getLatestVersion().equals(rsp.getCurrentVersion());
        update(rsp, CHANNEL_UPDATE_AVAILABLE,
                missing ? UnDefType.UNDEF : available ? OpenClosedType.OPEN : OpenClosedType.CLOSED);
        update(rsp, CHANNEL_CURRENT_VERSION, text(missing, rsp.getCurrentVersion()));
        update(rsp, CHANNEL_LATEST_VERSION, text(missing, rsp.getLatestVersion()));
        update(rsp, CHANNEL_IN_PROGRESS, missing ? UnDefType.UNDEF : OnOffType.from(rsp.getInProgress()));
        update(rsp, CHANNEL_PROGRESS,
                missing || !rsp.getHasProgress() || Float.isNaN(rsp.getProgress()) ? UnDefType.UNDEF
                        : new QuantityType<>(rsp.getProgress(), Units.PERCENT));
        update(rsp, CHANNEL_TITLE, text(missing, rsp.getTitle()));
        update(rsp, CHANNEL_RELEASE_SUMMARY, text(missing, rsp.getReleaseSummary()));
        update(rsp, CHANNEL_RELEASE_URL, text(missing, rsp.getReleaseUrl()));
    }

    private static State text(boolean missing, String value) {
        return missing || value.isEmpty() ? UnDefType.UNDEF : new StringType(value);
    }

    private void update(UpdateStateResponse rsp, String field, State state) {
        findChannelByKeyAndField(rsp.getKey(), field)
                .ifPresent(channel -> handler.updateState(channel.getUID(), state));
    }
}
