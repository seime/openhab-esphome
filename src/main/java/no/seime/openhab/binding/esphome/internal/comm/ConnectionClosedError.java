/**
 * Copyright (c) 2023 Contributors to the Seime Openhab Addons project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package no.seime.openhab.binding.esphome.internal.comm;

/**
 * A send on a connection that was already closed locally. Whoever closed it handles the disconnect, so this one does
 * not report end of stream.
 */
public class ConnectionClosedError extends ProtocolAPIError {

    public ConnectionClosedError(String message) {
        super(message);
    }
}
