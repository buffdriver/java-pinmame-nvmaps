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

  //---------------------------------------- synthetic files

  private static ByteBuffer buffer(int size) {
    return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
  }

  private static byte[] blob(String name, long topScore, int stride) {
    ByteBuffer out = buffer(28 + stride * 6);
    out.put("NFI2".getBytes()).putInt(20 + stride * 6);
    out.put("NMEM".getBytes()).putInt(12 + stride * 6);
    out.put(new byte[] {(byte) 0xdd, 0x20, 0x04, (byte) 0xee}).putInt(stride).putInt(6);
    for (int slot = 1; slot <= 5; slot++) {
      int start = 28 + slot * stride;
      out.position(start);
      out.put(name.getBytes(StandardCharsets.US_ASCII));
      out.position(start + 24);
      long score = topScore - slot + 1;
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
    ByteArrayOutputStream fs = new ByteArrayOutputStream();
    fs.writeBytes(new byte[] {'S', '1', 'N', 'V', 1});
    for (int i = 0; i < blobs.length; i++) {
      String path = String.format("/data/nv/test/LKRAM/%08d", i);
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
