package dev.doit.orbit;
import java.nio.*;import java.io.IOException;
import android.media.*;import android.util.Log;
import org.json.*;
final class Voice{
 static {System.loadLibrary("vosk");System.loadLibrary("voice");}
 static native long open(String path);
 static native void close(long m);
 // Model stays loaded between utterances (was reloaded from flash on every tap);
 // released on trim-memory / destroy. Recognizer is still per-utterance.
 static long model;static String modelPath;
 static synchronized long openCached(String path){
  if(model!=0&&path.equals(modelPath))return model;
  release();
  model=open(path);modelPath=model!=0?path:null;return model;
 }
 static synchronized void release(){if(model!=0)close(model);model=0;modelPath=null;}
 static native long start(long m);
 static native int accept(long r,ByteBuffer b,int n);
 static native String segment(long r); // vosk_recognizer_result: text of endpointed segment, recognizer stays alive
 static native String finish(long r);  // final_result + free

 // --- Why buffered capture (sim/voice/REPORT.md) ---
 // 1.7.2 fed Vosk while recording with per-100ms-chunk AGC toward RMS 3000.
 // Speech chunk RMS varies 10-20dB between vowels/consonants/pauses, so the
 // gain pumped 2.3x<->4.0x every chunk and clipped ~6% of samples on a loud
 // talker; gain floor 1.0 also meant a loud/clipping mic was never attenuated.
 // And break-on-first-endpoint dropped everything after a mid-sentence pause.
 // No partial results are shown in the UI, so: capture first (energy VAD
 // endpoint), normalize the whole utterance once, then decode collecting
 // every endpoint segment. No dictionary correction: signal level only.

 static final int SR=16000, FRAME=1600;          // 100ms PCM16 mono
 static final int MAX_MS=12000, TRAIL_MS=1400, NOSPEECH_MS=4000;

 // One capture: returns PCM bytes (HP-filtered), or null if no speech.
 // stats[0]=speechFrames stats[1]=peak stats[2]=noiseFloor
 static byte[] capture(AudioRecord rec,java.util.function.BooleanSupplier active,double[] stats)throws Exception{
  byte[] buf=new byte[SR*2*(MAX_MS/1000+1)];int len=0;
  byte[] fr=new byte[FRAME*2];
  double floor=1e9,peakFr=0,xp=0,yp=0;final double a=0.969; // 1-pole HP ~80Hz @16k
  int t=0,lastSpeech=-1;double peak=0;
  while(active.getAsBoolean()){
   int n=rec.read(fr,0,fr.length);if(n<=0)throw new IOException();
   int samples=n/2;double sum=0;
   for(int i=0;i<samples;i++){
    int v=(short)((fr[i*2]&0xff)|(fr[i*2+1]<<8));
    yp=a*(yp+v-xp);xp=v;
    int y=(int)Math.round(yp);if(y>32767)y=32767;else if(y<-32767)y=-32767;
    fr[i*2]=(byte)y;fr[i*2+1]=(byte)(y>>8);
    sum+=(double)y*y;if(Math.abs(y)>peak)peak=Math.abs(y);
   }
   if(len+n>buf.length)n=buf.length-len;
   System.arraycopy(fr,0,buf,len,n);len+=n;t+=samples*1000/SR;
   double rms=Math.sqrt(sum/Math.max(1,samples));
   if(rms<floor)floor=rms;
   // Cap threshold: if the user speaks the instant recording starts, the
   // first frames ARE speech and floor would sit at speech level.
   if(rms>peakFr)peakFr=rms;
   // Peak-relative term: trailing bus noise (SNR~10) sits above the absolute
   // threshold forever; relative to the loudest speech frame it is silence.
   double thresh=Math.max(120.0,Math.max(Math.min(floor*4,900.0),0.18*peakFr));
   if(rms>thresh){lastSpeech=t;stats[0]++;}
   if(lastSpeech<0&&t>=NOSPEECH_MS)break;
   if(lastSpeech>=0&&t-lastSpeech>=TRAIL_MS)break;
   if(t>=MAX_MS)break;
  }
  stats[1]=peak;stats[2]=floor;
  if(lastSpeech<0||len==0)return null;
  byte[] out=new byte[len];System.arraycopy(buf,0,out,0,len);return out;
 }

 // Utterance-level gain: 70th percentile of speech-frame RMS -> 3000,
 // clamped 0.2..12 (attenuates loud mics too). Returns applied gain.
 static double normalize(byte[] pcm){
  int frames=pcm.length/(FRAME*2);if(frames==0)return 1;
  double[] rms=new double[frames];int sp=0;
  for(int f=0;f<frames;f++){
   long sum=0;
   for(int i=0;i<FRAME;i++){int o=(f*FRAME+i)*2;int v=(short)((pcm[o]&0xff)|(pcm[o+1]<<8));sum+=(long)v*v;}
   rms[f]=Math.sqrt((double)sum/FRAME);if(rms[f]>120)sp++;
  }
  double[] use=new double[Math.max(1,sp)];int k=0;
  for(double r:rms)if(r>120)use[k++]=r;
  if(k==0)return 1;
  java.util.Arrays.sort(use,0,k);
  double ref=use[Math.min(k-1,(int)(k*0.70))];
  if(ref<=30)return 1;
  double gain=Math.max(0.2,Math.min(12.0,3000.0/ref));
  if(Math.abs(gain-1)<0.03)return 1;
  for(int i=0;i+1<pcm.length;i+=2){
   int v=(short)((pcm[i]&0xff)|(pcm[i+1]<<8));
   int y=(int)Math.round(v*gain);if(y>32000)y=32000;else if(y<-32000)y=-32000;
   pcm[i]=(byte)y;pcm[i+1]=(byte)(y>>8);
  }
  return gain;
 }

 static String decode(long m,byte[] pcm)throws Exception{
  long r=start(m);if(r==0)throw new IOException();
  try{
   StringBuilder sb=new StringBuilder();
   ByteBuffer b=ByteBuffer.allocateDirect(3200).order(ByteOrder.LITTLE_ENDIAN);
   for(int off=0;off<pcm.length;off+=3200){
    int n=Math.min(3200,pcm.length-off);
    b.clear();b.put(pcm,off,n); // native reads from buffer base address
    int st=accept(r,b,n);if(st<0)throw new IOException();
    if(st==1){ // endpoint: collect segment, keep decoding the rest
     String s=new JSONObject(segment(r)).optString("text","").trim();
     if(!s.isEmpty()){if(sb.length()>0)sb.append(' ');sb.append(s);}
    }
   }
   String tail=new JSONObject(finish(r)).optString("text","").trim();r=0;
   if(!tail.isEmpty()){if(sb.length()>0)sb.append(' ');sb.append(tail);}
   return sb.toString();
  }finally{if(r!=0)finish(r);}
 }

 static String hear(String path,java.util.function.BooleanSupplier active,boolean wake, Runnable ready,Runnable heard)throws Exception{
  long m=openCached(path);if(m==0)throw new IOException();
  AudioRecord rec=null;
  try{
   if(!active.getAsBoolean())return "";
   int ch=AudioFormat.CHANNEL_IN_MONO,enc=AudioFormat.ENCODING_PCM_16BIT;
   int minBuf=AudioRecord.getMinBufferSize(SR,ch,enc);
   rec=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,SR,ch,enc,
    Math.max(64000,minBuf*4));
   if(rec.getState()!=AudioRecord.STATE_INITIALIZED)throw new IOException();
   rec.startRecording();ready.run();
   boolean waiting=wake;
   long wakeDeadline=System.currentTimeMillis()+90000;
   while(active.getAsBoolean()&&(!waiting||System.currentTimeMillis()<wakeDeadline)){
    double[] stats=new double[3];
    byte[] pcm=capture(rec,active,stats);
    if(pcm==null){if(!waiting)return "";continue;}
    double gain=normalize(pcm);
    String words=decode(m,pcm);
    // Field diagnosis: level/gain/segments per utterance (no audio, no text).
    Log.i("DoIt","voice ms="+(pcm.length/32)+" speechFr="+(int)stats[0]
     +" peak="+(int)stats[1]+" floor="+(int)stats[2]
     +" gain="+String.format(java.util.Locale.US,"%.2f",gain)
     +" chars="+words.length());
    if(!waiting)return words;
    if(words.matches("(?i)^(두|도|두우|do|도우|두잇|doit)( .*|$)")){
     waiting=false;heard.run();
     int gap=words.indexOf(' ');if(gap>0)return words.substring(gap+1).trim();
     // wake word only: next capture is the command (waiting=false returns it)
    }
   }
   return "";
  }finally{
   if(rec!=null){try{rec.stop();}catch(Exception ignored){}rec.release();}
  }
 }

 // Stop-word listen while generating (GPT-style voice stop): decode
 // utterances until a stop word is heard or active() goes false.
 static boolean hearStop(String path,java.util.function.BooleanSupplier active)throws Exception{
  long m=openCached(path);if(m==0)return false;
  AudioRecord rec=null;
  try{
   int ch=AudioFormat.CHANNEL_IN_MONO,enc=AudioFormat.ENCODING_PCM_16BIT;
   int minBuf=AudioRecord.getMinBufferSize(SR,ch,enc);
   rec=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,SR,ch,enc,
    Math.max(64000,minBuf*4));
   if(rec.getState()!=AudioRecord.STATE_INITIALIZED)return false;
   rec.startRecording();
   while(active.getAsBoolean()){
    double[] stats=new double[3];
    byte[] pcm=capture(rec,active,stats);
    if(pcm==null)continue;
    normalize(pcm);
    String w=decode(m,pcm).replaceAll("[\\s.?!]+","");
    if(w.equals("중지")||w.equals("중지해줘")||w.equals("멈춰")||w.equals("멈춰줘")
     ||w.equals("그만")||w.equals("취소")||w.equals("중단")||w.equals("스톱"))return true;
   }
   return false;
  }finally{
   if(rec!=null){try{rec.stop();}catch(Exception ignored){}rec.release();}
  }
 }
}
