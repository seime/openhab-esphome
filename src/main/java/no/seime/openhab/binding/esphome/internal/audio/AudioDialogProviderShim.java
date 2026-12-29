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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.audio.AudioSink;
import org.openhab.core.audio.AudioSource;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starts an openHAB dialog for the device's wake word.
 * <p>
 * Calls openHAB 5.1's {@code AudioDialogProvider} by reflection. Remove when this binding targets 5.1 or newer.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public final class AudioDialogProviderShim {

    private static final String PROVIDER_CLASS = "org.openhab.core.audio.AudioDialogProvider";
    private static final Logger LOGGER = LoggerFactory.getLogger(AudioDialogProviderShim.class);

    /**
     * A started dialog.
     *
     * @param trigger the wake word trigger
     * @param closesStreamBeforeReply whether openHAB always closes the source's stream before it plays the reply
     */
    public record Dialog(Runnable trigger, boolean closesStreamBeforeReply) {
    }

    private AudioDialogProviderShim() {
    }

    /**
     * @param locationItem the Location item of the room the device is in, or null
     * @param onIdle runs when the dialog is idle, if openHAB supports it
     * @return the started dialog
     * @throws IllegalStateException if the dialog can't start yet
     * @throws UnsupportedOperationException if openHAB has no compatible dialog provider
     */
    public static Dialog startDialog(BundleContext bundleContext, AudioSink sink, AudioSource source,
            @Nullable String locationItem, Runnable onAbort, Runnable onIdle) {
        ServiceReference<?> reference = bundleContext.getServiceReference(PROVIDER_CLASS);
        if (reference == null) {
            if (!providerExists()) {
                throw new UnsupportedOperationException("requires openHAB 5.1 or newer");
            }
            throw new IllegalStateException("voice service not running");
        }
        try {
            Bundle providerBundle = reference.getBundle();
            Object provider = bundleContext.getService(reference);
            if (providerBundle == null || provider == null) {
                throw new IllegalStateException("voice service not running");
            }
            // must come from the service's bundle
            Class<?> providerClass = providerBundle.loadClass(PROVIDER_CLASS);
            Runnable trigger;
            boolean closesStreamBeforeReply;
            try {
                Method startDialog = providerClass.getMethod("startDialog", AudioSink.class, AudioSource.class,
                        String.class, String.class, Runnable.class, Runnable.class);
                trigger = (Runnable) startDialog.invoke(provider, sink, source, locationItem, null, onAbort, onIdle);
                // this method came with openHAB 5.3, after its dialog was changed to close the stream first
                closesStreamBeforeReply = true;
            } catch (NoSuchMethodException e) {
                LOGGER.debug("openHAB doesn't report when the voice dialog is idle, using the older dialog start");
                Method startDialog = providerClass.getMethod("startDialog", AudioSink.class, AudioSource.class,
                        String.class, String.class, Runnable.class);
                trigger = (Runnable) startDialog.invoke(provider, sink, source, locationItem, null, onAbort);
                closesStreamBeforeReply = false;
            }
            if (trigger == null) {
                throw new IllegalStateException("openHAB didn't start the dialog");
            }
            return new Dialog(trigger, closesStreamBeforeReply);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            Throwable error = cause != null ? cause : e;
            throw new IllegalStateException(Objects.toString(error.getMessage(), error.toString()), e);
        } catch (ReflectiveOperationException | ClassCastException e) {
            throw new UnsupportedOperationException("incompatible dialog provider: " + e, e);
        } finally {
            bundleContext.ungetService(reference);
        }
    }

    private static boolean providerExists() {
        try {
            Class.forName(PROVIDER_CLASS, false, AudioSink.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
