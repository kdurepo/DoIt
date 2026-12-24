package dev.doit.orbit;
import java.util.*;
// 1.8.60: Grok Bot character restored (asymmetric blob, capsule
// eyes only, no mouth/cheeks) + communication success layers kept
// honest: equivalence math succeeds, over-air LoRa is not claimed.
public class Final1860Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  // Silhouette is a blob, not a circle: radius varies strongly.
  double mn=9,mx=0,peakA=0;
  for(int i=0;i<720;i++){
   double ang=i*2*Math.PI/720,r=Emo.blobR(ang,3);
   if(r<mn)mn=r; if(r>mx){mx=r;peakA=ang;}
  }
  System.out.println("blobR min "+mn+" max "+mx+" peakA "+peakA);
  ok(mx/mn>1.18,"blob radius ratio >1.18, not a circle");
  ok(Math.cos(peakA)<-0.5,"blob max radius is left bulge like reference");
  // Left bulge: radius toward left-lower exceeds right-mid.
  ok(mx>Emo.blobR(0,3)+0.05,"left bulge exceeds right side");
  // Bots keep distinct outlines.
  ok(Math.abs(Emo.blobR(1.69,3)-Emo.blobR(1.69,11))>0.02,
   "per-seed outline differs");
  // Grok face: no mouth, no cheeks in any mood.
  boolean grok=true;
  for(int m=0;m<8;m++)
   if(Emo.of(m).mouth!=0||Emo.of(m).cheek!=0)grok=false;
  ok(grok,"no mouth/cheeks in any mood");
  ok(Emo.of(Emo.CALM).tilt<=-8&&Emo.of(Emo.CALM).tilt>=-16,
   "capsule eyes gently slanted (1.8.66 natural)");
  // Communication layer 1 (succeeded): Donguk equivalence.
  // Every byte round-trips plain + carrier + OFDM grid.
  byte[] all=new byte[256];
  for(int i=0;i<256;i++)all[i]=(byte)i;
  ok(Chirp.use(all)==256,"chirp use 256/256 verified");
  Random r=new Random(7);int mismatch=0,good=0,K=500;
  double sd=Math.sqrt(Math.pow(10,10.0/10)/2); // -10 dB
  for(int t=0;t<K;t++){
   int m=r.nextInt(256);double[][] y=Chirp.encode(m);
   for(int i=0;i<256;i++){
    y[i][0]+=r.nextGaussian()*sd;y[i][1]+=r.nextGaussian()*sd;}
   int p0=Chirp.decode(y);
   int p1=Chirp.decode(Chirp.carrier(Chirp.carrier(y,1),-1));
   int p2=Chirp.gridDecode(y);
   if(p0!=p1||p0!=p2)mismatch++;
   if(p0==m)good++;
  }
  System.out.println("-10dB success "+(double)good/K
   +" mismatch "+mismatch);
  ok(mismatch==0,"equivalence mismatch 0 @-10dB");
  ok((double)good/K>0.95,"success >95% @-10dB");
  // Layer 2 honesty: queued SOS is not delivered; only a real
  // ack body for this session counts.
  ok(Sos.ackSeq(Sos.ackBody(7,"abcd"))==7,"ack parses own session");
  ok(Sos.ackSeq("SOS 0 #7")==-1,"send packet is not an ack");
  System.out.println("Final1860 PASS "+n);
 }
}
