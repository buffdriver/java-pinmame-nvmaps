package net.nvrams.mapping.spike;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Optional read-only label adapter for the accepted external PinRead schema.
 * MIT, Copyright 2026 PinRead contributors. The map-derived data is supplied
 * separately under ODbL v1.0; see its provenance in the projection header.
 * Labels are candidates unless explicitly operator-verified. No awards are authorized.
 */
public final class SpikeNamedAudits {
  public static final String JSON_SHA256 = "1fb5477fec6abeae7705e7259b2fb5b081823e93741b98efa16718a68268fc20";
  public static final String PROJECTION_SHA256 = "7462b5dc5aeec1940ffc9b6c83a557f6f7357bdcd04b6886278ed5494e281633";
  public static final String SOURCE = "https://github.com/BRoadifer/pinball-memory-maps";
  public static final String REVISION = "9efec2da21056c30206eea8295714bda3f1103ac";
  public static final String LICENSE_URL = "https://opendatacommons.org/licenses/odbl/1-0/";
  private static final String HEADER = String.join("\t", "PinRead-named-schema-v1", JSON_SHA256, SOURCE, REVISION, LICENSE_URL);

  public enum Confidence { OPERATOR_VERIFIED, CANDIDATE, UNNAMED }
  public record Label(String menuId, String label, Confidence confidence, String operatorVerifiedLabel) {
    public boolean achievementEligible() { return false; }
  }
  private static final Label UNNAMED = new Label(null, null, Confidence.UNNAMED, null);
  public record NamedRecord(SpikeGameReader.AuditRecord raw, Label metadata) {}
  public record NamedChange(SpikeGameReader.AuditChange raw, Label metadata) {}
  public record NamedSnapshot(String rom, String namespace, String sourceBlobSha1, int generation,
                              String digest, List<NamedRecord> records) {
    public NamedSnapshot { records = List.copyOf(records); }
    public boolean achievementEligible() { return false; }
  }
  public record NamedSession(SpikeGameReader.AuditSession raw, List<NamedChange> changes) {
    public NamedSession { changes = List.copyOf(changes); }
    public boolean achievementEligible() { return false; }
  }
  private record Profile(String namespace, int count, String sourceBlobSha1, Map<Integer, Label> fields) {
    private Profile { fields = Map.copyOf(fields); }
  }
  private final Map<String, Profile> profiles;
  private SpikeNamedAudits(Map<String, Profile> profiles) { this.profiles = Map.copyOf(profiles); }

  private static String sha(byte[] data) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)); }
    catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
  }
  private static void require(boolean ok, String message) throws IOException {
    if (!ok) throw new IOException(message);
  }
  /** Accept only the exact reviewed UTF-8/LF projection. Revisions require explicit review and repinning. */
  public static SpikeNamedAudits load(byte[] projection) throws IOException {
    require(projection != null, "missing named schema");
    byte[] data = projection.clone();
    require(PROJECTION_SHA256.equals(sha(data)), "unaccepted named schema fingerprint");
    String[] lines = new String(data, StandardCharsets.UTF_8).split("\n", -1);
    require(lines[0].equals(HEADER) && lines[lines.length - 1].isEmpty(), "invalid schema provenance");
    Map<String, Profile> profiles = new HashMap<>();
    String rom = null, namespace = null, blob = null;
    int count = 0, total = 0, verified = 0;
    Map<Integer, Label> fields = new HashMap<>();
    Set<String> menus = new HashSet<>(), labels = new HashSet<>();
    try {
      for (int i = 1; i < lines.length - 1; i++) {
        String[] a = lines[i].split("\t", -1);
        if (a.length == 5 && a[0].equals("profile")) {
          if (rom != null) require(profiles.put(rom, new Profile(namespace, count, blob, fields)) == null, "duplicate ROM");
          rom = a[1]; namespace = a[2]; count = Integer.parseInt(a[3]); blob = a[4];
          require(SpikeGameReader.supportedRoms().contains(rom) && count > 1 && blob.matches("[0-9a-f]{40}"), "invalid schema profile");
          fields = new HashMap<>(); menus = new HashSet<>(); labels = new HashSet<>();
        } else {
          require(rom != null && a.length == 7 && a[0].equals("field") && a[1].equals(rom), "invalid schema row");
          int slot = Integer.parseInt(a[2]);
          require(slot > 0 && slot < count && a[3].matches("[0-9]{3}") && !a[4].isBlank(), "invalid field dimensions");
          require(menus.add(a[3]) && labels.add(a[4]), "duplicate menu ID or label");
          String expected = SpikeGameReader.verifiedLabel(rom, slot);
          Confidence confidence;
          if (a[5].equals("operator_verified")) {
            require(expected != null && expected.equals(a[6]), "invalid operator-verified label");
            confidence = Confidence.OPERATOR_VERIFIED; verified++;
          } else {
            require(a[5].equals("candidate") && a[6].isEmpty() && expected == null, "invalid candidate label");
            confidence = Confidence.CANDIDATE;
          }
          require(fields.put(slot, new Label(a[3], a[4], confidence, expected)) == null, "duplicate slot");
          total++;
        }
      }
      require(rom != null && profiles.put(rom, new Profile(namespace, count, blob, fields)) == null, "missing or duplicate ROM");
    } catch (NumberFormatException e) { throw new IOException("invalid schema integer", e); }
    require(profiles.keySet().equals(SpikeGameReader.supportedRoms()) && total == 1275 && verified == 13, "unexpected schema coverage");
    return new SpikeNamedAudits(profiles);
  }
  public Set<String> supportedRoms() { return profiles.keySet(); }
  public NamedSnapshot annotate(SpikeGameReader.AuditSnapshot snapshot) throws IOException {
    Profile p = profiles.get(snapshot.rom());
    require(p != null, "unsupported schema ROM");
    var save = snapshot.latest();
    require(p.namespace().equals(save.namespace()) && save.records().size() == p.count() - 1, "schema/snapshot mismatch");
    List<NamedRecord> out = new ArrayList<>();
    int expectedSlot = 1;
    for (var raw : save.records()) {
      require(raw.slot() == expectedSlot++, "unexpected audit slot sequence");
      out.add(new NamedRecord(raw, p.fields().getOrDefault(raw.slot(), UNNAMED)));
    }
    return new NamedSnapshot(snapshot.rom(), save.namespace(), p.sourceBlobSha1(), save.generation(), save.digest(), out);
  }
  /** Uses the existing strict KISS LE-only session validator, not a generic award evaluator. */
  public NamedSession compare(SpikeGameReader.AuditSnapshot before, SpikeGameReader.AuditSnapshot after) throws IOException {
    annotate(before); annotate(after);
    var raw = SpikeGameReader.compareAudits(before, after);
    var fields = profiles.get(before.rom()).fields();
    List<NamedChange> changes = raw.changes().stream()
        .map(c -> new NamedChange(c, fields.getOrDefault(c.slot(), UNNAMED))).toList();
    return new NamedSession(raw, changes);
  }
}
