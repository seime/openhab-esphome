package no.seime.openhab.binding.esphome.internal.handler.action;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.openhab.core.automation.annotation.ActionOutputs;
import org.openhab.core.automation.annotation.RuleAction;
import org.openhab.core.thing.binding.ThingActionsScope;

import io.esphome.api.ExecuteServiceRequest;
import io.esphome.api.ListEntitiesServicesArgument;
import io.esphome.api.ListEntitiesServicesResponse;
import io.esphome.api.ServiceArgType;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

public class DynamicThingActionsGeneratorTest {

    // The route MainUI uses to execute thing actions, POST /rest/actions/{thingUID}/{actionUid}, in openHAB core's
    // ThingActionsResource. Action UIDs that don't match get a bare 404. 4.2 UIDs have no "#hash" suffix.
    private static final Pattern ROUTE_4_2 = Pattern.compile("[a-zA-Z0-9]+\\.[a-zA-Z0-9]+");
    private static final Pattern ROUTE_4_3_TO_5_2 = Pattern
            .compile("[a-zA-Z0-9]+(\\-[a-zA-Z0-9]+)?\\.[a-zA-Z0-9]+(%23[A-Fa-f0-9]+)?");
    private static final Pattern ROUTE_5_3 = Pattern
            .compile("[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)*(?:\\.[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)*)+(?:%23[A-Fa-f0-9]+)?");
    private static final String HASH = "%23d41d8cd98f00b204e9800998ecf8427e";

    private final ESPHomeHandler handler = Mockito.mock(ESPHomeHandler.class);

    private ESPHomeThingActions generate(ListEntitiesServicesResponse... actions) throws Exception {
        return DynamicThingActionsGenerator.generateThingActions(List.of(actions), handler,
                new ClassLoader(getClass().getClassLoader()) {
                });
    }

    private static ListEntitiesServicesResponse action(int key, String name, ListEntitiesServicesArgument... args) {
        return ListEntitiesServicesResponse.newBuilder().setKey(key).setName(name).addAllArgs(Arrays.asList(args))
                .build();
    }

    private ExecuteServiceRequest sentRequest() {
        ArgumentCaptor<ExecuteServiceRequest> captor = ArgumentCaptor.forClass(ExecuteServiceRequest.class);
        Mockito.verify(handler).executeAPIAction(captor.capture());
        return captor.getValue();
    }

    private static Set<String> ruleActionMethodNames(Object actions) {
        return Arrays.stream(actions.getClass().getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(RuleAction.class)).map(Method::getName).collect(Collectors.toSet());
    }

    private static void assertExecutableFromMainUI(Object actions) {
        String scope = actions.getClass().getAnnotation(ThingActionsScope.class).name();
        for (String method : ruleActionMethodNames(actions)) {
            String uid = scope + "." + method;
            assertTrue(ROUTE_4_2.matcher(uid).matches(), uid);
            assertTrue(ROUTE_4_3_TO_5_2.matcher(uid + HASH).matches(), uid);
            assertTrue(ROUTE_5_3.matcher(uid + HASH).matches(), uid);
        }
    }

    @Test
    public void allActionsShareOneScopeExecutableFromMainUIOnAllSupportedVersions() throws Exception {
        ESPHomeThingActions actions = generate(
                action(42, "reset_filter_pressure_alert",
                        ListEntitiesServicesArgument.newBuilder().setName("threshold")
                                .setType(ServiceArgType.SERVICE_ARG_TYPE_FLOAT).build()),
                action(43, "calibrate_pressure_readings"));

        assertEquals(ESPHomeThingActions.SCOPE, actions.getClass().getAnnotation(ThingActionsScope.class).name());

        // openHAB only sees declared methods, so the firmware upgrade must be redeclared with its annotations
        assertEquals(Set.of("upgradeFirmware", "resetFilterPressureAlert", "calibratePressureReadings"),
                ruleActionMethodNames(actions));
        assertNotNull(actions.getClass().getDeclaredMethod("upgradeFirmware").getAnnotation(ActionOutputs.class));
        assertExecutableFromMainUI(actions);

        actions.getClass().getDeclaredMethod("resetFilterPressureAlert", Float.class).invoke(actions, 1.5f);

        ExecuteServiceRequest request = sentRequest();
        assertEquals(42, request.getKey());
        assertEquals(1.5f, request.getArgs(0).getFloat(), 0.0001f);
    }

    @Test
    public void deviceActionNamedLikeExistingMethodGetsSuffix() throws Exception {
        ESPHomeThingActions actions = generate(action(7, "upgrade_firmware"), action(8, "get_thing_handler"));

        assertEquals(Set.of("upgradeFirmware", "upgradeFirmwareDevice", "getThingHandlerDevice"),
                ruleActionMethodNames(actions));

        actions.getClass().getDeclaredMethod("upgradeFirmwareDevice").invoke(actions);
        assertEquals(7, sentRequest().getKey());
    }

    @Test
    public void uniqueMethodName() {
        Set<String> used = new HashSet<>(Set.of("upgradeFirmware"));
        assertEquals("resetAlert", DynamicThingActionsGenerator.uniqueMethodName("reset_alert", used));
        assertEquals("upgradeFirmwareDevice", DynamicThingActionsGenerator.uniqueMethodName("upgrade_firmware", used));
        assertEquals("upgradeFirmwareDevice2", DynamicThingActionsGenerator.uniqueMethodName("upgrade_firmware", used));
        assertTrue(used.containsAll(List.of("resetAlert", "upgradeFirmwareDevice", "upgradeFirmwareDevice2")));
    }

    @Test
    public void deviceWithoutActionsUsesBaseClass() {
        ESPHomeThingActions actions = new ESPHomeThingActions(handler);
        assertEquals(ESPHomeThingActions.SCOPE, actions.getClass().getAnnotation(ThingActionsScope.class).name());
        assertEquals(Set.of("upgradeFirmware"), ruleActionMethodNames(actions));
        assertExecutableFromMainUI(actions);
    }
}
