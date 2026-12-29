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
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.nvrams.mapping.NVRamParser;
import net.nvrams.mapping.NVRamScore;

import static net.nvrams.mapping.spike.SpikeContainer.readUInt;
import static net.nvrams.mapping.spike.SpikeContainer.slice;

/**
 * Parser for Stern SPIKE-1 and supported SPIKE-2 .nv files.
 * Ported from PinRead 0.6.3 (https://github.com/buffdriver/PinRead), MIT License, Copyright (c) 2026 PinRead contributors.
 *
 * Supported layouts: LKRAM generations, WrestleMania versioned saves and ELG bridge EEPROM.
 * The container itself is read by {@link SpikeContainer}.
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

  private static final String LKRAM = "LKRAM";
  private static final long SCORES_CHUNK = 0xEE0420DDL;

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
    Set<String> roms = new HashSet<>(SUPPORTED_ROMS);
    roms.addAll(Spike2RankedScores.getSupportedRoms());
    return Set.copyOf(roms);
  }

  @Override
  public boolean isSupportedRom(String rom) {
    return rom != null && (SUPPORTED_ROMS.contains(rom.toLowerCase(Locale.ROOT)) || Spike2RankedScores.isSupportedRom(rom));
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
    rom = rom == null ? null : rom.toLowerCase(Locale.ROOT);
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
    rom = rom == null ? null : rom.toLowerCase(Locale.ROOT);
    if (Spike2RankedScores.isSupportedRom(rom)) {
      return Spike2RankedScores.parseScores(rom, data);
    }
    SpikeContainer container = SpikeContainer.read(data);
    if ("wwe_135".equals(rom)) {
      return readWwe(container, parseAll);
    }
    if ("tfcp_1018".equals(rom)) {
      return readElg(data, container);
    }

    // scores are not lost by an invalid newest generation, an older valid one is used
    for (String path : container.generations(LKRAM).paths().descendingMap().values()) {
      try {
        byte[] blob = container.verified(path).data();
        return readScoreBlock(blob, rom, path, parseAll);
      }
      catch (IOException e) {
        LOG.warn("Ignoring SPIKE save {}, scores may be outdated: {}", path, e.getMessage());
      }
    }
    throw new IOException("No valid SPIKE score block found");
  }

  /** WrestleMania uses numbered files rather than LKRAM. */
  private List<NVRamScore> readWwe(SpikeContainer container, boolean parseAll) throws IOException {
    if (!container.generations(LKRAM).isEmpty()) {
      throw new IOException("Conflicting LKRAM and WrestleMania save layouts");
    }
    TreeMap<Integer, String> revisions = new TreeMap<>();
    for (String path : container.files().keySet()) {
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
        return readWweBlock(container.files().get(path).data(), parseAll);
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
  private List<NVRamScore> readElg(byte[] data, SpikeContainer container) throws IOException {
    if (!container.isEmpty()) {
      throw new IOException("Unexpected embedded filesystem for Transformers ELG");
    }
    int pos = container.filesystemEnd();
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

  private List<NVRamScore> readScoreBlock(byte[] blob, String rom, String path, boolean parseAll) throws IOException {
    SpikeContainer.checkBlob(blob);
    List<Integer> blocks = SpikeContainer.findSections(blob, "NMEM", SCORES_CHUNK);
    if (blocks.size() > 1) {
      throw new IOException("More than one score block");
    }
    if (blocks.isEmpty()) {
      throw new IOException("No score block");
    }
    int block = blocks.get(0);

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
}
