package no.seime.openhab.binding.esphome.internal.handler.action;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.openhab.core.automation.annotation.RuleAction;
import org.openhab.core.thing.binding.ThingActionsScope;

import io.esphome.api.ExecuteServiceRequest;
import io.esphome.api.ListEntitiesServicesArgument;
import io.esphome.api.ListEntitiesServicesResponse;
import io.esphome.api.ServiceArgType;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

public class DynamicThingActionsGeneratorTest {

    // Copied from openHAB core ThingActionsResource.ACTION_UID_PATH_REGEX (5.3): the REST route used by MainUI to
    // execute thing actions. Action UIDs that do not match get a bare 404.
    private static final Pattern ACTION_UID_PATH_REGEX = Pattern
            .compile("[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)*(?:\\.[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)*)+(?:%23[A-Fa-f0-9]+)?");

    @Test
    public void generatedActionIsExecutableViaRestAndPassesArguments() throws Exception {
        ListEntitiesServicesResponse rsp = ListEntitiesServicesResponse.newBuilder().setKey(42)
                .setName("reset_filter_pressure_alert").addArgs(ListEntitiesServicesArgument.newBuilder()
                        .setName("threshold").setType(ServiceArgType.SERVICE_ARG_TYPE_FLOAT))
                .build();

        AbstractESPHomeThingAction action = DynamicThingActionsGenerator.generateDynamicThingAction(rsp,
                new ClassLoader(getClass().getClassLoader()) {
                });
        action.setListEntitiesServicesResponse(rsp);
        ESPHomeHandler handler = Mockito.mock(ESPHomeHandler.class);
        action.setThingHandler(handler);

        String scope = action.getClass().getAnnotation(ThingActionsScope.class).name();
        assertEquals("esphome-reset-filter-pressure-alert", scope);

        Method method = action.getClass().getDeclaredMethod("resetFilterPressureAlert", Float.class);
        assertTrue(method.isAnnotationPresent(RuleAction.class));
        String actionUid = scope + "." + method.getName() + "%23d41d8cd98f00b204e9800998ecf8427e";
        assertTrue(ACTION_UID_PATH_REGEX.matcher(actionUid).matches(), actionUid);

        method.invoke(action, 1.5f);

        ArgumentCaptor<ExecuteServiceRequest> captor = ArgumentCaptor.forClass(ExecuteServiceRequest.class);
        Mockito.verify(handler).executeAPIAction(captor.capture());
        assertEquals(42, captor.getValue().getKey());
        assertEquals(1.5f, captor.getValue().getArgs(0).getFloat(), 0.0001f);
    }

    @Test
    public void deviceActionNamedLikeBuiltInActionGetsDistinctScope() throws Exception {
        ListEntitiesServicesResponse rsp = ListEntitiesServicesResponse.newBuilder().setKey(7)
                .setName("firmware_upgrade").build();

        AbstractESPHomeThingAction action = DynamicThingActionsGenerator.generateDynamicThingAction(rsp,
                new ClassLoader(getClass().getClassLoader()) {
                });

        String scope = action.getClass().getAnnotation(ThingActionsScope.class).name();
        assertEquals("esphome-firmware-upgrade-device", scope);
        assertNotEquals(FirmwareUpgradeAction.class.getAnnotation(ThingActionsScope.class).name(), scope);
        assertTrue(ACTION_UID_PATH_REGEX.matcher(scope + ".firmwareUpgrade").matches());
    }
}
