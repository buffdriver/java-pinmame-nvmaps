package net.nvrams.mapping.spike;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/** Read-only experimental SPIKE-1 audits and last-game results.
 * Port of PinRead audit 0.1.1 and last-game 0.1.0 (MIT, Copyright 2026 PinRead contributors).
 * No result establishes cabinet user identity or authorizes achievements. Unlike the
 * leaderboard parser, the newest invalid generation is never silently replaced.
 */
public final class SpikeGameReader {
  private SpikeGameReader() {}
  private record Profile(String namespace, int records, int size, int count, int acc, int scores, int width, int shift) {}
  private static final Map<String, Profile> PROFILES = Map.of(
      "kiss15_141", new Profile("KISS",201,948,356,400,872,8,0),
      "kiss15_141h", new Profile("KISS_LE",201,948,356,400,872,8,0),
      "gbust_117", new Profile("ghostbusters_pro",191,720,360,404,-1,0,1),
      "gbust_117h", new Profile("ghostbusters_le",191,720,360,404,-1,0,1),
      "got_137", new Profile("GOT",194,772,360,404,696,8,1),
      "got_137h", new Profile("GOT_LE",207,772,360,404,696,8,1),
      "wnbjm_155", new Profile("WN",100,812,316,360,752,4,0),
      "pabst_101", new Profile("can_crusher",100,812,316,360,752,4,0));
  private static final Map<Integer,String> VERIFIED = Map.ofEntries(
      Map.entry(1,"Total paid credits"),Map.entry(9,"Total balls played"),Map.entry(44,"Total balls saved"),
      Map.entry(45,"Left flipper used"),Map.entry(46,"Right flipper used"),Map.entry(47,"1 player games"),
      Map.entry(76,"L. ramp exit"),Map.entry(79,"R. ramp exit"),Map.entry(100,"Spinner"),
      Map.entry(102,"Pop bumper hits"),Map.entry(138,"Demon multiball started"),
      Map.entry(179,"Love Gun multiball started"),Map.entry(161,"Backstage passes awarded"));
  public static Set<String> supportedRoms() { return PROFILES.keySet(); }
  public static String verifiedLabel(String rom, int slot) { return "kiss15_141h".equals(rom) ? VERIFIED.get(slot) : null; }
  public record AuditRecord(int slot, int offset, long accumulated, long intermediate, long duplicate, int checksum) {}
  public record AuditSave(int generation, String namespace, String digest, List<AuditRecord> records) {
    public AuditSave { records = List.copyOf(records); }
    public long value(int slot) { return records.get(slot-1).accumulated(); }
    public long pending() { return records.stream().filter(r -> r.intermediate()!=0).count(); }
  }
  public record PinSave(int generation, String digest, int countCandidate, BigInteger cumulativeScore,
                        long completedPlayers, List<BigInteger> rawScores) {
    public PinSave { if (rawScores != null) rawScores = List.copyOf(rawScores); }
  }
  public record Rejected(int generation, String reason) {}
  /** Instances are created only by the reader; maps and record lists are immutable. */
  public static final class AuditSnapshot {
    private final String rom, digest;
    private final int latestNumber;
    private final NavigableMap<Integer,AuditSave> saves;
    private final List<Rejected> rejected;
    private AuditSnapshot(String rom,String digest,int latestNumber,TreeMap<Integer,AuditSave> saves,List<Rejected> rejected) {
      this.rom=rom; this.digest=digest; this.latestNumber=latestNumber;
      this.saves=Collections.unmodifiableNavigableMap(new TreeMap<>(saves)); this.rejected=List.copyOf(rejected);
    }
    public String rom(){return rom;} public String digest(){return digest;} public int latestNumber(){return latestNumber;}
    public NavigableMap<Integer,AuditSave> saves(){return saves;} public List<Rejected> rejected(){return rejected;}
    public AuditSave latest() throws IOException { AuditSave s=saves.get(latestNumber); require(s!=null,"latest generation invalid; no fallback for audits"); return s; }
    public boolean achievementEligible(){return false;}
  }
  public static final class Snapshot {
    private final AuditSnapshot audit;
    private final int latestNumber;
    private final NavigableMap<Integer,PinSave> saves;
    private final List<Rejected> rejected;
    private Snapshot(AuditSnapshot audit,int latestNumber,TreeMap<Integer,PinSave> saves,List<Rejected> rejected) {
      this.audit=audit; this.latestNumber=latestNumber; this.saves=Collections.unmodifiableNavigableMap(new TreeMap<>(saves)); this.rejected=List.copyOf(rejected);
    }
    public AuditSnapshot audit(){return audit;} public String rom(){return audit.rom();} public String digest(){return audit.digest();}
    public int latestNumber(){return latestNumber;} public NavigableMap<Integer,PinSave> saves(){return saves;} public List<Rejected> rejected(){return rejected;}
    public PinSave latest() throws IOException { PinSave s=saves.get(latestNumber); require(s!=null,"latest PIN_NVRAM invalid; no fallback"); return s; }
    public int scoreWidthBits(){return PROFILES.get(rom()).width()*8;} // 0 = no array
    public boolean achievementEligible(){return false;}
  }
  public record Hist(int generation,long pendingSlots,long scoreHistogram,long durationHistogram,long weightedGameCount) {}
  public record GameResult(int playerCountCandidate,List<BigInteger> scoresByRomSlot,BigInteger scoreSumDelta,String source) {
    public GameResult { scoresByRomSlot=List.copyOf(scoresByRomSlot); }
    public boolean playerIdentityVerified(){return false;} public boolean individualAuditAttribution(){return false;}
    public boolean achievementEligible(){return false;}
  }
  public record Inspection(String status,GameResult result,String reason) {}
  public record CaptureResult(GameResult result,int beforePinGeneration,int afterPinGeneration,List<Integer> sharedLkramGenerations) {
    public CaptureResult { sharedLkramGenerations=List.copyOf(sharedLkramGenerations); }
    public boolean callerMustVerifyCaptureBoundaries(){return true;} public boolean achievementEligible(){return false;}
  }
  public record AuditChange(int slot,String verifiedLabel,long before,long after,long delta) {}
  public record AuditSession(int beforeGeneration,int afterGeneration,int scoreBucketSlot,int durationBucketSlot,List<AuditChange> changes) {
    public AuditSession { changes=List.copyOf(changes); } public boolean achievementEligible(){return false;}
  }
  private record Entry(int offset,byte[] data) {}
  private static void require(boolean test,String message) throws IOException { if(!test) throw new IOException(message); }
  private static Profile profile(String rom) throws IOException {
    Profile p=rom==null?null:PROFILES.get(rom); require(p!=null,"unsupported exact ROM profile"); return p;
  }
  private static boolean tag(byte[] b,int p,String s) {
    if(p<0||p>b.length-s.length())return false;
    for(int i=0;i<s.length();i++)if((b[p+i]&255)!=s.charAt(i))return false; return true;
  }
  private static long u(byte[] b,int p,int n) throws IOException {
    require(p>=0&&n>=1&&n<=4&&p<=b.length-n,"truncated integer"); long v=0;
    for(int i=n-1;i>=0;i--)v=(v<<8)|(b[p+i]&255); return v;
  }
  private static BigInteger wide(byte[] b,int p,int n) throws IOException {
    require(p>=0&&p<=b.length-n,"truncated score"); byte[] v=new byte[n]; for(int i=0;i<n;i++)v[n-1-i]=b[p+i];return new BigInteger(1,v);
  }
  private static String digest(byte[] b) {
    try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));}
    catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
  }
  private static Map<String,Entry> files(byte[] b) throws IOException {
    require(tag(b,0,"S1ST\1")&&tag(b,9,"S1NV\1"),"unsupported S1ST/S1NV version");
    long end=9+u(b,5,4); require(end>=14&&end<=b.length,"invalid filesystem length");
    Map<String,Entry> out=new LinkedHashMap<>(); Set<String> seen=new HashSet<>(); int p=14;
    while(p<end){require(p+3L<=end,"truncated entry");long kind=u(b,p,1);int n=(int)u(b,p+1,2);p+=3;
      require((kind==1||kind==2)&&n>0&&p+(long)n+4<=end,"invalid entry header");
      for(int i=p;i<p+n;i++)require(b[i]>=0,"non-ASCII path");
      String name=new String(b,p,n,StandardCharsets.US_ASCII);p+=n;long len=u(b,p,4);p+=4;
      require(p+len<=end&&(kind!=2||len==0)&&seen.add(name),"invalid or duplicate entry");
      if(kind==1)out.put(name,new Entry(p,Arrays.copyOfRange(b,p,p+(int)len)));p+=(int)len;
    }return out;
  }
  private static TreeMap<Integer,String> paths(Map<String,Entry> files,Profile p,String area) throws IOException {
    var pattern=Pattern.compile("(/data/nv/[^/]+/"+area+")/([0-9]{8})");
    TreeMap<Integer,String> out=new TreeMap<>();String ns="/data/nv/"+p.namespace()+"/"+area;
    for(String path:files.keySet()){var m=pattern.matcher(path);if(m.matches()){
      require(ns.equals(m.group(1)),"namespace mismatch: expected "+ns+", found "+m.group(1));out.put(Integer.parseInt(m.group(2)),path);}}
    require(!out.isEmpty(),"missing "+area+" namespace");return out;
  }
  private static void crc(byte[] b,Entry expected) throws IOException {
    CRC32 crc=new CRC32();crc.update(b);require(expected!=null&&expected.data().length==4&&u(expected.data(),0,4)==crc.getValue(),"CRC32 mismatch");
  }
  private static void nfi(byte[] b) throws IOException {require(tag(b,0,"NFI2")&&u(b,4,4)+8==b.length,"invalid NFI2 header/length");}
  private static List<Integer> hits(byte[] b,String tag,long id) throws IOException {
    List<Integer> out=new ArrayList<>();for(int i=0;i<=b.length-12;i++)if(tag(b,i,tag)&&u(b,i+8,4)==id)out.add(i);return out;
  }
  private static void block(byte[] b,String tag,long id,int off,int len) throws IOException {
    require(hits(b,tag,id).equals(List.of(off)),"missing, duplicate or relocated block "+Long.toHexString(id));
    require(off+8L+len<=b.length&&u(b,off+4,4)==len,"invalid block length");
  }
  private static int sum(byte[] b,int p,int n){int s=0;for(int i=p;i<p+n;i++)s+=b[i]&255;return s;}
  private static AuditSave parseAudit(Entry e,Profile p,int g) throws IOException {
    byte[] b=e.data();nfi(b);var found=hits(b,"NMEM",0x242b9532L);require(found.size()==1,"missing or ambiguous audit block");int off=found.get(0),count=p.records();
    require(off+20L+16L*count<=b.length&&u(b,off+4,4)==12+16L*count&&u(b,off+12,4)==16&&u(b,off+16,4)==count,"unexpected audit block dimensions");
    List<AuditRecord> records=new ArrayList<>();require(sum(b,off+20,16)==0,"reserved slot 0 is not zero");
    for(int i=1;i<count;i++){int o=off+20+16*i;long a=u(b,o,4),mid=u(b,o+4,4),c=u(b,o+8,4);int check=(int)u(b,o+12,2);
      require(sum(b,o,16)!=0,"uninitialized slot "+i);require(((sum(b,o,12)+check)&65535)==65535,"checksum mismatch at slot "+i);
      require(a==c&&u(b,o+14,2)==0,"duplicate/tail invariant failed at slot "+i);records.add(new AuditRecord(i,e.offset()+o,a,mid,c,check));}
    return new AuditSave(g,"/data/nv/"+p.namespace()+"/LKRAM",digest(b),records);
  }
  private static AuditSnapshot audit(byte[] data,String rom,Profile p,Map<String,Entry> f) throws IOException {
    var paths=paths(f,p,"LKRAM");var good=new TreeMap<Integer,AuditSave>();var bad=new ArrayList<Rejected>();
    for(var e:paths.entrySet())try{Entry b=f.get(e.getValue());crc(b.data(),f.get(e.getValue()+".crc32"));good.put(e.getKey(),parseAudit(b,p,e.getKey()));}
    catch(IOException ex){bad.add(new Rejected(e.getKey(),ex.getMessage()));}
    return new AuditSnapshot(rom,digest(data),paths.lastKey(),good,bad);
  }
  public static AuditSnapshot readAudits(byte[] data,String rom) throws IOException {Profile p=profile(rom);return audit(data,rom,p,files(data));}
  private static PinSave parsePin(byte[] b,Profile p,int g) throws IOException {
    require(b.length==p.size(),"PIN_NVRAM size mismatch");nfi(b);int co=p.count(),ac=p.acc(),so=p.scores(),w=p.width();
    block(b,"NDAT",0xd252e2d4L,co,12);require(u(b,co+12,4)==1,"invalid player-count dimensions");int c=(int)u(b,co+16,1);
    block(b,"NDAT",0xc2cb0aedL,ac,24);require(u(b,ac+12,4)==16,"invalid accumulator dimensions");int o=ac+16;
    BigInteger total=wide(b,o,8);long n=u(b,o+8,4);require(((sum(b,o,12)+u(b,o+12,2))&65535)==65535&&u(b,o+14,2)==0,"invalid accumulator checksum/tail");
    require(c>=1&&c<=4,"invalid candidate player count");require(n!=0||total.signum()==0,"nonzero cumulative score with zero completed players");
    List<BigInteger> scores=null;if(w!=0){block(b,"NARR",0xfbb60f04L,so,12+4*w);require(u(b,so+12,4)==4&&u(b,so+16,4)==4*w,"invalid score array dimensions");scores=new ArrayList<>();for(int i=0;i<4;i++)scores.add(wide(b,so+20+i*w,w));}
    else require(hits(b,"NARR",0xfbb60f04L).isEmpty(),"unexpected Ghostbusters score array; profile review needed");
    return new PinSave(g,digest(b),c,total,n,scores);
  }
  public static Snapshot read(byte[] data,String rom) throws IOException {
    Profile p=profile(rom);var f=files(data);var audit=audit(data,rom,p,f);audit.latest();var paths=paths(f,p,"PIN_NVRAM");
    var good=new TreeMap<Integer,PinSave>();var bad=new ArrayList<Rejected>();
    for(var e:paths.entrySet())try{byte[] b=f.get(e.getValue()).data();crc(b,f.get(e.getValue()+".crc32"));good.put(e.getKey(),parsePin(b,p,e.getKey()));}catch(IOException ex){bad.add(new Rejected(e.getKey(),ex.getMessage()));}
    Snapshot s=new Snapshot(audit,paths.lastKey(),good,bad);s.latest();return s;
  }
  private static long range(AuditSave s,int lo,int hi){long n=0;for(int i=lo;i<hi;i++)n+=s.value(i);return n;}
  private static long weighted(AuditSave s,int start){long n=0;for(int i=0;i<4;i++)n+=(i+1)*s.value(start+i);return n;}
  public static Hist hist(Snapshot s) throws IOException {AuditSave a=s.audit().latest();int sh=profile(s.rom()).shift();return new Hist(a.generation(),a.pending(),range(a,20+sh,37+sh),range(a,51+sh,64+sh),weighted(a,47+sh));}
  private static void completedHist(Snapshot s) throws IOException {Hist h=hist(s);require(h.pendingSlots()==0,"pending audit words");require(h.scoreHistogram()==s.latest().completedPlayers()&&h.durationHistogram()==s.latest().completedPlayers(),"candidate completion histograms do not reconcile");}
  private record Delta(long count,BigInteger score) {}
  private static Delta transition(PinSave a,PinSave b) throws IOException {long n=b.completedPlayers()-a.completedPlayers();BigInteger score=b.cumulativeScore().subtract(a.cumulativeScore());require(n>=0&&score.signum()>=0,"accumulator decrease/reset/wrap");require(n!=0||score.signum()==0,"score changed without completed player");return new Delta(n,score);}
  private static GameResult reconcile(PinSave a,PinSave b) throws IOException {
    require(b.generation()==a.generation()+1,"nonadjacent PIN_NVRAM generations");Delta d=transition(a,b);require(d.count()>0,"no completed player increase");require(d.count()==b.countCandidate(),"completed-player increase does not equal candidate last-game count");int n=b.countCandidate();
    List<BigInteger> scores;String source;if(b.rawScores()==null){require(n==1,"aggregate only: cannot split multiplayer scores");scores=List.of(d.score());source="single_player_accumulator_delta_candidate";}
    else{require(b.rawScores().subList(n,4).stream().allMatch(x->x.signum()==0),"nonzero unused score slots");scores=b.rawScores().subList(0,n);require(scores.stream().reduce(BigInteger.ZERO,BigInteger::add).equals(d.score()),"score array does not reconcile with accumulator");source="score_array_reconciled_candidate";}
    return new GameResult(n,scores,d.score(),source);
  }
  public static Inspection inspect(Snapshot s) throws IOException {
    PinSave p=s.latest();if(p.completedPlayers()==0)return new Inspection("no_completed_results_observed",null,null);
    try{completedHist(s);PinSave prev=s.saves().get(p.generation()-1);require(prev!=null,"no valid immediate predecessor");return new Inspection("reconciled_history_candidate",reconcile(prev,p),null);}
    catch(IOException e){return new Inspection("raw_observation_only",null,e.getMessage());}
  }
  public static CaptureResult compare(Snapshot a,Snapshot b) throws IOException {
    require(a.rom().equals(b.rom()),"ROM mismatch");PinSave p=a.latest(),q=b.latest();require(q.generation()>p.generation()&&!a.digest().equals(b.digest()),"stale or reversed capture");
    var old=a.saves();var next=b.saves();require(next.containsKey(p.generation())&&next.get(p.generation()).digest().equals(p.digest()),"missing or changed PIN_NVRAM anchor");
    for(int k:old.keySet())if(next.containsKey(k))require(old.get(k).digest().equals(next.get(k).digest()),"shared PIN_NVRAM history changed");
    require(q.generation()-p.generation()<next.size(),"incomplete or corrupt PIN_NVRAM history");for(int k=p.generation();k<=q.generation();k++)require(next.containsKey(k),"incomplete or corrupt PIN_NVRAM history");
    var aa=a.audit().saves();var bb=b.audit().saves();require(b.audit().latestNumber()>a.audit().latestNumber(),"stale/reversed audit generations");List<Integer> shared=new ArrayList<>();
    for(int k:aa.keySet())if(bb.containsKey(k)){require(aa.get(k).digest().equals(bb.get(k).digest()),"shared LKRAM history changed");shared.add(k);}
    completedHist(a);completedHist(b);for(int k=p.generation()+1;k<q.generation();k++)require(transition(next.get(k-1),next.get(k)).equals(new Delta(0,BigInteger.ZERO)),"earlier completed results in capture; ambiguous game boundary");
    GameResult r=reconcile(next.get(q.generation()-1),q);require(transition(p,q).equals(new Delta(r.playerCountCandidate(),r.scoreSumDelta())),"endpoint accumulator mismatch");return new CaptureResult(r,p.generation(),q.generation(),shared);
  }
  /** Strict KISS LE-only audit-session baseline, not the more permissive score comparison. */
  public static AuditSession compareAudits(AuditSnapshot before,AuditSnapshot after) throws IOException {
    require("kiss15_141h".equals(before.rom())&&before.rom().equals(after.rom()),"session comparison supported only for exact KISS LE pilot ROM");
    AuditSave a=before.latest(),b=after.latest();require(b.generation()>a.generation(),"stale, repeated, or reversed snapshot");require(a.pending()==0&&b.pending()==0,"intermediate words remain at endpoint");var h=after.saves();
    require(b.generation()-a.generation()<h.size(),"incomplete generation chain");require(h.containsKey(a.generation())&&h.get(a.generation()).digest().equals(a.digest()),"missing or mismatched exact pre-game LKRAM anchor");
    for(int k:before.saves().keySet())if(h.containsKey(k))require(h.get(k).digest().equals(before.saves().get(k).digest()),"conflicting shared generation");
    for(int k=a.generation();k<=b.generation();k++){require(h.containsKey(k),"incomplete or invalid generation chain");if(k>a.generation())for(int i=1;i<=a.records().size();i++)require(h.get(k).value(i)>=h.get(k-1).value(i),"counter decrease/reset or missing slot in generation chain");}
    for(int i=47;i<51;i++)require(b.value(i)-a.value(i)==(i==47?1:0),"not exactly one additional single-player game");
    require(range(b,20,37)-range(a,20,37)==1&&range(b,51,64)-range(a,51,64)==1,"completed score/duration evidence missing or ambiguous");
    for(AuditSave g:List.of(a,b))require(range(g,20,37)==weighted(g,47)&&range(g,51,64)==weighted(g,47),"endpoint completed-game totals do not reconcile");
    List<AuditChange> changes=new ArrayList<>();int score=0,duration=0;for(int i=1;i<=a.records().size();i++){long d=b.value(i)-a.value(i);if(d!=0){changes.add(new AuditChange(i,verifiedLabel(before.rom(),i),a.value(i),b.value(i),d));if(i>=20&&i<37)score=i;if(i>=51&&i<64)duration=i;}}
    return new AuditSession(a.generation(),b.generation(),score,duration,changes);
  }
}
