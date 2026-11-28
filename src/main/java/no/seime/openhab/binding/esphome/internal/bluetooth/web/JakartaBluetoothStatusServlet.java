package no.seime.openhab.binding.esphome.internal.bluetooth.web;

import java.io.IOException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.thing.ThingRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import jakarta.servlet.Servlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Serves the {@link BluetoothStatusPage} on openHAB 5.x (Jakarta Servlet Whiteboard). On openHAB 4.x nothing tracks
 * {@code jakarta.servlet.Servlet} services, so this class is never loaded there.
 */
@NonNullByDefault
@Component(service = Servlet.class, property = {
        "osgi.http.whiteboard.servlet.name=" + BluetoothStatusPage.SERVLET_NAME,
        "osgi.http.whiteboard.servlet.pattern=" + BluetoothStatusPage.SERVLET_PATTERN })
public class JakartaBluetoothStatusServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    private final transient BluetoothStatusPage page;

    @Activate
    public JakartaBluetoothStatusServlet(@Reference ThingRegistry thingRegistry) {
        this.page = new BluetoothStatusPage(thingRegistry);
    }

    @Override
    protected void service(@Nullable HttpServletRequest request, @Nullable HttpServletResponse response)
            throws IOException {
        if (request == null || response == null) {
            return;
        }
        String method = request.getMethod();
        BluetoothStatusPage.Response result = page.handle(method == null ? "" : method, request.getPathInfo());
        response.setHeader("Cache-Control", "no-store");
        if (result.status() == HttpServletResponse.SC_METHOD_NOT_ALLOWED) {
            response.setHeader("Allow", "GET");
        }
        if (!result.location().isEmpty()) {
            response.sendRedirect(result.location());
        } else if (result.contentType().isEmpty()) {
            response.sendError(result.status());
        } else {
            response.setStatus(result.status());
            response.setContentType(result.contentType());
            response.getOutputStream().write(result.body());
        }
    }
}
