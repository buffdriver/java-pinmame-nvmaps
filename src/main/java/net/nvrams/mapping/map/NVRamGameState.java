package net.nvrams.mapping.map;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


/**
 * A collection of memory areas used during a game to store the state of the game (e.g., player #, ball #, 
 * progressive jackpot value, etc.).
 */
public class NVRamGameState extends NVRamObject {

  // A Map with Object as it can contains NVRamMapping or a List<NVRamMapping>
  private Map<String, Object> mappings = new LinkedHashMap<>();

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /**
   * Accepts single mappings as well as lists of mappings (e.g. "recent_scores"), so new list entries
   * in the maps do not break the parsing of the whole map.
   */
  @JsonAnySetter
  void setMapping(String key, JsonNode value) {
    if (value == null || value.isNull()) {
      return;
    }
    if (value.isArray()) {
      List<NVRamMapping> values = new ArrayList<>();
      for (JsonNode node : value) {
        if (node.isObject()) {
          values.add(MAPPER.treeToValue(node, NVRamMapping.class));
        }
      }
      mappings.put(key, values);
    }
    else if (value.isObject()) {
      mappings.put(key, MAPPER.treeToValue(value, NVRamMapping.class));
    }
  }

  @JsonSetter("scores")
  void setScores(List<NVRamMapping> values) {
    mappings.put("scores", values);
  }

  @JsonSetter("final_scores")
  void setFinalScores(List<NVRamMapping> values) {
    mappings.put("final_scores", values);
  }

  public NVRamMapping getPlayerCount() {
    return (NVRamMapping) mappings.get("player_count");
  }

  public NVRamMapping getCurrentPlayer() {
    return (NVRamMapping) mappings.get("current_player");
  }

  @SuppressWarnings("unchecked")
  public List<NVRamMapping> getScores() {
    return (List<NVRamMapping>) mappings.get("scores");
  }

  @SuppressWarnings("unchecked")
  public List<NVRamMapping> getMappings() {
    List<NVRamMapping> collector = new ArrayList<>();
    for (String key : mappings.keySet()) {
      Object m = mappings.get(key);
      if (m instanceof NVRamMapping) {
        collector.add((NVRamMapping) m);
      }
      else if (m instanceof List) {
        collector.addAll((List<NVRamMapping>) m);
      }
    }
    return collector;
  }

}
