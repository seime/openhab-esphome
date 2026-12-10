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
package no.seime.openhab.binding.esphome.internal.comm;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.jdt.annotation.NonNullByDefault;

import com.google.protobuf.GeneratedMessage;

import io.esphome.api.AlarmControlPanelCommandRequest;
import io.esphome.api.NoiseEncryptionSetKeyRequest;

/**
 * Text for logging a message to the device, with secrets left out.
 *
 * @author Arne Seime - Initial contribution
 */
@NonNullByDefault
public final class LogRedaction {

    public static final String REDACTED = "[redacted]";

    private LogRedaction() {
    }

    public static String describe(GeneratedMessage message) {
        if (message instanceof NoiseEncryptionSetKeyRequest) {
            return REDACTED;
        }
        if (message instanceof AlarmControlPanelCommandRequest alarm && !alarm.getCode().isEmpty()) {
            message = alarm.toBuilder().setCode(REDACTED).build();
        }
        return StringUtils.trimToEmpty(message.toString());
    }
}
