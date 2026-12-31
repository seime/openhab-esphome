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

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.audio.AudioException;
import org.openhab.core.audio.AudioFormat;
import org.openhab.core.audio.AudioSource;
import org.openhab.core.audio.AudioStream;
import org.openhab.core.audio.PipedAudioStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.esphome.api.SubscribeVoiceAssistantRequest;
import io.esphome.api.VoiceAssistantAudio;
import io.esphome.api.VoiceAssistantEvent;
import io.esphome.api.VoiceAssistantEventData;
import io.esphome.api.VoiceAssistantEventResponse;
import io.esphome.api.VoiceAssistantRequest;
import io.esphome.api.VoiceAssistantRequestFlag;
import io.esphome.api.VoiceAssistantResponse;
import io.esphome.api.VoiceAssistantSubscribeFlag;
import no.seime.openhab.binding.esphome.internal.comm.ProtocolAPIError;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

/**
 * An EPSHome {@link AudioSource} implementation receiving audio from an ESPHome voice assistant over the native API.
 *
 * @author Cody Cutrer - Initial contribution
 */
@NonNullByDefault
public class ESPHomeVoiceAssistantAudioSource implements AudioSource {

    private static final AudioFormat AUDIO_FORMAT = new AudioFormat(AudioFormat.CONTAINER_NONE,
            AudioFormat.CODEC_PCM_SIGNED, false, 16, null, 16000L, 1);
    private static final byte[] END_OF_STREAM_MARKER = new byte[0];
    private static final int AUDIO_QUEUE_CAPACITY = 128;
    // must hold more audio than the stall timeout
    private static final int PIPE_SIZE = 128 * 1024;
    private static final long DEFAULT_READER_STALL_MS = 2000;
    // Home Assistant sends API audio as 1 << 2, and LibreEcho closes the connection without it, so send both
    private static final int SUBSCRIBE_API_AUDIO = VoiceAssistantSubscribeFlag.VOICE_ASSISTANT_SUBSCRIBE_API_AUDIO_VALUE
            | 1 << 2;
    static final long REPLY_TIMEOUT_SECONDS = 60;
    // while its microphone stops after STT_VAD_END, the device ignores RUN_END and may leave the microphone on
    static final long MICROPHONE_STOP_MS = 1000;
    // openHAB may start the follow-up just after the reply has played
    private static final long FOLLOW_UP_WINDOW_MS = 2000;
    // how long the device has to start listening for the follow-up after the reply
    static final long FOLLOW_UP_START_MS = 3000;
    // the device ignores TTS_START without text, and openHAB doesn't share the reply
    private static final String REPLY_TEXT = "...";

    /**
     * Who plays the audio a sink was given.
     */
    public enum ReplyPlayback {
        /** The audio isn't the dialog's reply. */
        NONE,
        /** The sink plays the reply. */
        SINK,
        /** The device plays the reply, so the sink must not. */
        DEVICE
    }

    /**
     * What the voice assistant is doing, shown on the voice assistant channel.
     */
    private enum AssistantState {
        IDLE,
        LISTENING,
        PROCESSING,
        RESPONDING
    }

    private enum ReplyState {
        NONE,
        WAITING,
        // the sink plays the reply, and the run ends when it has played
        PLAYING,
        // the device plays the reply and ends the run itself
        DEVICE_PLAYING
    }

    private final Logger logger = LoggerFactory.getLogger(ESPHomeVoiceAssistantAudioSource.class);

    private final ESPHomeHandler handler;
    private final Runnable onIdle;
    private final String id;
    private final String label;
    private final long readerStallNanos;

    // the handler's connection lock: messages are sent under it, and packets arrive under it
    private final Object lock;
    /**
     * Audio of the current session. Each session gets its own queue, so a worker of an earlier session that is still
     * running cannot take audio meant for the current one.
     */
    private volatile BlockingQueue<byte[]> audioQueue = new ArrayBlockingQueue<>(AUDIO_QUEUE_CAPACITY);
    private final ExecutorService audioStreamExecutor;
    private final ExecutorService dialogExecutor;
    private final Set<ReadTrackingStream> openStreams = ConcurrentHashMap.newKeySet();
    private @Nullable Future<?> workerFuture;

    private volatile PipedAudioStream.Group streamGroup = PipedAudioStream.newGroup(AUDIO_FORMAT, PIPE_SIZE);
    private boolean subscribed;
    private boolean closed;
    private volatile boolean streaming;
    private int pendingDialogRequests;
    private boolean serverWakeWordWarned;
    private volatile @Nullable Runnable dialogTrigger;
    private boolean closedBeforeReply;
    private ReplyState replyState = ReplyState.NONE;
    private @Nullable Runnable replyStopper;
    private @Nullable ScheduledFuture<?> replyTimeout;
    // a reply the device gets once its microphone has stopped
    private @Nullable String pendingReplyUrl;
    private @Nullable ScheduledFuture<?> pendingReplyStart;
    private long listeningEndNanos;
    private boolean replyEnded;
    private long replyEndNanos;
    private boolean followUpWaiting;
    private @Nullable ScheduledFuture<?> followUpTimeout;
    private final Object stateLock = new Object();
    private AssistantState assistantState = AssistantState.IDLE;

    /**
     * @param onIdle runs when a conversation has ended
     */
    public ESPHomeVoiceAssistantAudioSource(ESPHomeHandler handler, Runnable onIdle) {
        this(handler, onIdle, DEFAULT_READER_STALL_MS);
    }

    ESPHomeVoiceAssistantAudioSource(ESPHomeHandler handler, Runnable onIdle, long readerStallMs) {
        this.handler = handler;
        this.lock = handler.getAudioLock();
        this.onIdle = onIdle;
        this.readerStallNanos = TimeUnit.MILLISECONDS.toNanos(readerStallMs);
        this.id = handler.getThing().getUID() + ":source:voice_assistant";
        String thingLabel = handler.getThing().getLabel() != null ? handler.getThing().getLabel()
                : handler.getThing().getUID().getId();
        this.label = "ESPHome " + thingLabel + " microphone";
        this.audioStreamExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "ESPHome-VA-AudioSource-" + id);
            thread.setDaemon(true);
            return thread;
        });
        this.dialogExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "ESPHome-VA-Dialog-" + id);
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public String getLabel(@Nullable Locale locale) {
        return label;
    }

    @Override
    public Set<AudioFormat> getSupportedFormats() {
        return Set.of(AUDIO_FORMAT);
    }

    @Override
    public AudioStream getInputStream(AudioFormat format) throws AudioException {
        if (!(AUDIO_FORMAT.isCompatible(format) || format.isCompatible(AUDIO_FORMAT))) {
            throw new AudioException("Unsupported ESPHome voice assistant input format requested");
        }

        try {
            synchronized (lock) {
                if (closed) {
                    throw new AudioException("Device disconnected");
                }
                PipedAudioStream stream = streamGroup.getAudioStreamInGroup();
                ReadTrackingStream trackedStream = new ReadTrackingStream(stream);
                openStreams.add(trackedStream);
                stream.onClose(() -> openStreams.remove(trackedStream));
                stream.onClose(this::onStreamClosed);
                ensureSubscribed();
                if (isFollowUp()) {
                    startFollowUp();
                }
                return trackedStream;
            }
        } catch (IOException | ProtocolAPIError e) {
            throw new AudioException("Failed to open ESPHome voice assistant audio stream", e);
        }
    }

    /**
     * Sets what runs when the device hears its wake word.
     */
    public void setDialogTrigger(@Nullable Runnable dialogTrigger) {
        synchronized (lock) {
            this.dialogTrigger = dialogTrigger;
            if (dialogTrigger == null && streamGroup.isEmpty()) {
                unsubscribe();
            }
        }
    }

    /**
     * Sets whether openHAB always closes its stream before it plays the reply. Audio played while the device listens is
     * then something else, such as openHAB's listening melody.
     */
    void setClosedBeforeReply(boolean closedBeforeReply) {
        synchronized (lock) {
            this.closedBeforeReply = closedBeforeReply;
        }
    }

    public boolean hasDialogTrigger() {
        return dialogTrigger != null;
    }

    /**
     * Shows the current state on the voice assistant channel.
     */
    void reportState() {
        synchronized (stateLock) {
            handler.updateVoiceAssistantState(assistantState.name());
        }
    }

    /**
     * @return true if no conversation is running, starting or may continue with a follow-up
     */
    boolean isIdle() {
        synchronized (lock) {
            return assistantState == AssistantState.IDLE && streamGroup.isEmpty() && pendingDialogRequests == 0
                    && !followUpWaiting && !inFollowUpWindow();
        }
    }

    private boolean inFollowUpWindow() {
        return replyEnded && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - replyEndNanos) < FOLLOW_UP_WINDOW_MS;
    }

    private void setAssistantState(AssistantState state) {
        synchronized (stateLock) {
            if (assistantState == state) {
                return;
            }
            assistantState = state;
            handler.updateVoiceAssistantState(state.name());
        }
        if (state == AssistantState.IDLE) {
            onIdle.run();
        }
    }

    /**
     * The device only reports wake words while subscribed.
     *
     * @return false if subscribing failed
     */
    public boolean subscribeForDialogTrigger() {
        synchronized (lock) {
            try {
                ensureSubscribed();
                return true;
            } catch (ProtocolAPIError e) {
                logger.debug("[{}] Failed to subscribe to voice assistant", handler.getLogPrefix(), e);
                return false;
            }
        }
    }

    public void handleVoiceAssistantRequest(VoiceAssistantRequest request) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (request.getStart() && dialogTrigger != null && streamGroup.isEmpty()) {
                if (usesServerWakeWord(request)) {
                    warnServerWakeWord();
                } else {
                    logger.debug("[{}] Heard wake word '{}', starting dialog", handler.getLogPrefix(),
                            request.getWakeWordPhrase());
                    handleOnDialogExecutor(request);
                    return;
                }
            }
            if (pendingDialogRequests > 0) {
                // wait for the dialog to start
                handleOnDialogExecutor(request);
                return;
            }
            handleRequest(request);
        }
    }

    private void warnServerWakeWord() {
        if (!serverWakeWordWarned) {
            serverWakeWordWarned = true;
            logger.warn(
                    "[{}] Device expects openHAB to detect its wake word. Turn off 'Voice dialog' on the thing to use your own dialog.",
                    handler.getLogPrefix());
        } else {
            logger.debug("[{}] Device isn't detecting the wake word itself, not starting dialog",
                    handler.getLogPrefix());
        }
    }

    /**
     * Runs on the dialog thread. Starting a dialog can be slow.
     */
    private void handleOnDialogExecutor(VoiceAssistantRequest request) {
        pendingDialogRequests++;
        dialogExecutor.execute(() -> {
            @Nullable
            Runnable trigger;
            synchronized (lock) {
                // a stop, or openHAB stopping the dialog, may have run since the request arrived
                trigger = closed ? null : dialogStartTrigger(request);
            }
            try {
                if (trigger != null) {
                    // opens a stream on this source
                    trigger.run();
                }
            } catch (RuntimeException e) {
                logger.warn("[{}] Failed to start dialog", handler.getLogPrefix(), e);
            } finally {
                synchronized (lock) {
                    pendingDialogRequests--;
                    if (!closed) {
                        handleRequest(request);
                    }
                }
            }
        });
    }

    private @Nullable Runnable dialogStartTrigger(VoiceAssistantRequest request) {
        Runnable trigger = dialogTrigger;
        return request.getStart() && trigger != null && streamGroup.isEmpty() && !usesServerWakeWord(request) ? trigger
                : null;
    }

    private static boolean usesServerWakeWord(VoiceAssistantRequest request) {
        return (request.getFlags() & VoiceAssistantRequestFlag.VOICE_ASSISTANT_REQUEST_USE_WAKE_WORD_VALUE) != 0;
    }

    private void handleRequest(VoiceAssistantRequest request) {
        if (!request.getStart()) {
            boolean wasStreaming = streaming;
            endSession();
            // the device only runs its end-of-run actions on RUN_END
            if (wasStreaming) {
                sendEvent(VoiceAssistantEvent.VOICE_ASSISTANT_RUN_END);
            }
            // the device stops a reply it plays itself, a stop command would only end other playback like music
            endReply(!isReplySentToDevice());
            setAssistantState(AssistantState.IDLE);
            return;
        }
        clearReply();
        cancelFollowUp();

        if (streamGroup.isEmpty()) {
            try {
                handler.sendMessage(VoiceAssistantResponse.newBuilder().setError(true).build());
            } catch (ProtocolAPIError e) {
                logger.debug("[{}] Failed to reject unsolicited voice assistant request", handler.getLogPrefix(), e);
            }
            return;
        }

        try {
            BlockingQueue<byte[]> sessionQueue = new ArrayBlockingQueue<>(AUDIO_QUEUE_CAPACITY);
            audioQueue = sessionQueue;
            openStreams.forEach(ReadTrackingStream::restartStallTimer);
            // the device can send audio as soon as it gets the response
            streaming = true;
            handler.sendMessage(VoiceAssistantResponse.newBuilder().setPort(0).setError(false).build());
            sendEvent(VoiceAssistantEvent.VOICE_ASSISTANT_RUN_START);
            if (usesServerWakeWord(request)) {
                sendEvent(VoiceAssistantEvent.VOICE_ASSISTANT_WAKE_WORD_START);
            } else {
                // STT_START shows the device listening for a command
                sendEvent(VoiceAssistantEvent.VOICE_ASSISTANT_STT_START);
                setAssistantState(AssistantState.LISTENING);
            }
            PipedAudioStream.Group activeGroup = streamGroup;
            workerFuture = audioStreamExecutor.submit(() -> processAudioQueue(sessionQueue, activeGroup));
        } catch (ProtocolAPIError e) {
            logger.debug("[{}] Failed to accept voice assistant request", handler.getLogPrefix(), e);
            endSession();
        }
    }

    public void handleVoiceAssistantAudio(VoiceAssistantAudio audio) {
        // Do NOT lock in "hot" ingestion path, instead rely on thread-safe visibility of volatile streaming flag

        if (!streaming) {
            return;
        }

        BlockingQueue<byte[]> queue = audioQueue;
        if (!audio.getData().isEmpty()) {
            byte[] data = audio.getData().toByteArray();
            while (!queue.offer(data)) {
                queue.poll(); // Evict oldest frame to prevent unbounded memory growth & keep latency low
            }
        }

        if (audio.getEnd()) {
            endQueue(queue);
        }
    }

    private static void endQueue(BlockingQueue<byte[]> queue) {
        while (!queue.offer(END_OF_STREAM_MARKER)) {
            queue.poll(); // Evict oldest frame to prevent END_OF_STREAM_MARKER being dropped silently
        }
    }

    private void processAudioQueue(BlockingQueue<byte[]> queue, PipedAudioStream.Group targetGroup) {
        try {
            while (streaming && !Thread.currentThread().isInterrupted()) {
                byte[] chunk = queue.take();
                if (chunk == END_OF_STREAM_MARKER || chunk.length == 0) {
                    break;
                }
                closeStalledReaders(chunk.length);
                try {
                    targetGroup.write(chunk);
                    targetGroup.flush();
                    openStreams.forEach(stream -> stream.wrote(chunk.length));
                } catch (RuntimeException e) {
                    logger.debug("[{}] Error forwarding ESPHome voice assistant audio", handler.getLogPrefix(), e);
                    break;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (lock) {
                if (this.streamGroup == targetGroup) {
                    endRun();
                    endSession();
                }
            }
        }
    }

    /**
     * Called before the dialog's sink plays audio.
     *
     * @param url the audio for the device to play in the run, or null if only the sink can play it
     * @param stopPlayback stops the audio if the device stops the run
     * @return who plays the audio
     */
    public ReplyPlayback startReply(@Nullable String url, Runnable stopPlayback) {
        synchronized (lock) {
            if (streaming && dialogTrigger != null) {
                if (closedBeforeReply) {
                    return ReplyPlayback.NONE;
                }
                // some speech-to-text services read until the reply plays
                endRun();
                endSession();
            }
            if (replyState != ReplyState.WAITING) {
                return ReplyPlayback.NONE;
            }
            replyStopper = stopPlayback;
            scheduleReplyTimeout();
            setAssistantState(AssistantState.RESPONDING);
            if (url == null) {
                replyState = ReplyState.PLAYING;
                sendTtsStart();
                return ReplyPlayback.SINK;
            }
            // like Home Assistant, so the device can listen again after the reply
            replyState = ReplyState.DEVICE_PLAYING;
            pendingReplyUrl = url;
            long waitMs = MICROPHONE_STOP_MS - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - listeningEndNanos);
            if (waitMs > 0) {
                pendingReplyStart = handler.schedule(() -> sendReplyToDevice(url), waitMs, TimeUnit.MILLISECONDS);
            } else {
                sendReplyToDevice(url);
            }
            return ReplyPlayback.DEVICE;
        }
    }

    private void sendReplyToDevice(String url) {
        synchronized (lock) {
            // the reply may have ended or been replaced while the microphone stopped
            if (!url.equals(pendingReplyUrl)) {
                return;
            }
            pendingReplyUrl = null;
            pendingReplyStart = null;
            sendContinueConversation(followUpWaiting);
            sendTtsStart();
            sendEvent(VoiceAssistantEventResponse.newBuilder().setEventType(VoiceAssistantEvent.VOICE_ASSISTANT_TTS_END)
                    .addData(VoiceAssistantEventData.newBuilder().setName("url").setValue(url)).build());
            sendEvent(VoiceAssistantEvent.VOICE_ASSISTANT_RUN_END);
        }
    }

    private void sendTtsStart() {
        sendEvent(VoiceAssistantEventResponse.newBuilder().setEventType(VoiceAssistantEvent.VOICE_ASSISTANT_TTS_START)
                .addData(VoiceAssistantEventData.newBuilder().setName("text").setValue(REPLY_TEXT)).build());
    }

    /**
     * Sets whether the device listens again once it has played the reply. The device reads it when the reply has
     * finished, so it can still change after RUN_END (checked against ESPHome 2026.7.3).
     */
    private void sendContinueConversation(boolean continueConversation) {
        sendEvent(VoiceAssistantEventResponse.newBuilder().setEventType(VoiceAssistantEvent.VOICE_ASSISTANT_INTENT_END)
                .addData(VoiceAssistantEventData.newBuilder().setName("continue_conversation")
                        .setValue(continueConversation ? "1" : "0"))
                .build());
    }

    /**
     * A stream opened outside a run, while or just after the reply plays, is openHAB listening for a follow-up.
     */
    private boolean isFollowUp() {
        if (dialogTrigger == null || streaming || pendingDialogRequests > 0) {
            return false;
        }
        return replyState == ReplyState.PLAYING || replyState == ReplyState.DEVICE_PLAYING || inFollowUpWindow();
    }

    private void startFollowUp() {
        followUpWaiting = true;
        if (replyState == ReplyState.DEVICE_PLAYING) {
            logger.debug("[{}] openHAB listens for a follow-up, asking the device to listen after the reply",
                    handler.getLogPrefix());
            // otherwise it goes along with the reply
            if (isReplySentToDevice()) {
                sendContinueConversation(true);
            }
        } else if (replyState != ReplyState.PLAYING) {
            scheduleFollowUpTimeout();
        }
    }

    private boolean isReplySentToDevice() {
        return replyState == ReplyState.DEVICE_PLAYING && pendingReplyUrl == null;
    }

    private void scheduleFollowUpTimeout() {
        ScheduledFuture<?> timeout = followUpTimeout;
        if (timeout != null) {
            timeout.cancel(false);
        }
        followUpTimeout = handler.schedule(this::onFollowUpTimeout, FOLLOW_UP_START_MS, TimeUnit.MILLISECONDS);
    }

    private void cancelFollowUp() {
        followUpWaiting = false;
        ScheduledFuture<?> timeout = followUpTimeout;
        if (timeout != null) {
            timeout.cancel(false);
            followUpTimeout = null;
        }
    }

    /**
     * Ends openHAB's follow-up if the device didn't start a run for it.
     */
    private void onFollowUpTimeout() {
        synchronized (lock) {
            if (!followUpWaiting || streaming) {
                return;
            }
            logger.debug("[{}] Device didn't listen for the follow-up, closing its stream", handler.getLogPrefix());
            cancelFollowUp();
            for (ReadTrackingStream stream : List.copyOf(openStreams)) {
                try {
                    stream.close();
                } catch (IOException e) {
                    logger.debug("[{}] Failed to close follow-up stream", handler.getLogPrefix(), e);
                }
            }
        }
    }

    /**
     * Called when the reply has finished playing.
     */
    public void endReply() {
        synchronized (lock) {
            endReply(false);
        }
    }

    /**
     * Called when the dialog is idle. Ends the run if no reply is coming.
     */
    public void onDialogIdle() {
        synchronized (lock) {
            // a reply that is still playing ends the run when it finishes
            if (replyState != ReplyState.WAITING) {
                return;
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - listeningEndNanos);
            scheduleReplyEnd(this::onNoReply, Math.max(0, MICROPHONE_STOP_MS - elapsedMs), TimeUnit.MILLISECONDS);
        }
    }

    private void onNoReply() {
        synchronized (lock) {
            if (replyState == ReplyState.WAITING) {
                logger.debug("[{}] Dialog finished without a reply, ending the run", handler.getLogPrefix());
                endReply(false);
            }
        }
    }

    private void endReply(boolean stopPlayback) {
        if (replyState == ReplyState.NONE) {
            return;
        }
        boolean sentToDevice = isReplySentToDevice();
        boolean played = replyState == ReplyState.PLAYING || sentToDevice;
        Runnable stopper = played && stopPlayback ? replyStopper : null;
        clearReply();
        if (stopper != null) {
            stopper.run();
        }
        setAssistantState(AssistantState.IDLE);
        // the device got RUN_END with the reply, and may already listen for a follow-up
        if (!sentToDevice) {
            sendEvent(VoiceAssistantEvent.VOICE_ASSISTANT_RUN_END);
        }
        if (played) {
            replyEnded = true;
            replyEndNanos = System.nanoTime();
            if (followUpWaiting) {
                scheduleFollowUpTimeout();
            }
        }
    }

    private void clearReply() {
        replyState = ReplyState.NONE;
        replyStopper = null;
        replyEnded = false;
        pendingReplyUrl = null;
        ScheduledFuture<?> start = pendingReplyStart;
        if (start != null) {
            start.cancel(false);
            pendingReplyStart = null;
        }
        ScheduledFuture<?> timeout = replyTimeout;
        if (timeout != null) {
            timeout.cancel(false);
            replyTimeout = null;
        }
    }

    private void scheduleReplyTimeout() {
        scheduleReplyEnd(this::onReplyTimeout, REPLY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private void scheduleReplyEnd(Runnable task, long delay, TimeUnit unit) {
        ScheduledFuture<?> timeout = replyTimeout;
        if (timeout != null) {
            timeout.cancel(false);
        }
        replyTimeout = handler.schedule(task, delay, unit);
    }

    private void onReplyTimeout() {
        synchronized (lock) {
            if (replyState != ReplyState.NONE) {
                logger.debug("[{}] Reply took over {}s, ending the run", handler.getLogPrefix(), REPLY_TIMEOUT_SECONDS);
                endReply(false);
            }
        }
    }

    public void close() {
        synchronized (lock) {
            closed = true;
            dialogTrigger = null;
            clearReply();
            cancelFollowUp();
            endSession();
            unsubscribe();
            audioStreamExecutor.shutdownNow();
            dialogExecutor.shutdown();
        }
        synchronized (stateLock) {
            // a conversation cut off by a disconnect never reaches IDLE
            if (assistantState != AssistantState.IDLE) {
                assistantState = AssistantState.IDLE;
                handler.clearVoiceAssistantState();
            }
        }
    }

    /**
     * Closes streams whose reader stopped reading or can't take the next chunk. A full pipe blocks the write.
     */
    private void closeStalledReaders(int length) {
        long now = System.nanoTime();
        for (ReadTrackingStream stream : openStreams) {
            if (stream.isStalled(now, readerStallNanos) || !stream.hasRoomFor(length)) {
                logger.debug("[{}] Audio reader stalled, closing its stream", handler.getLogPrefix());
                try {
                    stream.close();
                } catch (IOException e) {
                    logger.debug("[{}] Failed to close stalled audio stream", handler.getLogPrefix(), e);
                }
            }
        }
    }

    private void ensureSubscribed() throws ProtocolAPIError {
        if (closed) {
            throw new ProtocolAPIError(String.format("[%s] Voice assistant source is closed", handler.getLogPrefix()));
        }
        if (!subscribed) {
            handler.sendMessage(SubscribeVoiceAssistantRequest.newBuilder().setSubscribe(true)
                    .setFlags(SUBSCRIBE_API_AUDIO).build());
            subscribed = true;
        }
    }

    private void onStreamClosed() {
        synchronized (lock) {
            if (streamGroup.isEmpty()) {
                if (followUpWaiting && isReplySentToDevice()) {
                    // openHAB stopped listening for the follow-up
                    sendContinueConversation(false);
                }
                cancelFollowUp();
                endRun();
                endSession();
                if (dialogTrigger == null) {
                    unsubscribe();
                }
            }
        }
    }

    /**
     * Tells the device to stop streaming. In a dialog, the device shows it is thinking until the reply plays.
     */
    private void endRun() {
        if (!streaming) {
            return;
        }
        if (dialogTrigger == null) {
            sendEvent(VoiceAssistantEvent.VOICE_ASSISTANT_RUN_END);
            setAssistantState(AssistantState.IDLE);
            return;
        }
        sendEvent(VoiceAssistantEvent.VOICE_ASSISTANT_STT_VAD_END);
        listeningEndNanos = System.nanoTime();
        replyState = ReplyState.WAITING;
        scheduleReplyTimeout();
        setAssistantState(AssistantState.PROCESSING);
    }

    private void sendEvent(VoiceAssistantEvent event) {
        sendEvent(VoiceAssistantEventResponse.newBuilder().setEventType(event).build());
    }

    private void sendEvent(VoiceAssistantEventResponse event) {
        try {
            handler.sendMessage(event);
        } catch (ProtocolAPIError e) {
            logger.debug("[{}] Failed to send {}", handler.getLogPrefix(), event.getEventType(), e);
        }
    }

    private void unsubscribe() {
        if (subscribed) {
            try {
                handler.sendMessage(SubscribeVoiceAssistantRequest.newBuilder().setSubscribe(false).build());
            } catch (ProtocolAPIError e) {
                logger.debug("[{}] Failed to unsubscribe from ESPHome voice assistant audio", handler.getLogPrefix(),
                        e);
            }
            subscribed = false;
        }
    }

    private void endSession() {
        streaming = false;
        Future<?> future = workerFuture;
        if (future != null) {
            future.cancel(true);
            workerFuture = null;
        }
        // A worker may still start after the cancel, or miss its interrupt: the marker ends it either way
        BlockingQueue<byte[]> queue = audioQueue;
        queue.clear();
        endQueue(queue);
        streamGroup.close();
        streamGroup = PipedAudioStream.newGroup(AUDIO_FORMAT, PIPE_SIZE);
        // closing the group doesn't close its streams, and their readers can still finish reading
        openStreams.clear();
    }

    /**
     * Some readers may stop processing data without closing the stream.
     */
    private static class ReadTrackingStream extends AudioStream {
        private final PipedAudioStream stream;
        private volatile boolean reading;
        private volatile long lastReadNanos = System.nanoTime();
        private volatile long bytesRead;
        // only the audio thread uses it
        private long bytesWritten;

        ReadTrackingStream(PipedAudioStream stream) {
            this.stream = stream;
        }

        @Override
        public AudioFormat getFormat() {
            return stream.getFormat();
        }

        @Override
        public int read() throws IOException {
            reading = true;
            try {
                int b = stream.read();
                if (b >= 0) {
                    bytesRead++;
                }
                return b;
            } finally {
                markRead();
            }
        }

        @Override
        public int read(byte @Nullable [] b, int off, int len) throws IOException {
            reading = true;
            try {
                int count = stream.read(b, off, len);
                if (count > 0) {
                    bytesRead += count;
                }
                return count;
            } finally {
                markRead();
            }
        }

        @Override
        public void close() throws IOException {
            stream.close();
        }

        private void markRead() {
            lastReadNanos = System.nanoTime();
            reading = false;
        }

        void restartStallTimer() {
            lastReadNanos = System.nanoTime();
        }

        boolean isStalled(long now, long stallNanos) {
            return !reading && now - lastReadNanos > stallNanos;
        }

        void wrote(int length) {
            bytesWritten += length;
        }

        boolean hasRoomFor(int length) {
            return bytesWritten - bytesRead + length <= PIPE_SIZE;
        }
    }
}
