package dev.doit.orbit;
import java.util.*;
// 1.8.52: LoRa principle codec + survival measured state +
// black speaking-agent gates. Normal GPT untouched by design
// (Decide gates already covered in DecideTest).
public class Final1852Test{
 static int pass=0,fail=0;
 static void ck(String n,boolean b){if(b)pass++;else{fail++;System.out.println("FAIL "+n);}}
 public static void main(String[] a){
  Random r=new Random(7);
  // Byte = one CSS symbol, verified 3 paths in one call
  for(int len:new int[]{1,5,16,40}){
   byte[] data=new byte[len];r.nextBytes(data);
   ck("use len"+len,Chirp.use(data)==len);
  }
  ck("use text",Chirp.use("SOS-123".getBytes(
   java.nio.charset.StandardCharsets.UTF_8))==7);
  // Noisy -10dB: symbol decisions mostly exact
  {int ok=0,K=300;double var=10.0/2;
   for(int t=0;t<K;t++){int m=r.nextInt(256);
    double[][] y=Chirp.encode(m);
    for(int n=0;n<256;n++){y[n][0]+=r.nextGaussian()*Math.sqrt(var);
     y[n][1]+=r.nextGaussian()*Math.sqrt(var);}
    if(Chirp.decode(y)==m)ok++;}
   ck("noisy "+ok+"/"+K,ok>K*0.95);}
  // Survival horizon: measured drain only
  List<long[]> drain=Arrays.asList(
   new long[]{0,80},new long[]{3600000,76},new long[]{7200000,72});
  ck("horizon 18h",Math.abs(Survival.horizonHours(drain)-18)<0.01);
  ck("horizon flat unknown",Double.isNaN(Survival.horizonHours(
   Arrays.asList(new long[]{0,80},new long[]{7200000,80}))));
  ck("horizon short unknown",Double.isNaN(Survival.horizonHours(
   Arrays.asList(new long[]{0,80},new long[]{60000,79}))));
  ck("horizon charging unknown",Double.isNaN(Survival.horizonHours(
   Arrays.asList(new long[]{0,50},new long[]{7200000,90}))));
  // SOS plan arithmetic
  Survival.Plan p0=Survival.sosPlan(40,0),p1=Survival.sosPlan(40,2);
  ck("sos frames",p0.frames>=1);
  // 1.8.67: peers alone never imply a landing probability.
  ck("sos land unknown unmeasured",
   Double.isNaN(p0.landProb)&&p0.line().contains("land=unknown"));
  Survival.Plan pm=Survival.sosPlan(40,2,0);
  ck("sos land from measured margin",pm.landProb>0.98
   &&pm.line().contains("(estimate)"));
  // Speaking gate: black speaks, normal only talk mode
  ck("speak black",Survival.speakGate(true,false,true));
  ck("speak normal silent",!Survival.speakGate(false,false,true));
  ck("speak normal talk",Survival.speakGate(false,true,true));
  ck("speak no text",!Survival.speakGate(true,true,false));
  // Autonomous gate
  ck("auto black local",Survival.autoAllowed(true,false,false,false,60,250));
  ck("auto black low bat",!Survival.autoAllowed(true,false,false,false,10,250));
  ck("auto black strong low",Survival.autoAllowed(true,false,false,true,10,250));
  ck("auto heat stops",!Survival.autoAllowed(true,false,false,true,90,410));
  ck("auto normal needs gpt",!Survival.autoAllowed(false,false,true,false,90,250));
  ck("auto normal gpt sat",Survival.autoAllowed(false,true,true,false,90,250));
  // Report honesty: unmeasured stays unmeasured, no satTx claim
  String rep=Survival.report(true,55,Double.NaN,
   new boolean[]{false,false,false,false,false},0,3,-1,0,0,false);
  ck("report black",rep.contains("black_local_speaking"));
  ck("report unknown horizon",rep.contains("horizon=unknown"));
  ck("report unmeasured",rep.contains("bpm=unmeasured")
   &&rep.contains("motion=unmeasured"));
  ck("report satTx none",rep.contains("satTx=none"));
  ck("report store ladder",rep.contains("link=store"));
  String rep2=Survival.report(false,90,20,
   new boolean[]{true,false,false,false,false},2,0,1000,10,72,true);
  ck("report normal gpt",rep2.contains("normal_gpt")
   &&rep2.contains("link=net")&&rep2.contains("bpm=72"));
  System.out.println("Final1852Test pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
