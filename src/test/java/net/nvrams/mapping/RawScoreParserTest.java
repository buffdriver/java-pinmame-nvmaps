package net.nvrams.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 */
public class RawScoreParserTest {

  @Test
  public void testParsing() {
    doTest("#1", "JOE            250.000.000", 1, "JOE", 250000000);
    doTest("#3", "IND        30.000.000", 3, "IND", 30000000);
    doTest("#3", "I N        30.000.000", 3, "I N", 30000000);
    doTest("#10", "MT             110.000.000", 10, "MT", 110000000);

    doTest("1)", "RA        161.000", 1, "RA", 161000);
    doTest("2)", "P G     1.610.000", 2, "P G", 1610000);
    doTest("3)", "X      16.100.000", 3, "X", 16100000);
    doTest("4)", "TEX   161.000.000", 4, "TEX", 161000000);

    doTest("1)", "TEX 16", 1, "TEX", 16);
    doTest("1#", "DAD   267", 1, "DAD", 267);

    doTest("1)", "4.000.000", 1, "", 4000000);

    doTest("#1", "???   1.000.000", 1, "???", 1000000);

    //doTest(adapter, "2)", "P G", 2, "P G", 0);
    //doTest(adapter, "3#", "TEX", 3, "TEX", 0);
  }

  @Test
  public void testSpaceAsThousandsSeparator() {
    NVRamScore s = RawScoreParser.createScore("HIGHEST SCORES", "1) BBB       277 437 190");
    assertEquals("BBB", s.getInitials());
    assertEquals(277437190, s.getScore());

    s = RawScoreParser.createTitledScore("BUY-IN HIGHEST SCORES", "DWF     5 000 000 000");
    assertEquals("DWF", s.getInitials());
    assertEquals(5000000000L, s.getScore());

    s = RawScoreParser.createTitledScore("BAT SIGNAL CHALLENGE CHAMPION", "M R        25 000 000");
    assertEquals("M R", s.getInitials());
    assertEquals(25000000, s.getScore());
  }

  @Test
  public void testSuffix() {
    NVRamScore s = RawScoreParser.createTitledScore("COMBO CHAMPION", "W   12 COMBOS");
    assertEquals("W", s.getInitials());
    assertEquals(12, s.getScore());
    assertEquals(" COMBOS", s.getSuffix());

    s = RawScoreParser.createTitledScore("MEDALS CHAMPION", "XAQ   5M");
    assertEquals(5, s.getScore());
    assertEquals("M", s.getSuffix());
  }

  @Test
  public void testValueWithoutInitialsIsNoHighscore() {
    RawScoreParser parser = new RawScoreParser(List.of(), List.of());
    List<String> lines = List.of("REPLAY SCORE", "19.500.000", "", "TOP WATER SLIDERS", "1) TIM   101.000.000",
        "2) RJW    81.000.000", "", "RAPIDS RECORD", "CGB - 9");

    List<NVRamScore> scores = parser.getScores("surfnsaf", lines, true);
    assertEquals(3, scores.size());
    assertEquals("TIM", scores.getFirst().getInitials());

    // but it is used if there is nothing else
    scores = parser.getScores("dummy", List.of("HIGH SCORE", "4.000.000"), true);
    assertEquals(1, scores.size());
    assertEquals(4000000, scores.getFirst().getScore());
  }

  private void doTest(String posInput, String input, int rank, String initials, long score) {
    String[] seps = { ".", ",", "\ufffd", ""};
    for (String sep : seps) {
      String line = (posInput + " " + input).replace(".", sep);

      assertTrue(RawScoreParser.isScoreLine(line));
      NVRamScore s = RawScoreParser.createScore("TEST", line);
      assertEquals(initials, s.getInitials());
      assertEquals(score, s.getScore());
      assertEquals(rank, s.getPosition());
    }

    for (String sep : seps) {
      String line = (input).replace(".", sep);
      assertTrue(RawScoreParser.isTitleScoreLine(line));
      NVRamScore s = RawScoreParser.createTitledScore("TEST", line);
      assertEquals(initials, s.getInitials());
      assertEquals(score, s.getScore());
    }
  }
}
