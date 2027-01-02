package net.nvrams.mapping.spike;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import net.nvrams.mapping.map.NVRamMap;
import net.nvrams.mapping.map.SparseMemory;

/**
 * Read-only SPIKE-1 audit projection for the normal NVRAM map decoder.
 * Uses the verified LKRAM records from {@link SpikeGameReader}.
 * Ported from PinRead (https://github.com/buffdriver/PinRead), MIT License,
 * Copyright (c) 2026 PinRead contributors.
 */
public final class SpikeAuditMemory {

  private static final String PLATFORM = "stern-spike1";
  private static final String AUDIT_CHUNK_ID = "0x242B9532";
  private static final int RECORD_SIZE = 16;
  private static final int TOTAL_SIZE = 4;

  private SpikeAuditMemory() {
  }

  public static boolean isSpikeMap(NVRamMap map) {
    return map != null && map.getMetadata() != null
        && map.getMetadata().getPlatform() != null
        && map.getMetadata().getPlatform().matches(PLATFORM + "(?:\\.[0-9a-f]{8})?");
  }

  /**
   * Loads only the accumulated audit counters. Adjustment, score, pending
   * count, checksum, and game-state addresses are deliberately not populated.
   */
  public static SparseMemory read(NVRamMap map, byte[] data) throws IOException {
    layout(map);
    return read(map, SpikeGameReader.readAudits(data, map.getRom()), null);
  }

  /** Map generation for a previously validated exact-ROM audit snapshot. */
  public static SparseMemory read(NVRamMap map, SpikeGameReader.AuditSnapshot snapshot,
                                  Integer generation) throws IOException {
    AuditLayout layout = layout(map);
    if (!map.getRom().equals(snapshot.rom())) {
      throw new IOException("SPIKE-1 snapshot ROM mismatch");
    }
    SpikeGameReader.AuditSave save = generation == null ? snapshot.latest() : snapshot.saves().get(generation);
    if (save == null || save.records().size() != layout.count()) {
      throw new IOException("SPIKE-1 audit generation unavailable or wrong size");
    }
    SparseMemory memory = new SparseMemory(map);
    for (SpikeGameReader.AuditRecord record : save.records()) {
      long value = record.accumulated();
      memory.updateMemory(address(layout, record.slot()),
          new byte[]{(byte) value, (byte) (value >>> 8), (byte) (value >>> 16), (byte) (value >>> 24)});
    }
    return memory;
  }

  /** Only for rule generation: expose the same numeric locations, not a fabricated NVRAM save. */
  public static SparseMemory synthetic(NVRamMap map) throws IOException {
    AuditLayout layout = layout(map);
    SparseMemory memory = new SparseMemory(map);
    for (int slot = 1; slot <= layout.count(); slot++) {
      memory.updateMemory(address(layout, slot), new byte[TOTAL_SIZE]);
    }
    return memory;
  }

  private static int address(AuditLayout layout, int slot) {
    return layout.start() + (layout.count() - slot) * RECORD_SIZE;
  }

  private static AuditLayout layout(NVRamMap map) throws IOException {
    if (!isSpikeMap(map) || map.getRom() == null || map.getMetadata().getRoms() == null
        || !Arrays.asList(map.getMetadata().getRoms()).contains(map.getRom())) {
      throw new IOException("ROM is not declared by a SPIKE-1 map");
    }
    AuditLayout layout = auditLayout(map.getMetadata().getValidation());
    if (layout.count() != SpikeGameReader.auditCount(map.getRom())) {
      throw new IOException("SPIKE-1 audit map count does not match ROM profile");
    }
    verifyCanonicalLayout(map.getMetadata().getSpike1(), layout);
    return layout;
  }

  /**
   * Older frozen maps have only the checksum descriptor. When canonical array
   * metadata is present, require it to describe the same LKRAM audit records.
   */
  private static void verifyCanonicalLayout(Map<String, Object> spike1, AuditLayout layout) throws IOException {
    if (spike1 == null) {
      return;
    }
    if (!(spike1.get("arrays") instanceof List<?> arrays)) {
      throw new IOException("SPIKE-1 map has no persisted arrays");
    }
    boolean found = false;
    for (Object entry : arrays) {
      if (!(entry instanceof Map<?, ?> array)) {
        throw new IOException("Invalid SPIKE-1 array descriptor");
      }
      // Other chunk IDs are unsigned 32-bit values, so compare the audit ID
      // as declared in the canonical schema, without narrowing other IDs.
      Object chunkId = array.get("chunk_id");
      if (!(chunkId instanceof String id) || !id.equalsIgnoreCase(AUDIT_CHUNK_ID)) {
        continue;
      }
      if (found || !"LKRAM".equals(array.get("section"))
          || mapInteger(array.get("start")) != layout.start()
          || mapInteger(array.get("count")) != layout.count()
          || mapInteger(array.get("step")) != RECORD_SIZE) {
        throw new IOException("SPIKE-1 audit array does not match validation descriptor");
      }
      found = true;
    }
    if (!found) {
      throw new IOException("No SPIKE-1 LKRAM audit array");
    }
  }

  private record AuditLayout(int start, int count) {
  }

  /**
   * The SPIKE map format describes the audit array as a repeating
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
