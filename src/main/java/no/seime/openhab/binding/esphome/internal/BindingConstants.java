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
import org.openhab.core.thing.ThingTypeUID;

/**
 * The {@link BindingConstants} class defines common constants, which are
 * used across the whole binding.
 *
 * @author Arne Seime - Initial contribution
 */
@NonNullByDefault
public class BindingConstants {

    public static final String BINDING_ID = "esphome";

    // List of all Thing Type UIDs
    public static final ThingTypeUID THING_TYPE_DEVICE_BUILDER = new ThingTypeUID(BINDING_ID, "device-builder");
    public static final ThingTypeUID THING_TYPE_DEVICE = new ThingTypeUID(BINDING_ID, "device");
    public static final ThingTypeUID THING_TYPE_BLE_PROXY = new ThingTypeUID("bluetooth", "esphome");

    // Thing configuration parameters for THING_TYPE_DEVICE; must match field names in ESPHomeConfiguration
    public static final String CONFIG_HOSTNAME = "hostname";
    public static final String CONFIG_PORT = "port";
    public static final String CONFIG_DEVICE_ID = "deviceId";
    public static final String CONFIG_ENCRYPTION_KEY = "encryptionKey";
    public static final String CONFIG_ALLOW_ACTIONS = "allowActions";
    public static final String CONFIG_DEVICE_LOG_LEVEL = "deviceLogLevel";
    public static final String CONFIG_ENABLE_BLUETOOTH_PROXY = "enableBluetoothProxy";

    // Thing properties for THING_TYPE_DEVICE
    public static final String PROPERTY_LAST_KNOWN_IP_ADDRESS = "lastKnownIpAddress";

    public static final String CHANNEL_CONFIGURATION_ENTITY_KEY = "entity_key";
    public static final String CHANNEL_CONFIGURATION_ENTITY_TYPE = "entity_type";
    public static final String CHANNEL_CONFIGURATION_ENTITY_FIELD = "entity_field";

    public static final String CHANNEL_LATEST_FIRMWARE_VERSION = "latestFirmwareVersion";
    public static final String CHANNEL_FIRMWARE_UPDATE_AVAILABLE = "firmwareUpdateAvailable";
    public static final String CHANNEL_VOICE_ASSISTANT = "voiceAssistant";
}
