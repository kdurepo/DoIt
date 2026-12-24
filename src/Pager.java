package dev.doit.orbit;
import java.math.BigInteger;
import java.util.*;
// VHRX large-model paging (1.8.45): run a model far bigger than
// RAM by treating weights as pages in the VHRX BigInt space and
// streaming layer by layer (the AirLLM shape), with MoE expert
// paging when the model is sparse. Resident memory is bounded by
// the page cache, not by the model: peak = largest layer (or the
// active experts) + KV + activations.
// Honest physics: every token must read every ACTIVE weight byte
// past the compute unit exactly once. VHRX removes the RAM wall;
// it does not remove that byte count. Token rate is therefore
// min(flashBandwidth / activeBytesPerToken,
//     computeRate / (2*activeParams))
// and on watch-class flash a dense 7B is seconds per token, not
// chat. The usable shapes are: a light hybrid model resident for
// interaction, a big sparse model paged for slow deep answers,
// and speculative decoding where the light model drafts and the
// paged model only verifies.
final class Pager{
 static final class Spec{
  String name;double paramsB,activeB;int layers,hidden,kvHeads,headDim;
  int vocab;double bits;boolean hybridState; // linear/conv layers: constant state
  Spec(String n,double p,double a,int l,int h,int kv,int hd,int v,double bits,boolean hy){
   name=n;paramsB=p;activeB=a;layers=l;hidden=h;kvHeads=kv;headDim=hd;
   vocab=v;this.bits=bits;hybridState=hy;}
  long weightBytes(){return (long)(paramsB*1e9*bits/8);}
  long activeBytesPerToken(){return (long)(activeB*1e9*bits/8);}
  long layerBytes(){return layers==0?0:weightBytes()/layers;}
  // KV bytes per token, fp16 K+V. Hybrid models pay this only on
  // their full-attention layers (modelled here as 1 in 4).
  long kvBytesPerToken(){
   long full=2L*layers*kvHeads*headDim*2;
   return hybridState?full/4:full;
  }
 }
 // Light latest architectures (2025-26 model cards), sized for a
 // watch: the trend is hybrid linear/conv + few full-attention
 // GQA layers, tied embeddings, small vocab share. Qwen3-0.6B is
 // the smallest engine delta from the shipped Qwen2.5 path
 // (QK-norm, no bias); LFM2.5-350M and Qwen3.5-0.8B need conv /
 // Gated-DeltaNet kernels but carry constant-size state.
 static final Spec[] LIGHT={
  new Spec("SmolLM2-135M",0.135,0.135,30,576,3,64,49152,4.5,false),
  new Spec("LFM2.5-350M",0.35,0.35,16,1024,8,64,65536,4.5,true),
  new Spec("Qwen3-0.6B",0.6,0.6,28,1024,8,128,151936,4.5,false),
  new Spec("Qwen3.5-0.8B",0.8,0.8,24,1024,4,128,248320,4.5,true),
  new Spec("Gemma3-270M",0.27,0.27,18,640,4,256,262144,4.5,false),
 };
 // Big paged candidates: sparse-active is the only shape whose
 // per-token byte count stays survivable on flash.
 static final Spec[] BIG={
  new Spec("dense-3B",3,3,36,2048,8,128,151936,4.5,false),
  new Spec("dense-7B",7,7,28,3584,4,128,151936,4.5,false),
  new Spec("MoE-30B-A3B",30,3,48,2048,4,128,151936,4.5,false),
  new Spec("MoE-16B-A1.5B",16,1.5,40,2048,4,128,151936,4.5,true),
 };
 static final class Plan{
  Spec spec;long residentBytes,kvBytes;int cacheLayers;
  double tokPerSec,flashBound,computeBound;boolean fitsFlash;
  String line(){return String.format(Locale.US,
   "%s weights=%.1fGB active=%.2fGB/tok resident=%.0fMB cacheLayers=%d tok/s<=%.2f (flash %.2f compute %.2f)",
   spec.name,spec.weightBytes()/1e9,spec.activeBytesPerToken()/1e9,
   residentBytes/1e6,cacheLayers,tokPerSec,flashBound,computeBound);}
 }
 // ramBytes: page-cache budget. flashMBs: sustained sequential
 // read. gflops: sustained compute. ctx: KV context tokens.
 static Plan plan(Spec s,long ramBytes,double flashMBs,double gflops,
     int ctx,long freeFlashBytes){
  Plan p=new Plan();p.spec=s;
  long layer=s.layerBytes();
  // Resident: embedding row set is paged by token (one row), the
  // output head streams like a layer; norms are tiny. Cache holds
  // whole layers when they fit, else double-buffer one layer.
  p.cacheLayers=layer==0?0:(int)Math.min(s.layers,
   Math.max(1,ramBytes/Math.max(1,layer)));
  long cacheBytes=Math.min(ramBytes,layer*p.cacheLayers);
  p.kvBytes=s.kvBytesPerToken()*(long)ctx;
  p.residentBytes=cacheBytes+p.kvBytes+(long)s.hidden*64;
  p.computeBound=gflops*1e9/Math.max(1,2*s.activeB*1e9);
  // Fully cache-resident models stop paying flash per token.
  p.flashBound=p.cacheLayers>=s.layers?p.computeBound
   :flashMBs*1e6/Math.max(1,s.activeBytesPerToken());
  p.tokPerSec=Math.min(p.flashBound,p.computeBound);
  p.fitsFlash=s.weightBytes()<=freeFlashBytes;
  return p;
 }
 // Speculative decoding: draft model proposes k tokens, paged
 // model verifies in one pass. Expected tokens per verify pass
 // at acceptance a: (1-a^(k+1))/(1-a). Speedup is real only when
 // the draft is resident-fast and acceptance stays high.
 static double specTokensPerPass(double accept,int k){
  if(accept>=1)return k+1;
  return (1-Math.pow(accept,k+1))/(1-accept);
 }
 static double specTokPerSec(Plan big,double draftTokPerSec,
     double accept,int k){
  double perPass=specTokensPerPass(accept,k);
  double secPerPass=1.0/Math.max(1e-9,big.tokPerSec)
   +k/Math.max(1e-9,draftTokPerSec);
  return perPass/secPerPass;
 }
 // Architecture score for the watch light tier: smaller resident
 // bytes, constant state, and small vocab share win; engine
 // kernel novelty is a cost the caller weighs separately.
 static double lightScore(Spec s){
  double vocabShare=(double)s.vocab*s.hidden/(s.paramsB*1e9);
  return s.weightBytes()/1e6
   +(s.hybridState?0:40)          // growing KV state penalty
   +vocabShare*200;               // embedding-dominated penalty
 }
 static Spec bestLight(){
  Spec best=null;double bs=Double.MAX_VALUE;
  for(Spec s:LIGHT){double sc=lightScore(s);
   if(sc<bs){bs=sc;best=s;}}
  return best;
 }
 // Actual VHRX layer streaming: synthetic layer pages written into
 // the sparse BigInt space, then token passes read layer by layer
 // through a bounded L1 cache. Returns {faults, residentBytes,
 // checksum} so tests can prove the bound, not assert it.
 static long[] streamSim(int layers,int pagesPerLayer,int tokens,
     int l1Bytes){
  Vhrx v=new Vhrx(Vhrx.parseSize("2^256"),l1Bytes,l1Bytes);
  BigInteger base=BigInteger.ONE.shiftLeft(160);
  byte[] page=new byte[Vhrx.PAGE];
  for(int l=0;l<layers;l++)for(int pg=0;pg<pagesPerLayer;pg++){
   // Incompressible synthetic weights (xorshift), so the cache
   // bound measured is the real one, not a compression artifact.
   long s=0x9e3779b97f4a7c15L^(l*131L+pg+1);
   for(int i=0;i<page.length;i++){s^=s<<13;s^=s>>>7;s^=s<<17;
    page[i]=(byte)s;}
   page[0]=(byte)pg;page[1]=(byte)l;page[2]=(byte)(l+1);
   v.writePage(Vhrx.pageOf(base).add(
    BigInteger.valueOf((long)l*pagesPerLayer+pg)),page);
  }
  long checksum=0;
  for(int t=0;t<tokens;t++)
   for(int l=0;l<layers;l++)
    for(int pg=0;pg<pagesPerLayer;pg++){
     byte[] got=v.readPage(Vhrx.pageOf(base).add(
      BigInteger.valueOf((long)l*pagesPerLayer+pg)));
     checksum+=got[2]+got[0];
    }
  return new long[]{v.faults,v.physicalBytes(),checksum,v.l1Hits};
 }
}
