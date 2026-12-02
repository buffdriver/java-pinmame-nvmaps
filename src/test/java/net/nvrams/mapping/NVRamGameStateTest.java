package net.nvrams.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;

import net.nvrams.mapping.map.NVRamMap;
import tools.jackson.databind.ObjectMapper;

public class NVRamGameStateTest {

  @Test
  public void testListEntries() throws Exception {
    String json = "{\"game_state\": {"
        + "\"scores\": [{\"label\": \"Player 1\", \"start\": 1, \"length\": 4, \"encoding\": \"bcd\"}],"
        + "\"player_count\": {\"label\": \"Player Count\", \"start\": 10, \"encoding\": \"int\"},"
        + "\"recent_scores\": [{\"label\": \"Recent Game 1\", \"start\": 20, \"length\": 4, \"encoding\": \"bcd\"},"
        + "                    {\"label\": \"Recent Game 2\", \"start\": 24, \"length\": 4, \"encoding\": \"bcd\"}]"
        + "}}";
    NVRamMap map = new ObjectMapper().readValue(json, NVRamMap.class);
    assertNotNull(map.getGameState().getPlayerCount());
    assertEquals(1, map.getGameState().getScores().size());
    assertEquals(4, map.getGameState().getMappings().size());
  }
}
