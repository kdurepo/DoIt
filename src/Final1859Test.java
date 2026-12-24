package dev.doit.orbit;
import java.util.*;
// 1.8.59: Donguk's two scripts used as-is, very simple.
// Script 1: plain / carrier-shifted / dechirped-noise decisions are
// identical (mismatch 0) at every SNR. Script 2: CSS success equals
// ideal OFDM-grid success; repetition table 1-(1-p)^r.
public class Final1859Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  Random r=new Random(42);
  // Script 1+2 combined: same noise, three decisions, mismatch 0;
  // success rises with SNR like his table (3.65% @-25 .. 100% @0).
  double prev=-1;
  for(int snr:new int[]{-25,-20,-15,-10,-5,0}){
   int K=2000,good=0,mismatch=0;
   double sd=Math.sqrt(Math.pow(10,-snr/10.0)/2);
   for(int t=0;t<K;t++){
    int m=r.nextInt(256);
    double[][] y=Chirp.encode(m);
    for(int i=0;i<256;i++){
     y[i][0]+=r.nextGaussian()*sd;y[i][1]+=r.nextGaussian()*sd;}
    int p0=Chirp.decode(y);
    int p1=Chirp.decode(Chirp.carrier(Chirp.carrier(y,1),-1));
    int p2=Chirp.gridDecode(y);
    if(p0!=p1||p0!=p2)mismatch++;
    if(p0==m)good++;
   }
   double rate=(double)good/K;
   System.out.println("snr "+snr+" success "+rate+" mismatch "+mismatch);
   ok(mismatch==0,"mismatch 0 @"+snr+"dB");
   ok(rate>=prev-0.02,"success monotone @"+snr);
   prev=rate;
   if(snr==-25)ok(rate<0.15,"-25dB low like script 3.65%");
   if(snr==-10)ok(rate>0.95,"-10dB high like script 99.98%");
   if(snr==0)ok(rate>0.999,"0dB ~100% like script");
  }
  // Repetition table from script 2, exact.
  ok(Math.abs(Chirp.repProb(.01,64)-0.4744)<0.001,"rep .01x64=47.44%");
  ok(Math.abs(Chirp.repProb(.1,16)-0.8147)<0.001,"rep .1x16=81.47%");
  ok(Math.abs(Chirp.repProb(.5,4)-0.9375)<0.0001,"rep .5x4=93.75%");
  // One call use: Korean text bytes, all verified 3 paths.
  byte[] ko="구조 요청".getBytes("UTF-8");
  ok(Chirp.use(ko)==ko.length,"use korean bytes "+ko.length);
  ok(Chirp.report(new byte[0]).contains("verified=256/256"),
   "self-check 256/256");
  ok(Chirp.report(ko).contains("verified="+ko.length+"/"+ko.length),
   "report verified");
  // Tool wiring: signal takes text, contract says one byte/symbol.
  boolean reg=false;
  for(String[] t:Dyn.REGISTRY)
   if(t[0].equals("signal")&&t[1].equals("text"))reg=true;
  ok(reg,"signal text tool");
  ok(Dyn.contract().contains("one byte per symbol"),"contract simple");
  ok(GwServer.VERSION.equals("1.8.59"),"version 1.8.59");
  System.out.println("PASS "+n);
 }
}
