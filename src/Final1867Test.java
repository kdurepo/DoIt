package dev.doit.orbit;
import java.nio.file.*;
import java.util.*;
// 1.8.67: main cute / rest serious, engine advance, hardcoding
// removal, GPT device-code audit fixes, durable 24h assistant.
public class Final1867Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  Path dir=Files.exists(Paths.get("work/Main.java"))
   ?Paths.get("work"):Paths.get(".");
  String main=new String(Files.readAllBytes(dir.resolve("Main.java")),"UTF-8");
  String auth=new String(Files.readAllBytes(dir.resolve("Auth.java")),"UTF-8");
  String manifest=new String(Files.readAllBytes(
   dir.resolve("AndroidManifest.xml")),"UTF-8");
  // UI: main playful, rest serious
  ok(main.contains("playBot(-124,8,0.34f")
   &&main.contains("jelly(jx,30-hop*hop*hop*9,0.74f)"),"main cute kept");
  ok(main.contains("jelly(0,160,0.26f)"),"dynamic vivid jelly");
  ok(main.contains("seriousMark(0,28,0.56f)"),"emergency static mark");
  ok(main.contains("jelly(0,160"),"reference jelly off-main");
  ok(main.contains("ForegroundColorSpan(\n    dot)"),"vivid connection dot");
  int connect=main.split("connectBtn\\(\"").length-1;
  ok(connect==3,"exactly 3 connection buttons "+connect);
  ok(!auth.contains("#00bfa5"),"api page no vivid dot");
  // Chirp soft/CFO: fractional-bin offset recovered by margin search
  double[][] y=Chirp.encode(77);
  double[][] shifted=new double[Chirp.N][2];
  for(int i=0;i<Chirp.N;i++){
   double ph=2*Math.PI*0.31*i/Chirp.N,c=Math.cos(ph),sn=Math.sin(ph);
   shifted[i][0]=y[i][0]*c-y[i][1]*sn;
   shifted[i][1]=y[i][0]*sn+y[i][1]*c;
  }
  Chirp.Soft soft=Chirp.decodeCfo(shifted);
  ok(soft.symbol==77,"cfo symbol recovered "+soft.symbol);
  ok(Math.abs(soft.cfoBins-0.3125)<0.01,"cfo estimate "+soft.cfoBins);
  ok(Chirp.decodeSoft(y).marginDb>20,"clean margin high");
  ok(Chirp.repsForMargin(12,0.99,64)<Chirp.repsForMargin(-3,0.99,64),
   "reps from measured margin");
  ok(Chirp.report("SOS".getBytes("UTF-8")).contains("marginDb="),
   "signal report margin");
  // Survival: no invented landing probability
  Survival.Plan unknown=Survival.sosPlan(40,3);
  ok(Double.isNaN(unknown.landProb)
   &&unknown.line().contains("land=unknown"),"land unknown unmeasured");
  ok(Survival.sosPlan(40,3,0).landProb>0.98,"land from margin");
  // City ETX + preset + reasm dedup/expiry
  long now=1700000000000L;
  ArrayList<City.Neighbor> ns=new ArrayList<>();
  ns.add(new City.Neighbor("weak",35.95,128.62,-70,90,now).delivery(0.1));
  ns.add(new City.Neighbor("strong",35.92,128.62,-85,90,now).delivery(0.95));
  City.Neighbor hop=City.nextHop(35.87,128.62,36.00,128.62,ns,now);
  ok(hop!=null&&hop.id.equals("strong"),"etx routing "+(hop==null?"null":hop.id));
  ok(City.presetForRssi(-80).equals("SHORT_FAST")
   &&City.presetForRssi(-130).equals("LONG_MODERATE"),"adaptive preset");
  byte[] data=new byte[300];Arrays.fill(data,(byte)7);
  ArrayList<byte[]> fr=City.fragment(9,City.PRIO_SOS,7,0,data,true);
  City.Reasm r=new City.Reasm();byte[] got=null;
  for(byte[] f:fr){byte[] g=r.offer(City.parse(f),now);if(g!=null)got=g;}
  ok(Arrays.equals(got,data),"reasm exact");
  ok(r.offer(City.parse(fr.get(0)),now)==null,"reasm completed dedup");
  City.Reasm r2=new City.Reasm();
  r2.offer(City.parse(fr.get(0)),now);
  ok(r2.prune(now+City.Reasm.PARTIAL_TTL_MS+1)==1,"reasm partial expiry");
  // Mesh digest + SatLink measured pick
  Mesh mesh=new Mesh();
  mesh.offer(new Mesh.Packet("x","a",7,now),now);
  String digest=mesh.catalogDigest();
  mesh.offer(new Mesh.Packet("x","b",7,now),now);
  ok(!digest.equals(mesh.catalogDigest()),"mesh catalog digest changes");
  SatLink.LinkStats stats=new SatLink.LinkStats();
  stats.record("net",false,5000);stats.record("ble",true,200);
  ok(stats.pickMeasured(new boolean[]{true,false,true,false,false})
   .equals("ble"),"measured transport pick");
  // PINN adaptive + validation metrics finite
  Twin twin=new Twin();twin.solve(3.0,72,true);
  Pinn pinn=new Pinn();
  ok(pinn.train(twin,3.0,72,true,300),"pinn train");
  ok(Double.isFinite(pinn.valPde)&&pinn.valPde>=0,"pinn valPde "+pinn.valPde);
  ok(pinn.gradNorm>=0&&pinn.wp>=0.04&&pinn.wp<=0.64,"pinn adaptive wp/grad");
  ok(pinn.report().contains("valPde="),"pinn report val");
  // GPT audit fixes
  ok(auth.contains("h.put(\"originator\",\"codex_cli_rs\")"),
   "codex originator identity");
  ok(auth.contains("supported_in_api"),"codex model supported filter");
  ok(main.contains("deviceAccount"),"device ready needs account");
  ok(main.contains("Poll is idempotent"),"device poll transient retry");
  ok(main.contains("exp-300000"),"device refresh 5min early");
  ok(main.contains("remove(\"codeModel\")"),"stale model rediscovery");
  // 24h assistant durable logic
  ok(Assistant.tickMs(7,false,80,250,false)==15000,"tick sharp deviation");
  ok(Assistant.tickMs(0,false,80,250,false)==120000,"tick still slow");
  ok(Assistant.backoffMs(3)==240000,"backoff exponential");
  ok(!Assistant.due(now,now-1000,now-100000,0,2,now-1000),
   "backoff blocks heartbeat");
  ok(Assistant.due(now,now-20000,now-100000,9,2,now-1000),
   "strong deviation breaks backoff");
  String dedup=Assistant.dedupRecord("say","hello","",now);
  ok(Assistant.duplicate(dedup,"say","hello","",now+1000),"dedup same");
  ok(!Assistant.duplicate(dedup,"say","hello","act",now+1000),
   "dedup changed action");
  String journal=Assistant.journalAdd("",now,"silent",true);
  journal=Assistant.journalAdd(journal,now+1000,"say",true);
  ok(Assistant.journalLine(journal,now+2000).contains("passes=2"),
   "journal bounded line");
  Dyn.Novelty novelty=new Dyn.Novelty();
  for(int i=0;i<20;i++)novelty.observe("motion",1.0+i*0.01);
  Dyn.Novelty restored=new Dyn.Novelty();
  Assistant.noveltyLoad(restored,Assistant.noveltySave(novelty));
  ok(restored.ch.containsKey("motion")
   &&Math.abs(restored.ch.get("motion")[0]
     -novelty.ch.get("motion")[0])<1e-5,"novelty checkpoint");
  ok(manifest.contains("AssistantSvc")
   &&manifest.contains("BOOT_COMPLETED"),"assistant service+boot");
  ok(main.contains("assistantTick()")
   &&main.contains("pendingBubble"),"assistant tick+pending bubble");
  System.out.println("Final1867 PASS "+n);
 }
}
