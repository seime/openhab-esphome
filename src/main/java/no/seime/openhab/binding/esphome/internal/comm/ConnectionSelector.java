package no.seime.openhab.binding.esphome.internal.comm;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.util.Iterator;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ConnectionSelector {

    public static final int READ_BUFFER_SIZE = 10 * 2048;
    private final Logger logger = LoggerFactory.getLogger(ConnectionSelector.class);

    private final Selector selector;
    private volatile boolean keepRunning = true;
    private boolean selectorOpen;

    public ConnectionSelector() throws IOException {
        selector = Selector.open();
        selectorOpen = true;
    }

    public void start() {

        Thread selectorThread = new Thread(() -> {
            logger.debug("Starting selector thread");
            while (keepRunning) {
                try {
                    selector.select(1000);
                    // token representing the registration of a SelectableChannel with a Selector
                    Set<SelectionKey> keys = selector.selectedKeys();
                    logger.trace("Num selected keys: {}", keys.size());
                    Iterator<SelectionKey> keyIterator = keys.iterator();
                    while (keyIterator.hasNext()) {
                        SelectionKey key = keyIterator.next();
                        processKey(key);
                    }
                    keys.clear();
                } catch (ClosedSelectorException e) {
                    logger.debug("Selector closed, stopping thread");
                    keepRunning = false;
                } catch (Exception e) {
                    // This thread serves every device; keep it alive
                    logger.error("Error while selecting", e);
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        keepRunning = false;
                    }
                }
            }
            logger.debug(
                    "Selector thread stopped. This should only happen on bundle stop, not during regular operation. See previous log statements for more information.");
        });
        selectorThread.setName("ESPHome Socket Reader");
        selectorThread.start();
    }

    private void processKey(SelectionKey key) {
        EncryptedFrameHelper frameHelper = (EncryptedFrameHelper) key.attachment();
        try {
            logger.trace("Processing key readable={}, connectable={}", key.isReadable(), key.isConnectable());
            SocketChannel channel = (SocketChannel) key.channel();
            if (!key.isValid()) {
                return;
            }
            if (key.isConnectable()) {
                if (channel.finishConnect()) {
                    key.interestOps(SelectionKey.OP_READ);
                    frameHelper.onConnected();
                }
            } else if (key.isReadable()) {
                ByteBuffer buffer = ByteBuffer.allocate(READ_BUFFER_SIZE);
                int read = channel.read(buffer);
                if (read == -1) {
                    logger.debug("End of stream, closing");
                    channel.keyFor(selector).cancel();
                    frameHelper.endOfStream("No more bytes available in connection stream");
                } else {
                    if (read == READ_BUFFER_SIZE) {
                        logger.trace("Socket read filled the read buffer of {} bytes, more data pending",
                                READ_BUFFER_SIZE);
                    }

                    processReceivedData(frameHelper, buffer, channel);
                }
            }
        } catch (IOException | CancelledKeyException e) {
            logger.debug("Socket exception", e);
            frameHelper.endOfStream(e.getMessage());
        } catch (Exception e) {
            logger.warn("Error processing key", e);
        }
    }

    private void processReceivedData(EncryptedFrameHelper frameHelper, ByteBuffer buffer, SocketChannel channel)
            throws IOException {
        try {
            logger.trace("Received data");
            frameHelper.processReceivedData(buffer);
        } catch (Exception e) {
            logger.warn("Error processing received data, closing connection: {}", e.toString());
            logger.debug("Error processing received data", e);
            channel.close();
            frameHelper.onParseError(CommunicationError.PACKET_ERROR);
        }
    }

    public void stop() {
        if (selectorOpen) {
            keepRunning = false;
            selector.wakeup();
            try {
                selector.close();
            } catch (IOException e) {
                logger.debug("Error closing selector", e);
            }
            selectorOpen = false;
        }
    }

    /**
     * @param connected true if the non-blocking connect already completed, so only reads are of interest
     */
    public void register(SocketChannel socketChannel, EncryptedFrameHelper frameHelper, boolean connected)
            throws IOException {
        // Attach in register() so the selector never sees the key without its frame helper
        socketChannel.register(selector, connected ? SelectionKey.OP_READ : SelectionKey.OP_CONNECT, frameHelper);
        selector.wakeup();
    }

    public void unregister(SocketChannel socketChannel) {
        try {
            socketChannel.close();
        } catch (IOException e) {
            logger.warn("Error while closing channel", e);
        }
    }
}
