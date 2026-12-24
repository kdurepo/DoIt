package dev.doit.orbit;
import java.util.*;
// 1.8.46 decision core: cold start escalates, learning sharpens,
// risk gates hold, pack/unpack round-trips, calibration math.
public class DecideTest{
 static int n;
 static void check(boolean ok,String name){
  n++;if(!ok)throw new AssertionError(name);
  System.out.println("ok "+name);
 }
 public static void main(String[] a){
  Decide.Head h=new Decide.Head(
   new String[]{"device","fetch","timer","relay"},
   new int[]{0,0,1,2});
  double[] p0=h.probs("anything at all");
  check(Math.abs(p0[0]-0.25)<0.02,"cold start near uniform "+p0[0]);
  check(Decide.route(p0[h.argmax(p0)],Decide.Head.margin(p0),0,0,true)
   ==Decide.ESCALATE,"cold start escalates");
  // teach device from repeated verified outcomes (teacher labels)
  for(int i=0;i<8;i++)h.learn("battery state check","device",true);
  double[] p=h.probs("battery state check");
  check(h.cands.get(h.argmax(p)).id.equals("device"),"learned top1");
  check(p[h.argmax(p)]>0.55,"learned p sharp "+p[h.argmax(p)]);
  check(Decide.route(p[h.argmax(p)],Decide.Head.margin(p),0,
   h.get("device").samples(),true)==Decide.SELF,"confident observe local");
  // external risk never local, however confident
  check(Decide.route(0.99,0.9,Decide.R_EXTERNAL,99,true)==Decide.ESCALATE,
   "external never local online");
  check(Decide.route(0.99,0.9,Decide.R_EXTERNAL,99,false)==Decide.ASK,
   "external offline asks");
  // reversible needs more confidence than observe
  check(Decide.route(0.65,0.4,Decide.R_REVERSIBLE,9,true)==Decide.ESCALATE,
   "reversible 0.65 escalates");
  check(Decide.route(0.85,0.4,Decide.R_REVERSIBLE,9,true)==Decide.SELF,
   "reversible 0.85 local");
  // negative learning pushes away
  double before=h.probs("battery state check")[0];
  for(int i=0;i<4;i++)h.learn("battery state check","device",false);
  check(h.probs("battery state check")[0]<before,"failure pushes away");
  // entropy/margin sanity
  check(Decide.Head.entropy(new double[]{0.25,0.25,0.25,0.25})>1.99,
   "uniform entropy 2 bits");
  check(Decide.Head.margin(new double[]{0.7,0.2,0.1})>0.49,"margin");
  // pack/unpack round trip keeps decision + counts
  Decide.Head h2=new Decide.Head(
   new String[]{"device","fetch","timer","relay"},
   new int[]{0,0,1,2});
  h2.unpack(h.pack());
  check(h2.get("device").ok==h.get("device").ok,"pack counts");
  check(Math.abs(h2.probs("battery state check")[0]
   -h.probs("battery state check")[0])<0.05,"pack probs close");
  check(h.packedBytes()<4000,"head packs small "+h.packedBytes());
  h2.unpack("garbage\t!!"); // corrupt = cold, no crash
  check(true,"corrupt pack survives");
  // speculative prefix stops at first failure
  check(Decide.acceptedPrefix(new int[]{Agent.VERIFIED,Agent.OBSERVED,
   Agent.FAILED,Agent.VERIFIED})==2,"accepted prefix");
  check(Decide.acceptedPrefix(new int[]{Agent.FAILED})==0,"prefix zero");
  // calibration: perfect vs coin flip
  Decide.Calib good=new Decide.Calib(),bad=new Decide.Calib();
  for(int i=0;i<20;i++){good.add(0.95,true);bad.add(0.5,i%2==0);}
  check(good.brier()<bad.brier(),"brier orders");
  check(good.ece()<0.1,"ece small when calibrated "+good.ece());
  // temperature fit recovers a scale
  double[] cos=new double[40];boolean[] y=new boolean[40];
  Random r=new Random(7);
  for(int i=0;i<40;i++){y[i]=i%2==0;cos[i]=(y[i]?1:-1)*(0.2+r.nextDouble()*0.3);}
  double t=Decide.fitTemp(cos,y);
  check(t>=0.03&&t<=0.6,"fitTemp in range "+t);
  // multi-head one embedding
  double[][] all=Decide.decideAll(Decide.embed("battery state check"),
   new Decide.Head[]{h,h2});
  check(all.length==2&&all[0].length==4,"multi-head shapes");
  // decision packet + bits
  check(Decide.packDecision(3,0.9).length==2,"packet 2 bytes");
  check(Math.abs(Decide.choiceBits(20)-4.32)<0.01,"20 choices 4.32 bits");
  // UCB only explores observe candidates
  check(h.ucb(3)<-1e17,"ucb excludes external");
  check(h.ucb(0)>0,"ucb observe positive");
  // numeric vec context
  float[] v=Decide.vec(3.0,0.5,0.1);
  check(Math.abs(Decide.dot(v,v)-1.0)<1e-5,"vec normalised");
  // scope gate (1.8.47): Decide black-only, GPT normal-only
  check(!Decide.applies(false),"decide off in normal mode");
  check(Decide.applies(true),"decide on in black mode");
  check(Decide.gptApplies(false,true),"gpt on in normal mode");
  check(!Decide.gptApplies(true,true),"gpt off in black mode");
  check(!Decide.gptApplies(false,false),"gpt off unconfigured");
  System.out.println("DecideTest PASS "+n);
 }
}
