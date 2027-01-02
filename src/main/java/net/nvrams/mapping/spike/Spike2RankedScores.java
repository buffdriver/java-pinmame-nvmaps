package net.nvrams.mapping.spike;

import net.nvrams.mapping.NVRamScore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;

import static net.nvrams.mapping.spike.SpikeContainer.matches;
import static net.nvrams.mapping.spike.SpikeContainer.readUInt;
import static net.nvrams.mapping.spike.SpikeContainer.require;
import static net.nvrams.mapping.spike.SpikeContainer.slice;

/**
 * Ranked SPIKE-2 scores for exact, cabinet-tested ROM revisions. The binary
 * layout and zero reset are ported from PinRead research (MIT License,
 * Copyright (c) 2026 PinRead contributors; https://github.com/buffdriver/PinRead).
 * No specialist labels, audit values, file writes or emulator lifecycle here.
 */
public final class Spike2RankedScores {
  private static final Logger LOG = LoggerFactory.getLogger(Spike2RankedScores.class);
  private static final int NAME_OFFSET = 32;
  private static final int LAST_RANKED_SLOT = 5;
  private static final int MAP_HEADER = 24;
  private static final byte[] MAP_ANCHOR = HexFormat.of().parseHex("a1ff129855ebf122c9a0c24a09448fee73173db401000000");
  private static final long SCORE_CHUNK = 0xEE0420DDL;

  private record Layout(int recordSize, int scoreOffset, int scoreWidth, int checksumOffset) {
  }

  private static final Layout STANDARD = new Layout(96, 72, 8, 88);
  private static final Layout BEATLES = new Layout(88, 80, 4, 84);

  private record Profile(String namespace, String signature, int count, Layout layout, boolean emptyBootstrap) {
    Profile(String namespace, String signature, int count) {
      this(namespace, signature, count, STANDARD, false);
    }
  }

  private static final Map<String, Profile> PROFILES = Map.ofEntries(
      Map.entry("swars_131h", new Profile("star_wars_le", "5357000001000000", 22)),
      Map.entry("ehoh_113h", new Profile("elvira3", "4548000001000000", 37)),
      Map.entry("munsters_128", new Profile("munsters_pro", "4d55000001000000", 21)),
      Map.entry("aiq_112h", new Profile("avengers_infinity_le", "4149000001000000", 47)),
      Map.entry("bm66_114h", new Profile("batman", "4241000001000000", 40)),
      Map.entry("godzilla_117", new Profile("godzilla_pro", "5a49000001000000", 64)),
      Map.entry("jpark_116h", new Profile("jurassic_park_le", "4a52000001000000", 90)),
      Map.entry("kkong_103h", new Profile("king_kong_le", "534b000001000000", 86)),
      Map.entry("mtlr_105h", new Profile("metallica_spike", "4d45000001000000", 24)),
      Map.entry("mando_145h", new Profile("mando_le", "4d41000001000000", 51)),
      Map.entry("rush_119h", new Profile("rush_le", "5253000001000000", 51)),
      Map.entry("beatles_129h", new Profile("beatles", "4242000001000000", 29, BEATLES, false)),
      Map.entry("gotg_115", new Profile("guardians", "4752000001000000", 10)),
      Map.entry("iron_118h", new Profile("iron_maiden_le", "4d44000001000000", 36, STANDARD, true)),
      Map.entry("aero_116", new Profile("aerosmith", "4152000001000000", 9)),
      Map.entry("bksor_119h", new Profile("sword_of_rage_le", "534f000001000000", 25)),
      Map.entry("dnd_111h", new Profile("dungeons_and_dragons_le", "444e000001000000", 42)),
      Map.entry("jb007_106h", new Profile("james_bond_le", "424e000001000000", 20)),
      Map.entry("jaws_102h", new Profile("jaws_le", "4a57000001000000", 94)),
      Map.entry("jw_102", new Profile("john_wick_pro", "5743000001000000", 26)),
      Map.entry("ff_106", new Profile("foo_fighters_pro", "464f000001000000", 80)),
      Map.entry("stle_113h", new Profile("stranger_things_le", "5354000001000000", 17)),
      Map.entry("uxm_098", new Profile("uncanny_xmen_pro", "584d000000000000", 20)),
      Map.entry("venom_107", new Profile("venom_pro", "5645000001000000", 48)));

  private Spike2RankedScores() {
  }

  public static boolean isSupportedRom(String rom) {
    return rom != null && PROFILES.containsKey(rom.toLowerCase(Locale.ROOT));
  }

  public static Set<String> getSupportedRoms() {
    return PROFILES.keySet();
  }

  private static Profile profile(String rom) throws IOException {
    require(isSupportedRom(rom), "Unsupported SPIKE-2 ranked-score ROM: " + rom);
    return PROFILES.get(rom.toLowerCase(Locale.ROOT));
  }

  private record Block(String path, int start, int stride, int header, List<byte[]> records, List<byte[]> keys) {
    int rankOffset(int slot) {
      return start + (slot - (header == 0 ? 0 : 1)) * stride + header;
    }
  }

  private record Snapshot(SpikeContainer container, List<Block> lkram, List<Block> mirrors) {
  }

  /** Reads the newest valid LKRAM scores. Mirror problems are warnings, not write permission. */
  static List<NVRamScore> parseScores(String rom, byte[] data) throws IOException {
    Profile profile = profile(rom);
    SpikeContainer container = SpikeContainer.read(data);
    for (String path : generations(container, profile, "LKRAM").paths().descendingMap().values()) {
      try {
        Block block = lkramBlock(profile, path, container.verified(path).data());
        List<NVRamScore> scores = rankedScores(block, profile.layout());
        checkReadMirror(container, profile, block);
        return scores;
      }
      catch (IOException e) {
        LOG.warn("Ignoring SPIKE-2 save {}, scores may be outdated: {}", path, e.getMessage());
      }
    }
    throw new IOException("No valid SPIKE-2 LKRAM score block found");
  }

  private static void checkReadMirror(SpikeContainer container, Profile profile, Block lkram) {
    try {
      String path = generations(container, profile, "NVM").paths().lastEntry().getValue();
      Block mirror = mirrorBlock(profile, path, container.verified(path).data());
      if (!sameRecords(lkram.records(), mirror.records())) {
        LOG.warn("SPIKE-2 NVM mirror {} disagrees with LKRAM {}", path, lkram.path());
      }
    }
    catch (IOException e) {
      LOG.warn("Cannot verify SPIKE-2 NVM mirror for {}: {}", lkram.path(), e.getMessage());
    }
  }

  private static List<NVRamScore> rankedScores(Block block, Layout layout) throws IOException {
    List<NVRamScore> scores = new ArrayList<>();
    for (int slot = 1; slot <= LAST_RANKED_SLOT; slot++) {
      byte[] record = block.records().get(slot);
      if (empty(record)) {
        continue;
      }
      String name = name(record, slot, layout);
      long value = readUInt(record, layout.scoreOffset(), layout.scoreWidth());
      require(value >= 0, "Ranked score exceeds signed long at slot " + slot);
      scores.add(slot == 1
          ? new NVRamScore(name, value, -1, "GRAND CHAMPION")
          : new NVRamScore(name, value, slot - 1, "HIGHEST SCORES"));
    }
    return scores;
  }

  /**
   * Returns a clone with the five ranked values set to zero in every retained
   * LKRAM and MAP0 generation. Initials are retained (the tested reset).
   * Old generations may hold different specialists and are preserved individually.
   * No reset template or file operation is needed.
   */
  public static byte[] resetScores(String rom, byte[] current) throws IOException {
    Profile profile = profile(rom);
    Layout layout = profile.layout();
    Snapshot original = resetSnapshot(profile, current);
    List<byte[]> latest = original.lkram().get(0).records();
    List<byte[]> replacement = new ArrayList<>();
    replacement.add(latest.get(0));
    for (int slot = 1; slot <= LAST_RANKED_SLOT; slot++) {
      byte[] record = latest.get(slot).clone();
      if (!empty(record)) {
        Arrays.fill(record, layout.scoreOffset(), layout.scoreOffset() + layout.scoreWidth(), (byte) 0);
        putUInt(record, layout.checksumOffset(), 2, ~sum(record, layout) & 0xffff);
      }
      replacement.add(record);
    }

    byte[] result = current.clone();
    for (Block block : original.lkram()) {
      replace(result, original.container(), block, replacement, layout, true);
    }
    for (Block block : original.mirrors()) {
      if (!emptyBootstrap(profile, block, original.mirrors())) {
        replace(result, original.container(), block, replacement, layout, false);
      }
    }
    // Fail closed before returning a candidate if any retained generation no
    // longer validates, or any ranked/non-ranked record differs from the intent.
    Snapshot after = resetSnapshot(profile, result);
    checkReplacement(profile, original.lkram(), after.lkram(), replacement, false);
    checkReplacement(profile, original.mirrors(), after.mirrors(), replacement, true);
    return result;
  }

  // Writes still require every retained generation and mirror to be consistent.
  private static Snapshot resetSnapshot(Profile profile, byte[] data) throws IOException {
    SpikeContainer container = SpikeContainer.read(data);
    for (Map.Entry<String, SpikeContainer.Entry> file : container.files().entrySet()) {
      String path = file.getKey();
      if (path.endsWith(".crc32")) {
        container.verified(path.substring(0, path.length() - 6));
      }
      if (matches(file.getValue().data(), 0, "NFI2")) {
        checkNsec(file.getValue().data());
      }
    }
    List<Block> lkram = blocks(container, profile, "LKRAM");
    List<Block> mirrors = blocks(container, profile, "NVM");
    require(sameRecords(lkram.get(0).records(), mirrors.get(0).records()), "Newest SPIKE-2 NVM mirror disagrees with LKRAM");
    for (Block mirror : mirrors) {
      require(sameRecords(mirrors.get(0).keys(), mirror.keys()), "SPIKE-2 mirror keys changed across generations");
      require(lkram.stream().anyMatch(block -> sameRecords(block.records(), mirror.records()))
              || emptyBootstrap(profile, mirror, mirrors),
          "SPIKE-2 mirror does not match a retained LKRAM generation");
    }
    return new Snapshot(container, lkram, mirrors);
  }

  // Iron Maiden alone has a checksummed, completely empty oldest NVM
  // generation 1. Its keys still match the newer verified mirrors. Never
  // fill this bootstrap snapshot or accept a partially populated mismatch.
  private static boolean emptyBootstrap(Profile profile, Block mirror, List<Block> mirrors) {
    return profile.emptyBootstrap() && mirrors.size() >= 2
        && mirror == mirrors.get(mirrors.size() - 1) && mirror.path().endsWith("/00000001")
        && mirror.records().stream().allMatch(Spike2RankedScores::empty);
  }

  private static SpikeContainer.Generations generations(SpikeContainer container, Profile profile, String area) throws IOException {
    SpikeContainer.Generations generations = container.generations(area);
    require(!generations.isEmpty() && ("/data/nv/" + profile.namespace() + "/" + area).equals(generations.folder()),
        "Unexpected SPIKE-2 " + area + " namespace or no generations");
    return generations;
  }

  private static List<Block> blocks(SpikeContainer container, Profile profile, String area) throws IOException {
    List<Block> blocks = new ArrayList<>();
    for (String path : generations(container, profile, area).paths().descendingMap().values()) {
      byte[] blob = container.verified(path).data();
      blocks.add("LKRAM".equals(area) ? lkramBlock(profile, path, blob) : mirrorBlock(profile, path, blob));
    }
    return blocks;
  }

  private static Block lkramBlock(Profile profile, String path, byte[] blob) throws IOException {
    Layout layout = profile.layout();
    int recordSize = layout.recordSize();
    checkNsec(blob);
    require(matches(blob, 8, HexFormat.of().parseHex(profile.signature())), "Unexpected SPIKE-2 NFI2 signature");
    List<Integer> offsets = SpikeContainer.findSections(blob, "NMEM", SCORE_CHUNK);
    require(offsets.size() == 1, "Expected one SPIKE-2 score block");
    int at = offsets.get(0);
    require(readUInt(blob, at + 4, 4) == 12L + recordSize * profile.count()
        && readUInt(blob, at + 12, 4) == recordSize && readUInt(blob, at + 16, 4) == profile.count(),
        "Unexpected SPIKE-2 score record dimensions");
    int start = at + 20;
    List<byte[]> records = new ArrayList<>();
    for (int slot = 0; slot < profile.count(); slot++) {
      byte[] record = slice(blob, start + slot * recordSize, recordSize);
      require(slot != 0 || empty(record), "SPIKE-2 reserved slot 0 is not empty");
      checkRecord(record, slot, layout);
      records.add(record);
    }
    return new Block(path, start, recordSize, 0, records, List.of());
  }

  private static Block mirrorBlock(Profile profile, String path, byte[] blob) throws IOException {
    Layout layout = profile.layout();
    int recordSize = layout.recordSize();
    int stride = MAP_HEADER + recordSize;
    require(matches(blob, 0, "MAP0"), "Unexpected SPIKE-2 NVM mirror header");
    int start = -1;
    for (int i = 0; i <= blob.length - MAP_ANCHOR.length; i++) {
      if (matches(blob, i, MAP_ANCHOR)) {
        require(start < 0, "Duplicate SPIKE-2 NVM mirror anchor");
        start = i;
      }
    }
    require(start >= 0, "Missing SPIKE-2 NVM mirror anchor");
    List<byte[]> records = new ArrayList<>();
    records.add(new byte[recordSize]); // LKRAM slot zero has no mirror record.
    List<byte[]> keys = new ArrayList<>();
    Set<String> uniqueKeys = new HashSet<>();
    for (int slot = 1; slot < profile.count(); slot++) {
      int pos = start + (slot - 1) * stride;
      byte[] header = slice(blob, pos, MAP_HEADER);
      require(readUInt(header, 20, 4) == slot, "Unexpected SPIKE-2 MAP0 slot");
      require(uniqueKeys.add(HexFormat.of().formatHex(header, 0, 20)), "Duplicate SPIKE-2 MAP0 key");
      keys.add(header);
      byte[] record = slice(blob, pos + MAP_HEADER, recordSize);
      checkRecord(record, slot, layout);
      records.add(record);
    }
    return new Block(path, start, stride, MAP_HEADER, records, keys);
  }

  private static void checkNsec(byte[] blob) throws IOException {
    SpikeContainer.checkBlob(blob);
    require(blob.length >= 64 && matches(blob, 44, "NSEC") && readUInt(blob, 48, 4) + 52 == blob.length,
        "Unexpected SPIKE-2 NFI2/NSEC envelope");
    require(readUInt(blob, 56, 4) == crc(blob, 64, blob.length - 64), "SPIKE-2 NSEC CRC32 mismatch");
  }

  private static void checkRecord(byte[] record, int slot, Layout layout) throws IOException {
    if (!empty(record)) {
      require(((sum(record, layout) + readUInt(record, layout.checksumOffset(), 2)) & 0xffff) == 0xffff,
          "SPIKE-2 score checksum mismatch at slot " + slot);
    }
  }

  private static String name(byte[] record, int slot, Layout layout) throws IOException {
    int length = 0;
    while (length < layout.scoreOffset() - NAME_OFFSET && record[NAME_OFFSET + length] != 0) {
      int value = record[NAME_OFFSET + length] & 0xff;
      require(value >= 32 && value <= 126, "Unsupported SPIKE-2 initials at slot " + slot);
      length++;
    }
    return new String(record, NAME_OFFSET, length, StandardCharsets.US_ASCII);
  }

  private static boolean empty(byte[] record) {
    for (byte value : record) {
      if (value != 0) {
        return false;
      }
    }
    return true;
  }

  private static int sum(byte[] record, Layout layout) {
    int sum = 0;
    for (int i = 0; i < layout.checksumOffset(); i++) {
      sum += record[i] & 0xff;
    }
    return sum;
  }

  private static long crc(byte[] data, int start, int length) {
    CRC32 crc = new CRC32();
    crc.update(data, start, length);
    return crc.getValue();
  }

  private static void putUInt(byte[] data, int pos, int size, long value) {
    for (int i = 0; i < size; i++) {
      data[pos + i] = (byte) (value >>> (8 * i));
    }
  }

  private static void replace(byte[] data, SpikeContainer container, Block block,
                              List<byte[]> replacement, Layout layout, boolean nsec) {
    SpikeContainer.Entry entry = container.files().get(block.path());
    for (int slot = 1; slot <= LAST_RANKED_SLOT; slot++) {
      System.arraycopy(replacement.get(slot), 0, data, entry.offset() + block.rankOffset(slot), layout.recordSize());
    }
    int offset = entry.offset();
    int size = entry.data().length;
    if (nsec) {
      putUInt(data, offset + 56, 4, crc(data, offset + 64, size - 64));
    }
    putUInt(data, container.files().get(block.path() + ".crc32").offset(), 4, crc(data, offset, size));
  }

  private static boolean sameRecords(List<byte[]> first, List<byte[]> second) {
    if (first.size() != second.size()) {
      return false;
    }
    for (int i = 0; i < first.size(); i++) {
      if (!Arrays.equals(first.get(i), second.get(i))) {
        return false;
      }
    }
    return true;
  }

  private static void checkReplacement(Profile profile, List<Block> before, List<Block> after,
                                       List<byte[]> ranks, boolean mirror) throws IOException {
    require(before.size() == after.size(), "SPIKE-2 generation count changed");
    for (int i = 0; i < before.size(); i++) {
      Block old = before.get(i);
      Block changed = after.get(i);
      require(old.path().equals(changed.path()) && old.start() == changed.start()
          && sameRecords(old.keys(), changed.keys()), "SPIKE-2 score layout changed");
      boolean preserve = mirror && emptyBootstrap(profile, old, before);
      for (int slot = 0; slot < old.records().size(); slot++) {
        byte[] expected = !preserve && slot >= 1 && slot <= LAST_RANKED_SLOT ? ranks.get(slot) : old.records().get(slot);
        require(Arrays.equals(expected, changed.records().get(slot)), "Unexpected SPIKE-2 record change at slot " + slot);
      }
    }
  }
}
