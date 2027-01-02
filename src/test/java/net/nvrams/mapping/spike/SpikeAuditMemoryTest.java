package net.nvrams.mapping.spike;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;

import net.nvrams.mapping.map.NVRamMap;
import net.nvrams.mapping.map.NVRamMapParser;
import net.nvrams.mapping.map.SparseMemory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class SpikeAuditMemoryTest {

  private static final int KISS_START = 0x356D38;
  private static final int GOT_START = 0x477B78;

  @TempDir
  Path maps;

  private static byte[] fixture(String rom) throws IOException {
    return Files.readAllBytes(Path.of("nvrams", rom + ".nv"));
  }

  /**
   * Minimal test-only maps in the draft Tomlogic format, with neutral audit
   * labels. No third-party map or new NVRAM fixture needs to be distributed.
   */
  private NVRamMapParser parser(String rom, int start, int count) throws IOException {
    Files.createDirectories(maps.resolve("platforms"));
    Files.writeString(maps.resolve("index.json"), """
        {"%s":"test.map.json"}
        """.formatted(rom));
    Files.writeString(maps.resolve("platforms/stern-spike1.json"), """
        {"name":"SPIKE-1","cpu":"arm","endian":"little","memory_layout":[]}
        """);
    Files.writeString(maps.resolve("test.map.json"), """
        {
          "_fileformat":0.7,
          "_metadata":{
            "version":1,
            "platform":"stern-spike1",
            "roms":["%s"],
            "validation":{"checksum":[
              {"start":"0x10000","length":5,"complement":true,"repeat":{"count":1,"step":8}},
              {"start":"0x%X","length":14,"bits":16,"complement":true,"repeat":{"count":%d,"step":16}},
              {"start":"0x20000","length":34,"bits":16,"complement":true,"repeat":{"count":1,"step":40}}
            ]}
          },
          "audits":{"Test":{
            "01":{"label":"Audit 1","start":"0x%X","encoding":"int","length":4},
            "09":{"label":"Audit 9","start":"0x%X","encoding":"int","length":4},
            "46":{"label":"Audit 46","start":"0x%X","encoding":"int","length":4}
          }},
          "high_scores":[{"label":"Grand Champion",
            "initials":{"start":"0x20000","encoding":"ch","length":3},
            "score":{"start":"0x20018","encoding":"int","length":8}}]
        }
        """.formatted(rom, start, count, address(start, count, 1),
        address(start, count, 9), address(start, count, 46)));
    return new NVRamMapParser(maps.toString());
  }

  private static int address(int start, int count, int slot) {
    return start + (count - slot) * 16;
  }

  private static long value(NVRamMap map, SparseMemory memory, String key) {
    Long result = map.getAudits().get("Test").get(key).getValue(memory);
    assertNotNull(result);
    return result;
  }

  @Test
  void frozenPlatformAndSyntheticProjectionUseSameAuditLocations() throws Exception {
    String rom = "got_137h";
    NVRamMapParser parser = parser(rom, GOT_START, 206);
    var original = parser.getMap(rom);
    var data = fixture(rom);
    var snapshot = SpikeGameReader.readAudits(data, rom);
    Path platform = maps.resolve("platforms/stern-spike1.json");
    Files.copy(platform, maps.resolve("platforms/stern-spike1.1234abcd.json"));
    Path mapFile = maps.resolve("test.map.json");
    Files.writeString(mapFile, Files.readString(mapFile).replace("stern-spike1", "stern-spike1.1234abcd"));
    var frozen = new NVRamMapParser(maps.toString()).getMap(rom);
    var expected = SpikeAuditMemory.read(original, data);
    var actual = SpikeAuditMemory.read(frozen, snapshot, snapshot.latestNumber());
    var synthetic = SpikeAuditMemory.synthetic(frozen);
    for (var record : snapshot.latest().records()) {
      int start = address(GOT_START, 206, record.slot());
      assertEquals(readUInt(expected, start), readUInt(actual, start));
      assertEquals(0L, readUInt(synthetic, start));
      assertNull(synthetic.getByte(start + 4));
    }
    assertNull(synthetic.getByte(0x20000));
    assertThrows(IOException.class, () -> SpikeAuditMemory.read(frozen, snapshot, -1));
  }

  @Test
  void kissAuditsThroughMapParser() throws Exception {
    String rom = "kiss15_141h";
    NVRamMapParser parser = parser(rom, KISS_START, 200);
    NVRamMap map = parser.getMap(rom);
    byte[] data = fixture(rom);
    SparseMemory memory = parser.getMemory(map, data);

    assertEquals(0L, value(map, memory, "01"));
    assertEquals(0L, value(map, memory, "09"));
    assertEquals(0L, value(map, memory, "46"));
    for (var record : SpikeGameReader.readAudits(data, rom).latest().records()) {
      int start = address(KISS_START, 200, record.slot());
      assertEquals(record.accumulated(), readUInt(memory, start));
      assertNull(memory.getByte(start + 4), "pending bytes are not exposed");
    }
    assertNull(memory.getByte(KISS_START - 1));
    assertNull(memory.getByte(0x20000), "scores stay with SpikeParser");
    assertNull(memory.getPinmameData());
    assertFalse(parser.isSupportedRom(rom), "map is not a high-score parser for SPIKE-1 yet");
    Path file = Path.of("nvrams", rom + ".nv");
    assertEquals(List.of(), parser.parseNvRam(rom, file.toFile(), Locale.ENGLISH, true));
    assertEquals(List.of(), parser.getRaw(rom, file.toFile(), Locale.ENGLISH));
    assertThrows(UnsupportedOperationException.class, () -> parser.getDotNv(map, memory));
  }

  @Test
  void canonicalMetadataMustMatchTheValidatedAuditLayout() throws Exception {
    String rom = "kiss15_141h";
    var legacy = parser(rom, KISS_START, 200);
    assertNotNull(SpikeAuditMemory.synthetic(legacy.getMap(rom)).getByte(KISS_START));
    Path file = maps.resolve("test.map.json");
    String original = Files.readString(file);
    String array = """
        {"section":"LKRAM","chunk_id":"0x242B9532","start":"0x356D38","count":200,"step":16}
        """.strip();
    String canonical = original.replace("\"validation\":", "\"spike1\":{\"arrays\":[" + array + "]}," + "\"validation\":");
    Files.writeString(file, canonical);
    var map = new NVRamMapParser(maps.toString()).getMap(rom);
    assertNotNull(map.getMetadata().getSpike1());
    assertNotNull(SpikeAuditMemory.synthetic(map).getByte(KISS_START));
    assertNotNull(SpikeAuditMemory.read(map, fixture(rom)).getByte(KISS_START));
    for (String invalid : List.of(
        array.replace("LKRAM", "PIN_NVRAM"),
        array.replace("242B9532", "242B9533"),
        array.replace("356D38", "356D48"),
        array.replace("200", "199"),
        array.replace("16", "8"),
        array + "," + array)) {
      Files.writeString(file, canonical.replace(array, invalid));
      var parser = new NVRamMapParser(maps.toString());
      var bad = parser.getMap(rom);
      assertThrows(IOException.class, () -> SpikeAuditMemory.synthetic(bad));
      assertThrows(IOException.class, () -> SpikeAuditMemory.read(bad, fixture(rom)));
      assertNull(parser.getMemory(bad, fixture(rom)).getByte(KISS_START));
    }
  }

  @Test
  void nonzeroGameOfThronesCountersUseReverseRecordOrder() throws Exception {
    String rom = "got_137h";
    NVRamMapParser parser = parser(rom, GOT_START, 206);
    NVRamMap map = parser.getMap(rom);
    byte[] data = fixture(rom);
    SparseMemory memory = parser.getMemory(map, data);

    // Known values from the unchanged public fixture.
    assertEquals(16L, value(map, memory, "01"));
    assertEquals(18L, value(map, memory, "09"));
    assertEquals(291L, value(map, memory, "46"));
    for (var record : SpikeGameReader.readAudits(data, rom).latest().records()) {
      assertEquals(record.accumulated(), readUInt(memory, address(GOT_START, 206, record.slot())));
    }
  }

  @Test
  void additionalSupportedProfilesUseTheSameProjection() throws Exception {
    record Profile(String rom, int start, int count) {
    }
    for (Profile profile : List.of(
        new Profile("gbust_117h", 0x524968, 190),
        new Profile("wnbjm_155", 0x2DBB58, 99),
        new Profile("pabst_101", 0x2DC088, 99))) {
      NVRamMapParser parser = parser(profile.rom(), profile.start(), profile.count());
      NVRamMap map = parser.getMap(profile.rom());
      byte[] data = fixture(profile.rom());
      SparseMemory memory = parser.getMemory(map, data);
      var records = SpikeGameReader.readAudits(data, profile.rom()).latest().records();
      assertEquals(profile.count(), records.size());
      for (var record : records) {
        assertEquals(record.accumulated(),
            readUInt(memory, address(profile.start(), profile.count(), record.slot())));
      }
    }
  }

  @Test
  void wrongRomCountAndUnknownValidationReturnNoAudits() throws Exception {
    String rom = "kiss15_141h";
    NVRamMapParser parser = parser(rom, KISS_START, 200);
    NVRamMap map = parser.getMap(rom);
    assertNull(parser.getMemory(map, fixture("kiss15_141")).getByte(KISS_START));
    assertNull(parser.getMemory(map, new byte[10]).getByte(KISS_START));

    NVRamMapParser wrongCount = parser(rom, KISS_START, 199);
    assertNull(wrongCount.getMemory(wrongCount.getMap(rom), fixture(rom)).getByte(KISS_START));

    // Remove the only audit-shaped checksum descriptor.
    Path file = maps.resolve("test.map.json");
    Files.writeString(file, Files.readString(file).replace("\"bits\":16,\"complement\":true,\"repeat\":{\"count\":199", "\"bits\":8,\"complement\":true,\"repeat\":{\"count\":199"));
    NVRamMapParser wrongLayout = new NVRamMapParser(maps.toString());
    assertNull(wrongLayout.getMemory(wrongLayout.getMap(rom), fixture(rom)).getByte(KISS_START));
  }

  @Test
  void rejectsDamagedLatestGenerationEvenWhenOlderSaveIsValid() throws Exception {
    String rom = "got_137h";
    NVRamMapParser parser = parser(rom, GOT_START, 206);
    NVRamMap map = parser.getMap(rom);
    byte[] data = fixture(rom);
    SpikeContainer container = SpikeContainer.read(data);
    var paths = container.generations("LKRAM").paths();
    String latest = paths.lastEntry().getValue();
    assertNotNull(container.verified(paths.lowerEntry(paths.lastKey()).getValue()));

    var crcEntry = container.files().get(latest + ".crc32");
    byte[] badCrc = data.clone();
    badCrc[crcEntry.offset()] ^= 1;
    assertNull(parser.getMemory(map, badCrc).getByte(GOT_START));

    // Update the outer CRC after corrupting one audit record. The per-record
    // checksum/duplicate validation must still withhold the entire snapshot.
    var payload = container.verified(latest);
    byte[] badRecord = data.clone();
    int record = SpikeGameReader.readAudits(data, rom).latest().records().getFirst().offset();
    badRecord[record] ^= 1;
    CRC32 crc = new CRC32();
    crc.update(badRecord, payload.offset(), payload.data().length);
    ByteBuffer.wrap(badRecord).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(crcEntry.offset(), (int) crc.getValue());
    assertNull(parser.getMemory(map, badRecord).getByte(GOT_START));
  }

  @Test
  void conventionalMapMemoryIsUnchanged() throws Exception {
    Files.writeString(maps.resolve("index.json"), "{\"classic\":\"classic.map.json\"}");
    Files.writeString(maps.resolve("classic.map.json"), """
        {"_fileformat":0.7,"_metadata":{"version":1,"roms":["classic"],
          "endian":"little","ram_size":"0x4"},
          "audits":{"Test":{"01":{"label":"Audit 1","start":0,"length":4,"encoding":"int"}}}}
        """);
    var parser = new NVRamMapParser(maps.toString());
    var map = parser.getMap("classic");
    var memory = parser.getMemory(map, new byte[]{1, 2, 3, 4, 5});
    assertEquals(0x04030201L, value(map, memory, "01"));
    assertArrayEquals(new byte[]{5}, memory.getPinmameData());
    assertArrayEquals(new byte[]{1, 2, 3, 4, 5}, parser.getDotNv(map, memory));
  }

  private static long readUInt(SparseMemory memory, int address) {
    long result = 0;
    for (int i = 3; i >= 0; i--) {
      Integer b = memory.getByte(address + i);
      assertNotNull(b);
      result = (result << 8) | b;
    }
    return result;
  }
}
