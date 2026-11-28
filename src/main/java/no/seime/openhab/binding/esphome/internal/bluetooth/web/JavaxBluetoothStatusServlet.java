package no.seime.openhab.binding.esphome.internal.bluetooth.web;

import java.io.IOException;

import javax.servlet.Servlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.thing.ThingRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Serves the {@link BluetoothStatusPage} on openHAB 4.x (OSGi HTTP Whiteboard, javax.servlet). On openHAB 5.x nothing
 * tracks
 * {@code javax.servlet.Servlet} services, so this class is never loaded there.
 */
@NonNullByDefault
@Component(service = Servlet.class, property = {
        "osgi.http.whiteboard.servlet.name=" + BluetoothStatusPage.SERVLET_NAME,
        "osgi.http.whiteboard.servlet.pattern=" + BluetoothStatusPage.SERVLET_PATTERN })
public class JavaxBluetoothStatusServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    private final transient BluetoothStatusPage page;

    @Activate
    public JavaxBluetoothStatusServlet(@Reference ThingRegistry thingRegistry) {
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
