package dev.doit.orbit;
import java.util.*;
// Direct mathematical-equivalence test, using the app's Chirp.java as-is.
// Claim: s2 = s1 * exp(i2pi*df*n) preserves baseband information, i.e.
// D_new(T(x)) = D_LoRa(x) where T is the frequency shift and D_new
// undoes the shift then dechirps. Tested trial-by-trial, not just rates.
public class DirectTest{
 static double[][] shift(double[][] a,double df){
  double[][] b=new double[a.length][2];
  for(int n=0;n<a.length;n++){
   double ph=2*Math.PI*df*n,c=Math.cos(ph),s=Math.sin(ph);
   b[n][0]=a[n][0]*c-a[n][1]*s;b[n][1]=a[n][0]*s+a[n][1]*c;
  }
  return b;
 }
 static double[][] addNoise(double[][] a,double snrDb,Random r){
  double var=Math.pow(10,-snrDb/10.0); // signal power = 1/sample
  double sd=Math.sqrt(var/2);
  double[][] b=new double[a.length][2];
  for(int n=0;n<a.length;n++){
   b[n][0]=a[n][0]+r.nextGaussian()*sd;
   b[n][1]=a[n][1]+r.nextGaussian()*sd;
  }
  return b;
 }
 public static void main(String[] args){
  StringBuilder js=new StringBuilder();
  // 1) All 256 symbols, three paths, noiseless.
  int plain=0,carrier=0,grid=0;
  double maxWaveErr=0;
  for(int m=0;m<256;m++){
   double[][] a=Chirp.encode(m);
   if(Chirp.decode(a)==m)plain++;
   double[][] back=Chirp.carrier(Chirp.carrier(a,1),-1);
   for(int n=0;n<256;n++){
    double e=Math.hypot(back[n][0]-a[n][0],back[n][1]-a[n][1]);
    if(e>maxWaveErr)maxWaveErr=e;
   }
   if(Chirp.decode(back)==m)carrier++;
   if(Chirp.gridDecode(a)==m)grid++;
  }
  System.out.printf("noiseless all-256: plain=%d/256 carrier(0.317)=%d/256 grid=%d/256 maxWaveErr=%.3e%n",
    plain,carrier,grid,maxWaveErr);
  js.append(String.format(Locale.US,
    "{\"noiseless\":{\"plain\":%d,\"carrier\":%d,\"grid\":%d,\"of\":256,\"maxWaveErr\":%.3e},",
    plain,carrier,grid,maxWaveErr));

  // 2) Frequency-shift equivalence across shifts, all symbols each.
  double[] shifts={-0.499,-0.317,-0.1,0.0,0.1,0.317,0.499,1.317,10.317,100.317};
  js.append("\"shifts\":[");
  for(int i=0;i<shifts.length;i++){
   double df=shifts[i];int ok=0,agree=0;
   for(int m=0;m<256;m++){
    double[][] a=Chirp.encode(m);
    int d0=Chirp.decode(a);
    int d1=Chirp.decode(shift(shift(a,df),-df));
    if(d1==m)ok++;
    if(d1==d0)agree++;
   }
   System.out.printf("shift df=%8.3f cycles/sample: correct=%d/256 agreeWithPlain=%d/256%n",df,ok,agree);
   js.append(String.format(Locale.US,"%s{\"df\":%.3f,\"correct\":%d,\"agree\":%d}",
     i>0?",":"",df,ok,agree));
  }
  js.append("],");

  // 3) Noise sweep. Per trial, same noise realization:
  //    plain:      decode(a+w)
  //    grid:       gridDecode(a+w)          -> must equal plain exactly
  //    carrierB:   decode(shift(a+w)-shift) -> must equal plain exactly
  //    carrierA:   decode(shift(a)+w' -shift), fresh w' same SNR
  //                -> rate must match plain (rotated noise, same law)
  double[] snrs={-25,-20,-15,-12,-10,-5,0};
  int trials=2000;
  js.append("\"noise\":[");
  for(int i=0;i<snrs.length;i++){
   double snr=snrs[i];
   Random r=new Random(20261224L+(long)(snr*10));
   int pOk=0,gOk=0,bOk=0,aOk=0,gAgree=0,bAgree=0;
   for(int t=0;t<trials;t++){
    int m=r.nextInt(256);
    double[][] a=Chirp.encode(m);
    double[][] aw=addNoise(a,snr,r);
    int dp=Chirp.decode(aw);
    int dg=Chirp.gridDecode(aw);
    int db=Chirp.decode(shift(shift(aw,0.317),-0.317));
    int da=Chirp.decode(shift(addNoise(shift(a,0.317),snr,r),-0.317));
    if(dp==m)pOk++; if(dg==m)gOk++; if(db==m)bOk++; if(da==m)aOk++;
    if(dg==dp)gAgree++; if(db==dp)bAgree++;
   }
   System.out.printf("SNR %5.1fdB n=%d: plain=%.4f grid=%.4f carrierB=%.4f carrierA(fresh noise)=%.4f gridAgree=%d/%d carrierBAgree=%d/%d%n",
     snr,trials,(double)pOk/trials,(double)gOk/trials,(double)bOk/trials,(double)aOk/trials,
     gAgree,trials,bAgree,trials);
   js.append(String.format(Locale.US,
     "%s{\"snrDb\":%.1f,\"trials\":%d,\"plain\":%.4f,\"grid\":%.4f,\"carrierB\":%.4f,\"carrierA\":%.4f,\"gridAgree\":%d,\"carrierBAgree\":%d}",
     i>0?",":"",snr,trials,(double)pOk/trials,(double)gOk/trials,(double)bOk/trials,
     (double)aOk/trials,gAgree,bAgree));
  }
  js.append("],");

  // 4) Byte stream through Chirp.use exactly as the app calls it.
  byte[] all=new byte[256];
  for(int i=0;i<256;i++)all[i]=(byte)i;
  byte[] kor="구조 요청 SOS".getBytes(java.nio.charset.StandardCharsets.UTF_8);
  Random rr=new Random(42);
  byte[] rnd=new byte[10000];rr.nextBytes(rnd);
  System.out.printf("Chirp.use: all256=%d/256 koreanUtf8=%d/%d random10000=%d/10000%n",
    Chirp.use(all),Chirp.use(kor),kor.length,Chirp.use(rnd));
  System.out.println("Chirp.report(empty): "+Chirp.report(new byte[0]));
  System.out.println("Chirp.report(kor):   "+Chirp.report(kor));
  js.append(String.format(Locale.US,
    "\"use\":{\"all256\":%d,\"korean\":%d,\"koreanLen\":%d,\"random10000\":%d},",
    Chirp.use(all),Chirp.use(kor),kor.length,Chirp.use(rnd)));

  // 5) CFO offset in bins, plain decode vs decodeCfo.
  js.append("\"cfo\":[");
  double[] cfos={0.1,0.25,0.31,0.4,0.5};
  for(int i=0;i<cfos.length;i++){
   int okP=0,okC=0;
   for(int m=0;m<256;m++){
    double[][] y=shift(Chirp.encode(m),cfos[i]/256.0);
    if(Chirp.decode(y)==m)okP++;
    if(Chirp.decodeCfo(y).symbol==m)okC++;
   }
   System.out.printf("CFO %.2f bin: plain=%d/256 decodeCfo=%d/256%n",cfos[i],okP,okC);
   js.append(String.format(Locale.US,"%s{\"bins\":%.2f,\"plain\":%d,\"decodeCfo\":%d}",
     i>0?",":"",cfos[i],okP,okC));
  }
  js.append("]}");
  System.out.println("JSON:"+js);
 }
}
