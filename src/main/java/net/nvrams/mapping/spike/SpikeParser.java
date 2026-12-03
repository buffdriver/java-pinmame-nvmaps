package net.nvrams.mapping.spike;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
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
 * The file contains a small filesystem with several numbered generations of the score block.
 * The newest generation with valid checksums is used.
 */
public class SpikeParser implements NVRamParser {
  private final static Logger LOG = LoggerFactory.getLogger(SpikeParser.class);

  private static final Set<String> SUPPORTED_ROMS = Set.of(
      "gbust_117", "gbust_117h", "got_137", "got_137h", "kiss15_141", "kiss15_141h", "pabst_101", "wnbjm_155");

  private static final String GRAND_CHAMPION = "GRAND CHAMPION";
  private static final String HIGHEST_SCORES = "HIGHEST SCORES";

  private static final byte[] CONTAINER_MAGIC = {'S', '1', 'S', 'T', 1};
  private static final byte[] FILESYSTEM_MAGIC = {'S', '1', 'N', 'V', 1};
  private static final byte[] BLOB_MAGIC = {'N', 'F', 'I', '2'};
  private static final byte[] BLOCK_MAGIC = {'N', 'M', 'E', 'M'};
  private static final byte[] SCORES_MAGIC = {(byte) 0xdd, 0x20, 0x04, (byte) 0xee};

  private static final Pattern GENERATION_PATH = Pattern.compile("(/data/nv/[^/]+/LKRAM)/([0-9]{8})");

  private static final int NAME_LENGTH = 24;
  /** Slot 0 is unused, 1 is the grand champion, 2-5 the high scores. The meaning of later slots is unknown. */
  private static final int LAST_RANKED_SLOT = 5;

  public Set<String> getSupportedRoms() {
    return SUPPORTED_ROMS;
  }

  @Override
  public boolean isSupportedRom(String rom) {
    return SUPPORTED_ROMS.contains(rom);
  }

  @Override
  public List<NVRamScore> parseNvRam(String rom, File nvRam, Locale locale, boolean parseAll) throws IOException {
    return parseScores(Files.readAllBytes(nvRam.toPath()));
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
        if (!GRAND_CHAMPION.equals(label) && !HIGHEST_SCORES.equals(label)) {
          throw new IOException("Unknown section '" + label + "', the text was not created from a SPIKE nvram");
        }
        expectLabel = false;
      }
      else {
        scores.add(parseRawLine(line, label));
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
    score.setRawScore(line);
    return score;
  }

  //---------------------------------------- binary format

  List<NVRamScore> parseScores(byte[] data) throws IOException {
    Map<String, byte[]> files = readFiles(data);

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
        return readScoreBlock(blob);
      }
      catch (IOException e) {
        LOG.warn("Ignoring SPIKE save {}, scores may be outdated: {}", path, e.getMessage());
      }
    }
    throw new IOException("No valid SPIKE score block found");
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

  private List<NVRamScore> readScoreBlock(byte[] blob) throws IOException {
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
    // the records after the ranked ones are still validated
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
