package dev.doit.orbit;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
// Measurement bench (not shipped): Decide on the real case sets
// already in the repo (fields1840 24 + test100 100, minus 6 whose
// label tool was removed in 1.8.32). Labels are the tool lines in
// those files; intents are the wearer requests in them. Protocol:
// prequential (predict, then learn) and even/odd split. This
// measures the decision layer, not live GPT: routed-local means
// the tool phase generation would have been skipped.
public class DecideBench{
 static ArrayList<String[]> load(String path)throws Exception{
  String s=new String(Files.readAllBytes(Paths.get(path)),"UTF-8");
  ArrayList<String[]> out=new ArrayList<>();
  Matcher m=Pattern.compile(
   "\"intent\":\\s*\"([^\"]*)\"\\s*,\\s*\"tool\":\\s*\"!([a-z]+)([^\"]*)\"")
   .matcher(s);
  while(m.find()){
   if(m.group(2).equals("quote"))continue; // removed tool
   out.add(new String[]{m.group(1),m.group(2),
    ("!"+m.group(2)+m.group(3)).trim()});
  }
  return out;
 }
 static Decide.Head head(){
  String[] ids=new String[Dyn.REGISTRY.length+1];
  int[] risks=new int[ids.length];
  for(int i=0;i<Dyn.REGISTRY.length;i++){
   ids[i]=Dyn.REGISTRY[i][0];
   risks[i]=ids[i].equals("relay")?Decide.R_EXTERNAL
    :Agent.isAct(ids[i])?Decide.R_REVERSIBLE:Decide.R_OBSERVE;
  }
  ids[ids.length-1]="none";risks[ids.length-1]=Decide.R_OBSERVE;
  return new Decide.Head(ids,risks);
 }
 static boolean argFree(String id){
  return id.equals("none")||id.equals("device")||id.equals("pulse")
   ||id.equals("calibrate")||id.equals("undo");
 }
 public static void main(String[] a)throws Exception{
  ArrayList<String[]> cases=new ArrayList<>();
  cases.addAll(load("fields1840/cases.json"));
  cases.addAll(load("screens1826-test100/cases.json"));
  // de-dup intents, keep first
  LinkedHashMap<String,String[]> uniq=new LinkedHashMap<>();
  for(String[] c:cases)uniq.putIfAbsent(c[0],c);
  cases=new ArrayList<>(uniq.values());
  System.out.println("cases="+cases.size());

  // ---- prequential: predict then learn, in file order ----
  Decide.Head h=head();Decide.Calib cal=new Decide.Calib();
  int top1=0,top3=0,routed=0,routedOk=0,execLocal=0,execOk=0;
  int first20=0,last20=0;double entSum=0;long toolChars=0;
  ArrayList<Double> ps=new ArrayList<>();
  for(int i=0;i<cases.size();i++){
   String[] c=cases.get(i);
   double[] p=h.probs(c[0]);
   int best=h.argmax(p);String pred=h.cands.get(best).id;
   boolean ok=pred.equals(c[1]);
   if(ok)top1++;
   for(int idx:h.topk(p,3))if(h.cands.get(idx).id.equals(c[1])){top3++;break;}
   if(i<20&&ok)first20++;
   if(i>=cases.size()-20&&ok)last20++;
   entSum+=Decide.Head.entropy(p);toolChars+=c[2].length();
   cal.add(p[best],ok);ps.add(p[best]);
   int r=Decide.route(p[best],Decide.Head.margin(p),
    h.cands.get(best).risk,h.cands.get(best).samples(),true);
   if(r==Decide.SELF){routed++;if(ok)routedOk++;
    if(argFree(pred)){execLocal++;if(ok)execOk++;}}
   h.learn(c[0],c[1],true);
  }
  int n=cases.size();
  System.out.printf(Locale.US,
   "prequential top1=%d/%d %.3f top3=%.3f first20=%d last20=%d%n",
   top1,n,(double)top1/n,(double)top3/n,first20,last20);
  System.out.printf(Locale.US,
   "route local=%d/%d %.3f routedAcc=%s execLocal(argfree)=%d execAcc=%s%n",
   routed,n,(double)routed/n,
   routed==0?"-":String.format(Locale.US,"%.3f",(double)routedOk/routed),
   execLocal,execLocal==0?"-":String.format(Locale.US,"%.3f",
    (double)execOk/execLocal));
  System.out.printf(Locale.US,
   "calib brier=%.3f ece=%.3f meanP=%.3f meanEntropyBits=%.2f%n",
   cal.brier(),cal.ece(),
   ps.stream().mapToDouble(Double::doubleValue).average().orElse(0),
   entSum/n);
  System.out.printf(Locale.US,
   "choiceBits=%.2f toolLineCharsMean=%.1f packedHeadBytes=%d packetBytes=%d%n",
   Decide.choiceBits(h.cands.size()),(double)toolChars/n,
   h.packedBytes(),Decide.packDecision(3,0.9).length);

  // ---- even train / odd test split ----
  Decide.Head h2=head();
  for(int i=0;i<n;i+=2)h2.learn(cases.get(i)[0],cases.get(i)[1],true);
  int t1=0,t3=0,tn=0,rt=0,rtOk=0;Decide.Calib cal2=new Decide.Calib();
  for(int i=1;i<n;i+=2){
   String[] c=cases.get(i);double[] p=h2.probs(c[0]);
   int best=h2.argmax(p);boolean ok=h2.cands.get(best).id.equals(c[1]);
   tn++;if(ok)t1++;
   for(int idx:h2.topk(p,3))if(h2.cands.get(idx).id.equals(c[1])){t3++;break;}
   cal2.add(p[best],ok);
   if(Decide.route(p[best],Decide.Head.margin(p),
       h2.cands.get(best).risk,h2.cands.get(best).samples(),true)
      ==Decide.SELF){rt++;if(ok)rtOk++;}
  }
  System.out.printf(Locale.US,
   "split test=%d top1=%.3f top3=%.3f routeLocal=%d routedAcc=%s brier=%.3f ece=%.3f%n",
   tn,(double)t1/tn,(double)t3/tn,rt,
   rt==0?"-":String.format(Locale.US,"%.3f",(double)rtOk/rt),
   cal2.brier(),cal2.ece());

  // ---- rerank: frequency top8 pool, decide picks inside ----
  Map<String,Integer> freq=new HashMap<>();
  for(int i=0;i<n;i+=2)freq.merge(cases.get(i)[1],1,Integer::sum);
  int poolHit=0,rerankOk=0,freqOk=0;
  for(int i=1;i<n;i+=2){
   String[] c=cases.get(i);
   ArrayList<Decide.Cand> pool=new ArrayList<>(h2.cands);
   pool.sort((x,y)->Integer.compare(freq.getOrDefault(y.id,0),
    freq.getOrDefault(x.id,0)));
   pool=new ArrayList<>(pool.subList(0,8));
   boolean in=false;for(Decide.Cand cd:pool)if(cd.id.equals(c[1]))in=true;
   if(in)poolHit++;
   if(pool.get(0).id.equals(c[1]))freqOk++;
   double[] p=h2.probs(c[0]);Decide.Cand best=null;double bp=-1;
   for(Decide.Cand cd:pool){
    double pv=p[h2.cands.indexOf(cd)];
    if(pv>bp){bp=pv;best=cd;}
   }
   if(best.id.equals(c[1]))rerankOk++;
  }
  System.out.printf(Locale.US,
   "rerank pool8Hit=%.3f freqTop1=%.3f decideRerankTop1=%.3f%n",
   (double)poolHit/tn,(double)freqOk/tn,(double)rerankOk/tn);

  // ---- latency: embed+decide, multi-head sharing ----
  String probe=cases.get(0)[0];
  for(int i=0;i<2000;i++)h.probs(probe);
  long t0=System.nanoTime();int reps=20000;double sink=0;
  for(int i=0;i<reps;i++)sink+=h.probs(probe)[0];
  double us=(System.nanoTime()-t0)/1000.0/reps;
  Decide.Head[] heads={h,h2,head(),head()};
  float[] ctx=Decide.embed(probe);
  t0=System.nanoTime();
  for(int i=0;i<reps;i++)sink+=Decide.decideAll(ctx,heads)[0][0];
  double usShared=(System.nanoTime()-t0)/1000.0/reps;
  t0=System.nanoTime();
  for(int i=0;i<reps;i++)for(int k=0;k<4;k++)sink+=heads[k].probs(probe)[0];
  double usSep=(System.nanoTime()-t0)/1000.0/reps;
  System.out.printf(Locale.US,
   "latency decideUs=%.1f heads4SharedUs=%.1f heads4SeparateUs=%.1f sink=%.2f%n",
   us,usShared,usSep,sink);
  // chunk: one decision vs generating tool phase (220 token cap)
  System.out.printf(Locale.US,
   "chunk toolPhaseCapTokens=220 decisionBits=%.2f ratio=%.1fx%n",
   Decide.choiceBits(h.cands.size()),
   220.0/Decide.choiceBits(h.cands.size()));
 }
}
