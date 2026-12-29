package net.nvrams.mapping.spike;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.nvrams.mapping.BaseParserTest;
import net.nvrams.mapping.NVRamScore;

/**
 * Compares the real saves with the reference lists and uses synthetic files for the special cases.
 */
class SpikeParserTest extends BaseParserTest {

  private final SpikeParser parser = new SpikeParser();

  @TempDir
  Path tempDir;

  @Test
  void testAllFiles() throws Exception {
    assertEquals(List.of(), doTestAllFiles(parser, null, List.of()));
  }

  @Test
  void supportsOnlySpikeRoms() {
    assertTrue(parser.isSupportedRom("got_137h"));
    assertFalse(parser.isSupportedRom("afm_113b"));
  }

  @Test
  void romCaseConsistentForSupportedParsers() throws Exception {
    for (String rom : parser.getSupportedRoms()) {
      assertTrue(parser.isSupportedRom(rom.toUpperCase(Locale.ROOT)));
    }
    assertFalse(parser.isSupportedRom("GOTG_115H"));
    assertFalse(parser.isSupportedRom(null));

    byte[] kiss = containerFor("KISS_LE", blob("ABC", 123456, 40, 10, 2));
    byte[] wwe = wweContainer(new String[]{"1"}, wweBlob(1000, 7));
    byte[] elg = elgContainer(new int[]{0x8000}, elgBridge());
    List<String> roms = List.of("kiss15_141h", "wwe_135", "tfcp_1018");
    List<byte[]> saves = List.of(kiss, wwe, elg);
    for (int i = 0; i < roms.size(); i++) {
      String rom = roms.get(i);
      String upper = rom.toUpperCase(Locale.ROOT);
      Path file = Files.write(tempDir.resolve(rom + ".nv"), saves.get(i));
      List<NVRamScore> expected = parser.parseNvRam(rom, file.toFile(), Locale.US, true);
      assertEquals(expected, parser.parseNvRam(upper, file.toFile(), Locale.US, true));
      assertEquals(parser.getRaw(rom, file.toFile(), Locale.US), parser.getRaw(upper, file.toFile(), Locale.US));
      assertEquals(expected, parser.parseRaw(upper, parser.getRaw(rom, file.toFile(), Locale.US), Locale.US, true));
    }
  }

  @Test
  void reads32And64BitScores() throws Exception {
    List<NVRamScore> scores = parser.parseScores(container(blob("ABC", 9876543210123L, 40)));
    assertEquals(5, scores.size());
    assertEquals(9876543210123L, scores.get(0).getScore());
    assertEquals("GRAND CHAMPION", scores.get(0).getLabel());
    assertEquals(1, scores.get(1).getPosition());
    assertEquals(4, scores.get(4).getPosition());

    assertEquals(3000L, parser.parseScores(container(blob("ABC", 3000, 32))).get(0).getScore());
  }

  @Test
  void usesLatestGenerationEvenIfLower() throws Exception {
    byte[] data = container(blob("ABC", 100, 40), blob("ABC", 10, 40));
    assertEquals(10L, parser.parseScores(data).get(0).getScore());
  }

  @Test
  void emptyLatestGenerationIsNotReplacedByOldScores() throws Exception {
    byte[] empty = blob("ABC", 100, 40);
    Arrays.fill(empty, 28, empty.length, (byte) 0);
    assertTrue(parser.parseScores(container(blob("ABC", 100, 40), empty)).isEmpty());
  }

  @Test
  void corruptLatestGenerationFallsBackToPrevious() throws Exception {
    byte[] corrupt = blob("ABC", 200, 40);
    corrupt[28 + 40] = 'Z';
    assertEquals(100L, parser.parseScores(container(blob("ABC", 100, 40), corrupt)).get(0).getScore());
    assertThrows(IOException.class, () -> parser.parseScores(container(corrupt)));
  }

  @Test
  void rejectsInvalidFiles() {
    byte[] valid = container(blob("ABC", 100, 40));
    assertThrows(IOException.class, () -> parser.parseScores(Arrays.copyOf(valid, valid.length - 5)));
    assertThrows(IOException.class, () -> parser.parseScores(new byte[8192]));

    byte[] badCrc = valid.clone();
    badCrc[badCrc.length - 1] ^= 1;
    assertThrows(IOException.class, () -> parser.parseScores(badCrc));
  }

  @Test
  void rawTextCanBeParsedBack() throws Exception {
    for (String name : List.of("ABC", "T", "J.R. O'NEIL #1", "#1 A", "R2 D2", "12345")) {
      Path file = tempDir.resolve("got_137h.nv");
      Files.write(file, container(blob(name, 1234567890L, 40)));
      for (Locale locale : List.of(Locale.ENGLISH, Locale.GERMANY, Locale.FRANCE)) {
        List<NVRamScore> expected = parser.parseNvRam("got_137h", file.toFile(), locale, false);
        List<String> raw = parser.getRaw("got_137h", file.toFile(), locale);
        assertEquals(expected, parser.parseRaw("got_137h", raw, locale, false), String.join("\n", raw));
        assertEquals(name, expected.get(0).getInitials());
      }
    }
  }

  @Test
  void rejectsRawTextOfOtherSources() {
    List<String> lines = List.of("#1 ABC   1.000", "#2 DEF   500");
    assertThrows(IOException.class, () -> parser.parseRaw("got_137h", lines, Locale.GERMANY, false));
  }

  @Test
  void championshipsForBothEditionsAndRankedOnlyCompatibility() throws Exception {
    String[][] layouts = {
        {"kiss15_141", "KISS", "10"}, {"kiss15_141h", "KISS_LE", "10"},
        {"gbust_117", "ghostbusters_pro", "15"}, {"gbust_117h", "ghostbusters_le", "15"},
        {"got_137", "GOT", "18"}, {"got_137h", "GOT_LE", "18"}
    };
    List<String> kiss = List.of("CITY COMBO CHAMPION", "HEAVEN'S ON FIRE CHAMPION",
        "KISS ARMY CHAMPION", "ROCK CITY CHAMPION");
    List<String> gb = List.of("GOZER CHAMPION", "TERROR DOG CHAMPION", "SUPER JACKPOT CHAMPION",
        "LOOPIN SUPERS CHAMPION", "STORAGE FACILITY CHAMPION", "MASS HYSTERIA CHAMPION",
        "MIDNIGHT MADNESS CHAMPION", "ARE YOU A GOD? CHAMPION", "GOD MODE CHAMPION");
    List<String> got = List.of("TARGARYEN CHAMPION", "STARK CHAMPION", "BARATHEON CHAMPION",
        "LANNISTER CHAMPION", "GREYJOY CHAMPION", "TYRELL CHAMPION", "MARTELL CHAMPION",
        "WINTER IS COMING CHAMPION", "WINTER HAS COME CHAMPION", "HAND OF THE KING CHAMPION",
        "IRON THRONE CHAMPION", "MIDNIGHT MADNESS CHAMPION");
    for (String[] layout : layouts) {
      String rom = layout[0];
      int count = Integer.parseInt(layout[2]);
      List<String> labels = count == 10 ? kiss : count == 15 ? gb : got;
      for (long quantity : List.of(0L, 1L, 7L)) {
        byte[] data = containerFor(layout[1], blob("R2 D2", 123456789L, 40, count, quantity));
        List<NVRamScore> scores = parser.parseScores(data, rom, true);
        assertEquals(count - 1, scores.size());
        assertEquals(labels, scores.subList(5, scores.size()).stream().map(NVRamScore::getLabel).toList());
        assertEquals(5, parser.parseScores(data, rom, false).size());
        for (NVRamScore score : scores.subList(5, scores.size())) {
          assertEquals(-1, score.getPosition());
          if (score.getLabel().equals("CITY COMBO CHAMPION")) {
            assertEquals(quantity, score.getScore());
            assertEquals(quantity == 1 ? "COMBO" : "COMBOS", score.getSuffix());
          }
          else if (score.getLabel().equals("LOOPIN SUPERS CHAMPION")) {
            assertEquals(quantity, score.getScore());
            assertEquals(quantity == 1 ? "LOOP" : "LOOPS", score.getSuffix());
          }
          else {
            assertEquals(null, score.getSuffix());
          }
        }
        Path file = tempDir.resolve(rom + ".nv");
        Files.write(file, data);
        for (Locale locale : List.of(Locale.ENGLISH, Locale.GERMANY, Locale.FRANCE)) {
          List<String> raw = parser.getRaw(rom, file.toFile(), locale);
          List<NVRamScore> roundtrip = parser.parseRaw(rom, raw, locale, true);
          assertEquals(scores, roundtrip);
          assertEquals(labels, roundtrip.subList(5, roundtrip.size()).stream().map(NVRamScore::getLabel).toList());
          assertEquals(scores.stream().map(NVRamScore::getSuffix).toList(),
              roundtrip.stream().map(NVRamScore::getSuffix).toList());
          assertEquals(5, parser.parseRaw(rom, raw, locale, false).size());
        }
      }
    }
  }

  @Test
  void championshipGatesAndFallback() throws Exception {
    byte[] good = blob("ABC", 123456L, 40, 10, 2);
    assertEquals(5, parser.parseScores(containerFor("KISS_LE", good), "kiss15_141", true).size());
    assertEquals(5, parser.parseScores(containerFor("KISS", good), "unknown", true).size());
    assertEquals(5, parser.parseScores(containerFor("KISS", blob("ABC", 123456L, 32, 10, 2)),
        "kiss15_141", true).size());
    assertEquals(5, parser.parseScores(containerFor("KISS", blob("ABC", 123456L, 40, 11, 2)),
        "kiss15_141", true).size());
    byte[] corrupt = good.clone();
    corrupt[28 + 6 * 40] ^= 1;
    List<NVRamScore> scores = parser.parseScores(containerFor("KISS", good, corrupt), "kiss15_141", true);
    assertEquals(9, scores.size());
    assertEquals(2L, scores.get(5).getScore());
    assertThrows(IOException.class, () -> parser.parseScores(containerFor("KISS", corrupt), "kiss15_141", false));
    assertThrows(IOException.class, () -> parser.parseRaw("got_137",
        List.of("CITY COMBO CHAMPION", "ABC   2 COMBOS"), Locale.ENGLISH, true));
  }

  @Test
  void primusRankedLayout() throws Exception {
    assertTrue(parser.isSupportedRom("primus_103"));
    List<NVRamScore> scores = parser.parseScores(containerFor("primus", blob("XYZ", 87654, 32)), "primus_103", true);
    assertEquals(5, scores.size());
    assertEquals(87654L, scores.get(0).getScore());
    assertEquals("XYZ", scores.get(0).getInitials());
  }

  @Test
  void wweNumericRevisionAndComboRoundTrip() throws Exception {
    assertTrue(parser.isSupportedRom("wwe_135"));
    for (long quantity : List.of(0L, 1L, 7L)) {
      byte[] data = wweContainer(new String[]{"10", "9"}, wweBlob(4000000000L, quantity), wweBlob(100, 2));
      List<NVRamScore> scores = parser.parseScores(data, "wwe_135", true);
      assertEquals(6, scores.size());
      assertEquals(4000000000L, scores.get(0).getScore());
      assertEquals(3999999996L, scores.get(4).getScore());
      assertEquals("COMBO CHAMPION", scores.get(5).getLabel());
      assertEquals(quantity, scores.get(5).getScore());
      assertEquals(quantity == 1 ? "COMBO" : "COMBOS", scores.get(5).getSuffix());
      assertEquals(5, parser.parseScores(data, "wwe_135", false).size());
      Path file = tempDir.resolve("wwe_135.nv");
      Files.write(file, data);
      for (Locale locale : List.of(Locale.ENGLISH, Locale.GERMANY, Locale.FRANCE)) {
        List<String> raw = parser.getRaw("wwe_135", file.toFile(), locale);
        List<NVRamScore> roundTrip = parser.parseRaw("wwe_135", raw, locale, true);
        assertEquals(scores, roundTrip);
        assertEquals("COMBO CHAMPION", roundTrip.get(5).getLabel());
        assertEquals(scores.get(5).getSuffix(), roundTrip.get(5).getSuffix());
        assertEquals(5, parser.parseRaw("wwe_135", raw, locale, false).size());
      }
      assertTrue(Arrays.equals(data, Files.readAllBytes(file)));
    }
  }

  @Test
  void wweFallbackAndExactRomGates() throws Exception {
    byte[] good = wweBlob(1000, 7);
    byte[] corruptFile = wweBlob(2000, 1);
    corruptFile[0] ^= 1;
    byte[] corruptRecord = wweBlob(2000, 1);
    corruptRecord[0xc84] ^= 1;
    wweChecksum(corruptRecord);
    for (byte[] invalid : List.of(corruptFile, corruptRecord, Arrays.copyOf(good, good.length - 1))) {
      assertEquals(1000L, parser.parseScores(wweContainer(new String[]{"2", "3"}, good, invalid),
          "wwe_135", false).get(0).getScore());
      assertThrows(IOException.class, () -> parser.parseScores(wweContainer(new String[]{"3"}, invalid),
          "wwe_135", false));
    }
    byte[] empty = new byte[12044];
    wweChecksum(empty);
    assertTrue(parser.parseScores(wweContainer(new String[]{"2", "3"}, good, empty), "wwe_135", true).isEmpty());
    assertThrows(IOException.class, () -> parser.parseScores(wweContainer(new String[]{"3", "03"}, good, good), "wwe_135", true));
    assertThrows(IOException.class, () -> parser.parseScores(wweContainer(new String[]{"bad"}, good), "wwe_135", true));
    assertThrows(IOException.class, () -> parser.parseScores(wweContainer(new String[]{"3"}, good), "unknown", true));
    assertThrows(IOException.class, () -> parser.parseScores(container(blob("XYZ", 1000, 32)), "wwe_135", true));
    assertThrows(IOException.class, () -> parser.parseRaw("got_137", List.of("COMBO CHAMPION", "ABC   1 COMBO"), Locale.ENGLISH, true));
    ByteArrayOutputStream fs = new ByteArrayOutputStream();
    fs.writeBytes(new byte[]{'S', '1', 'N', 'V', 1});
    writeFile(fs, "/data/nv/test/LKRAM/00000001", good);
    writeFile(fs, "/data/wwe-g1-1.35.0.r.3", good);
    byte[] mixed = buffer(9 + fs.size()).put(new byte[]{'S','1','S','T',1}).putInt(fs.size()).put(fs.toByteArray()).array();
    assertThrows(IOException.class, () -> parser.parseScores(mixed, "wwe_135", true));
  }

  @Test
  void elgBridgeLocationAndRawRoundTrip() throws Exception {
    assertTrue(parser.isSupportedRom("tfcp_1018"));
    assertFalse(parser.isSupportedRom("avscp_103"));
    byte[] bridge = elgBridge();
    byte[] data = elgContainer(new int[]{0x50, 0x8000, 0x51}, new byte[16], bridge, new byte[32]);
    List<NVRamScore> scores = parser.parseScores(data, "tfcp_1018", true);
    assertEquals(5, scores.size());
    assertEquals("A B", scores.get(0).getInitials());
    assertEquals(4000000000L, scores.get(0).getScore());
    assertEquals(0L, scores.get(4).getScore());
    assertEquals(scores, parser.parseScores(elgContainer(new int[]{0x8000}, bridge), "tfcp_1018", false));
    Path file = tempDir.resolve("tfcp_1018.nv");
    Files.write(file, data);
    for (Locale locale : List.of(Locale.ENGLISH, Locale.GERMANY, Locale.FRANCE)) {
      assertEquals(scores, parser.parseRaw("tfcp_1018", parser.getRaw("tfcp_1018", file.toFile(), locale), locale, true));
    }
    assertTrue(Arrays.equals(data, Files.readAllBytes(file)));
  }

  @Test
  void elgRejectsMalformedAndUnknownLayouts() throws Exception {
    byte[] bridge = elgBridge();
    byte[] valid = elgContainer(new int[]{0x8000}, bridge);
    byte[] erased = new byte[64];
    Arrays.fill(erased, (byte) 0xff);
    for (byte[] invalid : List.of(Arrays.copyOf(valid, valid.length - 1), Arrays.copyOf(valid, valid.length + 1),
        elgContainer(new int[]{0x8000, 0x8000}, bridge, bridge),
        elgContainer(new int[]{0x8000}, new byte[63]),
        elgContainer(new int[]{0x8000}, erased),
        elgContainer(new int[]{0x8000}, new byte[64]),
        elgContainer(new int[]{0x50}, bridge),
        elgContainer(new int[]{0x8000, 0x50}, bridge, new byte[0]),
        container(blob("XYZ", 1000, 32)))) {
      assertThrows(IOException.class, () -> parser.parseScores(invalid, "tfcp_1018", true));
    }
    assertThrows(IOException.class, () -> parser.parseScores(valid, "avscp_103", true));
    assertThrows(IOException.class, () -> parser.parseScores(valid, null, true));
  }

  private static byte[] wweBlob(long top, long combos) {
    ByteBuffer out = buffer(12044);
    int[] offsets = {0xd24, 0xd04, 0xce4, 0xcc4, 0xca4, 0xc84};
    for (int i = 0; i < offsets.length; i++) {
      int start = offsets[i];
      out.position(start);
      out.put("XYZ".getBytes(StandardCharsets.US_ASCII));
      out.position(start + 24);
      out.putInt((int) (i == 5 ? combos : top - i));
      int sum = 0;
      for (int p = start; p < start + 28; p++) {
        sum += out.get(p) & 0xff;
      }
      out.putShort((short) ~sum);
    }
    wweChecksum(out.array());
    return out.array();
  }

  private static void wweChecksum(byte[] blob) {
    int sum = 0;
    for (int i = 0; i < blob.length - 4; i++) {
      sum += blob[i] & 0xff;
    }
    ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN).putInt(blob.length - 4, ~sum);
  }

  private static byte[] wweContainer(String[] revisions, byte[]... blobs) {
    ByteArrayOutputStream fs = new ByteArrayOutputStream();
    fs.writeBytes(new byte[]{'S', '1', 'N', 'V', 1});
    for (int i = 0; i < revisions.length; i++) {
      writeFile(fs, "/data/wwe-g1-1.35.0.r." + revisions[i], blobs[i]);
    }
    return buffer(9 + fs.size()).put(new byte[]{'S','1','S','T',1}).putInt(fs.size()).put(fs.toByteArray()).array();
  }

  private static byte[] elgBridge() {
    ByteBuffer bridge = buffer(64);
    for (int i = 0; i < 5; i++) {
      bridge.position(11 + i * 7);
      bridge.put("A B".getBytes(StandardCharsets.US_ASCII));
      bridge.putInt((int) (i == 4 ? 0 : 4000000000L - i));
    }
    return bridge.array();
  }

  private static byte[] elgContainer(int[] devices, byte[]... blobs) {
    ByteArrayOutputStream payload = new ByteArrayOutputStream();
    for (int i = 0; i < devices.length; i++) {
      payload.writeBytes(buffer(6).putShort((short) devices[i]).putInt(blobs[i].length).array());
      payload.writeBytes(blobs[i]);
    }
    return buffer(18 + payload.size()).put(new byte[]{'S','1','S','T',1}).putInt(5)
        .put(new byte[]{'S','1','N','V',1}).putInt(payload.size()).put(payload.toByteArray()).array();
  }

  //---------------------------------------- synthetic files

  private static ByteBuffer buffer(int size) {
    return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
  }

  private static byte[] blob(String name, long topScore, int stride) {
    return blob(name, topScore, stride, 6, 0);
  }

  private static byte[] blob(String name, long topScore, int stride, int count, long quantity) {
    ByteBuffer out = buffer(28 + stride * count);
    out.put("NFI2".getBytes(StandardCharsets.US_ASCII)).putInt(20 + stride * count);
    out.put("NMEM".getBytes(StandardCharsets.US_ASCII)).putInt(12 + stride * count);
    out.put(new byte[] {(byte) 0xdd, 0x20, 0x04, (byte) 0xee}).putInt(stride).putInt(count);
    for (int slot = 1; slot < count; slot++) {
      int start = 28 + slot * stride;
      out.position(start);
      out.put(name.getBytes(StandardCharsets.US_ASCII));
      out.position(start + 24);
      long score = slot >= 6 && (slot == 6 || slot == 9) ? quantity : topScore - slot + 1;
      if (stride == 32) {
        out.putInt((int) score);
      }
      else {
        out.putLong(score);
      }
      int sum = 0;
      for (int i = start; i < out.position(); i++) {
        sum += out.get(i) & 0xFF;
      }
      out.putShort((short) ~sum);
    }
    return out.array();
  }

  private static byte[] container(byte[]... blobs) {
    return containerFor("test", blobs);
  }

  private static byte[] containerFor(String namespace, byte[]... blobs) {
    ByteArrayOutputStream fs = new ByteArrayOutputStream();
    fs.writeBytes(new byte[] {'S', '1', 'N', 'V', 1});
    for (int i = 0; i < blobs.length; i++) {
      String path = String.format(Locale.ROOT, "/data/nv/%s/LKRAM/%08d", namespace, i);
      CRC32 crc = new CRC32();
      crc.update(blobs[i]);
      writeFile(fs, path, blobs[i]);
      writeFile(fs, path + ".crc32", buffer(4).putInt((int) crc.getValue()).array());
    }
    return buffer(9 + fs.size()).put(new byte[] {'S', '1', 'S', 'T', 1}).putInt(fs.size()).put(fs.toByteArray()).array();
  }

  private static void writeFile(ByteArrayOutputStream fs, String path, byte[] content) {
    fs.writeBytes(buffer(7 + path.length()).put((byte) 1).putShort((short) path.length())
        .put(path.getBytes(StandardCharsets.US_ASCII)).putInt(content.length).array());
    fs.writeBytes(content);
  }
}
