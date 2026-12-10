package io.vtz.apitest.domain.mock;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StopModeTest {
    @Test
    void absentOrBlankValueSelectsFast() {
        assertEquals(StopMode.FAST, StopMode.parse(null));
        assertEquals(StopMode.FAST, StopMode.parse("  "));
    }

    @Test
    void parsesKnownValuesIgnoringCaseAndWhitespace() {
        assertEquals(StopMode.FAST, StopMode.parse("fast"));
        assertEquals(StopMode.WAIT, StopMode.parse(" Wait "));
    }

    @Test
    void rejectsUnknownValueInsteadOfFallingBack() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> StopMode.parse("slow"));

        assertEquals("unknown mock stop mode 'slow', expected 'fast' or 'wait'", error.getMessage());
    }
}
