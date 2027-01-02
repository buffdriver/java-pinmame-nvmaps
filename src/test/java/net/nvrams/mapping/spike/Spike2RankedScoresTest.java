package net.nvrams.mapping.spike;

import net.nvrams.mapping.NVRamScore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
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
    assertEquals(24, Spike2RankedScores.getSupportedRoms().size());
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
    for (String rom : List.of("aero_116", "bksor_119h", "dnd_111h", "jb007_106h", "jaws_102h", "jw_102", "ff_106", "stle_113h", "uxm_098", "venom_107")) {
      byte[] extension = fixture(rom, false);
      String alias = rom.endsWith("h") ? rom.substring(0, rom.length() - 1) : rom + "h";
      assertFalse(Spike2RankedScores.isSupportedRom(alias), alias);
      assertThrows(IOException.class, () -> Spike2RankedScores.resetScores(alias, extension));
      assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", extension));
      assertThrows(IOException.class, () -> Spike2RankedScores.parseScores("aiq_112h", extension));
    }
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112", original));
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("bm66_114h", original));
    assertThrows(IOException.class, () -> Spike2RankedScores.parseScores("bm66_114h", original));
  }

  @Test
  void badNewestCrcFallsBackButResetRejected() throws IOException {
    byte[] bytes = fixture("aiq_112h", false);
    SpikeContainer c = SpikeContainer.read(bytes);
    String path = c.generations("LKRAM").paths().lastEntry().getValue();
    SpikeContainer.Entry entry = c.files().get(path);
    bytes[entry.offset() + 65] ^= 1;
    assertEquals(5000001L, Spike2RankedScores.parseScores("aiq_112h", bytes).get(0).getScore());
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));
    crc(bytes, c, path);
    // The outer CRC is fixed, but the NSEC CRC is still wrong.
    assertEquals(5000001L, Spike2RankedScores.parseScores("aiq_112h", bytes).get(0).getScore());
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));

    String first = c.generations("LKRAM").paths().firstEntry().getValue();
    bytes[c.files().get(first).offset() + 65] ^= 1;
    assertThrows(IOException.class, () -> Spike2RankedScores.parseScores("aiq_112h", bytes));
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));
  }

  @Test
  void badRecordChecksumFallsBackButResetRejected() throws IOException {
    byte[] bytes = fixture("aiq_112h", false);
    SpikeContainer c = SpikeContainer.read(bytes);
    String path = c.generations("LKRAM").paths().lastEntry().getValue();
    int record = recordOffset(c, path, 1, 96);
    bytes[record + 72] ^= 1;
    // Both CRC levels are valid, but the score record checksum is not.
    checksums(bytes, c, path);
    assertEquals(5000001L, Spike2RankedScores.parseScores("aiq_112h", bytes).get(0).getScore());
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));
  }

  @Test
  void checksummedButInconsistentMirrorAllowsReadNotReset() throws IOException {
    byte[] bytes = fixture("aiq_112h", false);
    SpikeContainer c = SpikeContainer.read(bytes);
    String path = c.generations("NVM").paths().lastEntry().getValue();
    int record = recordOffset(c, path, 1, 96);
    bytes[record + 72] ^= 1;
    int sum = 0;
    for (int i = 0; i < 88; i++) {
      sum += bytes[record + i] & 0xff;
    }
    put(bytes, record + 88, 2, ~sum & 0xffff);
    crc(bytes, c, path);
    assertEquals(5000002L, Spike2RankedScores.parseScores("aiq_112h", bytes).get(0).getScore());
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));
  }

  @Test
  void corruptOrMissingMirrorAllowsReadNotReset() throws IOException {
    byte[] bytes = fixture("aiq_112h", false);
    SpikeContainer c = SpikeContainer.read(bytes);
    String path = c.generations("NVM").paths().lastEntry().getValue();
    bytes[c.files().get(path).offset()] ^= 1;
    assertEquals(5000002L, Spike2RankedScores.parseScores("aiq_112h", bytes).get(0).getScore());
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));
    crc(bytes, c, path); // MAP0 header is still invalid.
    assertEquals(5000002L, Spike2RankedScores.parseScores("aiq_112h", bytes).get(0).getScore());
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", bytes));

    byte[] missing = fixture("aiq_112h", false);
    // Rename the synthetic NVM area and its CRC files without changing their contents.
    for (var file : c.files().entrySet()) {
      String name = file.getKey();
      if (name.contains("/NVM/")) {
        int nameStart = file.getValue().offset() - 4 - name.length();
        missing[nameStart + name.indexOf("/NVM/") + 1] = 'X';
      }
    }
    assertTrue(SpikeContainer.read(missing).generations("NVM").isEmpty());
    assertEquals(5000002L, Spike2RankedScores.parseScores("aiq_112h", missing).get(0).getScore());
    assertThrows(IOException.class, () -> Spike2RankedScores.resetScores("aiq_112h", missing));
  }

  @Test
  void blankLongAndEmptySlotsAndOpaqueSpecialists(@TempDir Path dir) throws IOException {
    SpikeParser parser = new SpikeParser();
    for (String rom : List.of("aiq_112h", "beatles_129h")) {
      byte[] original = fixture(rom, false);
      byte[] expected = fixture(rom, true);
      int size = "beatles_129h".equals(rom) ? 88 : 96;
      int nameEnd = size == 88 ? 80 : 72;
      String longName = "LONG PLAYER NAME #1";
      for (byte[] bytes : List.of(original, expected)) {
        // Both the original and independent golden reset receive the same name edits.
        editSlots(bytes, size, 1, record -> setName(record, nameEnd, "   "), false);
        editSlots(bytes, size, 2, record -> setName(record, nameEnd, longName), false);
        editSlots(bytes, size, 3, record -> setName(record, nameEnd, ""), false);
        editSlots(bytes, size, 4, record -> Arrays.fill(record, (byte) 0), false);
        editSlots(bytes, size, 6, record -> record[32] = (byte) 0xff, false);
      }
      byte[] copy = original.clone();
      Path file = Files.write(dir.resolve(rom + ".nv"), original);
      List<NVRamScore> scores = parser.parseNvRam(rom, file.toFile(), Locale.US, true);
      assertEquals(List.of(-1, 1, 2, 4), scores.stream().map(NVRamScore::getPosition).toList());
      assertEquals(List.of("", longName, "", "T05"), scores.stream().map(NVRamScore::getInitials).toList());
      assertEquals(5000002L, scores.get(0).getScore());
      assertEquals(4000002L, scores.get(1).getScore());
      for (Locale locale : List.of(Locale.US, Locale.GERMANY, Locale.FRANCE)) {
        assertEquals(scores, parser.parseRaw(rom, parser.getRaw(rom, file.toFile(), locale), locale, false));
      }
      byte[] reset = Spike2RankedScores.resetScores(rom, original);
      assertArrayEquals(expected, reset);
      assertArrayEquals(copy, original);
      assertArrayEquals(reset, Spike2RankedScores.resetScores(rom, reset));
      List<NVRamScore> zero = Spike2RankedScores.parseScores(rom, reset);
      assertEquals(scores.stream().map(NVRamScore::getInitials).toList(), zero.stream().map(NVRamScore::getInitials).toList());
      assertTrue(zero.stream().allMatch(score -> score.getScore() == 0));
    }
  }

  @Test
  void emptyLatestRankedGenerationDoesNotFallBack() throws IOException {
    byte[] bytes = fixture("aiq_112h", false);
    for (int slot = 1; slot <= 5; slot++) {
      editSlots(bytes, 96, slot, record -> Arrays.fill(record, (byte) 0), true);
    }
    assertTrue(Spike2RankedScores.parseScores("aiq_112h", bytes).isEmpty());
    assertTrue(Spike2RankedScores.parseScores("aiq_112h", Spike2RankedScores.resetScores("aiq_112h", bytes)).isEmpty());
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

  private static int recordOffset(SpikeContainer container, String path, int slot, int size) throws IOException {
    SpikeContainer.Entry entry = container.files().get(path);
    if (path.contains("/LKRAM/")) {
      int section = SpikeContainer.findSections(entry.data(), "NMEM", 0xEE0420DDL).get(0);
      return entry.offset() + section + 20 + slot * size;
    }
    return entry.offset() + 4 + "synthetic-metadata".length() + 24 + (slot - 1) * (size + 24);
  }

  private static void setName(byte[] record, int nameEnd, String name) {
    Arrays.fill(record, 32, nameEnd, (byte) 0);
    byte[] text = name.getBytes(StandardCharsets.US_ASCII);
    System.arraycopy(text, 0, record, 32, text.length);
  }

  private static void editSlots(byte[] bytes, int size, int slot, Consumer<byte[]> edit, boolean latestOnly)
      throws IOException {
    SpikeContainer container = SpikeContainer.read(bytes);
    int checksumOffset = size == 88 ? 84 : 88;
    for (String area : List.of("LKRAM", "NVM")) {
      var paths = container.generations(area).paths().descendingMap().values();
      for (String path : paths) {
        int offset = recordOffset(container, path, slot, size);
        byte[] record = Arrays.copyOfRange(bytes, offset, offset + size);
        edit.accept(record);
        if (!Arrays.equals(record, new byte[size])) {
          int sum = 0;
          for (int i = 0; i < checksumOffset; i++) {
            sum += record[i] & 0xff;
          }
          put(record, checksumOffset, 2, ~sum & 0xffff);
        }
        System.arraycopy(record, 0, bytes, offset, size);
        checksums(bytes, container, path);
        if (latestOnly) {
          break;
        }
      }
    }
  }

  private static void checksums(byte[] bytes, SpikeContainer container, String path) {
    SpikeContainer.Entry entry = container.files().get(path);
    if (path.contains("/LKRAM/")) {
      CRC32 crc = new CRC32();
      crc.update(bytes, entry.offset() + 64, entry.data().length - 64);
      put(bytes, entry.offset() + 56, 4, crc.getValue());
    }
    crc(bytes, container, path);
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
