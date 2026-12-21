package no.seime.openhab.binding.esphome.internal.comm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;

import com.google.protobuf.ByteString;
import com.google.protobuf.GeneratedMessage;
import com.jano7.executor.KeySequentialExecutor;
import com.southernstorm.noise.protocol.CipherState;
import com.southernstorm.noise.protocol.CipherStatePair;
import com.southernstorm.noise.protocol.Noise;

import io.esphome.api.PingRequest;
import io.esphome.api.PingResponse;
import io.esphome.api.SerialProxyDataReceived;
import io.esphome.api.SerialProxyGetModemPinsResponse;
import io.esphome.api.SerialProxyRequestResponse;
import io.esphome.api.SerialProxyRequestType;
import io.esphome.api.SerialProxyWriteRequest;
import no.seime.openhab.binding.esphome.internal.CommunicationListener;

class EncryptedFrameHelperTest {

    private CommunicationListener listener;
    private EncryptedFrameHelper helper;
    /** Plays the device: encrypts frames sent to the helper */
    private CipherState deviceSender;
    /** Plays the device: decrypts frames sent by the helper */
    private CipherState deviceReceiver;

    @BeforeEach
    void setUp() throws Exception {
        listener = mock(CommunicationListener.class);
        helper = new EncryptedFrameHelper(mock(ConnectionSelector.class), listener, "", null, "test",
                new KeySequentialExecutor(Runnable::run));
        deviceSender = Noise.createCipher("ChaChaPoly");
        deviceReceiver = Noise.createCipher("ChaChaPoly");
        CipherState helperSender = Noise.createCipher("ChaChaPoly");
        CipherState helperReceiver = Noise.createCipher("ChaChaPoly");
        byte[] key = new byte[32];
        deviceSender.initializeKey(key, 0);
        helperReceiver.initializeKey(key, 0);
        byte[] otherKey = new byte[32];
        Arrays.fill(otherKey, (byte) 1);
        helperSender.initializeKey(otherKey, 0);
        deviceReceiver.initializeKey(otherKey, 0);
        // Start after the handshake so this tests the production encrypted receive path.
        setState("READY");
        setField(helper, "cipherStatePair", new CipherStatePair(helperSender, helperReceiver));
    }

    @AfterEach
    void tearDown() {
        deviceSender.destroy();
        deviceReceiver.destroy();
    }

    static Stream<Arguments> incomingMessages() {
        return Stream.of(Arguments.of(8, PingResponse.getDefaultInstance()),
                Arguments.of(139,
                        SerialProxyDataReceived.newBuilder().setInstance(1).setData(ByteString.copyFromUtf8("crazy"))
                                .build()),
                Arguments.of(143, SerialProxyGetModemPinsResponse.newBuilder().setLineStates(3).build()),
                Arguments.of(147, SerialProxyRequestResponse.newBuilder()
                        .setType(SerialProxyRequestType.SERIAL_PROXY_REQUEST_TYPE_FLUSH).build()));
    }

    @ParameterizedTest
    @MethodSource("incomingMessages")
    void dispatchesIncomingEncryptedMessages(int messageType, GeneratedMessage expected) throws Exception {
        helper.processReceivedData(writeMode(deviceFrame(messageType, expected)));

        verify(listener).onPacket(expected);
        verifyNoMoreInteractions(listener);
    }

    @Test
    void reassemblesFramesSplitAtEveryOffset() throws Exception {
        GeneratedMessage first = dataReceived("first");
        GeneratedMessage second = dataReceived("second");
        int streamLength = deviceFrame(139, first).length + deviceFrame(139, second).length;

        for (int split = 1; split < streamLength; split++) {
            setUp();
            byte[] stream = concat(deviceFrame(139, first), deviceFrame(139, second));

            helper.processReceivedData(writeMode(Arrays.copyOfRange(stream, 0, split)));
            helper.processReceivedData(writeMode(Arrays.copyOfRange(stream, split, stream.length)));

            InOrder order = inOrder(listener);
            order.verify(listener).onPacket(first);
            order.verify(listener).onPacket(second);
            verifyNoMoreInteractions(listener);
        }
    }

    @Test
    void handlesByteByByteDelivery() throws Exception {
        GeneratedMessage message = dataReceived("trickle");
        for (byte b : concat(deviceFrame(139, message), deviceFrame(139, message))) {
            helper.processReceivedData(writeMode(new byte[] { b }));
        }

        verify(listener, times(2)).onPacket(message);
        verifyNoMoreInteractions(listener);
    }

    @Test
    void processesLargeBatchOfFramesWithoutRecursion() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        int count = 5000;
        for (int i = 0; i < count; i++) {
            stream.write(deviceFrame(8, PingResponse.getDefaultInstance()));
        }
        byte[] data = stream.toByteArray();
        for (int offset = 0; offset < data.length; offset += ConnectionSelector.READ_BUFFER_SIZE) {
            helper.processReceivedData(writeMode(Arrays.copyOfRange(data, offset,
                    Math.min(data.length, offset + ConnectionSelector.READ_BUFFER_SIZE))));
        }

        verify(listener, times(count)).onPacket(PingResponse.getDefaultInstance());
        verifyNoMoreInteractions(listener);
    }

    @ParameterizedTest
    @ValueSource(ints = { 32700, 45000, EncryptedFrameHelper.MAX_FRAME_SIZE - 16 - 4 - 10 })
    void receivesFramesLargerThanInitialBufferAndSignedShortRange(int size) throws Exception {
        // Payload sized so the encrypted frame approaches the given size; data field overhead is a few bytes
        GeneratedMessage message = SerialProxyDataReceived.newBuilder().setInstance(1)
                .setData(ByteString.copyFrom(new byte[size])).build();
        byte[] frame = deviceFrame(139, message);
        for (int offset = 0; offset < frame.length; offset += ConnectionSelector.READ_BUFFER_SIZE) {
            helper.processReceivedData(writeMode(Arrays.copyOfRange(frame, offset,
                    Math.min(frame.length, offset + ConnectionSelector.READ_BUFFER_SIZE))));
        }

        verify(listener).onPacket(message);
        verifyNoMoreInteractions(listener);
    }

    @Test
    void reportsPlaintextDevice() throws Exception {
        helper.processReceivedData(writeMode(new byte[] { 0x00, 0x00, 0x00 }));

        verify(listener).onParseError(CommunicationError.DEVICE_REQUIRES_PLAINTEXT);
        verifyNoMoreInteractions(listener);
    }

    @Test
    void handshakeMacFailureMeansInvalidKey() throws Exception {
        setState("HANDSHAKE");
        helper.processReceivedData(writeMode(rawFrame(reject("Handshake MAC failure"))));

        verify(listener).onParseError(CommunicationError.ENCRYPTION_KEY_INVALID);
        verifyNoMoreInteractions(listener);
    }

    @Test
    void otherHandshakeRejectIsNotReportedAsInvalidKey() throws Exception {
        setState("HANDSHAKE");
        helper.processReceivedData(writeMode(rawFrame(reject("Bad handshake packet len"))));

        verify(listener).onParseError(CommunicationError.HANDSHAKE_FAILED);
        verifyNoMoreInteractions(listener);
    }

    @Test
    void emptyServerHelloFailsHandshake() throws Exception {
        setState("HELLO");
        helper.processReceivedData(writeMode(rawFrame(new byte[0])));

        verify(listener).onParseError(CommunicationError.HANDSHAKE_FAILED);
        verifyNoMoreInteractions(listener);
    }

    @Test
    void unknownProtocolInServerHelloFailsHandshake() throws Exception {
        setState("HELLO");
        helper.processReceivedData(writeMode(rawFrame(new byte[] { 0x02, 'd', 0 })));

        verify(listener).onParseError(CommunicationError.HANDSHAKE_FAILED);
        verifyNoMoreInteractions(listener);
    }

    @Test
    void rejectsOversizedOutgoingMessageWithoutConsumingNonce() throws Exception {
        GeneratedMessage tooLarge = SerialProxyWriteRequest.newBuilder()
                .setData(ByteString.copyFrom(new byte[EncryptedFrameHelper.MAX_OUTGOING_FRAME_SIZE])).build();
        assertThrows(ProtocolAPIError.class, () -> helper.encodeFrame(tooLarge));

        // The next frame must still decrypt with the device's first nonce
        ByteBuffer frame = helper.encodeFrame(PingRequest.getDefaultInstance());
        assertEquals(EncryptedFrameHelper.PROTOCOL_ENCRYPTED, frame.get());
        int length = Short.toUnsignedInt(frame.getShort());
        byte[] ciphertext = new byte[length];
        frame.get(ciphertext);
        byte[] plaintext = new byte[length];
        int plainLength = deviceReceiver.decryptWithAd(null, ciphertext, 0, plaintext, 0, length);
        assertArrayEquals(new byte[] { 0, 7, 0, 0 }, Arrays.copyOf(plaintext, plainLength));
    }

    @Test
    void handshakeResponseFailingAuthenticationMeansInvalidKey() throws Exception {
        EncryptedFrameHelper handshaking = startHandshake();
        byte[] ephemeral = new byte[32];
        Arrays.fill(ephemeral, (byte) 9);
        handshaking.processReceivedData(writeMode(rawFrame(handshakeResponse(ephemeral))));

        verify(listener).onParseError(CommunicationError.ENCRYPTION_KEY_INVALID);
        verifyNoMoreInteractions(listener);
    }

    @Test
    void malformedHandshakeResponseIsNotReportedAsInvalidKey() throws Exception {
        EncryptedFrameHelper handshaking = startHandshake();
        // An all-zero ephemeral key is rejected by the Noise library before any authentication
        handshaking.processReceivedData(writeMode(rawFrame(handshakeResponse(new byte[32]))));

        verify(listener).onParseError(CommunicationError.HANDSHAKE_FAILED);
        verifyNoMoreInteractions(listener);
    }

    @Test
    void failedWriteClosesConnectionAndReportsDisconnect() throws Exception {
        ESPHomeConnection connection = mock(ESPHomeConnection.class);
        doThrow(new ProtocolAPIError("Timed out")).when(connection).send(any(ByteBuffer.class));
        setField(helper, "connection", connection);

        assertThrows(ProtocolAPIError.class, () -> helper.send(PingRequest.getDefaultInstance()));

        verify(connection).close();
        verify(listener).onEndOfStream(anyString());
        verifyNoMoreInteractions(listener);
    }

    @Test
    void sendOnClosedConnectionFailsWithoutReportingDisconnect() {
        assertThrows(ConnectionClosedError.class, () -> helper.send(PingRequest.getDefaultInstance()));
        // Whoever closed the connection reports the disconnect
        verify(listener, never()).onEndOfStream(anyString());
    }

    @Test
    void validatesEncryptionKey() {
        assertTrue(EncryptedFrameHelper.isValidEncryptionKey(Base64.getEncoder().encodeToString(new byte[32])));
        assertFalse(EncryptedFrameHelper.isValidEncryptionKey(Base64.getEncoder().encodeToString(new byte[16])));
        assertFalse(EncryptedFrameHelper.isValidEncryptionKey("not base64!"));
        assertFalse(EncryptedFrameHelper.isValidEncryptionKey(null));
    }

    /** A helper with a valid key that has answered the server hello and waits for the handshake response */
    private EncryptedFrameHelper startHandshake() throws Exception {
        EncryptedFrameHelper handshaking = new EncryptedFrameHelper(mock(ConnectionSelector.class), listener,
                Base64.getEncoder().encodeToString(new byte[32]), null, "test",
                new KeySequentialExecutor(Runnable::run));
        setField(handshaking, "connection", mock(ESPHomeConnection.class));
        handshaking.onConnected();
        handshaking.processReceivedData(
                writeMode(rawFrame(new byte[] { EncryptedFrameHelper.PROTOCOL_ENCRYPTED, 'd', 0 })));
        return handshaking;
    }

    /** [0x00 OK][device ephemeral key][encrypted empty payload, i.e. only the MAC] */
    private static byte[] handshakeResponse(byte[] ephemeral) {
        return concat(concat(new byte[] { 0 }, ephemeral), new byte[16]);
    }

    private static SerialProxyDataReceived dataReceived(String data) {
        return SerialProxyDataReceived.newBuilder().setInstance(1).setData(ByteString.copyFromUtf8(data)).build();
    }

    private byte[] deviceFrame(int messageType, GeneratedMessage message) throws Exception {
        byte[] payload = message.toByteArray();
        byte[] plaintext = ByteBuffer.allocate(4 + payload.length).putShort((short) messageType)
                .putShort((short) payload.length).put(payload).array();
        byte[] ciphertext = new byte[plaintext.length + deviceSender.getMACLength()];
        int length = deviceSender.encryptWithAd(null, plaintext, 0, ciphertext, 0, plaintext.length);
        return rawFrame(Arrays.copyOf(ciphertext, length));
    }

    private static byte[] rawFrame(byte[] payload) {
        return ByteBuffer.allocate(3 + payload.length).put((byte) EncryptedFrameHelper.PROTOCOL_ENCRYPTED)
                .putShort((short) payload.length).put(payload).array();
    }

    private static byte[] reject(String reason) {
        return concat(new byte[] { 1 }, reason.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] result = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, result, a.length, b.length);
        return result;
    }

    /** A buffer as a channel read leaves it: in write mode, position at the end of the data */
    private static ByteBuffer writeMode(byte[] data) {
        return ByteBuffer.allocate(data.length).put(data);
    }

    private void setState(String name) throws Exception {
        Field stateField = EncryptedFrameHelper.class.getDeclaredField("state");
        Object value = Arrays.stream(stateField.getType().getEnumConstants())
                .filter(constant -> constant.toString().equals(name)).findFirst().orElseThrow();
        setField(helper, "state", value);
    }

    private static void setField(EncryptedFrameHelper helper, String name, Object value) throws Exception {
        Field field = EncryptedFrameHelper.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(helper, value);
    }
}
