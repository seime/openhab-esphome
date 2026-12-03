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
package no.seime.openhab.binding.esphome.internal.audio;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.semantics.SemanticsPredicates;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.link.ItemChannelLinkRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds the semantic Location of the items linked to a channel, so the voice dialog knows which room a device is in.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
@Component(service = VoiceLocationResolver.class)
public class VoiceLocationResolver {

    private final Logger logger = LoggerFactory.getLogger(VoiceLocationResolver.class);

    private final ItemRegistry itemRegistry;
    private final ItemChannelLinkRegistry itemChannelLinkRegistry;

    @Activate
    public VoiceLocationResolver(@Reference ItemRegistry itemRegistry,
            @Reference ItemChannelLinkRegistry itemChannelLinkRegistry) {
        this.itemRegistry = itemRegistry;
        this.itemChannelLinkRegistry = itemChannelLinkRegistry;
    }

    /**
     * @return the name of the Location item of the linked items, or null if none is in a Location. If they are in
     *         several, the one of the first item by name.
     */
    public @Nullable String resolve(ChannelUID channelUID) {
        Set<String> locations = new LinkedHashSet<>();
        for (String itemName : new TreeSet<>(itemChannelLinkRegistry.getLinkedItemNames(channelUID))) {
            Item item = itemRegistry.get(itemName);
            String location = item != null ? findLocation(item.getGroupNames(), new HashSet<>()) : null;
            if (location != null) {
                locations.add(location);
            }
        }
        String location = locations.isEmpty() ? null : locations.iterator().next();
        if (locations.size() > 1) {
            logger.debug("Items linked to {} are in several locations {}, using {}", channelUID, locations, location);
        }
        return location;
    }

    /**
     * Like openHAB's Semantics.getLocation(): a Location among the groups, else among their groups.
     *
     * @param ancestors the groups above these ones, as groups can contain each other
     */
    private @Nullable String findLocation(List<String> groupNames, Set<String> ancestors) {
        List<Item> groups = new ArrayList<>();
        for (String groupName : groupNames) {
            Item group = itemRegistry.get(groupName);
            if (group == null || ancestors.contains(groupName)) {
                continue;
            }
            if (SemanticsPredicates.isLocation().test(group)) {
                return groupName;
            }
            groups.add(group);
        }
        for (Item group : groups) {
            ancestors.add(group.getName());
            String location = findLocation(group.getGroupNames(), ancestors);
            ancestors.remove(group.getName());
            if (location != null) {
                return location;
            }
        }
        return null;
    }
}
