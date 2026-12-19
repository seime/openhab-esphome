package no.seime.openhab.binding.esphome.devicetest;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import java.io.File;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.automation.annotation.RuleAction;
import org.openhab.core.thing.binding.ThingActions;
import org.openhab.core.thing.binding.ThingActionsScope;
import org.osgi.framework.ServiceRegistration;

public class ThingActionEsphomeDeviceTest extends AbstractESPHomeDeviceTest {

    protected File getEspDeviceConfigurationYamlFileName() {
        return new File("src/test/resources/device_configurations/thing_action.yaml");
    }

    @Test
    public void testThingAction() {

        doReturn(mock(ServiceRegistration.class)).when(bundleContext).registerService(eq(ThingActions.class),
                any(ThingActions.class), any());

        thingHandler.initialize();
        await().until(() -> thingHandler.isInterrogated());

        assertEquals(2, thingHandler.getDynamicChannels().size());

        // All actions of the device are registered as one instance in the "esphome" scope
        ArgumentCaptor<ThingActions> captor = ArgumentCaptor.forClass(ThingActions.class);
        verify(bundleContext, times(1)).registerService(eq(ThingActions.class), captor.capture(), any());

        ThingActions actions = captor.getValue();
        assertEquals("esphome", actions.getClass().getAnnotation(ThingActionsScope.class).name());
        assertEquals(Set.of("upgradeFirmware", "snakeCaseAction", "simpleAction"),
                Arrays.stream(actions.getClass().getDeclaredMethods())
                        .filter(m -> m.isAnnotationPresent(RuleAction.class)).map(Method::getName)
                        .collect(Collectors.toSet()));

        thingHandler.dispose();
    }
}
