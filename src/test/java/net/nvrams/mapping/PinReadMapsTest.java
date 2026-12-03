package net.nvrams.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import net.nvrams.mapping.map.NVRamMapParser;

/**
 * Compares the maps in resources/pinread with the reference lists.
 */
class PinReadMapsTest extends BaseParserTest {

  private final NVRamMapParser parser = new NVRamMapParser("resources/pinread");

  @Test
  void testAllFiles() throws Exception {
    assertEquals(23, parser.getSupportedRoms().size());
    // the PINemHi based reference list of wrldtou2 misses the first entry
    assertEquals(List.of(), doTestAllFiles(parser, null, List.of("wrldtou2.nv")));
  }

  @Test
  void testWorldTour() throws Exception {
    List<NVRamScore> scores = parser.parseNvRam("wrldtou2", new File("nvrams/wrldtou2.nv"), Locale.ENGLISH, false);
    assertEquals(List.of("AJG", "JWA", "MAG", "RFM", "K J"), scores.stream().map(NVRamScore::getInitials).toList());
    assertEquals(300000000L, scores.get(0).getScore());
  }
}
