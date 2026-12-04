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

import static no.seime.openhab.binding.esphome.internal.comm.ConnectionSelector.READ_BUFFER_SIZE;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

import javax.crypto.AEADBadTagException;
import javax.crypto.BadPaddingException;
import javax.crypto.ShortBufferException;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.jdt.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.protobuf.GeneratedMessage;
import com.jano7.executor.KeyRunnable;
import com.jano7.executor.KeySequentialExecutor;
import com.southernstorm.noise.protocol.CipherStatePair;
import com.southernstorm.noise.protocol.HandshakeState;

import io.esphome.api.ApiOptions;
import io.esphome.api.NoiseEncryptionSetKeyRequest;
import no.seime.openhab.binding.esphome.internal.CommunicationListener;

/**
 * Noise ({@value #NOISE_PROTOCOL}) framing for the ESPHome native API.
 * <p>
 * Outer frame: {@code [0x01][len_hi][len_lo][payload]}. In the data phase the payload is a Noise ciphertext of
 * {@code [type_hi][type_lo][len_hi][len_lo][protobuf]}.
 */
public class EncryptedFrameHelper {
    public static final int PROTOCOL_PLAINTEXT = 0x00;
    public static final int PROTOCOL_ENCRYPTED = 0x01;
    static final int FRAME_HEADER_SIZE = 3;
    static final int MAX_FRAME_SIZE = 0xFFFF;
    /**
     * Largest data frame an ESPHome device accepts (MAX_MESSAGE_SIZE in api_frame_helper.h, 8 KiB on ESP8266).
     * Larger frames make the device drop the connection.
     */
    static final int MAX_OUTGOING_FRAME_SIZE = 32768;
    private static final int MESSAGE_HEADER_SIZE = 4;
    private static final int MAC_LENGTH = 16;
    private static final int ENCRYPTION_KEY_LENGTH = 32;
    /** Reject reason ESPHome sends when the handshake fails authentication, i.e. the PSK does not match */
    private static final String HANDSHAKE_MAC_FAILURE = "Handshake MAC failure";
    private final static String NOISE_PROTOCOL = "Noise_NNpsk0_25519_ChaChaPoly_SHA256";
    protected final Logger logger = LoggerFactory.getLogger(EncryptedFrameHelper.class);
    private final String encryptionKeyBase64;
    private final @Nullable String expectedDeviceId;
    private final KeySequentialExecutor scheduler;
    private final MessageTypeToClassConverter messageTypeToClassConverter = new MessageTypeToClassConverter();
    protected CommunicationListener listener;
    /** Accumulates received bytes. Always in write mode between calls to {@link #processReceivedData} */
    private ByteBuffer internalBuffer = ByteBuffer.allocate(READ_BUFFER_SIZE * 2);
    protected ESPHomeConnection connection;
    protected String logPrefix;
    private HandshakeState client;
    private volatile @Nullable CipherStatePair cipherStatePair;
    private volatile NoiseProtocolState state = NoiseProtocolState.HELLO;
    private final String connectionId = UUID.randomUUID().toString();
    private final Object sendLock = new Object();

    public EncryptedFrameHelper(ConnectionSelector connectionSelector, CommunicationListener listener,
            String encryptionKeyBase64, @Nullable String expectedDeviceId, String logPrefix,
            KeySequentialExecutor packetProcessor) {
        this.logPrefix = logPrefix;
        this.listener = listener;
        this.encryptionKeyBase64 = encryptionKeyBase64;
        this.expectedDeviceId = expectedDeviceId;
        this.scheduler = packetProcessor;

        connection = new ESPHomeConnection(connectionSelector, this, logPrefix);
    }

    /**
     * @return true if the key is base64 encoded and decodes to the 32 bytes the Noise PSK requires
     */
    public static boolean isValidEncryptionKey(@Nullable String encryptionKeyBase64) {
        if (encryptionKeyBase64 == null) {
            return false;
        }
        try {
            return Base64.getDecoder().decode(encryptionKeyBase64).length == ENCRYPTION_KEY_LENGTH;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public void connect(String hostname, int port) throws ProtocolException {
        connection.connect(hostname, port);
    }

    public void onConnected() throws ProtocolAPIError {
        if (!isValidEncryptionKey(encryptionKeyBase64)) {
            logger.warn("[{}] Encryption key must be base64 encoded and {} bytes long", logPrefix,
                    ENCRYPTION_KEY_LENGTH);
            listener.onParseError(CommunicationError.ENCRYPTION_KEY_INVALID);
            return;
        }
        try {
            client = new HandshakeState(NOISE_PROTOCOL, HandshakeState.INITIATOR);

            // Set preshared key
            byte[] key = Base64.getDecoder().decode(encryptionKeyBase64);
            client.setPreSharedKey(key, 0, key.length);

            // Prologue is "NoiseAPIInit" followed by the big endian length of the (empty) client hello frame
            byte[] prologue = "NoiseAPIInit".getBytes(StandardCharsets.US_ASCII);
            byte[] prologuePadded = new byte[prologue.length + 2];
            System.arraycopy(prologue, 0, prologuePadded, 0, prologue.length);
            client.setPrologue(prologuePadded, 0, prologuePadded.length);

            client.start();

            synchronized (sendLock) {
                state = NoiseProtocolState.HELLO;
                connection.send(createFrame(new byte[0]));
            }

        } catch (NoSuchAlgorithmException e) {
            throw new ProtocolAPIError("Error initializing encryption", e);
        }
    }

    /**
     * Appends newly read bytes to the internal buffer and dispatches every complete frame in it.
     *
     * @param newDataBuffer buffer in write mode as filled by a channel read
     */
    public void processReceivedData(ByteBuffer newDataBuffer) throws ProtocolException {
        newDataBuffer.flip();
        ensureCapacity(newDataBuffer.remaining());
        internalBuffer.put(newDataBuffer);
        internalBuffer.flip();

        boolean keepRemaining = false;
        try {
            while (internalBuffer.remaining() >= FRAME_HEADER_SIZE) {
                int start = internalBuffer.position();
                int preamble = Byte.toUnsignedInt(internalBuffer.get(start));
                if (preamble != PROTOCOL_ENCRYPTED) {
                    listener.onParseError(preamble == PROTOCOL_PLAINTEXT ? CommunicationError.DEVICE_REQUIRES_PLAINTEXT
                            : CommunicationError.INVALID_PROTOCOL_PREAMBLE);
                    return;
                }
                int frameLength = (Byte.toUnsignedInt(internalBuffer.get(start + 1)) << 8)
                        | Byte.toUnsignedInt(internalBuffer.get(start + 2));
                if (internalBuffer.remaining() < FRAME_HEADER_SIZE + frameLength) {
                    break; // Wait for the rest of the frame
                }
                internalBuffer.position(start + FRAME_HEADER_SIZE);
                byte[] frame = new byte[frameLength];
                internalBuffer.get(frame);
                if (!handleFrame(frame)) {
                    return;
                }
            }
            keepRemaining = true;
        } finally {
            // Leave the buffer in write mode. After a fatal error the connection is torn down, so drop whatever is
            // left
            if (keepRemaining) {
                internalBuffer.compact();
            } else {
                internalBuffer.clear();
            }
        }
    }

    private void ensureCapacity(int additionalBytes) {
        if (internalBuffer.remaining() < additionalBytes) {
            int required = internalBuffer.position() + additionalBytes;
            ByteBuffer larger = ByteBuffer.allocate(Math.max(required, internalBuffer.capacity() * 2));
            internalBuffer.flip();
            larger.put(internalBuffer);
            internalBuffer = larger;
            logger.debug("[{}] Increased receive buffer to {} bytes", logPrefix, larger.capacity());
        }
    }

    /**
     * @return false if the frame caused a fatal error and the remaining data must not be processed
     */
    private boolean handleFrame(byte[] frame) throws ProtocolException {
        return switch (state) {
            case HELLO -> handleHello(frame);
            case HANDSHAKE -> handleHandshake(frame);
            case READY -> {
                handleReady(frame);
                yield true;
            }
        };
    }

    private boolean handleHello(byte[] packetData) throws ProtocolAPIError {
        // [chosen protocol][device name\0][mac address\0]
        if (packetData.length == 0) {
            logger.warn("[{}] Device sent an empty server hello", logPrefix);
            listener.onParseError(CommunicationError.HANDSHAKE_FAILED);
            return false;
        }
        if (packetData[0] != PROTOCOL_ENCRYPTED) {
            logger.warn("[{}] Device selected unsupported protocol {}", logPrefix, packetData[0]);
            listener.onParseError(CommunicationError.HANDSHAKE_FAILED);
            return false;
        }

        int nullByteIndex = 1;
        while (nullByteIndex < packetData.length && packetData[nullByteIndex] != 0) {
            nullByteIndex++;
        }
        String deviceId = new String(packetData, 1, nullByteIndex - 1, StandardCharsets.UTF_8);

        if (expectedDeviceId != null && !expectedDeviceId.equals(deviceId)) {
            logger.warn("[{}] Expected deviceId '{}' but got '{}'", logPrefix, expectedDeviceId, deviceId);
            listener.onParseError(CommunicationError.DEVICE_NAME_MISMATCH);
            return false;
        }

        try {
            final byte[] noiseHandshakeBuffer = new byte[64];
            int noiseHandshakeLength = client.writeMessage(noiseHandshakeBuffer, 0, new byte[0], 0, 0);

            // Prepend handshake status byte 0x00 (OK)
            byte[] payload = new byte[noiseHandshakeLength + 1];
            System.arraycopy(noiseHandshakeBuffer, 0, payload, 1, noiseHandshakeLength);

            ByteBuffer frame = createFrame(payload);
            synchronized (sendLock) {
                state = NoiseProtocolState.HANDSHAKE;
                connection.send(frame);
            }
            return true;
        } catch (ShortBufferException e) {
            throw new ProtocolAPIError(e.getMessage(), e);
        }
    }

    private ByteBuffer createFrame(byte[] payload) {
        int frameLength = payload.length;
        ByteBuffer buffer = ByteBuffer.allocate(frameLength + FRAME_HEADER_SIZE);
        buffer.put((byte) PROTOCOL_ENCRYPTED);
        buffer.putShort((short) frameLength);
        buffer.put(payload);
        buffer.flip();

        return buffer;
    }

    private boolean handleHandshake(byte[] packetData) throws ProtocolException {
        if (packetData.length == 0) {
            logger.warn("[{}] Device sent an empty handshake frame", logPrefix);
            listener.onParseError(CommunicationError.HANDSHAKE_FAILED);
            return false;
        }
        if (packetData[0] != 0) {
            // Explicit reject: [0x01][reason]
            String reason = new String(packetData, 1, packetData.length - 1, StandardCharsets.UTF_8);
            if (HANDSHAKE_MAC_FAILURE.equals(reason)) {
                listener.onParseError(CommunicationError.ENCRYPTION_KEY_INVALID);
            } else {
                logger.warn("[{}] Device rejected the handshake: {}", logPrefix,
                        StringUtils.abbreviate(reason.replaceAll("\\p{Cntrl}", "?"), 64));
                listener.onParseError(CommunicationError.HANDSHAKE_FAILED);
            }
            return false;
        }
        try {
            byte[] payload = new byte[64];
            client.readMessage(packetData, 1, packetData.length - 1, payload, 0);

            synchronized (sendLock) {
                cipherStatePair = client.split();
                state = NoiseProtocolState.READY;
            }

            scheduler.execute(new KeyRunnable<>(connectionId, () -> {
                try {
                    listener.onConnect();
                } catch (Exception e) {
                    logger.debug("[{}] Error in onConnect", logPrefix, e);
                    listener.onParseError(CommunicationError.PACKET_ERROR);
                }
            }));
            return true;
        } catch (AEADBadTagException e) {
            // The device's handshake response failed authentication, which means the PSK does not match
            listener.onParseError(CommunicationError.ENCRYPTION_KEY_INVALID);
            return false;
        } catch (BadPaddingException e) {
            // Any other rejection of the response (e.g. a null ephemeral key) is malformed, not a key mismatch
            logger.warn("[{}] Invalid handshake response: {}", logPrefix, e.getMessage());
            listener.onParseError(CommunicationError.HANDSHAKE_FAILED);
            return false;
        } catch (ShortBufferException e) {
            throw new ProtocolAPIError(e.getMessage(), e);
        }
    }

    private void handleReady(final byte[] packetData) {
        // Decrypt on the packet processor; KeySequentialExecutor keeps frames in order per connection, which the
        // Noise nonce sequence requires
        scheduler.execute(new KeyRunnable<>(connectionId, () -> {
            try {
                byte[] decrypted = decryptPacket(packetData);
                if (decrypted.length < MESSAGE_HEADER_SIZE) {
                    logger.warn("[{}] Decrypted message too short: {} bytes", logPrefix, decrypted.length);
                    listener.onParseError(CommunicationError.PACKET_ERROR);
                    return;
                }
                int messageType = (Byte.toUnsignedInt(decrypted[0]) << 8) | Byte.toUnsignedInt(decrypted[1]);
                // The length field in bytes 2-3 is redundant; the payload is the rest of the decrypted frame
                byte[] messageData = Arrays.copyOfRange(decrypted, MESSAGE_HEADER_SIZE, decrypted.length);
                decodeProtoMessage(messageType, messageData);
            } catch (Exception e) {
                logger.debug("[{}] Error decrypting frame", logPrefix, e);
                listener.onParseError(CommunicationError.PACKET_ERROR);
            }
        }));
    }

    public ByteBuffer encodeFrame(GeneratedMessage message) throws ProtocolAPIError {
        synchronized (sendLock) {
            CipherStatePair cipherStates = cipherStatePair;
            if (state != NoiseProtocolState.READY || cipherStates == null) {
                throw new ProtocolAPIError("Transport encryption is not ready (state=" + state + ")");
            }
            byte[] protoBytes = message.toByteArray();
            int frameLength = MESSAGE_HEADER_SIZE + protoBytes.length + MAC_LENGTH;
            // Check before encrypting, as encrypting consumes a nonce the device would then expect
            if (frameLength > MAX_OUTGOING_FRAME_SIZE) {
                throw new ProtocolAPIError(String.format("Message %s is too large: %d bytes exceeds max frame size %d",
                        message.getClass().getSimpleName(), frameLength, MAX_OUTGOING_FRAME_SIZE));
            }
            try {
                int type = message.getDescriptorForType().getOptions().getExtension(ApiOptions.id);
                byte[] frameUnencrypted = ByteBuffer.allocate(MESSAGE_HEADER_SIZE + protoBytes.length)
                        .putShort((short) type).putShort((short) protoBytes.length).put(protoBytes).array();
                byte[] frameEncrypted = encryptPacket(cipherStates, frameUnencrypted);

                return createFrame(frameEncrypted);

            } catch (Exception e) {
                throw new ProtocolAPIError(e.getMessage(), e);
            }
        }
    }

    private static byte[] encryptPacket(CipherStatePair cipherStates, byte[] msg) throws Exception {
        byte[] encrypted = new byte[msg.length + MAC_LENGTH];
        final int cipherTextLength = cipherStates.getSender().encryptWithAd(null, msg, 0, encrypted, 0, msg.length);
        return cipherTextLength == encrypted.length ? encrypted : Arrays.copyOf(encrypted, cipherTextLength);
    }

    private byte[] decryptPacket(byte[] msg) throws Exception {
        CipherStatePair cipherStates = cipherStatePair;
        if (cipherStates == null) {
            throw new ProtocolAPIError("Transport encryption is not ready");
        }
        byte[] decrypted = new byte[msg.length];
        final int plainTextLength = cipherStates.getReceiver().decryptWithAd(null, msg, 0, decrypted, 0, msg.length);
        return Arrays.copyOf(decrypted, plainTextLength);
    }

    public void setPacketListener(CommunicationListener listener) {
        this.listener = listener;
    }

    public void close() {
        // Not guarded by sendLock: closing the channel must be able to abort a sender stuck on a full socket
        connection.close();
    }

    protected void decodeProtoMessage(int messageType, byte[] bytes) {
        logger.trace("[{}] Received packet of type {} with data {}", logPrefix, messageType, bytes);

        try {
            Method parseMethod = messageTypeToClassConverter.getMethod(messageType);
            if (parseMethod != null) {
                GeneratedMessage invoke = (GeneratedMessage) parseMethod.invoke(null, bytes);
                if (invoke != null) {
                    listener.onPacket(invoke);
                } else {
                    logger.warn("[{}] Received null packet of type {}", logPrefix, parseMethod);
                }
            } else {
                logger.trace("[{}] Ignoring unknown message type {}", logPrefix, messageType);
            }
        } catch (Exception e) {
            logger.warn("[{}] Error parsing packet", logPrefix, e);
            listener.onParseError(CommunicationError.PACKET_ERROR);
        }
    }

    public void endOfStream(String message) {
        listener.onEndOfStream(message);
    }

    public void onParseError(CommunicationError error) {
        listener.onParseError(error);
    }

    public void send(GeneratedMessage message) throws ProtocolAPIError {
        if (logger.isDebugEnabled()) {
            // ToString method costs a bit
            logger.debug("[{}] Sending message type {} with content '{}'", logPrefix,
                    message.getClass().getSimpleName(), message instanceof NoiseEncryptionSetKeyRequest ? "[redacted]"
                            : StringUtils.trimToEmpty(message.toString()));
        }
        synchronized (sendLock) {
            // Encrypt and write under the same lock so frames hit the wire in nonce order
            ByteBuffer frame = encodeFrame(message);
            try {
                connection.send(frame);
            } catch (ProtocolAPIError e) {
                // The frame used a nonce and may be partly written, so the device can no longer decode the stream
                connection.close();
                String reason = String.valueOf(e.getMessage());
                scheduler.execute(new KeyRunnable<>(connectionId, () -> listener.onEndOfStream(reason)));
                throw e;
            }
        }
    }

    private enum NoiseProtocolState {
        HELLO,
        HANDSHAKE,
        READY
    }
}
