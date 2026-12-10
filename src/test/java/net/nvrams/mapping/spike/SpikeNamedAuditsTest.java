package net.nvrams.mapping.spike;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The externally licensed projection is not bundled in the MIT repository.
 * Full positive-path schema parity is covered by the separate offline harness. */
class SpikeNamedAuditsTest {
  @Test
  void refusesMissingOrUnreviewedSchema() {
    assertThrows(IOException.class, () -> SpikeNamedAudits.load(null));
    assertThrows(IOException.class, () -> SpikeNamedAudits.load(new byte[0]));
    assertThrows(IOException.class, () -> SpikeNamedAudits.load("PinRead-named-schema-v1\n".getBytes(StandardCharsets.UTF_8)));
  }
}
