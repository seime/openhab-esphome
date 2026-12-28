# ESPHome Binding for openHAB

[<img src="logo.png" width="200" alt="ESPHome binding for openHAB"/>](https://esphome.io)

[<img src="https://github.com/seime/support-me/blob/main/openHAB_workswith.png" width=300>](https://www.openhab.org)

[<img src="https://github.com/seime/support-me/blob/main/beer_me.png" width=150>](https://buymeacoffee.com/arnes)

This binding makes [ESPHome](https://esphome.io) devices available in openHAB through the ESPHome Home Assistant Native
API.

ESPHome installation instructions: https://esphome.io/install/

<img src="esphomedashboard.png" alt="ESPHome dashboard" width="30%"/>

Benefits of using the native API over MQTT:

- Very tight integration with openHAB, state patterns, options, icons etc fully integrated
- Robust and reliable communication - 2 way keep-alive pings at fairly short intervals let you know if the device has
  gone offline
- No need for an MQTT broker (but that is nice to have anyway for other things :))
- Slightly faster than messaging over MQTT (according to the ESPHome documentation)

Read more here: https://esphome.io/components/api#advantages-over-mqtt

## Getting started for non ESPHome users

1. [Install ESPHome](https://esphome.io/guides/installing_esphome)
2. Create an ESPHome configuration for your device and flash it to your ESP8266 or ESP32
3. Install the openHAB ESPHome binding by copying the jar file
   https://github.com/seime/openhab-esphome/releases/latest/download/no.seime.openhab.binding.esphome.jar into your
   `addons` folder, or by installing from the Marketplace
   https://community.openhab.org/t/esphome-binding-for-the-native-api/146849 (see [Releases](#releases) for other
   versions)
4. Wait for discovery to find your device - or add manually in a thing file.

Devices that already have an API encryption key require `encryptionKey` in the Thing configuration, or a default
key in the binding configuration.

For unprovisioned devices supporting encrypted API key provisioning, adoption is automatic after an editable
(UI-managed) Thing is created, provided neither the Thing nor the binding supplies a key. The binding connects
using ESPHome's reserved bootstrap key, checks that the device reports it is provisionable, generates a random
32-byte key, saves it in the Thing's `encryptionKey`, and sends it to the device. After confirmation it reconnects
with the saved key.

If the Thing has no `encryptionKey` but the binding has a default key, any Thing - including file-defined Things - is
adopted with the binding default key instead: when the device rejects that key, the binding connects with the
bootstrap key and, if the device is provisionable, sends it the binding default key and reconnects. Nothing is
written to the Thing configuration. Without a binding default key, file-defined Things require a manually
configured key.

The device must have API encryption enabled and accept provisioning within its provisioning window. Bootstrap
provisioning protects against passive sniffing, but not an active attacker; use a trusted network for adoption.
This matters most when adopting with the binding default key: an active attacker could capture the shared key used by
all your devices.
If provisioning fails after the key is saved, the key remains in the Thing configuration to avoid losing a credential
the device may already have accepted. Check the device before clearing that key and retrying adoption.

## Releases

Every change to `master` is built and published as a
[GitHub release](https://github.com/seime/openhab-esphome/releases) for openHAB 4.2 and newer (including 5.x), named
after the bundle version, e.g. `4.2.0.202611231545`. The newest one is marked *Latest*. Older ones are kept
for 90 days (the newest 5 are always kept), so you can pin or roll back to a specific build.

Each release contains the same jar under two names: `no.seime.openhab.binding.esphome-<version>.jar` and
`no.seime.openhab.binding.esphome.jar`. The second one gives a permanent link to the newest build, which is what
the Marketplace uses:
https://github.com/seime/openhab-esphome/releases/latest/download/no.seime.openhab.binding.esphome.jar

The release name is the same as the version openHAB reports, so you can find the release you are running with
`bundle:list | grep ESPHome` in the openHAB console:

```
253 │ Active │  80 │ 4.2.0.202611231545 │ Seime Add-ons :: Bundles :: ESPHome Native API
```

For openHAB 4.0 - 4.1 use the unmaintained
[`latest_4.1_release`](https://github.com/seime/openhab-esphome/releases/tag/latest_4.1_release).

## Discovery

The binding uses mDNS to automatically discover devices on the network.

## Binding Configuration

Configuration file to use: `$OH_CONFDIR/services/runtime.cfg` .

### Common encryption key for all devices

It is possible to set a default encryption key for all devices in the binding configuration. This is useful if you
have a lot of devices using the same encryption key. If you are using file-based config, add

```
binding.esphome:defaultEncryptionKey=<BASE64ENCODEDKEY>
```

### Audio streaming with reverse proxy / custom base URL

When streaming audio to ESPHome Media Player entities, openHAB serves audio over HTTP and provides a URL for the device to stream from. 
By default, openHAB's primary IPv4 address and HTTP port are used. 
If openHAB is behind a reverse proxy (or in a container/VLAN setup), you can override the base URL in the binding configuration:

```
binding.esphome:audioBaseUrl=https://openhab.internal
```

> Note: Earlier versions named the channels of a media player `none` (for example `none_mediaplayer#volume`) and its
> audio sink `esphome:device:<id>:sink` if the device runs ESPHome 2026.1 or newer. They now use the name of the media
> player, for example `media_player_mediaplayer#volume` and `esphome:device:<id>:sink:media_player`. Items linked to the
> old channels and rules or settings using the old sink must be updated. On the same device, an alarm control panel,
> water heater, infrared, event or update entity that has no name, or the same name as the media player, can also get new
> channel ids.

### Thread pool size

The internal threadpool defaults to maximum `numProcessors * 2` threads. If you have a lot of devices, you may want to
increase this. You can do this by setting the `maxPoolSize` parameter in the binding configuration.

```
binding.esphome:maxPoolSize=20
```

## Always connected devices vs. battery-powered / deep sleep devices.

The default operating mode is `always connected`. This means that the binding will attempt to reconnect to devices
that are offline. This is the recommended mode for devices that are always connected to the network, such as those
running on mains power.

To enable deep sleep mode, set `deepSleep = true` in the device configuration. In this mode, the binding will not
attempt to reconnect to devices that are offline and will instead wait for them to come back online. This is the
recommended mode for battery-powered devices that use deep sleep to save power. Also set `deepSleepTimeoutSeconds` to
a reasonable value to detect if the device isn't reachable.

It is also possible to set `deepSleepAssumeOnline = true` to assume the `thing`/device is online without any
verification. This
is useful for devices that are known to be online, but be just sleeping when the `thing` is initialized.

## Thing Configuration

### `device` Thing Configuration

| Name                      | Type      | Description                                                                                                                                                                                                                                                                                                                                                                                                                                         | Default  | Required                         | Advanced |
|---------------------------|-----------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------|----------------------------------|----------|
| `deviceId`                | `text`    | Expected name of ESPHome. Used to ensure that we're communicating with the correct device. Use value from `esphome.name` in ESPHome device configuration                                                                                                                                                                                                                                                                                            |          | yes                              | no       |
| `hostname`                | `text`    | Hostname or IP address of the device. Typically something like `myboard.local` or `192.168.0.123`. *It is recommended to configure your ESP with a static IP address and use that here, it will allow for quicker reconnects*                                                                                                                                                                                                                       |          | yes                              | no       |
| `port`                    | `integer` | IP Port of the device                                                                                                                                                                                                                                                                                                                                                                                                                               | 6053     | no                               | yes      |
| `encryptionKey`           | `text`    | Encryption key as defined in `api: encryption: key: <BASE64ENCODEDKEY>`. See https://esphome.io/components/api#configuration-variables. *Can also be set on the binding level if your ESPs all use the same key.* *If omitted, UI-managed Things for devices that support it are provisioned with a generated key automatically.*                                                                                                                   |          | no                               | yes      |
| `allowActions`            | `boolean` | Allow the device to send actions and events.                                                                                                                                                                                                                                                                                                                                                                                                        | false    | no                               | no       |
| `deepSleep`               | `boolean` | Enables deep sleep / passive connection mode. If your ESPHome device is configured with `deep_sleep`, enable this setting.                                                                                                                                                                                                                                                                                                                          | false    | no                               | yes      |
| `deepSleepTimeoutSeconds` | `integer` | Deep sleep timeout watchdog. If this number of seconds has passed, the thing status changes to `OFFLINE`. Set this to *at least* the number of seconds your device sleep. Set to `0` to disable                                                                                                                                                                                                                                                     | 3600     | no                               | yes      |
| `deepSleepAssumeOnline`   | `boolean` | If `deepSleep` parameter is `true`, assume thing is `ONLINE` without any verification. If device has not woken up in `deepSleepTimeoutSeconds`, the thing status is changed to `OFFLINE`.                                                                                                                                                                                                                                                           | false    | no                               | yes      |
| `pingInterval`            | `integer` | Seconds between sending ping requests to device to check if alive                                                                                                                                                                                                                                                                                                                                                                                   | 10       | no                               | yes      |
| `maxPingTimeouts`         | `integer` | Number of ping intervals without incoming API messages before reconnecting.                                                                                                                                                                                                                                                                                                                                                                                  | 4        | no                               | yes      |
| `reconnectInterval`       | `integer` | Seconds for 1st reconnect attempt when connection is lost or the device restarts. Random number between 0 and reconnectInterval / 2 is added to spread load. NOTE: The binding listens for mDNS announcements from devices coming online, and will reconnect automatically. If this works well on your setup (network wise), this value should be raised to avoid continous re-connect attempts for offline devices (ie devices running on battery) | 10       | no                               | yes      |
| `maxReconnectInterval`    | `integer` | Maximum reconnect interval in seconds. Reconnect interval will increase exponentially until this value is reached.                                                                                                                                                                                                                                                                                                                                  | 120      | no                               | yes      |
| `connectTimeout`          | `integer` | Seconds until a connection attempt to a device is declared as failed.                                                                                                                                                                                                                                                                                                                                                                               | 60       | no                               | yes      |
| `logPrefix`               | `text`    | Log prefix to use for this device.                                                                                                                                                                                                                                                                                                                                                                                                                  | Thing ID | no                               | yes      |
| `deviceLogLevel`          | `text`    | ESPHome device log level to stream from the device.                                                                                                                                                                                                                                                                                                                                                                                                 | NONE     | no                               | yes      |
| `enableBluetoothProxy`    | `boolean` | Allow this device to proxy Bluetooth traffic. Requires ESPHome device to be configured with `bluetooth_proxy`                                                                                                                                                                                                                                                                                                                                       | false    | no                               | no       |
| `voiceDialog`             | `boolean` | Start an openHAB voice dialog when the device detects its wake word. Uses openHAB's default voice services. Turn off to set up your own dialog. Requires openHAB 5.1 or newer.                                                                                                                                                                                                                                                                      | true     | no                               | no       |
| `voiceLocationItem`       | `text`    | Name of the semantic Location Item of the room the device is in, used for room-based voice requests. If not set, the Location of the Item linked to the `voiceAssistant` channel is used. Only applies if `voiceDialog` is on.                                                                                                                                                                                                                      |          | no                               | no       |
| `configFileFullPath`      | `text`    | Fully qualified path to esphome yaml for this device. Used for firmware upgrades.                                                                                                                                                                                                                                                                                                                                                                   |          | no                               | yes      |

## Channels

Channels are auto-generated based on actual device configuration. Bring the device online, and the binding will
interrogate the device and create channels based on the device configuration.

Most channels are of `STATE` kind, meaning they are linked to an Item and hold a state (e.g., Temperature, Switch
status).

### Event channels

The ESPHome `event` entity type is mapped to an openHAB `TRIGGER` channel. These channels do not hold a state and cannot
be linked to an Item. Instead, they fire an event on the openHAB event bus when the device reports an event.

You can use these in rules like this:

```
configuration: {
}
triggers: 
    - id: "1"
      label: My Event Channel triggered
      pluginId: core.ChannelEventTrigger
      type: core.ChannelEventTrigger
      configuration:
        event: dag
        channelUID: esphome: device: mydevice: scene_dag
```

Or in Rules DSL:

```xtend
rule "ESPHome Event"
when
    Channel "esphome:device:mydevice:scene_dag" triggered dag
then
    logInfo("rules", "Event 'dag' was triggered")
end
```

### Infrared channels

ESPHome `infrared` entities (platform `ir_rf_proxy`) get one channel per role the firmware reports:

| Channel             | Kind      | Description                                                       |
|---------------------|-----------|-------------------------------------------------------------------|
| `<name>#transmit`   | `STATE`   | String channel. Send raw timings as a command to transmit them.   |
| `<name>#receive`    | `TRIGGER` | Fires with the raw timings of each infrared signal received.      |

Timings are signed microseconds: positive is a mark (LED on), negative a space (LED off). The transmit command format
is `[<carrier Hz>:]<timing>,<timing>,...[x<repeat>]`, for example `38000:9000,-4500,560,-560` or `9000,-4500,560x3`.
The carrier defaults to 38000 Hz and the repeat count to 1. Invalid commands are logged and not sent.

The receive channel fires the timings comma separated, for example `9000,-4500,560,-560`, so a received code can be
sent unchanged through a transmit channel. There is no protocol decoding (NEC, Pronto etc.) yet.

ESPHome configuration:

```yaml
remote_transmitter:
  id: ir_tx
  pin: GPIOXX
  carrier_duty_percent: 50%

remote_receiver:
  id: ir_rx
  pin:
    number: GPIOXX
    inverted: true

infrared:
  - platform: ir_rf_proxy
    name: IR Transmitter
    remote_transmitter_id: ir_tx
  - platform: ir_rf_proxy
    name: IR Receiver
    receiver_frequency: 38kHz
    remote_receiver_id: ir_rx
```

Rules DSL example that repeats every received code through another device's transmitter:

```xtend
rule "Repeat infrared"
when
    Channel "esphome:device:livingroom:ir_receiver#receive" triggered
then
    logInfo("ir", "Received " + receivedEvent)
    IR_Bedroom_Transmit.sendCommand("38000:" + receivedEvent)
end
```

### Siren channels

An ESPHome `siren` entity gets a `<name>#state` Switch channel that turns the siren on and off. Depending on what the
siren supports, it also gets:

| Channel             | Item type     | Description                                       |
|---------------------|---------------|---------------------------------------------------|
| `<name>#tone`       | `String`      | Tone to play, chosen from the siren's tones.      |
| `<name>#duration`   | `Number:Time` | How long the siren sounds. Plain numbers are seconds. |
| `<name>#volume`     | `Dimmer`      | Volume in percent.                                |

The device does not report tone, duration or volume. The binding keeps the last value sent to each of these channels
and sends them when the siren is next turned on; until then the device's own defaults apply. The values are not kept
across restarts of openHAB or the binding.

ESPHome itself has no siren component, so siren entities come from external components.
### Water heater channels

An ESPHome `water_heater` entity gets the channels its feature flags allow:

| Channel                          | Item type            | Created when                                  |
|----------------------------------|----------------------|-----------------------------------------------|
| `<name>#current_temperature`     | `Number:Temperature` | the heater reports its current temperature (read-only) |
| `<name>#target_temperature`      | `Number:Temperature` | the heater has a single target temperature    |
| `<name>#target_temperature_low`  | `Number:Temperature` | the heater has a two-point target             |
| `<name>#target_temperature_high` | `Number:Temperature` | the heater has a two-point target             |
| `<name>#mode`                    | `String`             | the heater supports operation modes           |
| `<name>#away`                    | `Switch`             | the heater supports away mode                 |
| `<name>#on`                      | `Switch`             | the heater can be turned on and off           |

Temperatures are shown in the unit the water heater reports. A target temperature sent with a unit is converted to that
unit; a plain number is taken to be in it. The mode channel's options are the modes the heater supports, such as `ECO`,
`ELECTRIC`, `PERFORMANCE`, `HIGH_DEMAND`, `HEAT_PUMP`, `GAS` or `OFF`.

### Alarm control panel channels

An ESPHome `alarm_control_panel` entity gets two channels:

| Channel           | Item type | Description                                                                 |
|-------------------|-----------|-----------------------------------------------------------------------------|
| `<name>#state`    | `String`  | Read-only panel state: `DISARMED`, `ARMED_HOME`, `ARMED_AWAY`, `ARMED_NIGHT`, `ARMED_VACATION`, `ARMED_CUSTOM_BYPASS`, `PENDING`, `ARMING`, `DISARMING` or `TRIGGERED`. |
| `<name>#command`  | `String`  | Command to send: `DISARM`, plus `ARM_AWAY`, `ARM_HOME`, `ARM_NIGHT`, `ARM_VACATION`, `ARM_CUSTOM_BYPASS` and `TRIGGER` as far as the panel supports them. |

A panel can require a code to disarm, and optionally to arm. The code can be given in the command itself, like
`DISARM:1234`. Without one, the command channel's `Code` parameter is used, if set; a code in the command takes
precedence. With the parameter set, the command buttons in the UI work without typing the code. Without either, the
command is sent without a code and the panel refuses it if it needs one.

With a `.things` file, set the code by declaring the command channel with its item type and the `code` parameter.
The binding still creates the channel from the device, and keeps the code you declared:

```
Thing esphome:device:alarmpanel "Alarm panel" [deviceId="alarmpanel", hostname="alarmpanel.local", encryptionKey="..."] {
    Channels:
        String : alarm#command [ code="1234" ]
}
```

The `Code` parameter is stored in openHAB's configuration like any other channel parameter. Leave it empty and give the
code in the command if you don't want it stored. The binding never writes the code to its logs.

Rules DSL example:

```xtend
rule "Arm when leaving"
when
    Item Presence changed to OFF
then
    Alarm_Command.sendCommand("ARM_AWAY")
end
```

### Voice assistant channel

With `voiceDialog` on, devices that stream their voice assistant's audio to openHAB get a `voiceAssistant` channel
showing the assistant's state: `IDLE`, `LISTENING`, `PROCESSING` or `RESPONDING`.

To support room-based voice requests, link this channel to an Item in a semantic Location, or in an Equipment group that
is in a Location. The voice dialog then tells the interpreter which room the device is in, so interpreters that support
it can apply a request like "turn on the light" to that room. Changes can take until the end of the next conversation to
apply.

To set the room explicitly instead, set `voiceLocationItem` on the Thing to the name of the Location Item. It takes
precedence over the Location of the linked Item.

## Full Example file example

### Thing Configuration for ESPHome device

```
esphome:device:garage-opener  "Garage ESP32" [deviceId="garage-opener", hostname="garage-opener.local", encryptionKey="JVWAgubY1nCe3x/5xeyMBfaN9y68OOUMh5dACIeVmjk=",
                                              pingInterval=10, maxPingTimeouts=4, reconnectInterval=10, maxReconnectInterval=120, connectTimeout=60, logPrefix="garage", deviceLogLevel="INFO"]
```

### Item Configuration

```
Number:Temperature Garage_Temperature "Temperature" <temperature>   {channel="esphome:device:garage-opener:temperature"}
Number:Dimensionless Garage_Humidity "Humidity"     <humidity>      {channel="esphome:device:garage-opener:humidity"}
Switch Garage_Switch "Relay"                        <switch>        {channel="esphome:device:garage-opener:relay_4"}
```

## FAQ

### My hostname field suddenly changed to xxxx.local.?

> Openhab updates thing configuration based on mDNS messages. There is currently no way to avoid this, but there are 2
> workarounds:
> * Use a different thingUID from the one discovered, ie `esphome:device:fridge` -> `esphome:device:fridge-esp`
> * Use file based configuration as they are read-only
    > See https://github.com/seime/openhab-esphome/issues/1 . TLDR: A "feature" in openHAB.

### I cannot connect to my device

I get errors like
```[WARN ] [phome.internal.handler.ESPHomeHandler] - [mydevice] Error initial connection no.seime.openhab.binding.esphome.internal.comm.ProtocolAPIError: Failed to connect to 'XXXX.local.' port 6053```
> See the previous question

### openHAB loses connection to my device

with log messages like
`[WARN ] [home.internal.handler.ESPHomeHandler] - [esphome-deviceId] Disconnecting. Reason: No ESPHome messages received for 41 seconds. Will reconnect in 10 seconds`
`[INFO ] [ESPHome Socket Reader] [home.internal.comm.ESPHomeConnection] - [esphome-deviceId] Disconnecting socket.`

> This can be caused by a flaky device or network connection. It can also be caused by device overload, causing it to
> drop messages. If you are using the have a lot of chatty devices or using the bluetooth proxy, the ESP might overload
> it's TCP
> send buffer. To check if this is your problem, set the `api` component logger to `VERBOSE` and look for
`Cannot send message because of TCP buffer space`.
> If this happens, get a more powerful ESP or reduce how often it sends data.

> If you have the `uptime` sensor in your ESPHome configuration, you can use that to monitor the device uptime. If the
> device uptime is increasing while openHAB reports the device as offline, it is likely a network issue.

### I get warnings like

`Unit 'XXXX' unknown to openHAB, returning DecimalType for state '1234.0' on channel 'esphome:device:8dcf64d482:my_channel_name`

> The unit is reported by the ESPHome device, but it doesn't match anything known to openHAB.
>
> Solution: Add a valid `unit_of_measurement` to your entity in the ESPHome configuration. Use `unit_of_measurement: ""`
> to remove the unit altogether from the entity.

### I get warnings like

`No device_class reported by sensor '<name of sensor>'. Add device_class to sensor configuration in ESPHome. Defaulting to plain Number without dimension`

> This is because the ESP sensor does not report a `device_class`. This field is used to determine item and category
> type in openHAB.
> Solution: Specify a `device_class` to your ESPHome configuration. Example: <br/>
> ![img.png](esphomeconfig_deviceclass.png)
> <br/>See https://developers.home-assistant.io/docs/core/entity/sensor/#available-device-classes for valid device_class
> values (**use lowercase values**)
> Also note that you may override default device_class by specifying `device_class: ""` to remove any device class from
> the sensor.

Also see https://community.openhab.org/t/esphome-binding-for-the-native-api/146849/1 for more information.

## Bluetooth proxy support

It is now possible to use the built-in Bluetooth proxy in ESPHome. This allows you to use ESPHome devices as proxies
for other Bluetooth devices such as BTHome sensors, Shelly BLU, Airthings etc.
See https://www.openhab.org/addons/bindings/bluetooth/ for a list of OH supported devices.

Both advertisement-only devices (beacons, BTHome sensors, ...) and connectable GATT devices are supported. For
connectable devices the binding picks the online proxy with the strongest RSSI for the target device that has a free
connection slot (proxies within 10 dB of the strongest are considered), and locks the connection to that proxy for its
whole lifetime, so RSSI fluctuations on other proxies will not cause the connection to hop between ESPs mid-session.
If a proxy refuses the connection or cannot reach the device, the next proxy is tried; if all are full, the binding
waits up to 20 seconds for a free slot. A proxy that failed three times in a row to connect to a device is only tried
after the others for the next five minutes, or until it reconnects to openHAB. If the chosen proxy goes offline, the
BLE device is notified so the child handler can attempt to reconnect via another proxy.

The Bluetooth proxy bridge is configured via the Bluetooth binding in MainUI (or via `.things` file configuration).

1. Configure the ESPHome device with the `bluetooth_proxy` component. See https://esphome.io/components/bluetooth_proxy

```yaml
bluetooth_proxy:
  active: true
```

2. Configure the ESPHome `device` in openHAB with `enableBluetoothProxy = true`.
   Device Builder discovery automatically enables this setting for discovered devices
   whose resolved ESPHome configuration contains the `bluetooth_proxy` component.
   For devices already added to openHAB, enable the setting manually.
   A device is only used as a proxy if its firmware reports Bluetooth proxy support. When it connects, the binding
   logs a warning if the setting is enabled but the firmware lacks `bluetooth_proxy`, and an info message if the
   firmware has `bluetooth_proxy` but the setting is not enabled.

```yaml
esphome:device:garage-opener  "Garage ESP32" [ ... enableBluetoothProxy=true ]
```

3. Configure a Bluetooth Proxy bridge of type `esphome`

This is the standard configuration for any type of Bluetooth adapter in openHAB (not documented elsewhere)

| Name                             | Type      | Description                                                                 | Default | Required | Advanced |
|----------------------------------|-----------|-----------------------------------------------------------------------------|---------|----------|----------|
| `backgroundDiscovery`            | `boolean` | Add discovered device automatically to tihe inbox in the background         | false   | no       | no       |
| `inactiveDeviceCleanupInterval`  | `integer` | Number of seconds of Bluetooth device inactivity before removing from inbox | 60      | no       | no       |
| `inactiveDeviceCleanupThreshold` | `integer` |                                                                             | 300     | no       | no       |

```
Bridge bluetooth:esphome:proxy "ESPHome BLE Advertisement listener" [backgroundDiscovery = false] {
    bthome parasite1 "b-Parasite #4354" [address="XX:XX:XX:XX:18:91", expectedReportingIntervalSeconds = 600]
}
```

The bridge has one channel:

| Channel      | Type     | Description                                                                 |
|--------------|----------|-----------------------------------------------------------------------------|
| `proxyCount` | `Number` | Number of online ESPHome devices with Bluetooth proxy enabled in use by the bridge |

The bridge stays `UNKNOWN` after startup until the first ESPHome device has registered, and goes `OFFLINE` if none
has registered within 60 seconds.

> **NOTE:** Set backgroundDiscovery to true if you want to automatically add discovered devices to the inbox. If not use
> manual scanning from the inbox.

### Active scanning during discovery

ESPHome proxies scan passively or actively, as set by `scan_parameters: active` of `esp32_ble_tracker`. When openHAB
scans for new Bluetooth devices, e.g. with *Scan* in the inbox, the binding switches proxies that scan passively to
active scanning, so devices also send their scan response, which often holds their name and more service data. When
the scan ends, the proxies are returned to their configured mode. This needs firmware that reports its scanner state
and lets its mode be set; current ESPHome on ESP32 does.

The status page shows each proxy's scanner state and mode. A failed scanner is shown in red and logged as a warning.

### Bluetooth status page

The binding serves a status page of the Bluetooth proxies at `http://<openhab-host>:8080/esphome/bluetooth/`,
modelled on Home Assistant's Bluetooth visualization. In MainUI, the proxy bridge Thing links to it under
*Information → Thing Type*, and its `statusPage` property holds the path. While a proxy bridge exists, the page is
also listed as the *ESPHome Bluetooth* tile under MainUI's *Other apps*: open the panel with the right-most icon at
the top right of the home page.

<img src="bluetooth_status_tile.png" alt="The ESPHome Bluetooth tile in MainUI's Other apps panel" width="250"/>

![Bluetooth status page, visualization](bluetooth_status_visualization.png)

- **Visualization**: a network map with openHAB in the centre, the ESPHome proxies around it and the Bluetooth devices
  they hear. Edges are coloured by RSSI (devices with an openHAB Thing only), connected devices are highlighted, and
  each proxy shows its used and free connection slots. Filter by minimum RSSI, devices with a Thing, or search.
- **Advertisement monitor**: every device heard in the last 10 minutes, with its name, manufacturer, Thing and RSSI
  per proxy.

  ![Bluetooth status page, advertisement monitor](bluetooth_status_advertisements.png)

- **Connection monitor**: the connection slots in use on each proxy, the devices openHAB connected to in the last
  24 hours, and recent connection events (connecting, refused for lack of a free slot, failover, disconnects).
- **Proxies**: connection slots, devices heard and status per ESPHome device.

The page refreshes every 5 seconds. It is read-only and, like other add-on pages, not behind the openHAB login. Its
data is also available as JSON at `/esphome/bluetooth/api/status`. History is kept in memory and starts over when the
binding restarts. The page works on openHAB 4.2 and 5.x.

## Serial proxy support

The binding exposes ESPHome serial proxies through openHAB's serial transport. This allows other bindings that use
the serial transport to communicate with a serial device connected to an ESPHome node over the native API connection.

1. Configure a UART and a `serial_proxy` on the ESPHome device. For example, add the following to your device
   configuration, adjusting the pins, baud rate and port type for your hardware:

```yaml
uart:
  id: device_uart
  tx_pin: GPIO17
  rx_pin: GPIO16
  baud_rate: 9600

serial_proxy:
  name: device-port
  uart_id: device_uart
  port_type: TTL
```

2. Add the ESPHome device as a normal `esphome:device` Thing and bring it online. Serial proxies reported by the
   device are registered automatically; no additional enable setting or separate proxy Thing is required.
3. In the binding that will communicate with the serial device, use an ESPHome URI as its serial port:

```text
esphome://my-device/device-port
```

The URI format is `esphome://<device>[:<api-port>]/<proxy-name-or-index>`:

- `<device>` can be the ESPHome Thing's ID, its configured `deviceId`, the ESPHome device name, or its hostname/IP address.
- `<api-port>` defaults to `6053`. Specify it when the ESPHome Thing uses a different native API port.
- The path selects the proxy by its reported name or zero-based index, for example `esphome://my-device/0`.
  Omitting the path also selects the first proxy. Percent-encode special characters in names (for example,
  `RS485%20port` for `RS485 port`), or use the index. Discovered port identifiers include this encoding automatically.

The consuming binding can set baud rate, data bits, stop bits and parity through the serial transport. RTS/CTS hardware
flow control and RTS/DTR control are supported where the ESPHome hardware and configuration provide them; software
flow control is not supported. Each proxy can be opened by one openHAB consumer at a time. If the ESPHome device
disconnects, its ports are closed and removed until the device reconnects; the consuming binding must reopen the port.

## Streaming logs from ESPHome device to openHAB

As an alternative to manually streaming device logs via ESPHome dashboard, you can have openHAB stream
the device logs directly to openHAB - which will write them using the standard log system.

1. Make sure your ESPHome yaml is configured with a log level that produces the logs you want to see.
   See https://esphome.io/components/logger.html
2. Configure the `deviceLogLevel` parameter on the `thing` configuration. Valid
   values: https://esphome.io/components/logger.html#log-levels
3. The default log level in openHAB is `WARN`, so you need to add a logger named `ESPHOMEDEVICE`with level `INFO` to see
   actual log statements. Either add this to your `log4j.xml` file or use the Karaf console:

```
log:set INFO ESPHOMEDEVICE
```

**or**

```xml

<Loggers>
    ...
    <Logger level="DEBUG" name="ESPHOMEDEVICE"/>
</Loggers>
```

This will produce logs on level `INFO` in the openHAB logs like this:

```
[2024-04-04 15:06:25.822] [boiler] [D][dallas.sensor:143]: 'VV Temp bottom': Got Temperature=21.0°C
[2024-04-04 15:06:25.834] [boiler] [D][sensor:094]: 'VV Temp bottom': Sending state 21.00000 °C with 1 decimals of accuracy
[2024-04-04 15:06:25.850] [boiler] [D][dallas.sensor:143]: 'VV Temp middle': Got Temperature=71.7°C 
[2024-04-04 15:06:25.863] [boiler] [D][sensor:094]: 'VV Temp middle': Sending state 71.68750 °C with 1 decimals of accuracy
```

To redirect device logs to a separate log file, edit your `log4j.xml` file and add the following in the `<Appenders>`
section:

```xml

<RollingFile fileName="${sys:openhab.logdir}/esphomedevice.log"
             filePattern="${sys:openhab.logdir}/esphomedevice.log.%i" name="ESPHOMEDEVICE">
    <PatternLayout pattern="[%d{yyyy-MM-dd HH:mm:ss.SSS}] %m%n"/>
    <Policies>
        <SizeBasedTriggeringPolicy size="32 MB"/>
    </Policies>
</RollingFile>
```

And add the following in the `Loggers` section:

```xml

<Logger additivity="false" level="INFO" name="ESPHOMEDEVICE">
    <AppenderRef ref="ESPHOMEDEVICE"/>
</Logger>
```

## Sending state from openHAB to ESPHome

You can send state to the ESPHome device using the `homeassistant` sensor type. Only `entity_id` field is used.

You can listen for several types of OpenHAB events, default is `ItemStateChangedEvent`. The following are supported:

| entity_id                                  | OH Event listened for         | Item/Thing   |
|--------------------------------------------|-------------------------------|--------------|
| `<whatever>.ItemName`                      | `ItemStateChangedEvent`       | ItemName     | 
| `ItemStateChangedEvent.ItemName`           | `ItemStateChangedEvent`       | ItemName     | 
| `ItemStateEvent.ItemName`                  | `ItemStateEvent`              | ItemName     | 
| `ItemStateUpdatedEvent.ItemName`           | `ItemStateUpdatedEvent`       | ItemName     | 
| `ItemStatePredictedEvent.ItemName`         | `ItemStatePredictedEvent`     | ItemName     | 
| `GroupItemStateChangedEvent.ItemName`      | `GroupItemStateChangedEvent`  | ItemName     | 
| `GroupStateUpdatedEvent.ItemName`          | `GroupStateUpdatedEvent`      | ItemName     | 
| `ThingStatusInfoEvent.my_thing_uid`        | `ThingStatusInfoEvent`        | my:thing:uid | 
| `ThingStatusInfoChangedEvent.my_thing_uid` | `ThingStatusInfoChangedEvent` | my:thing:uid | 

> NOTE: EntityID in HA is case-insensitive - meaning only lowercase is used. Whatever you add in `entity_id` in the
> ESPHome yaml will be converted to lowercase.
> In OH item names are case-sensitive, so you can have 2 items like `MYITEM` and `MyItem`, and we cannot distinguish
> between the 2. Avoid this setup.

> NOTE2: In Thing UIDs, the `:` is replaced with `_`

> NOTE3: For Group events, it is the group state that is sent, not the individual item states.

### Examples

Making state changes to OH temperature sensor available in ESPHome:

```yaml
sensor:
  - platform: homeassistant
    name: "Outside temperature"
    entity_id: ItemStateChangedEvent.MyTemperatureItem
    device_class: temperature
```

Listening for commands sent from OH to some OH item and making it available in ESPHome:

```yaml
binary_sensor:
  - platform: homeassistant
    name: "Flower watering activating"
    entity_id: ItemCommandEvent.WaterValve_Switch
```

Making ESPHome device react when a Thing changes status, ie goes offline/online:

```yaml
text_sensor:
  - platform: homeassistant
    name: "ThingStatusInfoChangedEvent"
    entity_id: ThingStatusInfoChangedEvent.astro_moon_local
```

## Time sync from openHAB

Time sync from your openHAB server is supported using
the [HomeAssistant time source component](https://esphome.io/components/time/homeassistant).

```yaml
time:
  - platform: homeassistant
    id: openhab_time
```

## Actions and Events

To process actions and events sent via
the [Native API Component's actions](https://esphome.io/components/api/#api-actions), the binding adds three new trigger
types accessible via UI rules:

![New Triggers](triggers.png)

Be sure to enable `allowActions` in the Thing configuration so that openHAB will request the device to send events.
The event object has `getData`, `getDataTemplate`, and `getVariables` methods to access the appropriate information for
action and event events.
For tag scanned events, the event's payload is the tag ID.
The event's source will be of the form `no.seime.openhab.binding.openhab$<device_id>`, where device_id is the ESPHome
device ID that sent the event.

Unfortunately, these triggers are not available from Rules DSL, but some other openHAB automation languages may support
setting triggers based on any event sent through
the [event bus](https://www.openhab.org/docs/developer/utils/events.html).
To listen for these events, they look like this:

| ESPHome Action              | Topic                             | Event Type                | Payload                                                                |
|-----------------------------|-----------------------------------|---------------------------|------------------------------------------------------------------------|
| `homeassistant.action`      | `openhab/esphome/action/<action>` | `esphome.ActionEvent`     | JSON object with "data", "data_template", and "variables" sub-objects. |
| `homeassistant.event`       | `openhab/esphome/event/<event>`   | `esphome.EventEvent`      | JSON object with "data", "data_template", and "variables" sub-objects. |
| `homeassistant.tag_scanned` | `openhab/esphome/tag_scanned`     | `esphome.TagScannedEvent` | The tag id.                                                            |

For JRuby, use the [
`event` trigger](https://openhab.github.io/openhab-jruby/main/OpenHAB/DSL/Rules/BuilderDSL.html#event-instance_method).
For Python Scripting, use [
`GenericEventTrigger`](https://www.openhab.org/addons/automation/pythonscripting/#module-openhab-triggers).

### Calling device actions

[User-defined actions](https://esphome.io/components/api/#api-actions) on the device are exposed as `Thing` actions
and can be executed from rules, from the REST API, or from the Thing's Actions page in MainUI (openHAB 4.3 and newer;
openHAB 4.2 has no such page).
All actions of a device, including the [firmware upgrade](#firmware-upgrade-support), are in the scope `esphome`, and
each device action is a method named after the action in lowerCamelCase. If that name is already taken, for example
by a device action named `upgrade_firmware`, `Device` is appended (`upgradeFirmwareDevice`).
For example, an action named `reset_filter_pressure_alert` is called like this:

```java
val actions = getActions("esphome", "esphome:device:mydevice")
actions.resetFilterPressureAlert()
actions.upgradeFirmware()
```

> Note: Earlier versions used a separate scope for each action (`esphome-reset_filter_pressure_alert`,
> `esphome-firmware-upgrade`). Most of these could not be executed from MainUI, and rules using them must be updated.

## Firmware upgrade support

The binding can now trigger firmware updates via a `Thing` action.

It finds the latest firmware version by checking https://github.com/esphome/esphome/releases/latest at startup
and every 24 hours.

2 channels are automatically added to each thing:

- `latestFirmwareVersion` (`String`) which contains the latest firmware version.
- `firmwareUpdateAvailable` (`Contact`) where `OPEN` indicates a newer esphome version is available

The following configuration must be in place for firmware **upgrade** to work:

1. Set the `Thing` configuration parameter `configFileFullPath` to the fully qualified path of the esphome yaml file.
2. In the addon/binding configuration, add the fully qualified path to `esphome` binary. Parameter is
   `esphomeExecutable`
   if not done via MainUI
3. Similarly, add the command to run to upgrade your local installation of esphome to the latest version. For Homebrew (
   MacOS) this could be `brew upgrade esphome`. Parameter is `esphomeUpgradeExecutable` if not done via MainUI.

> Note: Point 2 and 3 really depend on what OS your machine is running and whether Docker is involved or not. If you get
> it working, feel free to add an example section below for your OS and Docker setup.

> Note2: The upgrade process runs even if the device is running the latest esphome version available.

### ESPHome `update` entities

Devices with an ESPHome [`update`](https://esphome.io/components/update/) entity (for example the Home Assistant Voice
PE, which checks a firmware manifest) get these channels for each entity, prefixed with the entity name:

- `update_available` (`Contact`): `OPEN` when the device reports a latest version that differs from the current one
- `current_version`, `latest_version` (`String`)
- `in_progress` (`Switch`) and `progress` (`Number:Dimensionless`, percent) while an update is installing
- `title`, `release_summary`, `release_url` (`String`): release information, if the device provides it
- `command` (`String`): send `CHECK` to look for a new version, or `UPDATE` to install it on the device

Unlike the `Thing` action above, these updates are performed by the device itself; no local ESPHome installation is
needed.

## Limitations

Most entity types and functions are now supported. However, there are some limitations:

The following entity types are **not** yet supported (please submit a PR of file a feature request!)

- `camera`
- `voice` - See PR

- `light` - not all modes are supported. Please create a PR if you need a specific mode.
- `radio_frequency` - only `infrared` entities of the IR/RF proxy are supported.

### Device Builder discovery

Add an **ESPHome Device Builder** thing and set `url` to the dashboard base URL
(for example `http://192.168.1.10:6052/`). Include any reverse proxy path prefix.
For a dashboard with authentication enabled, set `username` and `password`.
The URL must provide direct access to the dashboard API; a Home Assistant ingress
page requiring a browser session is not suitable.

The binding scans on startup and every five minutes by default. Set `scanInterval`
in seconds on the Device Builder thing to change the interval, or set it to `0` to
disable automatic scans. You can also start discovery from the inbox. For each
configured device with a native `api`, it reads the resolved configuration,
including substitutions, packages and secrets, and fills in the device address,
API port and encryption key. It enables `allowActions` when the configuration
contains outgoing Home Assistant actions, events or tag scans, or Home Assistant
control entities. It also automatically enables `enableBluetoothProxy` when the
resolved configuration contains a `bluetooth_proxy` component.

Device Builder and mDNS discovery use the same `deviceId` representation property
and thing UID, so they share one inbox entry. Later mDNS announcements preserve
the additional settings already found in that entry. Discovery populates inbox
entries; it does not change the configuration of devices already added as things.
