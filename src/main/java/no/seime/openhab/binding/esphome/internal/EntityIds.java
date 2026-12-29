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
}
