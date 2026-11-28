package no.seime.openhab.binding.esphome.internal.bluetooth.web;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.thing.ThingRegistry;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import no.seime.openhab.binding.esphome.internal.BindingConstants;
import no.seime.openhab.binding.esphome.internal.bluetooth.ESPHomeBluetoothProxyHandler;
import no.seime.openhab.binding.esphome.internal.bluetooth.ProxyStatusSnapshot;

/**
 * Read-only status page of the ESPHome Bluetooth proxies: connection slots per ESP, devices in range with their
 * signal strength per ESP, and recent connections. The page is served at {@value #PATH}/, its data as JSON at
 * {@value #PATH}{@value #STATUS_PATH}. Like other add-on pages it is not behind the openHAB login, so it only reads.
 *
 * <p>
 * Independent of the servlet API: openHAB 4.x serves {@code javax.servlet} and 5.x {@code jakarta.servlet}, so
 * {@link JavaxBluetoothStatusServlet} and {@link JakartaBluetoothStatusServlet} only adapt this class.
 */
@NonNullByDefault
public class BluetoothStatusPage {

    public static final String PATH = "/esphome/bluetooth";
    /** Whiteboard property values shared by both servlets. */
    public static final String SERVLET_NAME = "ESPHome Bluetooth status";
    public static final String SERVLET_PATTERN = PATH + "/*";

    static final String STATUS_PATH = "/api/status";
    private static final String PAGE_RESOURCE = "/web/bluetooth/index.html";

    /**
     * What to send back.
     *
     * @param status HTTP status
     * @param contentType content type, or empty for none
     * @param body response body
     * @param location redirect target, or empty
     */
    public record Response(int status, String contentType, byte[] body, String location) {
        static Response error(int status) {
            return new Response(status, "", new byte[0], "");
        }
    }

    private final ThingRegistry thingRegistry;
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().create();

    public BluetoothStatusPage(ThingRegistry thingRegistry) {
        this.thingRegistry = thingRegistry;
    }

    /**
     * Handles a request.
     *
     * @param method HTTP method
     * @param pathInfo path below {@value #PATH}, or {@code null} for the servlet path itself
     * @return the response
     */
    public Response handle(String method, @Nullable String pathInfo) {
        if (!"GET".equals(method)) {
            return Response.error(405);
        }
        if (pathInfo == null || pathInfo.isEmpty()) {
            // without the trailing slash relative links on the page would resolve against /esphome
            return new Response(302, "", new byte[0], PATH + "/");
        }
        if ("/".equals(pathInfo) || "/index.html".equals(pathInfo)) {
            return page();
        }
        if (STATUS_PATH.equals(pathInfo)) {
            return new Response(200, "application/json;charset=utf-8",
                    gson.toJson(snapshots()).getBytes(StandardCharsets.UTF_8), "");
        }
        return Response.error(404);
    }

    private Response page() {
        try (InputStream page = BluetoothStatusPage.class.getResourceAsStream(PAGE_RESOURCE)) {
            if (page == null) {
                return Response.error(404);
            }
            return new Response(200, "text/html;charset=utf-8", page.readAllBytes(), "");
        } catch (IOException e) {
            return Response.error(500);
        }
    }

    /**
     * @return the snapshots of all initialized ESPHome Bluetooth proxy bridges
     */
    List<ProxyStatusSnapshot> snapshots() {
        return thingRegistry.stream()
                .filter(thing -> BindingConstants.THING_TYPE_BLE_PROXY.equals(thing.getThingTypeUID()))
                .map(thing -> thing.getHandler()).filter(ESPHomeBluetoothProxyHandler.class::isInstance)
                .map(handler -> ((ESPHomeBluetoothProxyHandler) handler).getStatusSnapshot()).toList();
    }
}
