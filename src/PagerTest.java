package dev.doit.orbit;
import java.util.*;
// 1.8.45 VHRX paging: token-rate bounds from flash/compute,
// resident bound, speculative decoding, light architecture pick,
// actual VHRX layer-streaming simulation.
public class PagerTest{
 static int n;
 static void check(boolean ok,String name){
  n++;if(!ok)throw new AssertionError(name);
  System.out.println("ok "+name);
 }
 public static void main(String[] a){
  // watch-class: 256MB cache budget, 300MB/s flash, 30 GFLOPS
  long ram=256L*1024*1024;
  Pager.Plan dense7=Pager.plan(Pager.BIG[1],ram,300,30,640,16L<<30);
  check(dense7.spec.weightBytes()>3.5e9,"7B Q4.5 ~3.9GB");
  check(dense7.tokPerSec<0.1,"dense7B watch flash <0.1 tok/s "+dense7.tokPerSec);
  check(dense7.residentBytes<=ram+dense7.kvBytes+1024*1024,
   "resident bounded by cache+kv");
  check(dense7.cacheLayers>=1&&dense7.cacheLayers<=dense7.spec.layers,
   "cache layers sane");
  // sparse-active survives better: MoE A1.5B >> dense 7B
  Pager.Plan moe=Pager.plan(Pager.BIG[3],ram,300,30,640,32L<<30);
  check(moe.tokPerSec>dense7.tokPerSec*3,"MoE active paging faster");
  check(moe.fitsFlash,"16B fits 32GB flash");
  check(!Pager.plan(Pager.BIG[2],ram,300,30,640,8L<<30).fitsFlash,
   "30B does not fit 8GB free");
  // phone-class flash/compute: dense 3B becomes slow-chat
  Pager.Plan phone3=Pager.plan(Pager.BIG[0],512L*1024*1024,2000,300,2048,64L<<30);
  check(phone3.tokPerSec>0.5&&phone3.tokPerSec<3,
   "phone dense3B paged ~1 tok/s "+phone3.tokPerSec);
  // light resident model: flash bound is not the limit once cached;
  // KV per token small, hybrid state smaller
  Pager.Spec lfm=Pager.LIGHT[1],qwen=Pager.LIGHT[2];
  check(lfm.kvBytesPerToken()<qwen.kvBytesPerToken(),
   "hybrid KV/token smaller");
  check(lfm.weightBytes()<250e6,"LFM2.5-350M Q4.5 <250MB");
  check(qwen.weightBytes()<400e6,"Qwen3-0.6B Q4.5 <400MB");
  // vocab-dominated Gemma3-270M penalised despite fewer params
  check(Pager.lightScore(Pager.LIGHT[4])>Pager.lightScore(lfm),
   "vocab share penalty works");
  Pager.Spec best=Pager.bestLight();
  check(best!=null&&best.paramsB<=0.8,"best light is sub-1B "+best.name);
  // speculative: acceptance drives gain, bounded by k+1
  check(Math.abs(Pager.specTokensPerPass(0,4)-1)<1e-9,"accept0 -> 1");
  check(Math.abs(Pager.specTokensPerPass(1,4)-5)<1e-9,"accept1 -> k+1");
  double mid=Pager.specTokensPerPass(0.7,4);
  check(mid>2.5&&mid<3.2,"accept0.7 k4 ~2.8 "+mid);
  double spec=Pager.specTokPerSec(moe,20,0.7,4);
  check(spec>moe.tokPerSec,"speculative beats plain paging");
  check(spec<moe.tokPerSec*3,"speculative gain bounded");
  // VHRX streaming sim: 28 layers x 8 pages, 3 tokens, 64KB L1.
  // Resident physical bytes stay cache-class while the logical
  // model is 224 pages; faults repeat per token (weights re-read).
  long[] sim=Pager.streamSim(28,8,3,64*1024);
  check(sim[2]>0,"stream checksum nonzero");
  check(sim[0]>=28*8,"stream faults at least one full pass "+sim[0]);
  System.out.println("sim faults="+sim[0]+" physical="+sim[1]
   +" l1Hits="+sim[3]);
  // bigger cache: fewer faults on repeat tokens
  long[] simBig=Pager.streamSim(28,8,3,4*1024*1024);
  check(simBig[0]<sim[0],"bigger cache fewer faults");
  check(simBig[0]==28*8,"all-resident faults = one pass");
  System.out.println("PagerTest PASS "+n);
  for(Pager.Spec s:Pager.LIGHT)
   System.out.println(Pager.plan(s,ram,300,30,640,16L<<30).line());
  for(Pager.Spec s:Pager.BIG)
   System.out.println(Pager.plan(s,ram,300,30,640,32L<<30).line());
  System.out.println("bestLight="+best.name);
 }
}
