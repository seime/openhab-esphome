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
package no.seime.openhab.binding.esphome.internal;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The binding-wide configuration. It is updated in place when the binding configuration changes, so readers always
 * see the current values.
 *
 * @author Florian Hotze - Initial contribution
 */
public class BindingConfiguration {

    /**
     * Notified after the binding configuration changed.
     */
    @FunctionalInterface
    public interface Listener {
        void onBindingConfigurationChanged();
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private volatile @Nullable String defaultEncryptionKey;
    private volatile @Nullable String audioBaseUrl;
    private volatile @Nullable String esphomeExecutable;
    private volatile @Nullable String esphomeUpgradeExecutable;

    /**
     * @param properties the binding configuration properties
     */
    public void update(Map<String, ?> properties) {
        List<@Nullable String> oldValues = values();

        defaultEncryptionKey = StringUtils.trimToNull((String) properties.get("defaultEncryptionKey"));
        audioBaseUrl = StringUtils.trimToNull((String) properties.get("audioBaseUrl"));
        esphomeExecutable = StringUtils.trimToNull((String) properties.get("esphomeExecutable"));
        esphomeUpgradeExecutable = StringUtils.trimToNull((String) properties.get("esphomeUpgradeExecutable"));

        if (!Objects.equals(oldValues, values())) {
            listeners.forEach(Listener::onBindingConfigurationChanged);
        }
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private List<@Nullable String> values() {
        return Arrays.asList(defaultEncryptionKey, audioBaseUrl, esphomeExecutable, esphomeUpgradeExecutable);
    }

    /**
     * @return the encryption key to use for things that do not configure one
     */
    public @Nullable String getDefaultEncryptionKey() {
        return defaultEncryptionKey;
    }

    /**
     * @return the base URL devices use to stream audio from openHAB, or null to derive it from the openHAB address
     */
    public @Nullable String getAudioBaseUrl() {
        return audioBaseUrl;
    }

    public @Nullable String getEsphomeExecutable() {
        return esphomeExecutable;
    }

    public @Nullable String getEsphomeUpgradeExecutable() {
        return esphomeUpgradeExecutable;
    }
}
