package dev.doit.orbit;
import java.util.*;
// Jev/Laya-style decision core (1.8.46, black-mode scope 1.8.47):
// probability over a small
// candidate set instead of token generation. This is the pattern,
// not Jev/Laya weights: a hashed char-ngram encoder (Korean works
// at char level) + one learned prototype per candidate, distilled
// on-device from the teacher model's own past decisions and from
// verified journal outcomes. No example, domain word or fixed
// answer ships: candidates are the app's real tool/component names,
// prototypes start empty (uniform p, always escalate) and only
// sharpen from what actually happened on this watch.
//
// Ideas implemented here, each measurable:
//  1 rerank        candidates in, calibrated p out (top-k)
//  2 chunk choice  one decision picks a whole plan (tool sequence),
//                  replacing a generated tool phase
//  3 routing       risk-priced abstention: local / escalate / ask
//  4 speculative   draft plan verified step by step, accepted
//                  prefix kept, first failure hands back to model
//  5 multi-head    one embedding, many heads (tool/screen/auto)
//  6 calibration   Brier + ECE tracked, temperature fitted online
//  7 bandit        UCB exploration, observe-only candidates only
//  8 negative learn failed verdicts push the prototype away
//  9 compression   int8 prototypes; a decision packs to a few
//                  bytes (mesh/LoRa class), log2(n) bits of choice
// 10 entropy gate  entropy/margin drive rounds and abstention
final class Decide{
 // Scope gate (1.8.47, wearer correction): normal mode is GPT,
 // untouched by this core. Decide inference and learning apply
 // only in black (emergency) mode, assisting the local model;
 // GPT generation applies only outside black mode.
 static boolean applies(boolean black){return black;}
 static boolean gptApplies(boolean black,boolean ready){
  return !black&&ready;}
 static final int DIM=256;
 static final int SELF=0,ESCALATE=1,ASK=2;
 // risk classes: 0 observe/read, 1 reversible act, 2 external or
 // irreversible (never decided locally, whatever p says)
 static final int R_OBSERVE=0,R_REVERSIBLE=1,R_EXTERNAL=2;

 // ---- encoder: signed hashed word + char 2/3-grams, L2 norm ----
 static float[] embed(String text){
  float[] v=new float[DIM];
  if(text==null)return v;
  String s=text.toLowerCase(Locale.ROOT).trim();
  for(String w:s.split("[^\\p{L}\\p{N}]+")){
   if(w.isEmpty())continue;
   add(v,"w:"+w,1.0f);
   String p="^"+w+"$";
   for(int n=2;n<=3;n++)
    for(int i=0;i+n<=p.length();i++)
     add(v,p.substring(i,i+n),n==2?0.6f:0.45f);
  }
  norm(v);return v;
 }
 static void add(float[] v,String gram,float w){
  int h=gram.hashCode();
  int idx=(h&0x7fffffff)%DIM;
  v[idx]+=((h>>>16)&1)==0?w:-w;
 }
 static void norm(float[] v){
  double s=0;for(float x:v)s+=x*x;s=Math.sqrt(s);
  if(s>1e-9)for(int i=0;i<v.length;i++)v[i]/=s;
 }
 static double dot(float[] a,float[] b){
  double s=0;int n=Math.min(a.length,b.length);
  for(int i=0;i<n;i++)s+=a[i]*b[i];return s;
 }

 // ---- one candidate: prototype + Beta outcome counts ----
 static final class Cand{
  final String id;final int risk;
  float[] proto=new float[DIM];
  int ok,fail; // verified outcomes only
  Cand(String id,int risk){this.id=id;this.risk=risk;}
  double prior(){return (ok+1.0)/(ok+fail+2.0);} // Beta(1,1) mean
  int samples(){return ok+fail;}
 }
 static final class Head{
  final ArrayList<Cand> cands=new ArrayList<>();
  double temp=0.12; // softmax temperature on cosine, fitted
  Head(String[] ids,int[] risks){
   for(int i=0;i<ids.length;i++)
    cands.add(new Cand(ids[i],risks==null?0:risks[i]));
  }
  Cand get(String id){
   for(Cand c:cands)if(c.id.equals(id))return c;return null;
  }
  int samples(){int s=0;for(Cand c:cands)s+=c.samples();return s;}
  // scores -> probabilities. Empty prototypes give cos=0 for all,
  // so p is the prior only: cold start cannot pretend to know.
  double[] probs(float[] ctx){
   double[] sc=new double[cands.size()];
   double mx=-1e18;
   for(int i=0;i<cands.size();i++){
    Cand c=cands.get(i);
    sc[i]=dot(ctx,c.proto)/temp+0.7*Math.log(c.prior());
    if(sc[i]>mx)mx=sc[i];
   }
   double sum=0;
   for(int i=0;i<sc.length;i++){sc[i]=Math.exp(sc[i]-mx);sum+=sc[i];}
   for(int i=0;i<sc.length;i++)sc[i]/=sum;
   return sc;
  }
  double[] probs(String text){return probs(embed(text));}
  int argmax(double[] p){
   int b=0;for(int i=1;i<p.length;i++)if(p[i]>p[b])b=i;return b;
  }
  // top-k candidate indices, best first (rerank output)
  int[] topk(double[] p,int k){
   Integer[] idx=new Integer[p.length];
   for(int i=0;i<p.length;i++)idx[i]=i;
   Arrays.sort(idx,(a,b)->Double.compare(p[b],p[a]));
   int n=Math.min(k,p.length);int[] out=new int[n];
   for(int i=0;i<n;i++)out[i]=idx[i];return out;
  }
  static double entropy(double[] p){
   double h=0;for(double x:p)if(x>1e-12)h-=x*Math.log(x)/Math.log(2);
   return h; // bits
  }
  static double margin(double[] p){
   double a=0,b=0;
   for(double x:p){if(x>a){b=a;a=x;}else if(x>b)b=x;}
   return a-b;
  }
  // Distill one teacher/outcome label. Success pulls the prototype
  // toward the context; failure pushes it away (negative learn).
  // Step decays with samples so early noise cannot lock in.
  void learn(float[] ctx,String id,boolean success){
   Cand c=get(id);if(c==null)return;
   double lr=success?0.55/(1.0+c.ok*0.35):0.35/(1.0+c.fail*0.35);
   for(int i=0;i<DIM;i++)
    c.proto[i]+= (success?lr:-lr)*(ctx[i]-(success?c.proto[i]:0));
   norm(c.proto);
   if(success)c.ok++;else c.fail++;
  }
  void learn(String text,String id,boolean success){
   learn(embed(text),id,success);
  }
  // UCB exploration bonus; caller must restrict to observe-risk.
  double ucb(int i){
   Cand c=cands.get(i);
   if(c.risk!=R_OBSERVE)return -1e18;
   int total=Math.max(1,samples());
   return c.prior()+Math.sqrt(2.0*Math.log(total+1)/(c.samples()+1));
  }
  // int8 prototype pack: DIM bytes + counts. Whole head for 20
  // candidates is ~5KB, vs a generated phase of hundreds of tokens.
  String pack(){
   StringBuilder b=new StringBuilder();
   b.append(String.format(Locale.US,"%.3f",temp));
   for(Cand c:cands){
    b.append('\n').append(c.id).append('\t').append(c.ok)
     .append('\t').append(c.fail).append('\t');
    byte[] q=new byte[DIM];
    for(int i=0;i<DIM;i++)
     q[i]=(byte)Math.max(-127,Math.min(127,Math.round(c.proto[i]*127)));
    b.append(Base64.getEncoder().encodeToString(q));
   }
   return b.toString();
  }
  void unpack(String s){
   if(s==null||s.isEmpty())return;
   try{
    String[] lines=s.split("\n");
    temp=Double.parseDouble(lines[0]);
    for(int i=1;i<lines.length;i++){
     String[] f=lines[i].split("\t",-1);
     if(f.length!=4)continue;
     Cand c=get(f[0]);if(c==null)continue;
     c.ok=Integer.parseInt(f[1]);c.fail=Integer.parseInt(f[2]);
     byte[] q=Base64.getDecoder().decode(f[3]);
     for(int j=0;j<Math.min(DIM,q.length);j++)c.proto[j]=q[j]/127f;
     norm(c.proto);
    }
   }catch(Exception ignored){/* corrupt state = cold start */}
  }
  int packedBytes(){return pack().length();}
 }

 // ---- routing: risk-priced abstention ----
 // Expected local cost = (1-p) * riskCost. Escalate when that beats
 // the model-call cost; external risk never routes local. Minimum
 // samples keep a lucky first hit from taking over.
 static int route(double p,double margin,int risk,int candSamples,
     boolean online){
  if(risk>=R_EXTERNAL)return online?ESCALATE:ASK;
  if(candSamples<3)return online?ESCALATE:SELF;
  double tau=risk==R_OBSERVE?0.55:0.78;
  if(!online)tau-=0.10; // offline: local is the only generator
  if(p>=tau&&margin>=0.18)return SELF;
  return online?ESCALATE:SELF;
 }
 static String routeName(int r){
  return r==SELF?"local":r==ASK?"ask":"escalate";
 }
 // Bits a decision carries vs bits of generating the same choice
 // as text: log2(n) against the phase budget it replaces.
 static double choiceBits(int n){return Math.log(Math.max(1,n))/Math.log(2);}
 // Decision packet for mesh-class links: candidate index + p in
 // 2 bytes, vs the request text it summarises.
 static byte[] packDecision(int idx,double p){
  return new byte[]{(byte)idx,(byte)Math.round(
   Math.max(0,Math.min(1,p))*255)};
 }

 // ---- chunk / speculative plan verification ----
 // A chunk is a whole plan chosen in one decision (tool names in
 // order). Steps run for real; verdicts accept a prefix. First
 // failure stops the chunk and the model replans from there:
 // accepted steps are model rounds that never had to be generated.
 static int acceptedPrefix(int[] verdicts){
  int n=0;
  for(int v:verdicts){
   if(v==Agent.FAILED)break;
   n++;
  }
  return n;
 }
 static String chunkId(String[] tools){return String.join(",",tools);}

 // ---- calibration tracking (Brier + ECE, 10 bins) ----
 static final class Calib{
  int n;double brier;
  final int[] binN=new int[10];final double[] binP=new double[10];
  final int[] binY=new int[10];
  void add(double p,boolean y){
   n++;double d=p-(y?1:0);brier+=d*d;
   int b=Math.min(9,(int)(p*10));binN[b]++;binP[b]+=p;
   if(y)binY[b]++;
  }
  double brier(){return n==0?0:brier/n;}
  double ece(){
   if(n==0)return 0;double e=0;
   for(int b=0;b<10;b++)if(binN[b]>0)
    e+=(double)binN[b]/n*Math.abs(binP[b]/binN[b]-(double)binY[b]/binN[b]);
   return e;
  }
 }
 // Fit temperature by grid search on recorded (cosine,label) pairs:
 // the head earns its confidence scale from outcomes, not a guess.
 static double fitTemp(double[] cos,boolean[] y){
  double best=0.12,bestLoss=1e18;
  for(double t=0.03;t<=0.60;t+=0.01){
   double loss=0;
   for(int i=0;i<cos.length;i++){
    double p=1.0/(1.0+Math.exp(-cos[i]/t));
    p=Math.max(1e-9,Math.min(1-1e-9,p));
    loss-=y[i]?Math.log(p):Math.log(1-p);
   }
   if(loss<bestLoss){bestLoss=loss;best=t;}
  }
  return best;
 }

 // ---- multi-head: one embedding, every head decides ----
 static double[][] decideAll(float[] ctx,Head[] heads){
  double[][] out=new double[heads.length][];
  for(int i=0;i<heads.length;i++)out[i]=heads[i].probs(ctx);
  return out;
 }
 // Numeric context (autonomous sensors) into the same space:
 // caller supplies already-scaled features; padded/truncated.
 static float[] vec(double... feats){
  float[] v=new float[DIM];
  for(int i=0;i<Math.min(DIM,feats.length);i++)v[i]=(float)feats[i];
  norm(v);return v;
 }
}
