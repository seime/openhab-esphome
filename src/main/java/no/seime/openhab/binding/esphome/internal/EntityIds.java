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
package no.seime.openhab.binding.esphome.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;

import io.esphome.api.ListEntitiesMediaPlayerResponse;

/**
 * Creates the openHAB ids of ESPHome entities.
 *
 * @author Arne Seime - Initial contribution
 */
@NonNullByDefault
public final class EntityIds {

    private EntityIds() {
    }

    /**
     * @return the name with all characters not allowed in an id replaced, empty if the name is blank
     */
    public static String fromName(String name) {
        return name.trim().toLowerCase().replaceAll("[^a-z0-9_-]", "_");
    }

    /**
     * ESPHome 2026.1 and newer don't send object_id to this binding. They create it from the name, so the ids stay the
     * same as with older firmware.
     *
     * @return the object_id if the device sends it, otherwise an id created from the name. Empty if both are blank.
     */
    public static String ofMediaPlayer(ListEntitiesMediaPlayerResponse mediaPlayer) {
        String objectId = mediaPlayer.getObjectId();
        return objectId.isBlank() ? fromName(mediaPlayer.getName()) : objectId;
    }
}
