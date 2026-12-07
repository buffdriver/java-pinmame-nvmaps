package net.nvrams.mapping.spike;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.nvrams.mapping.NVRamParser;
import net.nvrams.mapping.NVRamScore;

/**
 * Parser for Stern SPIKE-1 .nv files.
 * Ported from PinRead 0.6.3 (https://github.com/buffdriver/PinRead), MIT License, Copyright (c) 2026 PinRead contributors.
 *
 * Supported layouts: LKRAM generations, WrestleMania versioned saves and ELG bridge EEPROM.
 * Versioned saves use the highest numbered valid copy. ELG score integrity is unverified.
 * Expanded layouts ported from the approved PinRead baseline 0396f39 (MIT).
 */
public class SpikeParser implements NVRamParser {
  private final static Logger LOG = LoggerFactory.getLogger(SpikeParser.class);

  private static final Set<String> SUPPORTED_ROMS = Set.of(
      "gbust_117", "gbust_117h", "got_137", "got_137h", "kiss15_141", "kiss15_141h", "pabst_101", "wnbjm_155",
      "primus_103", "wwe_135", "tfcp_1018");

  private static final String GRAND_CHAMPION = "GRAND CHAMPION";
  private static final String HIGHEST_SCORES = "HIGHEST SCORES";

  private static final byte[] CONTAINER_MAGIC = {'S', '1', 'S', 'T', 1};
  private static final byte[] FILESYSTEM_MAGIC = {'S', '1', 'N', 'V', 1};
  private static final byte[] BLOB_MAGIC = {'N', 'F', 'I', '2'};
  private static final byte[] BLOCK_MAGIC = {'N', 'M', 'E', 'M'};
  private static final byte[] SCORES_MAGIC = {(byte) 0xdd, 0x20, 0x04, (byte) 0xee};

  private static final Pattern GENERATION_PATH = Pattern.compile("(/data/nv/[^/]+/LKRAM)/([0-9]{8})");

  private static final String WWE_PREFIX = "/data/wwe-g1-1.35.0.r.";
  private static final Pattern WWE_REVISION = Pattern.compile("[0-9]{1,8}");
  private static final int WWE_SIZE = 12044;
  private static final int[] WWE_OFFSETS = {0x0d24, 0x0d04, 0x0ce4, 0x0cc4, 0x0ca4, 0x0c84};
  private static final String COMBO_CHAMPION = "COMBO CHAMPION";
  private static final int ELG_BRIDGE = 0x8000;
  private static final int ELG_SIZE = 64;
  private static final int ELG_SCORE_OFFSET = 11;

  private static final int NAME_LENGTH = 24;
  /** Slot 0 is unused, 1 is the grand champion, 2-5 the high scores. Known later slots are mapped per ROM. */
  private static final int LAST_RANKED_SLOT = 5;

  // PinRead championship research, approved baseline dbd5915 (MIT).
  // https://github.com/buffdriver/PinRead/tree/baseline/spike1-championships
  // Arrays are indexed by physical slot minus six, not by display position.
  private static final String[] KISS = {
      "CITY COMBO CHAMPION", "HEAVEN'S ON FIRE CHAMPION", "KISS ARMY CHAMPION", "ROCK CITY CHAMPION"
  };
  private static final String[] GHOSTBUSTERS = {
      "GOZER CHAMPION", "TERROR DOG CHAMPION", "SUPER JACKPOT CHAMPION", "LOOPIN SUPERS CHAMPION",
      "STORAGE FACILITY CHAMPION", "MASS HYSTERIA CHAMPION", "MIDNIGHT MADNESS CHAMPION",
      "ARE YOU A GOD? CHAMPION", "GOD MODE CHAMPION"
  };
  private static final String[] GOT = {
      "TARGARYEN CHAMPION", "STARK CHAMPION", "BARATHEON CHAMPION", "GREYJOY CHAMPION",
      "LANNISTER CHAMPION", "MARTELL CHAMPION", "TYRELL CHAMPION", "WINTER IS COMING CHAMPION",
      "WINTER HAS COME CHAMPION", "HAND OF THE KING CHAMPION", "IRON THRONE CHAMPION",
      "MIDNIGHT MADNESS CHAMPION"
  };
  // Midnight Madness is not observed in attract mode and is appended by convention.
  private static final int[] GOT_ORDER = {6, 7, 8, 10, 9, 12, 11, 13, 14, 15, 16, 17};
  private record ChampionshipLayout(String namespace, String[] labels) {}

  private static ChampionshipLayout championshipLayout(String rom) {
    if (rom == null) {
      return null;
    }
    return switch (rom) {
      case "kiss15_141" -> new ChampionshipLayout("KISS", KISS);
      case "kiss15_141h" -> new ChampionshipLayout("KISS_LE", KISS);
      case "gbust_117" -> new ChampionshipLayout("ghostbusters_pro", GHOSTBUSTERS);
      case "gbust_117h" -> new ChampionshipLayout("ghostbusters_le", GHOSTBUSTERS);
      case "got_137" -> new ChampionshipLayout("GOT", GOT);
      case "got_137h" -> new ChampionshipLayout("GOT_LE", GOT);
      default -> null;
    };
  }

  private static boolean isChampionship(String rom, String label) {
    ChampionshipLayout layout = championshipLayout(rom);
    return ("wwe_135".equals(rom) && COMBO_CHAMPION.equals(label))
        || (layout != null && Arrays.asList(layout.labels()).contains(label));
  }

  private static String championshipSuffix(String label, long value) {
    return switch (label) {
      case "CITY COMBO CHAMPION", COMBO_CHAMPION -> value == 1 ? "COMBO" : "COMBOS";
      case "LOOPIN SUPERS CHAMPION" -> value == 1 ? "LOOP" : "LOOPS";
      default -> null;
    };
  }


  public Set<String> getSupportedRoms() {
    return SUPPORTED_ROMS;
  }

  @Override
  public boolean isSupportedRom(String rom) {
    return SUPPORTED_ROMS.contains(rom);
  }

  @Override
  public List<NVRamScore> parseNvRam(String rom, File nvRam, Locale locale, boolean parseAll) throws IOException {
    return parseScores(Files.readAllBytes(nvRam.toPath()), rom, parseAll);
  }

  @Override
  public List<String> getRaw(String rom, File nvRam, Locale locale) throws IOException {
    List<String> raw = new ArrayList<>();
    String currentLabel = null;
    for (NVRamScore score : parseNvRam(rom, nvRam, locale, true)) {
      if (!score.getLabel().equals(currentLabel)) {
        if (currentLabel != null) {
          raw.add("");
        }
        currentLabel = score.getLabel();
        raw.add(currentLabel);
      }
      raw.add(score.toRaw(locale));
    }
    return raw;
  }

  /**
   * Does not use NVRamScore.fromRaw(), as SPIKE names may contain any printable character.
   */
  @Override
  public List<NVRamScore> parseRaw(String rom, List<String> lines, Locale locale, boolean parseAll) throws IOException {
    List<NVRamScore> scores = new ArrayList<>();
    String label = null;
    boolean expectLabel = true;
    for (String line : lines) {
      if (line.isBlank()) {
        expectLabel = true;
      }
      else if (expectLabel) {
        label = line.trim();
        if (!GRAND_CHAMPION.equals(label) && !HIGHEST_SCORES.equals(label) && !isChampionship(rom, label)) {
          throw new IOException("Unknown section '" + label + "', the text was not created from a SPIKE nvram");
        }
        expectLabel = false;
      }
      else {
        NVRamScore score = parseRawLine(line, label);
        if (parseAll || !isChampionship(rom, label)) {
          scores.add(score);
        }
      }
    }
    return scores;
  }

  private NVRamScore parseRawLine(String line, String label) throws IOException {
    int position = -1;
    String text = line;
    if (HIGHEST_SCORES.equals(label)) {
      int space = line.indexOf(' ');
      if (!line.matches("#\\d+ .*")) {
        throw new IOException("Missing position in score line '" + line + "'");
      }
      position = Integer.parseInt(line.substring(1, space));
      text = line.substring(space + 1);
    }

    // name and score are separated by at least 3 spaces
    int separator = text.lastIndexOf("   ");
    String name = separator >= 0 ? text.substring(0, separator) : "";
    String digits = text.substring(separator >= 0 ? separator : 0).replaceAll("\\D", "");
    if (digits.isEmpty()) {
      throw new IOException("Missing score in line '" + line + "'");
    }
    NVRamScore score = new NVRamScore(name, Long.valueOf(digits), position, label);
    score.setSuffix(championshipSuffix(label, score.getScore()));
    score.setRawScore(line);
    return score;
  }

  //---------------------------------------- binary format

  List<NVRamScore> parseScores(byte[] data) throws IOException {
    return parseScores(data, null, false);
  }

  List<NVRamScore> parseScores(byte[] data, String rom, boolean parseAll) throws IOException {
    Map<String, byte[]> files = readFiles(data);
    if ("wwe_135".equals(rom)) {
      return readWwe(files, parseAll);
    }
    if ("tfcp_1018".equals(rom)) {
      return readElg(data, files);
    }

    String folder = null;
    TreeMap<Integer, String> generations = new TreeMap<>();
    for (String path : files.keySet()) {
      Matcher m = GENERATION_PATH.matcher(path);
      if (m.matches()) {
        if (folder != null && !folder.equals(m.group(1))) {
          throw new IOException("Multiple SPIKE score folders, cannot determine the latest scores");
        }
        folder = m.group(1);
        generations.put(Integer.valueOf(m.group(2)), path);
      }
    }

    for (String path : generations.descendingMap().values()) {
      try {
        byte[] blob = files.get(path);
        checkCrc(blob, files.get(path + ".crc32"));
        return readScoreBlock(blob, rom, path, parseAll);
      }
      catch (IOException e) {
        LOG.warn("Ignoring SPIKE save {}, scores may be outdated: {}", path, e.getMessage());
      }
    }
    throw new IOException("No valid SPIKE score block found");
  }

  /** WrestleMania uses numbered files rather than LKRAM. */
  private List<NVRamScore> readWwe(Map<String, byte[]> files, boolean parseAll) throws IOException {
    TreeMap<Integer, String> revisions = new TreeMap<>();
    for (String path : files.keySet()) {
      if (GENERATION_PATH.matcher(path).matches()) {
        throw new IOException("Conflicting LKRAM and WrestleMania save layouts");
      }
      if (path.startsWith(WWE_PREFIX)) {
        String revision = path.substring(WWE_PREFIX.length());
        if (!WWE_REVISION.matcher(revision).matches()) {
          throw new IOException("Unsupported WrestleMania revision name");
        }
        if (revisions.put(Integer.valueOf(revision), path) != null) {
          throw new IOException("Duplicate numeric WrestleMania revision");
        }
      }
    }
    for (String path : revisions.descendingMap().values()) {
      try {
        return readWweBlock(files.get(path), parseAll);
      }
      catch (IOException e) {
        LOG.warn("Ignoring WrestleMania save {}, scores may be outdated: {}", path, e.getMessage());
      }
    }
    throw new IOException("No valid WrestleMania score revision");
  }

  private List<NVRamScore> readWweBlock(byte[] blob, boolean parseAll) throws IOException {
    if (blob.length != WWE_SIZE) {
      throw new IOException("Unexpected WrestleMania save size");
    }
    long sum = readUInt(blob, blob.length - 4, 4);
    for (int i = 0; i < blob.length - 4; i++) {
      sum += blob[i] & 0xff;
    }
    if ((sum & 0xffffffffL) != 0xffffffffL) {
      throw new IOException("WrestleMania file checksum mismatch");
    }
    List<NVRamScore> scores = new ArrayList<>();
    for (int i = 0; i < WWE_OFFSETS.length; i++) {
      byte[] record = slice(blob, WWE_OFFSETS[i], 32);
      if (isEmpty(record)) {
        continue;
      }
      int slot = i + 1;
      checkRecord(record, 28, slot);
      String name = readName(record, slot);
      long value = readUInt(record, 24, 4);
      if (slot <= LAST_RANKED_SLOT) {
        scores.add(ranked(name, value, slot));
      }
      else if (parseAll) {
        NVRamScore score = new NVRamScore(name, value, -1, COMBO_CHAMPION);
        score.setSuffix(championshipSuffix(COMBO_CHAMPION, value));
        scores.add(score);
      }
    }
    return scores;
  }

  /** S1ST v1 EEPROM section: LE uint32 length, then repeated LE uint16 device ID,
   * LE uint32 payload length and payload. The ELG bridge is device 0x8000.
   * The game-level checksum and non-default scores remain unverified.
   */
  private List<NVRamScore> readElg(byte[] data, Map<String, byte[]> files) throws IOException {
    if (!files.isEmpty()) {
      throw new IOException("Unexpected embedded filesystem for Transformers ELG");
    }
    int pos = (int) (9 + readUInt(data, 5, 4));
    long length = readUInt(data, pos, 4);
    pos += 4;
    if (pos + length != data.length) {
      throw new IOException("Invalid SPIKE EEPROM section length");
    }
    Set<Integer> seen = new HashSet<>();
    byte[] bridge = null;
    while (pos < data.length) {
      int device = (int) readUInt(data, pos, 2);
      long size = readUInt(data, pos + 2, 4);
      pos += 6;
      if (size == 0 || size > data.length - pos) {
        throw new IOException("Invalid SPIKE EEPROM payload length");
      }
      if (!seen.add(device)) {
        throw new IOException("Duplicate SPIKE EEPROM device");
      }
      if (device == ELG_BRIDGE) {
        if (size != ELG_SIZE) {
          throw new IOException("Expected 64-byte ELG bridge EEPROM");
        }
        bridge = slice(data, pos, size);
      }
      pos += (int) size;
    }
    if (bridge == null) {
      throw new IOException("Missing ELG bridge EEPROM");
    }
    List<NVRamScore> scores = new ArrayList<>();
    for (int slot = 1; slot <= LAST_RANKED_SLOT; slot++) {
      int off = ELG_SCORE_OFFSET + (slot - 1) * 7;
      for (int i = off; i < off + 3; i++) {
        if (bridge[i] < 32 || bridge[i] > 126) {
          throw new IOException("Invalid ELG initials at slot " + slot);
        }
      }
      String name = new String(bridge, off, 3, StandardCharsets.US_ASCII);
      if (name.isBlank()) {
        throw new IOException("Uninitialized ELG initials at slot " + slot);
      }
      scores.add(ranked(name, readUInt(bridge, off + 3, 4), slot));
    }
    LOG.warn("Transformers ELG score integrity checksum is unverified; mapping validated against factory display only");
    return scores;
  }

  private static NVRamScore ranked(String name, long value, int slot) {
    return slot == 1
        ? new NVRamScore(name, value, -1, GRAND_CHAMPION)
        : new NVRamScore(name, value, slot - 1, HIGHEST_SCORES);
  }

  private Map<String, byte[]> readFiles(byte[] data) throws IOException {
    if (!matches(data, 0, CONTAINER_MAGIC) || !matches(data, 9, FILESYSTEM_MAGIC)) {
      throw new IOException("Not a supported SPIKE-1 nvram file");
    }
    long end = 9 + readUInt(data, 5, 4);
    if (end < 14 || end > data.length) {
      throw new IOException("Invalid SPIKE filesystem length");
    }

    // only look at the filesystem, the container may have trailing data
    byte[] fs = Arrays.copyOf(data, (int) end);
    Map<String, byte[]> files = new LinkedHashMap<>();
    int pos = 14;
    while (pos < fs.length) {
      long type = readUInt(fs, pos, 1);   // 1 = file, 2 = folder
      int nameLength = (int) readUInt(fs, pos + 1, 2);
      if ((type != 1 && type != 2) || nameLength == 0) {
        throw new IOException("Invalid SPIKE filesystem entry");
      }
      String path = new String(slice(fs, pos + 3, nameLength), StandardCharsets.US_ASCII);
      pos += 3 + nameLength;
      long size = readUInt(fs, pos, 4);
      byte[] content = slice(fs, pos + 4, size);
      pos += 4 + content.length;
      if (type == 2 && size != 0) {
        throw new IOException("Invalid SPIKE folder entry " + path);
      }
      if (type == 1 && files.put(path, content) != null) {
        throw new IOException("Duplicate SPIKE file " + path);
      }
    }
    return files;
  }

  private void checkCrc(byte[] blob, byte[] expected) throws IOException {
    CRC32 crc = new CRC32();
    crc.update(blob);
    if (expected == null || expected.length != 4 || readUInt(expected, 0, 4) != crc.getValue()) {
      throw new IOException("CRC32 mismatch");
    }
  }

  private List<NVRamScore> readScoreBlock(byte[] blob, String rom, String path, boolean parseAll) throws IOException {
    if (!matches(blob, 0, BLOB_MAGIC) || readUInt(blob, 4, 4) + 8 != blob.length) {
      throw new IOException("Invalid score file header");
    }

    int block = -1;
    for (int i = 0; i < blob.length; i++) {
      if (matches(blob, i, BLOCK_MAGIC) && matches(blob, i + 8, SCORES_MAGIC)) {
        if (block >= 0) {
          throw new IOException("More than one score block");
        }
        block = i;
      }
    }
    if (block < 0) {
      throw new IOException("No score block");
    }

    long length = readUInt(blob, block + 4, 4);
    long stride = readUInt(blob, block + 12, 4);
    long count = readUInt(blob, block + 16, 4);
    if ((stride != 32 && stride != 40) || count < 6 || count > 256 || length != 12 + stride * count) {
      throw new IOException("Unsupported score record dimensions");
    }

    int scoreLength = stride == 32 ? 4 : 8;
    List<NVRamScore> scores = new ArrayList<>();
    ChampionshipLayout layout = championshipLayout(rom);
    boolean includeChampionships = parseAll && layout != null && stride == 40
        && count == 6 + layout.labels().length
        && path.startsWith("/data/nv/" + layout.namespace() + "/LKRAM/");
    Map<Integer, NVRamScore> championships = new LinkedHashMap<>();
    // All populated records are validated, even when only ranked scores are requested.
    for (int slot = 0; slot < count; slot++) {
      byte[] record = slice(blob, block + 20 + slot * (int) stride, stride);
      if (isEmpty(record)) {
        continue;
      }
      checkRecord(record, NAME_LENGTH + scoreLength, slot);
      String name = readName(record, slot);
      if (slot >= 1 && slot <= LAST_RANKED_SLOT) {
        long score = readUInt(record, NAME_LENGTH, scoreLength);
        scores.add(slot == 1
            ? new NVRamScore(name, score, -1, GRAND_CHAMPION)
            : new NVRamScore(name, score, slot - 1, HIGHEST_SCORES));
      }
      else if (includeChampionships && slot >= 6) {
        long value = readUInt(record, NAME_LENGTH, scoreLength);
        String label = layout.labels()[slot - 6];
        NVRamScore score = new NVRamScore(name, value, -1, label);
        score.setSuffix(championshipSuffix(label, value));
        championships.put(slot, score);
      }
    }
    if (includeChampionships && layout.labels() == GOT) {
      for (int slot : GOT_ORDER) {
        if (championships.containsKey(slot)) {
          scores.add(championships.get(slot));
        }
      }
    }
    else {
      scores.addAll(championships.values());
    }
    return scores;
  }

  private void checkRecord(byte[] record, int checksumOffset, int slot) throws IOException {
    long sum = readUInt(record, checksumOffset, 2);
    for (int i = 0; i < checksumOffset; i++) {
      sum += record[i] & 0xFF;
    }
    if ((sum & 0xFFFF) != 0xFFFF) {
      throw new IOException("Score checksum mismatch at slot " + slot);
    }
  }

  private String readName(byte[] record, int slot) throws IOException {
    int length = 0;
    while (length < NAME_LENGTH && record[length] != 0) {
      if (record[length] < 32 || record[length] > 126) {
        throw new IOException("Invalid initials at slot " + slot);
      }
      length++;
    }
    if (length == 0) {
      throw new IOException("Missing initials at slot " + slot);
    }
    return new String(record, 0, length, StandardCharsets.US_ASCII);
  }

  private static boolean isEmpty(byte[] record) {
    for (byte b : record) {
      if (b != 0) {
        return false;
      }
    }
    return true;
  }

  private static boolean matches(byte[] data, int offset, byte[] magic) {
    return offset + magic.length <= data.length
        && Arrays.equals(data, offset, offset + magic.length, magic, 0, magic.length);
  }

  private static byte[] slice(byte[] data, int offset, long length) throws IOException {
    if (offset + length > data.length) {
      throw new IOException("Truncated SPIKE data");
    }
    return Arrays.copyOfRange(data, offset, offset + (int) length);
  }

  /** Reads a little-endian unsigned integer */
  private static long readUInt(byte[] data, int offset, int length) throws IOException {
    if (offset + length > data.length) {
      throw new IOException("Truncated SPIKE data");
    }
    long value = 0;
    for (int i = length - 1; i >= 0; i--) {
      value = (value << 8) | (data[offset + i] & 0xFF);
    }
    return value;
  }
}
