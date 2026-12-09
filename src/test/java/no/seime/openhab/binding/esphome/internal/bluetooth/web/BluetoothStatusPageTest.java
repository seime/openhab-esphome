package no.seime.openhab.binding.esphome.internal.bluetooth.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.bluetooth.ESPHomeBluetoothProxyHandler;
import no.seime.openhab.binding.esphome.internal.bluetooth.ProxyStatusSnapshot;

public class BluetoothStatusPageTest {

    private final ThingRegistry thingRegistry = mock(ThingRegistry.class);
    private final BluetoothStatusPage page = new BluetoothStatusPage(thingRegistry);

    @BeforeEach
    void setUp() {
        when(thingRegistry.stream()).thenAnswer(invocation -> Stream.empty());
    }

    private static String body(BluetoothStatusPage.Response response) {
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    @Test
    void servesThePage() {
        BluetoothStatusPage.Response response = page.handle("GET", "/");

        assertEquals(200, response.status());
        assertTrue(response.contentType().startsWith("text/html"));
        assertTrue(body(response).contains("ESPHome Bluetooth"));
    }

    @Test
    void servesTheTileImage() {
        BluetoothStatusPage.Response response = page.handle("GET", "/tile.svg");

        assertEquals(200, response.status());
        assertEquals("image/svg+xml", response.contentType());
        assertTrue(body(response).startsWith("<svg"));
        assertEquals(BluetoothStatusPage.PATH + "/tile.svg", BluetoothStatusPage.TILE_IMAGE_URL);
    }

    @Test
    void redirectsTheBarePathToTrailingSlash() {
        BluetoothStatusPage.Response response = page.handle("GET", null);

        assertEquals(302, response.status());
        assertEquals(BluetoothStatusPage.PATH + "/", response.location());
    }

    @Test
    void rejectsOtherMethods() {
        assertEquals(405, page.handle("POST", BluetoothStatusPage.STATUS_PATH).status());
    }

    @Test
    void unknownPathIsNotFound() {
        assertEquals(404, page.handle("GET", "/nope").status());
    }

    @Test
    void statusIsJsonOfAllProxyBridges() {
        Thing proxyThing = mock(Thing.class);
        when(proxyThing.getThingTypeUID()).thenReturn(BindingConstants.THING_TYPE_BLE_PROXY);
        ESPHomeBluetoothProxyHandler proxy = mock(ESPHomeBluetoothProxyHandler.class);
        when(proxyThing.getHandler()).thenReturn(proxy);
        when(proxy.getStatusSnapshot())
                .thenReturn(new ProxyStatusSnapshot("bluetooth:esphome:proxy", "Proxy", "ONLINE", 1L,
                        java.util.List.of(new ProxyStatusSnapshot.EspStatus("esphome:device:a", "A <b>", "ONLINE", true,
                                2, 3, 5L, java.util.List.of("E4:85:01:04:25:9B"), 7, "running", "active", "passive")),
                        java.util.List.of(), java.util.List.of(), java.util.List.of()));
        when(thingRegistry.stream()).thenAnswer(invocation -> Stream.of(proxyThing));

        BluetoothStatusPage.Response response = page.handle("GET", BluetoothStatusPage.STATUS_PATH);

        assertEquals(200, response.status());
        assertTrue(response.contentType().startsWith("application/json"));
        JsonArray proxies = JsonParser.parseString(body(response)).getAsJsonArray();
        JsonObject esp = proxies.get(0).getAsJsonObject().getAsJsonArray("esps").get(0).getAsJsonObject();
        assertEquals("A <b>", esp.get("label").getAsString(), "text is passed as is; the page escapes it");
        assertEquals(2, esp.get("freeSlots").getAsInt());
        assertEquals("E4:85:01:04:25:9B", esp.getAsJsonArray("allocated").get(0).getAsString());
        assertEquals("running", esp.get("scannerState").getAsString());
        assertEquals("active", esp.get("scannerMode").getAsString());
    }
}
