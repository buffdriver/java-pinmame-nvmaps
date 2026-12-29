package net.nvrams.mapping.spike;

import net.nvrams.mapping.NVRamScore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

class Spike2RankedScoresTest {
  private static byte[] fixture(String rom, boolean zero) throws IOException {
    String path = "/spike2-synthetic/" + rom + (zero ? ".zero" : "") + ".nv";
    try (InputStream in = Spike2RankedScoresTest.class.getResourceAsStream(path)) {
      assertNotNull(in, path);
      return in.readAllBytes();
    }
  }

  @Test
  void allExactProfilesReadAndResetWithoutChangingOtherBytes(@TempDir Path dir) throws IOException {
    SpikeParser parser = new SpikeParser();
    assertEquals(14, Spike2RankedScores.getSupportedRoms().size());
    for (String rom : Spike2RankedScores.getSupportedRoms()) {
      byte[] original = fixture(rom, false);
      byte[] copy = original.clone();
      Path file = Files.write(dir.resolve(rom + ".nv"), original);

      assertTrue(parser.isSupportedRom(rom), rom);
      assertTrue(parser.getSupportedRoms().contains(rom), rom);
      assertTrue(parser.isSupportedRom(rom.toUpperCase(Locale.ROOT)), rom);
      assertEquals(5, parser.parseScores(original, rom.toUpperCase(Locale.ROOT), true).size(), rom);
      List<NVRamScore> scores = parser.parseNvRam(rom, file.toFile(), Locale.US, true);
      assertEquals(5, scores.size(), rom);
      assertEquals("A B", scores.get(0).getInitials());
      assertEquals("GRAND CHAMPION", scores.get(0).getLabel());
      assertEquals(5000002L, scores.get(0).getScore());
      assertEquals("HIGHEST SCORES", scores.get(4).getLabel());
      assertEquals(4, scores.get(4).getPosition());
      assertEquals(scores, parser.parseRaw(rom, parser.getRaw(rom, file.toFile(), Locale.US), Locale.US, false));

      byte[] reset = Spike2RankedScores.resetScores(rom, original);
      // Synthesized independently from the target layout, including different
      // historical specialists, non-score files and a trailer sentinel.
      assertArrayEquals(fixture(rom, true), reset, rom);
      assertArrayEquals(copy, original, rom);
      assertArrayEquals(reset, Spike2RankedScores.resetScores(rom, reset), rom);
      Files.write(file, reset);
      scores = parser.parseNvRam(rom, file.toFile(), Locale.US, true);
      assertEquals(5, scores.size(), rom);
      assertTrue(scores.stream().allMatch(score -> score.getScore() == 0), rom);
      assertEquals("A B", scores.get(0).getInitials());
      assertEquals(scores, parser.parseRaw(rom, parser.getRaw(rom, file.toFile(), Locale.US), Locale.US, true));
    }
  }

  @Test
  void unknownAndMismatchedProfileRejected() throws IOException {
    byte[] original = fixture("aiq_112h", false);
    assertFalse(Spike2RankedScores.isSupportedRom("aiq_112"));
    assertFalse(Spike2RankedScores.isSupportedRom("gotg_115h"));
    assertTrue(Spike2RankedScores.isSupportedRom("gotg_115"));
    assertFalse(Spike2RankedScores.isSupportedRom(null));
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112", original));
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("bm66_114h", original));
    assertThrows(IOException.class, () -> Spike2RankedScores.parseScores("bm66_114h", original));
  }

  @Test
  void badOuterAndInternalCrcRejected() throws IOException {
    byte[] bytes = fixture("aiq_112h", false);
    SpikeContainer c = SpikeContainer.read(bytes);
    String path = c.generations("LKRAM").paths().lastEntry().getValue();
    SpikeContainer.Entry entry = c.files().get(path);
    bytes[entry.offset() + 65] ^= 1;
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));
    crc(bytes, c, path);
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));
    assertThrows(IOException.class, () -> Spike2RankedScores.parseScores("aiq_112h", bytes));
  }

  @Test
  void checksummedButInconsistentMirrorRejected() throws IOException {
    byte[] bytes = fixture("aiq_112h", false);
    SpikeContainer c = SpikeContainer.read(bytes);
    String path = c.generations("NVM").paths().lastEntry().getValue();
    // Synthetic mirror header is MAP0 + "synthetic-metadata".
    int record = c.files().get(path).offset() + 4 + "synthetic-metadata".length() + 24;
    bytes[record + 72] ^= 1;
    int sum = 0;
    for (int i = 0; i < 88; i++) {
      sum += bytes[record + i] & 0xff;
    }
    put(bytes, record + 88, 2, ~sum & 0xffff);
    crc(bytes, c, path);
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));
    assertThrows(IOException.class, () -> Spike2RankedScores.parseScores("aiq_112h", bytes));
  }

  @Test
  void historicalCorruptionRefusesResetButNotValidNewestRead() throws IOException {
    byte[] bytes = fixture("aiq_112h", false);
    SpikeContainer c = SpikeContainer.read(bytes);
    String path = c.generations("LKRAM").paths().firstEntry().getValue();
    bytes[c.files().get(path).offset() + 65] ^= 1;
    assertEquals(5, Spike2RankedScores.parseScores("aiq_112h", bytes).size());
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));
  }

  @Test
  void beatlesUnsignedScoreAndExactLayout() throws IOException {
    byte[] wide = fixture("beatles_129h.unsigned", false);
    assertEquals(0xFEDCBA98L, Spike2RankedScores.parseScores("beatles_129h", wide).get(0).getScore());
    assertArrayEquals(fixture("beatles_129h", true), Spike2RankedScores.resetScores("beatles_129h", wide));
    SpikeContainer c = SpikeContainer.read(wide);
    String path = c.generations("LKRAM").paths().lastEntry().getValue();
    SpikeContainer.Entry entry = c.files().get(path);
    int section = SpikeContainer.findSections(entry.data(), "NMEM", 0xEE0420DDL).get(0);
    put(wide, entry.offset() + section + 12, 4, 96);
    CRC32 crc = new CRC32();
    crc.update(wide, entry.offset() + 64, entry.data().length - 64);
    put(wide, entry.offset() + 56, 4, crc.getValue());
    crc(wide, c, path);
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("beatles_129h", wide));
  }

  @Test
  void ironEmptyBootstrapUnchangedAndPartialRejected() throws IOException {
    byte[] original = fixture("iron_118h", false);
    SpikeContainer c = SpikeContainer.read(original);
    String first = c.generations("NVM").paths().firstEntry().getValue();
    String last = c.generations("NVM").paths().lastEntry().getValue();
    SpikeContainer after = SpikeContainer.read(Spike2RankedScores.resetScores("iron_118h", original));
    assertArrayEquals(c.verified(first).data(), after.verified(first).data());
    assertArrayEquals(c.files().get(first + ".crc32").data(), after.files().get(first + ".crc32").data());
    int start = 4 + "synthetic-metadata".length() + 24;
    System.arraycopy(original, c.files().get(last).offset() + start,
        original, c.files().get(first).offset() + start, 96);
    crc(original, c, first);
    assertEquals(5, Spike2RankedScores.parseScores("iron_118h", original).size());
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("iron_118h", original));
  }

  @Test
  void emptyBootstrapForOtherRomRejected() throws IOException {
    byte[] original = fixture("aiq_112h", false);
    SpikeContainer c = SpikeContainer.read(original);
    String first = c.generations("NVM").paths().firstEntry().getValue();
    int start = c.files().get(first).offset() + 4 + "synthetic-metadata".length() + 24;
    for (int slot = 1; slot < 47; slot++) {
      java.util.Arrays.fill(original, start + (slot - 1) * 120, start + (slot - 1) * 120 + 96, (byte) 0);
    }
    crc(original, c, first);
    assertEquals(5, Spike2RankedScores.parseScores("aiq_112h", original).size());
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", original));
  }

  private static void crc(byte[] data, SpikeContainer container, String path) {
    SpikeContainer.Entry entry = container.files().get(path);
    CRC32 crc = new CRC32();
    crc.update(data, entry.offset(), entry.data().length);
    put(data, container.files().get(path + ".crc32").offset(), 4, crc.getValue());
  }

  private static void put(byte[] data, int offset, int size, long value) {
    for (int i = 0; i < size; i++) {
      data[offset + i] = (byte) (value >>> (8 * i));
    }
  }
}
