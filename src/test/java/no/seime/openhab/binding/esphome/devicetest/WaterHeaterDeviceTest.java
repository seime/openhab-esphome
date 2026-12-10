package no.seime.openhab.binding.esphome.devicetest;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.io.File;

import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.thing.ChannelUID;

public class WaterHeaterDeviceTest extends AbstractESPHomeDeviceTest {

    @Override
    protected File getEspDeviceConfigurationYamlFileName() {
        return new File("src/test/resources/device_configurations/water_heater.yaml");
    }

    private ChannelUID channel(String field) {
        return new ChannelUID(thing.getUID(), "boiler#" + field);
    }

    @Test
    public void testWaterHeater() {
        thingHandler.initialize();
        await().until(() -> thingHandler.isInterrogated());

        // current temperature, target temperature, mode, away, power + 2 for firmware
        assertEquals(7, thingHandler.getDynamicChannels().size());

        verify(thingHandlerCallback, timeout(5000)).stateUpdated(eq(channel("current_temperature")),
                eq(new QuantityType<>(55.5, SIUnits.CELSIUS)));
        verify(thingHandlerCallback, timeout(5000)).stateUpdated(eq(channel("target_temperature")),
                eq(new QuantityType<>(60, SIUnits.CELSIUS)));
        verify(thingHandlerCallback, timeout(5000)).stateUpdated(eq(channel("on")), eq(OnOffType.ON));
        verify(thingHandlerCallback, timeout(5000)).stateUpdated(eq(channel("away")), eq(OnOffType.OFF));

        thingHandler.handleCommand(channel("mode"), new StringType("PERFORMANCE"));
        verify(thingHandlerCallback, timeout(5000)).stateUpdated(eq(channel("mode")),
                eq(new StringType("PERFORMANCE")));

        thingHandler.handleCommand(channel("target_temperature"), new QuantityType<>(65, SIUnits.CELSIUS));
        verify(thingHandlerCallback, timeout(5000)).stateUpdated(eq(channel("target_temperature")),
                eq(new QuantityType<>(65, SIUnits.CELSIUS)));

        thingHandler.dispose();
    }
}
