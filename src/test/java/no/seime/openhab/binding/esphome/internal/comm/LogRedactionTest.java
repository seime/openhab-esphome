package no.seime.openhab.binding.esphome.internal.comm;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import com.google.protobuf.ByteString;

import io.esphome.api.AlarmControlPanelCommandRequest;
import io.esphome.api.AlarmControlPanelStateCommand;
import io.esphome.api.NoiseEncryptionSetKeyRequest;
import io.esphome.api.SwitchCommandRequest;

class LogRedactionTest {

    @Test
    void alarmCodeIsRedacted() {
        String text = LogRedaction.describe(AlarmControlPanelCommandRequest.newBuilder().setKey(4)
                .setCommand(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_ARM_AWAY).setCode("1234").build());
        assertFalse(text.contains("1234"), text);
        assertTrue(text.contains(LogRedaction.REDACTED), text);
        assertTrue(text.contains("ALARM_CONTROL_PANEL_ARM_AWAY"), text);
    }

    @Test
    void alarmCommandWithoutCodeIsUnchanged() {
        String text = LogRedaction.describe(AlarmControlPanelCommandRequest.newBuilder().setKey(4)
                .setCommand(AlarmControlPanelStateCommand.ALARM_CONTROL_PANEL_ARM_AWAY).build());
        assertFalse(text.contains(LogRedaction.REDACTED), text);
    }

    @Test
    void encryptionKeyIsRedacted() {
        assertEquals(LogRedaction.REDACTED, LogRedaction
                .describe(NoiseEncryptionSetKeyRequest.newBuilder().setKey(ByteString.copyFromUtf8("secret")).build()));
    }

    @Test
    void otherMessagesAreUnchanged() {
        SwitchCommandRequest message = SwitchCommandRequest.newBuilder().setKey(1).setState(true).build();
        assertEquals(message.toString().trim(), LogRedaction.describe(message));
    }
}
