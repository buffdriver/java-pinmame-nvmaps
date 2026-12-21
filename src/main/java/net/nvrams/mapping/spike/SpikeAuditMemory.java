package net.nvrams.mapping.spike;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import net.nvrams.mapping.map.NVRamMap;
import net.nvrams.mapping.map.NVRamMetadata;
import net.nvrams.mapping.map.SparseMemory;

/**
 * Read-only SPIKE-1 audit projection for the normal NVRAM map decoder.
 * Uses the verified LKRAM records from {@link SpikeGameReader}.
 * Ported from PinRead (https://github.com/buffdriver/PinRead), MIT License,
 * Copyright (c) 2026 PinRead contributors.
 */
public final class SpikeAuditMemory {

  private static final String PLATFORM = "stern-spike1";
  private static final int RECORD_SIZE = 16;
  private static final int TOTAL_SIZE = 4;

  private SpikeAuditMemory() {
  }

  public static boolean isSpikeMap(NVRamMap map) {
    return map != null && map.getMetadata() != null
        && PLATFORM.equals(map.getMetadata().getPlatform());
  }

  /**
   * Loads only the accumulated audit counters. Adjustment, score, pending
   * count, checksum, and game-state addresses are deliberately not populated.
   */
  public static SparseMemory read(NVRamMap map, byte[] data) throws IOException {
    if (!isSpikeMap(map)) {
      throw new IOException("Not a SPIKE-1 map");
    }
    NVRamMetadata metadata = map.getMetadata();
    String rom = map.getRom();
    if (rom == null || metadata.getRoms() == null
        || !Arrays.asList(metadata.getRoms()).contains(rom)) {
      throw new IOException("ROM is not declared by the SPIKE-1 map");
    }

    AuditLayout layout = auditLayout(metadata.getValidation());
    // The existing reader validates the exact namespace, newest generation,
    // CRC, record dimensions, individual checksums and duplicate totals.
    SpikeGameReader.AuditSave save = SpikeGameReader.readAudits(data, rom).latest();
    if (save.records().size() != layout.count()) {
      throw new IOException("SPIKE-1 audit map count does not match LKRAM");
    }

    SparseMemory memory = new SparseMemory(map);
    for (SpikeGameReader.AuditRecord record : save.records()) {
      // The map lists memory addresses in ascending order, while LKRAM
      // records are ordered by ID, with ID 1 at the highest address.
      int address = layout.start() + (layout.count() - record.slot()) * RECORD_SIZE;
      int offset = record.offset();
      memory.updateMemory(address, Arrays.copyOfRange(data, offset, offset + TOTAL_SIZE));
    }
    return memory;
  }

  private record AuditLayout(int start, int count) {
  }

  /**
   * The draft SPIKE map format describes the audit array as a repeating
   * 14-byte complemented 16-bit checksum entry with a 16-byte stride.
   * Require one unambiguous descriptor; do not depend on its label/order.
   */
  private static AuditLayout auditLayout(Map<String, Object> validation) throws IOException {
    if (validation == null || !(validation.get("checksum") instanceof List<?> checksums)) {
      throw new IOException("SPIKE-1 map has no validation checksums");
    }

    AuditLayout result = null;
    for (Object entry : checksums) {
      if (!(entry instanceof Map<?, ?> checksum)
          || !(checksum.get("repeat") instanceof Map<?, ?> repeat)) {
        continue;
      }
      if (!Integer.valueOf(RECORD_SIZE).equals(repeat.get("step"))
          || !Integer.valueOf(14).equals(checksum.get("length"))
          || !Integer.valueOf(16).equals(checksum.get("bits"))) {
        continue;
      }
      if (result != null || !Boolean.TRUE.equals(checksum.get("complement"))
          || checksum.containsKey("end") || checksum.containsKey("checksum")) {
        throw new IOException("Unsupported or ambiguous SPIKE-1 audit validation descriptor");
      }
      int start = mapInteger(checksum.get("start"));
      int count = mapInteger(repeat.get("count"));
      if (start < 0x8000 || count < 1 || count > 4096
          || (long) start + (long) count * RECORD_SIZE > 0x08000000L) {
        throw new IOException("Invalid SPIKE-1 audit map range");
      }
      result = new AuditLayout(start, count);
    }
    if (result == null) {
      throw new IOException("No SPIKE-1 audit checksum descriptor");
    }
    return result;
  }

  private static int mapInteger(Object value) throws IOException {
    try {
      if (value instanceof Integer integer) {
        return integer;
      }
      if (value instanceof Long number) {
        return Math.toIntExact(number);
      }
      if (value instanceof String string && string.matches("0[xX][0-9a-fA-F]+")) {
        return Math.toIntExact(Long.parseLong(string.substring(2), 16));
      }
    }
    catch (ArithmeticException | NumberFormatException e) {
      throw new IOException("Invalid SPIKE-1 map integer", e);
    }
    throw new IOException("Invalid SPIKE-1 map integer: " + value);
  }
}
