package net.nvrams.mapping.spike;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/**
 * The S1ST/S1NV container of a Stern SPIKE-1 or SPIKE-2 .nv file, shared by the score parser ({@link SpikeParser}) and the
 * audit/last-game reader ({@link SpikeGameReader}).
 * <p>
 * The container holds a small filesystem. Saves are stored as numbered generations ({@code /data/nv/<namespace>/<area>/00000012})
 * with a {@code .crc32} file next to each generation. An LKRAM generation is an NFI2 blob made of tagged sections
 * ({@code NMEM}, {@code NDAT}, {@code NARR}) identified by a 32-bit chunk ID, e.g. {@code 242B9532} audits,
 * {@code EE0420DD} scores.
 * <p>
 * Ported from PinRead (https://github.com/buffdriver/PinRead), MIT License, Copyright (c) 2026 PinRead contributors.
 */
final class SpikeContainer {

  /** A file of the filesystem, offset is the position of the content in the .nv file. */
  record Entry(int offset, byte[] data) {
  }

  /**
   * The numbered generations of one save area.
   *
   * @param folder the folder of the generations, e.g. {@code /data/nv/KISS/LKRAM}, null if there are none
   * @param paths  generation number -> path, ascending
   */
  record Generations(String folder, NavigableMap<Integer, String> paths) {
    boolean isEmpty() {
      return paths.isEmpty();
    }
  }

  private static final byte[] CONTAINER_MAGIC = {'S', '1', 'S', 'T', 1};
  private static final byte[] FILESYSTEM_MAGIC = {'S', '1', 'N', 'V', 1};
  private static final byte[] BLOB_MAGIC = {'N', 'F', 'I', '2'};
  private static final int FILESYSTEM_START = 14;

  private final int filesystemEnd;
  private final Map<String, Entry> files;

  private SpikeContainer(int filesystemEnd, Map<String, Entry> files) {
    this.filesystemEnd = filesystemEnd;
    this.files = Collections.unmodifiableMap(files);
  }

  /**
   * Reads the filesystem of the container. The container may have more sections (EEPROM) after it.
   */
  static SpikeContainer read(byte[] data) throws IOException {
    require(data != null && matches(data, 0, CONTAINER_MAGIC) && matches(data, 9, FILESYSTEM_MAGIC),
        "Not a supported SPIKE nvram file (S1ST/S1NV v1)");
    long end = 9 + readUInt(data, 5, 4);
    require(end >= FILESYSTEM_START && end <= data.length, "Invalid SPIKE filesystem length");

    Map<String, Entry> files = new LinkedHashMap<>();
    Set<String> seen = new HashSet<>();
    int pos = FILESYSTEM_START;
    while (pos < end) {
      require(pos + 3L <= end, "Truncated SPIKE filesystem entry");
      long type = readUInt(data, pos, 1);   // 1 = file, 2 = folder
      int nameLength = (int) readUInt(data, pos + 1, 2);
      pos += 3;
      require((type == 1 || type == 2) && nameLength > 0 && pos + (long) nameLength + 4 <= end,
          "Invalid SPIKE filesystem entry");
      for (int i = pos; i < pos + nameLength; i++) {
        require(data[i] >= 0, "Non-ASCII SPIKE file name");
      }
      String path = new String(data, pos, nameLength, StandardCharsets.US_ASCII);
      pos += nameLength;
      long size = readUInt(data, pos, 4);
      pos += 4;
      require(pos + size <= end, "Truncated SPIKE file " + path);
      require(type == 1 || size == 0, "Invalid SPIKE folder entry " + path);
      require(seen.add(path), "Duplicate SPIKE file " + path);
      if (type == 1) {
        files.put(path, new Entry(pos, Arrays.copyOfRange(data, pos, pos + (int) size)));
      }
      pos += (int) size;
    }
    return new SpikeContainer((int) end, files);
  }

  /** The position after the filesystem, where further container sections start. */
  int filesystemEnd() {
    return filesystemEnd;
  }

  Map<String, Entry> files() {
    return files;
  }

  boolean isEmpty() {
    return files.isEmpty();
  }

  /**
   * The numbered generations of a save area, e.g. "LKRAM" or "PIN_NVRAM".
   *
   * @throws IOException if the area exists in more than one namespace
   */
  Generations generations(String area) throws IOException {
    Pattern pattern = Pattern.compile("(/data/nv/[^/]+/" + Pattern.quote(area) + ")/([0-9]{8})");
    String folder = null;
    TreeMap<Integer, String> paths = new TreeMap<>();
    for (String path : files.keySet()) {
      Matcher m = pattern.matcher(path);
      if (m.matches()) {
        require(folder == null || folder.equals(m.group(1)), "Multiple SPIKE " + area + " folders: " + folder + ", " + m.group(1));
        folder = m.group(1);
        paths.put(Integer.parseInt(m.group(2)), path);
      }
    }
    return new Generations(folder, Collections.unmodifiableNavigableMap(paths));
  }

  /**
   * @return the file, after checking its content against the {@code .crc32} file next to it
   */
  Entry verified(String path) throws IOException {
    Entry entry = files.get(path);
    require(entry != null, "Missing SPIKE file " + path);
    Entry expected = files.get(path + ".crc32");
    CRC32 crc = new CRC32();
    crc.update(entry.data());
    require(expected != null && expected.data().length == 4 && readUInt(expected.data(), 0, 4) == crc.getValue(), "CRC32 mismatch");
    return entry;
  }

  //---------------------------------------- generation blobs

  /** Checks the NFI2 header and length of a generation blob. */
  static void checkBlob(byte[] blob) throws IOException {
    require(matches(blob, 0, BLOB_MAGIC) && readUInt(blob, 4, 4) + 8 == blob.length, "Invalid NFI2 header/length");
  }

  /**
   * @param tag the section type, "NMEM", "NDAT" or "NARR"
   * @param id  the chunk ID, e.g. 0x242B9532L for the audits
   * @return the positions of all sections with this tag and chunk ID
   */
  static List<Integer> findSections(byte[] blob, String tag, long id) throws IOException {
    List<Integer> found = new ArrayList<>();
    for (int i = 0; i <= blob.length - 12; i++) {
      if (matches(blob, i, tag) && readUInt(blob, i + 8, 4) == id) {
        found.add(i);
      }
    }
    return found;
  }

  //---------------------------------------- bytes

  static boolean matches(byte[] data, int offset, byte[] magic) {
    return offset >= 0 && offset + magic.length <= data.length
        && Arrays.equals(data, offset, offset + magic.length, magic, 0, magic.length);
  }

  static boolean matches(byte[] data, int offset, String tag) {
    if (offset < 0 || offset > data.length - tag.length()) {
      return false;
    }
    for (int i = 0; i < tag.length(); i++) {
      if ((data[offset + i] & 0xFF) != tag.charAt(i)) {
        return false;
      }
    }
    return true;
  }

  /** Reads a little-endian unsigned integer of 1 to 8 bytes. */
  static long readUInt(byte[] data, int offset, int length) throws IOException {
    require(length >= 1 && length <= 8, "Unsupported integer length " + length);
    require(offset >= 0 && offset <= data.length - length, "Truncated SPIKE data");
    long value = 0;
    for (int i = length - 1; i >= 0; i--) {
      value = (value << 8) | (data[offset + i] & 0xFF);
    }
    return value;
  }

  static byte[] slice(byte[] data, int offset, long length) throws IOException {
    require(offset >= 0 && length >= 0 && offset + length <= data.length, "Truncated SPIKE data");
    return Arrays.copyOfRange(data, offset, offset + (int) length);
  }

  static void require(boolean ok, String message) throws IOException {
    if (!ok) {
      throw new IOException(message);
    }
  }
}
