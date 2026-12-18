package net.nvrams.mapping.map;

import java.util.List;

import net.nvrams.mapping.NVRamScore;
import net.nvrams.mapping.common.TextDecoders;

/**
 * Utility methods for decoding specific scores
 */
public class NvRamScoreDecoders {

  public static NVRamScore decodeScore(String rom, NVRamScoreMapping scoreMapping, String label, SparseMemory memory) {
    if (isMonopolyMap(memory)) {
      return decodeMonopolyScore(scoreMapping, label, memory);
    }
    if (hasWhitestarNames(scoreMapping, memory)) {
      return decodeAustinNameScore(scoreMapping, label, memory);
    }
    return scoreMapping.toScore(label, memory);
  }

  /**
   * All Monopoly ROMs (monopoly.map.json, monop233.map.json, monop251.map.json...) store 3 initials plus a token id.
   */
  private static boolean isMonopolyMap(SparseMemory memory) {
    String mapPath = memory.getMapPath();
    if (mapPath == null) {
      return false;
    }
    String mapFileName = mapPath.replace('\\', '/');
    mapFileName = mapFileName.substring(mapFileName.lastIndexOf('/') + 1);
    return mapFileName.startsWith("monop");
  }

  /**
   * Whitestar games store names of up to 10 characters, padded with '[' after a name entry, e.g. "DADD[[[[[[".
   */
  private static boolean hasWhitestarNames(NVRamScoreMapping scoreMapping, SparseMemory memory) {
    NVRamMapping initials = scoreMapping.getInitials();
    if (initials == null) {
      return false;
    }
    return "whitestar".equals(memory.getPlatform())
        && "ch".equals(initials.getEncoding())
        && initials.getLength() != null
        && initials.getLength() == 10;
  }

  private static NVRamScore decodeAustinNameScore(NVRamScoreMapping scoreMapping, String label, SparseMemory memory) {
    List<Integer> initialsBytes = scoreMapping.getInitials().getIntegers(memory);
    String initials = initialsBytes != null ? TextDecoders.austinNameToText(initialsBytes) : "";
    Long value = scoreMapping.getValue(memory);
    return new NVRamScore(initials, value, -1, label);
  }

  private static NVRamScore decodeMonopolyScore(NVRamScoreMapping scoreMapping, String label, SparseMemory memory) {
    List<Integer> initialsBytes = scoreMapping.getInitials().getIntegers(memory);
    String initials = initialsBytes != null ? TextDecoders._monopolyNameToText(initialsBytes) : "";
    String suffix = initialsBytes != null ? TextDecoders.monopolySuffix(initialsBytes) : "";
    Long value = scoreMapping.getValue(memory);
    NVRamScore sc = new NVRamScore(initials, value, -1, label);
    sc.setSuffix(suffix);
    return sc;
  }
}
