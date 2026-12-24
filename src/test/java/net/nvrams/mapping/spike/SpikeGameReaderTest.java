package net.nvrams.mapping.spike;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static net.nvrams.mapping.spike.SpikeGameReader.*;

/** Tests use existing public and byte-generated synthetic fixtures; no cabinet files are added. */
class SpikeGameReaderTest {
  private record Fixture(String sha256, int records, int auditGeneration, int pinGeneration,
                         int scoreWidth, long completed, long cumulative, String status, Long score) {}

  private static final Map<String, Fixture> FIXTURES = Map.of(
      "kiss15_141", new Fixture("dc91d2d9a6178094ca3e786c219fff484c8a28042f69fbb63221785745a4578f", 200,0,0,64,0,0,"no_completed_results_observed",null),
      "gbust_117", new Fixture("37f57efda5d9e2948ed5fb51f87f37433216dface10accfd0a9f3853fcf1addb",190,1,2,0,0,0,"no_completed_results_observed",null),
      "gbust_117h", new Fixture("25d780ffef8f2f11caa139804fc1ab558c52c63fb157e6b3443d61539929724b",190,18,9,0,4,90756680,"reconciled_history_candidate",32044690L),
      "got_137", new Fixture("16c5356794b77cf39bb0ce6cff16380e01a17ebc68205ed4e60ad6fb936c067f",193,1,2,64,0,0,"no_completed_results_observed",null),
      "got_137h", new Fixture("b24f60a41558f33ba538c3bd5dc292fa5de7ccae47c06d630002129cd5a89c29",206,36,15,64,4,271945480,"reconciled_history_candidate",115122980L),
      "wnbjm_155", new Fixture("2466be66161e60f4484e7c669d480eb781ceed5f64e04c01881983431ea044c7",99,2,2,32,5,5350,"raw_observation_only",null),
      "pabst_101", new Fixture("7cb47b6a0ca40debb01ddfe15082a6b89e81d05bf5a93d53ebb13072467cd92f",99,0,0,32,0,0,"no_completed_results_observed",null));

  private byte[] fixture(String rom) throws Exception {
    byte[] data = Files.readAllBytes(Path.of("nvrams", rom + ".nv"));
    assertEquals(FIXTURES.get(rom).sha256(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)), rom);
    return data;
  }

  @Test
  void publicFixturesAndConservativeDecisions() throws Exception {
    for (var entry : FIXTURES.entrySet()) {
      String rom = entry.getKey(); Fixture f = entry.getValue();
      Snapshot s = read(fixture(rom), rom);
      assertEquals(f.records(), s.audit().latest().records().size(), rom);
      assertEquals(f.auditGeneration(), s.audit().latestNumber(), rom);
      assertEquals(f.pinGeneration(), s.latestNumber(), rom);
      assertEquals(f.scoreWidth(), s.scoreWidthBits(), rom);
      assertEquals(f.completed(), s.latest().completedPlayers(), rom);
      assertEquals(BigInteger.valueOf(f.cumulative()), s.latest().cumulativeScore(), rom);
      assertEquals(0L, hist(s).pendingSlots(), rom);
      assertEquals(f.completed(), hist(s).scoreHistogram(), rom);
      assertEquals(f.completed(), hist(s).durationHistogram(), rom);
      Inspection result = inspect(s);
      assertEquals(f.status(), result.status(), rom);
      assertFalse(s.achievementEligible(), rom);
      if (f.score() == null) assertNull(result.result(), rom);
      else {
        assertEquals(List.of(BigInteger.valueOf(f.score())), result.result().scoresByRomSlot(), rom);
        assertFalse(result.result().achievementEligible(), rom);
        assertFalse(result.result().playerIdentityVerified(), rom);
        assertFalse(result.result().individualAuditAttribution(), rom);
      }
    }
  }

  @Test
  void allWrongRomClaimsFail() throws Exception {
    int count = 0;
    for (String actual : FIXTURES.keySet()) {
      byte[] data = fixture(actual);
      for (String claimed : supportedRoms()) {
        if (claimed.equals(actual)) continue;
        assertThrows(IOException.class, () -> read(data, claimed), actual + " as " + claimed);
        count++;
      }
    }
    assertEquals(FIXTURES.size() * (supportedRoms().size() - 1), count);
  }

  @Test
  void primusSyntheticProfileIsReadWithoutRomAliasing() throws Exception {
    try (var resource = getClass().getResourceAsStream("/spike/primus-synthetic.nv")) {
      assertNotNull(resource);
      byte[] data = resource.readAllBytes();
      Snapshot snapshot = read(data, "primus_103");
      assertEquals(99, snapshot.audit().latest().records().size());
      assertEquals(2L, snapshot.latest().completedPlayers());
      assertEquals(BigInteger.valueOf(1200), snapshot.latest().cumulativeScore());
      assertThrows(IOException.class, () -> read(data, "pabst_101"));
    }
  }

  @Test
  void rejectsInvalidOrStaleCaptures() throws Exception {
    assertThrows(IOException.class, () -> read(new byte[10], "kiss15_141h"));
    assertThrows(IOException.class, () -> read(new byte[10], "primus_103"));
    byte[] data = fixture("got_137h");
    Snapshot s = read(data, "got_137h");
    assertThrows(IOException.class, () -> compare(s, s));
    assertThrows(IOException.class, () -> compareAudits(s.audit(), s.audit()));
    assertThrows(UnsupportedOperationException.class, () -> s.saves().clear());
    assertThrows(UnsupportedOperationException.class, () -> s.latest().rawScores().clear());
    assertThrows(UnsupportedOperationException.class, () -> s.audit().latest().records().clear());
  }
}
