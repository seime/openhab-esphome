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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.SocketChannel;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import org.eclipse.jdt.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ESPHomeConnection {

    /** How long a write may wait for room in a full socket send buffer before the connection is considered dead */
    static final long WRITE_TIMEOUT_MILLIS = 5000;
    private static final long WRITE_RETRY_NANOS = TimeUnit.MILLISECONDS.toNanos(5);

    private final Logger logger = LoggerFactory.getLogger(ESPHomeConnection.class);
    private final EncryptedFrameHelper frameHelper;
    private final ConnectionSelector connectionSelector;
    private final String logPrefix;
    private volatile @Nullable SocketChannel socketChannel;

    public ESPHomeConnection(ConnectionSelector connectionSelector, EncryptedFrameHelper frameHelper,
            String logPrefix) {
        this.frameHelper = frameHelper;
        this.connectionSelector = connectionSelector;
        this.logPrefix = logPrefix;
    }

    public synchronized void send(ByteBuffer buffer) throws ProtocolAPIError {
        SocketChannel channel = socketChannel;
        if (channel == null) {
            throw new ConnectionClosedError(String.format("[%s] Connection is closed", logPrefix));
        }
        try {
            // The channel is non-blocking: write returns 0 while the socket send buffer is full
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WRITE_TIMEOUT_MILLIS);
            while (buffer.hasRemaining()) {
                logger.trace("[{}] Writing data {} bytes", logPrefix, buffer.remaining());
                if (channel.write(buffer) == 0) {
                    if (!channel.isOpen()) {
                        // Only a local close() makes the channel report closed
                        throw new ConnectionClosedError(
                                String.format("[%s] Connection closed while sending", logPrefix));
                    }
                    if (System.nanoTime() - deadline > 0) {
                        throw new ProtocolAPIError(
                                String.format("[%s] Timed out after %d ms waiting for the device to accept data",
                                        logPrefix, WRITE_TIMEOUT_MILLIS));
                    }
                    LockSupport.parkNanos(WRITE_RETRY_NANOS);
                }
            }
        } catch (ClosedChannelException e) {
            // Includes AsynchronousCloseException: close() ran while this thread was writing
            throw new ConnectionClosedError(String.format("[%s] Connection closed while sending", logPrefix));
        } catch (IOException e) {
            throw new ProtocolAPIError(String.format("[%s] Error sending message: %s ", logPrefix, e));
        }
    }

    public void connect(String hostname, int port) throws ProtocolAPIError {
        try {
            logger.info("[{}] Opening socket to {} at port {}.", logPrefix, hostname, port);

            SocketChannel channel = SocketChannel.open();
            channel.configureBlocking(false);
            socketChannel = channel;
            InetSocketAddress espHomeAddress = new InetSocketAddress(hostname, port);
            boolean connected = channel.connect(espHomeAddress);
            connectionSelector.register(channel, frameHelper, connected);
            if (connected) {
                // Connection completed at once (typically loopback); the selector will not report OP_CONNECT
                frameHelper.onConnected();
            }

        } catch (Exception e) {
            throw new ProtocolAPIError("Failed to connect to '" + hostname + "' port " + port, e);
        }
    }

    /**
     * Not synchronized with {@link #send} so a sender blocked on a full socket can be aborted.
     */
    public void close() {
        SocketChannel channel = socketChannel;
        socketChannel = null;
        if (channel != null) {
            logger.info("[{}] Disconnecting socket.", logPrefix);
            connectionSelector.unregister(channel);
        }
    }
}
