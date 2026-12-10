package no.seime.openhab.binding.esphome.devicetest;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.io.File;

import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.ChannelUID;

public class AlarmControlPanelDeviceTest extends AbstractESPHomeDeviceTest {

    @Override
    protected File getEspDeviceConfigurationYamlFileName() {
        return new File("src/test/resources/device_configurations/alarm_control_panel.yaml");
    }

    @Test
    public void testAlarmControlPanel() {
        thingHandler.initialize();
        await().until(() -> thingHandler.isInterrogated());

        // state, command + 2 for firmware
        assertEquals(4, thingHandler.getDynamicChannels().size());

        ChannelUID state = new ChannelUID(thing.getUID(), "alarm#state");
        ChannelUID command = new ChannelUID(thing.getUID(), "alarm#command");

        verify(thingHandlerCallback, timeout(5000)).stateUpdated(eq(state), eq(new StringType("DISARMED")));

        // arming does not need a code on this panel
        thingHandler.handleCommand(command, new StringType("ARM_AWAY"));
        verify(thingHandlerCallback, timeout(5000)).stateUpdated(eq(state), eq(new StringType("ARMED_AWAY")));

        // disarming without the code is refused by the panel
        clearInvocations(thingHandlerCallback);
        thingHandler.handleCommand(command, new StringType("DISARM"));
        verify(thingHandlerCallback, after(2000).never()).stateUpdated(eq(state), eq(new StringType("DISARMED")));

        thingHandler.handleCommand(command, new StringType("DISARM:1234"));
        verify(thingHandlerCallback, timeout(5000)).stateUpdated(eq(state), eq(new StringType("DISARMED")));

        thingHandler.dispose();
    }
}
