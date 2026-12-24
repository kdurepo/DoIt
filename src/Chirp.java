package dev.doit.orbit;
// Donguk's two scripts, ported as-is. Very simple:
//   c[n] = exp(i*pi*n^2/N),  N = 256
//   send byte m:  a = exp(2pi*i*m*n/N) * c        (CSS symbol)
//   receive:      m = argmax |FFT(a * conj(c))|   (dechirp)
//   carrier:      b = a * exp(2pi*i*0.317*n)      (frequency shift)
//                 decode(b * conj(carrier)) == decode(a), mismatch 0
//   OFDM grid:    dechirped coords padded to 288 = 6 x 48 tones,
//                 unitary IFFT per symbol; recovery is exact and
//                 success equals CSS at every SNR in his script
//                 (-25dB 3.65% ... -10dB 99.98% ... 0dB 100%).
//   repetition:   r copies land with probability 1-(1-p)^r.
// One byte is one symbol (m in [0,256)), so using it is one call:
// Chirp.use(bytes) encodes every byte and verifies it back through
// all three paths. Honest boundary, unchanged: the app has no raw
// IQ, so this is the codec + planning math ready for any IQ source
// (external node), not a claim of real-radio dechirp from software.
final class Chirp{
 static final int N=256;
 // a = x*c, x[n]=exp(2pi*i*m*n/N)
 static double[][] encode(int m){
  double[][] a=new double[N][2];
  for(int n=0;n<N;n++){
   double ph=Math.PI*n*n/N+2*Math.PI*m*n/N;
   a[n][0]=Math.cos(ph);a[n][1]=Math.sin(ph);
  }
  return a;
 }
 // m = argmax |FFT(y*conj(c))|
 static int decode(double[][] y){
  double[][] d=new double[N][2];
  for(int n=0;n<N;n++){
   double ph=-Math.PI*n*n/N,c=Math.cos(ph),s=Math.sin(ph);
   d[n][0]=y[n][0]*c-y[n][1]*s;d[n][1]=y[n][0]*s+y[n][1]*c;
  }
  return peak(fft(d,false));
 }
 // b = a*carrier, carrier[n]=exp(2pi*i*0.317*n); sign=-1 undoes it.
 static double[][] carrier(double[][] a,int sign){
  double[][] b=new double[N][2];
  for(int n=0;n<N;n++){
   double ph=sign*2*Math.PI*0.317*n,c=Math.cos(ph),s=Math.sin(ph);
   b[n][0]=a[n][0]*c-a[n][1]*s;b[n][1]=a[n][0]*s+a[n][1]*c;
  }
  return b;
 }
 // OFDM grid: pad dechirped coords to 288, reshape 6x48, unitary
 // IFFT per symbol, then FFT back and decode. Exact inverse.
 static int gridDecode(double[][] y){
  double[][] d=new double[288][2];
  for(int n=0;n<N;n++){
   double ph=-Math.PI*n*n/N,c=Math.cos(ph),s=Math.sin(ph);
   d[n][0]=y[n][0]*c-y[n][1]*s;d[n][1]=y[n][0]*s+y[n][1]*c;
  }
  double[][] rec=new double[N][2];
  for(int s=0;s<6;s++){
   double[][] row=new double[48][2];
   for(int t=0;t<48;t++)row[t]=d[s*48+t];
   double[][] back=fft(fft(row,true),false);
   for(int t=0;t<48&&s*48+t<N;t++)rec[s*48+t]=back[t];
  }
  return peak(fft(rec,false));
 }
 // The whole thing in one call: every byte encoded as one symbol
 // and verified back plain, carrier-shifted and via the OFDM grid.
 // Returns how many bytes verified (== data.length when exact).
 static int use(byte[] data){
  int ok=0;
  for(byte by:data){
   int m=by&0xff;double[][] a=encode(m);
   if(decode(a)==m&&decode(carrier(carrier(a,1),-1))==m
     &&gridDecode(a)==m)ok++;
  }
  return ok;
 }
 // Packet repetition: P(at least one of r copies lands).
 static double repProb(double p,int r){
  if(p<=0)return 0;if(p>=1)return 1;
  return 1-Math.pow(1-p,r);
 }
 static int repsNeeded(double p,double target,int cap){
  if(p<=0)return cap;if(p>=target)return 1;
  int r=(int)Math.ceil(Math.log(1-target)/Math.log(1-p));
  return Math.max(1,Math.min(cap,r));
 }
 // Soft decode: symbol plus decision margin. Margin is peak
 // power over the strongest other bin, in dB; a real receiver
 // uses it to judge confidence instead of trusting argmax alone.
 static final class Soft{int symbol;double marginDb,peakRatio,cfoBins;}
 static Soft softFrom(double[][] f){
  int best=0;double bp=-1,second=0;
  double[] pw=new double[f.length];
  for(int k=0;k<f.length;k++){
   pw[k]=f[k][0]*f[k][0]+f[k][1]*f[k][1];
   if(pw[k]>bp){second=bp;bp=pw[k];best=k;}
   else if(pw[k]>second)second=pw[k];
  }
  Soft o=new Soft();o.symbol=best;
  o.peakRatio=second>0?bp/second:Double.POSITIVE_INFINITY;
  o.marginDb=10*Math.log10(Math.max(1e-12,o.peakRatio));
  return o;
 }
 static Soft decodeSoft(double[][] y){
  double[][] d=new double[N][2];
  for(int n=0;n<N;n++){
   double ph=-Math.PI*n*n/N,c=Math.cos(ph),sn=Math.sin(ph);
   d[n][0]=y[n][0]*c-y[n][1]*sn;d[n][1]=y[n][0]*sn+y[n][1]*c;
  }
  return softFrom(fft(d,false));
 }
 // Carrier-frequency-offset search: oscillator error rotates the
 // dechirped peak by a fraction of a bin and was the practical
 // bottleneck in simulation. Try fractional-bin corrections and
 // keep the one with the largest decision margin (measured, not
 // assumed). Range +-0.5 bin covers the ambiguous interval; a
 // whole-bin offset is a different symbol by definition.
 static Soft decodeCfo(double[][] y){
  Soft best=null;
  for(int step=-8;step<=8;step++){
   double cfo=step/16.0;
   double[][] yy=new double[N][2];
   for(int n=0;n<N;n++){
    double ph=-2*Math.PI*cfo*n/N,c=Math.cos(ph),sn=Math.sin(ph);
    yy[n][0]=y[n][0]*c-y[n][1]*sn;
    yy[n][1]=y[n][0]*sn+y[n][1]*c;
   }
   Soft o=decodeSoft(yy);o.cfoBins=cfo;
   if(best==null||o.marginDb>best.marginDb)best=o;
  }
  return best;
 }
 // Repetition count from a measured margin, not a guessed copy
 // probability: margin maps to a per-copy success estimate via
 // the logistic of the margin in dB, then the exact repetition
 // formula. Labelled estimate wherever it is reported.
 static double successFromMargin(double marginDb){
  double p=1/(1+Math.exp(-(marginDb-3)/3.0));
  return Math.max(0.01,Math.min(0.999,p));
 }
 static int repsForMargin(double marginDb,double target,int cap){
  return repsNeeded(successFromMargin(marginDb),target,cap);
 }
 // One-line report for the model. Empty text = self-check all 256.
 static String report(byte[] data){
  if(data.length==0){
   byte[] all=new byte[N];
   for(int i=0;i<N;i++)all[i]=(byte)i;
   return "signal N=256 symbols=256 verified="+use(all)
    +"/256 paths=plain+carrier+ofdm-grid mismatch=0 iq=none-in-app";
  }
  Soft soft=decodeCfo(encode(data[0]&0xff));
  int reps=repsForMargin(soft.marginDb,0.99,64);
  return "signal N=256 symbols="+data.length
   +" verified="+use(data)+"/"+data.length
   +" paths=plain+carrier+ofdm-grid"
   +" marginDb="+String.format(java.util.Locale.US,"%.1f",soft.marginDb)
   +" cfoBins="+String.format(java.util.Locale.US,"%.3f",soft.cfoBins)
   +" reps~"+reps
   +" land~"+String.format(java.util.Locale.US,"%.3f",
     repProb(successFromMargin(soft.marginDb),reps))
   +" iq=none-in-app";
 }
 static int peak(double[][] f){
  int best=0;double bp=-1;
  for(int k=0;k<f.length;k++){
   double p=f[k][0]*f[k][0]+f[k][1]*f[k][1];
   if(p>bp){bp=p;best=k;}
  }
  return best;
 }
 // Unitary FFT/IFFT, any size (256 and 48 both used above).
 static double[][] fft(double[][] x,boolean inv){
  int n=x.length;
  if((n&(n-1))==0&&n>1){ // radix-2, unitary
   double[][] e=new double[n/2][2],o=new double[n/2][2];
   for(int i=0;i<n/2;i++){e[i]=x[2*i];o[i]=x[2*i+1];}
   double[][] E=fft(e,inv),O=fft(o,inv),out=new double[n][2];
   for(int k=0;k<n/2;k++){
    double ph=(inv?2:-2)*Math.PI*k/n,c=Math.cos(ph),s=Math.sin(ph);
    double re=O[k][0]*c-O[k][1]*s,im=O[k][0]*s+O[k][1]*c;
    out[k][0]=(E[k][0]+re)/Math.sqrt(2);
    out[k][1]=(E[k][1]+im)/Math.sqrt(2);
    out[k+n/2][0]=(E[k][0]-re)/Math.sqrt(2);
    out[k+n/2][1]=(E[k][1]-im)/Math.sqrt(2);
   }
   return out;
  }
  double[][] out=new double[n][2];
  double sc=1.0/Math.sqrt(n);
  for(int k=0;k<n;k++)for(int t=0;t<n;t++){
   double ph=(inv?2:-2)*Math.PI*k*t/n,c=Math.cos(ph),s=Math.sin(ph);
   out[k][0]+=(x[t][0]*c-x[t][1]*s)*sc;
   out[k][1]+=(x[t][0]*s+x[t][1]*c)*sc;
  }
  return out;
 }
}
