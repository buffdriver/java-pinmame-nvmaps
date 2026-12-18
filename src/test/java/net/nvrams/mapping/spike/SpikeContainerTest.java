package net.nvrams.mapping.spike;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;

import org.junit.jupiter.api.Test;

/**
 * The shared S1ST/S1NV reader, independent of the score and audit layouts.
 */
class SpikeContainerTest {

  private static final byte[] CONTENT = {1, 2, 3, 4};

  @Test
  void readsFilesGenerationsAndCrc() throws Exception {
    byte[] data = container(fs -> {
      folder(fs, "/data/nv/KISS/LKRAM");
      withCrc(fs, "/data/nv/KISS/LKRAM/00000002", CONTENT);
      withCrc(fs, "/data/nv/KISS/LKRAM/00000010", CONTENT);
      file(fs, "/data/other", CONTENT);
    }, new byte[] {9, 9});

    SpikeContainer container = SpikeContainer.read(data);
    assertEquals(data.length - 2, container.filesystemEnd());
    assertEquals(5, container.files().size());

    SpikeContainer.Generations generations = container.generations("LKRAM");
    assertEquals("/data/nv/KISS/LKRAM", generations.folder());
    assertEquals(List.of(2, 10), List.copyOf(generations.paths().keySet()));
    assertTrue(container.generations("PIN_NVRAM").isEmpty());
    assertNull(container.generations("PIN_NVRAM").folder());

    SpikeContainer.Entry entry = container.verified("/data/nv/KISS/LKRAM/00000010");
    assertArrayEquals(CONTENT, entry.data());
    assertArrayEquals(CONTENT, java.util.Arrays.copyOfRange(data, entry.offset(), entry.offset() + CONTENT.length));
  }

  @Test
  void rejectsCrcProblems() throws Exception {
    SpikeContainer container = SpikeContainer.read(container(fs -> {
      file(fs, "/a", CONTENT);
      file(fs, "/a.crc32", buffer(4).putInt(0).array());
      file(fs, "/b", CONTENT);
    }));
    assertThrows(IOException.class, () -> container.verified("/a"));
    assertThrows(IOException.class, () -> container.verified("/b"));
    assertThrows(IOException.class, () -> container.verified("/missing"));
  }

  @Test
  void rejectsMalformedFilesystems() {
    assertThrows(IOException.class, () -> SpikeContainer.read(null));
    assertThrows(IOException.class, () -> SpikeContainer.read(new byte[0]));
    assertThrows(IOException.class, () -> SpikeContainer.read(container(fs -> {
      file(fs, "/a", CONTENT);
      file(fs, "/a", CONTENT);
    })), "duplicate file");
    assertThrows(IOException.class, () -> SpikeContainer.read(container(fs -> {
      folder(fs, "/a");
      folder(fs, "/a");
    })), "duplicate folder");
    assertThrows(IOException.class, () -> SpikeContainer.read(container(fs -> file(fs, "/\u00e4", CONTENT))),
        "non-ASCII name");

    byte[] truncated = container(fs -> file(fs, "/a", CONTENT));
    ByteBuffer.wrap(truncated).order(ByteOrder.LITTLE_ENDIAN).putInt(5, truncated.length);
    assertThrows(IOException.class, () -> SpikeContainer.read(truncated), "filesystem longer than file");
  }

  @Test
  void rejectsGenerationsInSeveralNamespaces() throws Exception {
    SpikeContainer container = SpikeContainer.read(container(fs -> {
      withCrc(fs, "/data/nv/KISS/LKRAM/00000001", CONTENT);
      withCrc(fs, "/data/nv/KISS_LE/LKRAM/00000002", CONTENT);
    }));
    assertThrows(IOException.class, () -> container.generations("LKRAM"));
  }

  @Test
  void findsSectionsByTagAndChunkId() throws Exception {
    ByteBuffer blob = buffer(8 + 12 + 12);
    blob.put("NFI2".getBytes(StandardCharsets.US_ASCII)).putInt(24);
    blob.put("NMEM".getBytes(StandardCharsets.US_ASCII)).putInt(4).putInt(0x242B9532);
    blob.put("NDAT".getBytes(StandardCharsets.US_ASCII)).putInt(4).putInt(0x242B9532);
    byte[] data = blob.array();

    SpikeContainer.checkBlob(data);
    assertEquals(List.of(8), SpikeContainer.findSections(data, "NMEM", 0x242B9532L));
    assertEquals(List.of(20), SpikeContainer.findSections(data, "NDAT", 0x242B9532L));
    assertTrue(SpikeContainer.findSections(data, "NMEM", 0xEE0420DDL).isEmpty());
    assertThrows(IOException.class, () -> SpikeContainer.checkBlob(java.util.Arrays.copyOf(data, 30)));
  }

  @Test
  void readsLittleEndianIntegers() throws Exception {
    byte[] data = {(byte) 0xDD, 0x20, 0x04, (byte) 0xEE, 1};
    assertEquals(0xEE0420DDL, SpikeContainer.readUInt(data, 0, 4));
    assertEquals(0x01EE0420DDL, SpikeContainer.readUInt(data, 0, 5));
    assertThrows(IOException.class, () -> SpikeContainer.readUInt(data, 2, 4));
    assertThrows(IOException.class, () -> SpikeContainer.readUInt(data, -1, 1));
    assertThrows(IOException.class, () -> SpikeContainer.slice(data, 3, 3));
  }

  //---------------------------------------- synthetic containers

  private interface Filesystem {
    void write(ByteArrayOutputStream fs);
  }

  private static byte[] container(Filesystem entries) {
    return container(entries, new byte[0]);
  }

  /** @param trailer further container sections after the filesystem */
  private static byte[] container(Filesystem entries, byte[] trailer) {
    ByteArrayOutputStream fs = new ByteArrayOutputStream();
    fs.writeBytes(new byte[] {'S', '1', 'N', 'V', 1});
    entries.write(fs);
    return buffer(9 + fs.size() + trailer.length).put(new byte[] {'S', '1', 'S', 'T', 1}).putInt(fs.size())
        .put(fs.toByteArray()).put(trailer).array();
  }

  private static void withCrc(ByteArrayOutputStream fs, String path, byte[] content) {
    CRC32 crc = new CRC32();
    crc.update(content);
    file(fs, path, content);
    file(fs, path + ".crc32", buffer(4).putInt((int) crc.getValue()).array());
  }

  private static void file(ByteArrayOutputStream fs, String path, byte[] content) {
    entry(fs, 1, path, content);
  }

  private static void folder(ByteArrayOutputStream fs, String path) {
    entry(fs, 2, path, new byte[0]);
  }

  private static void entry(ByteArrayOutputStream fs, int type, String path, byte[] content) {
    byte[] name = path.getBytes(StandardCharsets.UTF_8);
    fs.writeBytes(buffer(7 + name.length).put((byte) type).putShort((short) name.length).put(name)
        .putInt(content.length).array());
    fs.writeBytes(content);
  }

  private static ByteBuffer buffer(int size) {
    return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
  }
}
