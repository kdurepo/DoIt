package dev.doit.orbit;
import android.app.*;
import android.os.*;
import android.hardware.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.speech.*;
import android.speech.tts.*;
import android.media.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import java.nio.*;
import java.nio.channels.*;
import static java.lang.Math.*;
public class Main extends Activity implements SensorEventListener {
 static volatile Main instance;
 final ExecutorService worker=Executors.newSingleThreadExecutor(), io=Executors.newSingleThreadExecutor();
 volatile Q q; volatile long count; volatile boolean failed;
 SensorManager sm; Sensor sensor; File log; HUD hud; SharedPreferences pref;
 boolean left,ready,listen;volatile boolean busy; float ax,ay,az,x0,y0,motion,angle;
 float[] graph=new float[90];int cursor,credit;volatile int serial;
 long last,deadline,stamp;String flash="";boolean torchOn,timerBuzzed;
 Pose pose=new Pose(); Sensor rot,lin; long cal,quiet;int phase;float tilt; boolean walking;
 volatile boolean hearing; boolean resumed; boolean lowPower;
 Notes notes;
 BatteryManager battery; boolean fastSensors; long sensorSwitch,barAt;
 // VHRX virtualization + parallel bots + SAT policy (see Virt/Bots/Sat).
 final Virt virt=new Virt(2,1,4); final Bots bots=new Bots(virt);
 volatile boolean[] satPolicy=Sat.policy(100,250,false,false);
 // Idle saving: 20s without touch/voice/command while resumed -> all
 // sensors off (incl. heart-rate LED), render loop stopped, Q KV and
 // Vosk model released. Touch, resume or one significant-motion trigger
 // (60s cooldown, so bus vibration cannot keep it awake) restores it.
 PowerManager power; Sensor sigMotion; boolean idle; long lastTouch,sigIgnoreUntil;
 // Significant-motion wakes back off (60s doubling to 480s) when no touch
 // follows, so continuous vibration cannot hold a ~1/3 awake duty cycle;
 // touch/resume or a long idle (genuine pickup) resets the cooldown.
 long sigCooldown=60000,idleSince; boolean armPending;
 static final long IDLE_MS=20000;
 final Runnable idleCheck=new Runnable(){public void run(){
  if(!resumed)return;
  if(busy||hearing||phase>0||pulse!=null){hud.postDelayed(this,5000);return;}
  long left=IDLE_MS-(now()-lastTouch);
  if(left<=0)enterIdle();else hud.postDelayed(this,left+250);
 }};
 final TriggerEventListener sigListener=new TriggerEventListener(){
  public void onTrigger(TriggerEvent e){
   if(!idle||!resumed)return;
   if(now()<sigIgnoreUntil){armSigMotion();return;}
   if(now()-idleSince>600000)sigCooldown=60000;
   sigIgnoreUntil=now()+sigCooldown;
   sigCooldown=Math.min(sigCooldown*2,480000);
   wakeIdle();
  }};
 void armSigMotion(){
  if(sigMotion==null||!idle||!resumed)return;
  long wait=sigIgnoreUntil-now();
  if(wait>0){
   if(armPending)return;
   armPending=true;
   hud.postDelayed(()->{armPending=false;armSigMotion();},wait+250);return;
  }
  try{sm.requestTriggerSensor(sigListener,sigMotion);}catch(Exception ignored){}
 }
 void enterIdle(){
  if(idle||!resumed||busy||hearing||phase>0||pulse!=null)return;
  idle=true;idleSince=now();sm.unregisterListener(this);bpm=0;flushLog();
  // 24h assistant: with "Do" wake on, keep accel/linear at 1Hz in
  // idle so the autonomous novelty check still measures (batched;
  // battery cost is real and SAT can still gate the model pass).
  if(pref.getBoolean("wake24",false)&&!emergency()){
   if(sensor!=null)sm.registerListener(this,sensor,1000000,5000000);
   if(lin!=null)sm.registerListener(this,lin,1000000,5000000);
  }
  if(q!=null)q.release();
  releaseVoice();
  armSigMotion();
 }
 void wakeIdle(){
  if(!idle)return;
  idle=false;lastTouch=now();
  if(sigMotion!=null)try{sm.cancelTriggerSensor(sigListener,sigMotion);}catch(Exception ignored){}
  if(resumed){sensors();registerMotion();hud.invalidate();scheduleIdle();}
 }
 void scheduleIdle(){hud.removeCallbacks(idleCheck);hud.postDelayed(idleCheck,IDLE_MS+250);}
 void touchActivity(){lastTouch=now();sigCooldown=60000;if(idle)wakeIdle();else if(resumed)scheduleIdle();}
 // Battery ETA: discharge rate from level samples recorded only on
 // battery-changed events and resume/pause (no polling). Samples live
 // in prefs (existing storage), capped and pruned. Estimate only.
 final BroadcastReceiver batRx=new BroadcastReceiver(){
  public void onReceive(Context c,Intent i){recordBattery(i);if(resumed&&!idle)hud.invalidate();}
 };
 void recordBattery(Intent i){
  if(i==null)return;
  int lvl=i.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);
  int scale=i.getIntExtra(BatteryManager.EXTRA_SCALE,100);
  int plugged=i.getIntExtra(BatteryManager.EXTRA_PLUGGED,0);
  if(lvl<0||scale<=0)return;
  int pct=Math.round(100f*lvl/scale);
  long t=System.currentTimeMillis();
  if(plugged!=0){ // keep one charge-baseline sample (pct+1000 marker)
   pref.edit().putString("batSamples",t+":"+(pct+1000)+",").apply();return;}
  String[] parts=pref.getString("batSamples","").split(",");
  StringBuilder out=new StringBuilder();int kept=0;long lastT=0;int lastPct=-1;
  for(String part:parts){
   if(part.isEmpty())continue;
   int c=part.indexOf(':');if(c<0)continue;
   long pt;int pp;
   try{pt=Long.parseLong(part.substring(0,c));pp=Integer.parseInt(part.substring(c+1));}
   catch(Exception bad){continue;}
   if(t-pt>48L*3600000)continue;
   out.append(part).append(',');kept++;lastT=pt;lastPct=pp;
  }
  if(lastPct!=pct||t-lastT>600000){
   out.append(t).append(':').append(pct).append(',');kept++;
  }
  String v=out.toString();
  while(kept>48){v=v.substring(v.indexOf(',')+1);kept--;}
  pref.edit().putString("batSamples",v).apply();
 }
 String etaCache="";long etaAt;int etaPct=-1;
 String batteryEta(int pct){
  long t0=System.currentTimeMillis();
  if(pct==etaPct&&t0-etaAt<60000)return etaCache;
  etaPct=pct;etaAt=t0;etaCache=batteryEtaCalc(pct);return etaCache;
 }
 String batteryEtaCalc(int pct){
  Intent i=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
  if(i!=null&&i.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0)return "⚡";
  pct=Math.max(0,Math.min(100,pct));
  double rate,best=-1,score=1e18,baseRate=-1; // measured discharge only; no default rate
  long t=System.currentTimeMillis();
  for(String part:pref.getString("batSamples","").split(",")){
   if(part.isEmpty())continue;
   int c=part.indexOf(':');if(c<0)continue;
   long pt;int pp;
   try{pt=Long.parseLong(part.substring(0,c));pp=Integer.parseInt(part.substring(c+1));}
   catch(Exception bad){continue;}
   double hours=(t-pt)/3600000.0;
   boolean baseline=pp>1000;
   if(baseline){pp-=1000;if(hours>4)continue;} // unplug time unknown when stale
   if(hours<0.5||hours>24||pp<=pct)continue;
   double r=(pp-pct)/hours;
   if(baseline){baseRate=r;continue;} // only until a real discharge pair exists
   // Sample closest to a 3h window: oldest-only lags regime changes by up
   // to a day, newest-only is dominated by 1% gauge quantisation.
   double sc=Math.abs(Math.log(hours/3.0));
   if(sc<score){score=sc;best=r;}
  }
  if(best<0)best=baseRate;
  if(best<=0)return ""; // no measured sample yet: show percent only, never invent hours
  rate=Math.max(0.5,Math.min(20,best));
  double eta=pct/rate;
  if(eta>72)return "~72h+";
  if(eta>=10)return "~"+Math.round(eta)+"h";
  if(eta>=1)return "~"+String.format(Locale.US,"%.1f",eta)+"h";
  return "~"+Math.max(1,Math.round(eta*60))+"m";
 }
 final float[] logBuf=new float[48];final long[] logIdx=new long[16];int logN;
 String clockText="";long clockMinute=-1;
 File localVoice(){return new File(getFilesDir(),"vosk-ko-022");}
 volatile boolean installing,packOK,voskTouched;
 void releaseVoice(){if(voskTouched)Voice.release();}
 void prepare(){
  if(installing)return;
  installing=true;voskTouched=true;
  worker.execute(()->{
   try{
    File root=localVoice();
    File done=new File(root,".ready");
    if(!done.isFile()||!new File(root,"am/final.mdl").isFile()){
     byte[] buf=new byte[65536];int files=0;
     try(java.util.zip.ZipInputStream zip=new java.util.zip.ZipInputStream(getAssets().open("ko.zip"))){
      java.util.zip.ZipEntry en;
      while((en=zip.getNextEntry())!=null){
       if(en.isDirectory())continue;
       String path=en.getName().substring(en.getName().indexOf('/')+1);
       File out=new File(root,path);
       if(!out.getCanonicalPath().startsWith(root.getCanonicalPath()+"/"))throw new IOException();
       out.getParentFile().mkdirs();
       try(OutputStream os=new FileOutputStream(out)){int n;while((n=zip.read(buf))!=-1)os.write(buf,0,n);}
       files++;
      }
     }
     if(files!=15)throw new IOException();
     long h=Voice.openCached(root.getPath());if(h==0)throw new IOException();
     long r=Voice.start(h);if(r==0)throw new IOException();Voice.finish(r);
     done.createNewFile();
     android.util.Log.i("DoIt","KO recognizer initialized");
    }
    packOK=true;android.util.Log.i("DoIt","KO pack ready");
   }catch(Throwable t){android.util.Log.e("DoIt","KO setup",t);}
   finally{installing=false;if(!packOK)runOnUiThread(()->note("⚠"));}
  });
 }
 void calibration(){touchActivity();
  if(rot==null){note("⚠");return;}
  phase=1;cal=now();hud.setKeepScreenOn(true);setFastSensors(true);
 }
 void tune(){
  if(phase==0)return;
  long dt=now()-cal;
  if(dt<4000)return;
  if(motion>1.25){cal=now()-2750;return;}
  if(phase==1){pose.down();phase=2;cal=now();return;}
  if(pose.forward()){
   String id=left?"L":"R";
   pref.edit().putFloat(id+"x",(float)pose.axisX).putFloat(id+"y",(float)pose.axisY).putFloat(id+"z",(float)pose.axisZ).apply();
   note("✓");
  }else{restore();note("⚠");}
  phase=0;hud.setKeepScreenOn(false);touchActivity();
 }
 void restore(){
  pose.reset(left);String id=left?"L":"R";
  if(pref.contains(id+"x")){pose.axisX=pref.getFloat(id+"x",0);pose.axisY=pref.getFloat(id+"y",0);pose.axisZ=pref.getFloat(id+"z",0);}
 }
 // Grok Bot style tokens (fixed reference): off-white bg, white
 // cards, black ink, vivid solid blob colours, black pill badges,
 // bold type. Token names say the actual colour: no white=black or
 // gold=orange aliases (1.8.38 audit). Every renderer colour goes
 // through these tokens; scattered hex literals were normalised.
 static final int teal=0xff00bfa5,purple=0xff8b5cf6,blue=0xff1e8cff;
 static final int red=0xffff2d3f,orange=0xffff6b00;
 static final int eyeWhite=0xffffffff; // capsule eyes stay white in both themes
 // One palette, two themes. Emergency is not a separate screen:
 // the same dynamic A2UI renderer, character, bubble and stop
 // button draw through these tokens, switched to true black
 // (OLED pixels off) with dark cards. applyTheme() is the switch.
 static int ink=0xff161513,bg=0xfff3f0ea,surf=0xffffffff;
 static int hairline=0xffe8e3da,pill=0xff161513,muted=0xff7a756c;
 static int tint=0xffede9e2,zebra=0xfff9f7f3,tick=0xffddd7cc;
 static int line2=0xffcfc8ba,shadow=0x12161513,blobShadow=0x2b161513;
 static int pinShadow=0x33000000,scrim=0x66000000,scrollThumb=0xffbdbdb8;
 static final int[] BLOB={teal,purple,blue,0xff111111,red,orange};
 static boolean darkTheme;
 static void applyTheme(boolean dark){
  if(dark==darkTheme&&bg==(dark?0xff000000:0xfff3f0ea))return;
  darkTheme=dark;
  if(dark){
   ink=0xfff5f5f2;bg=0xff000000;surf=0xff17181a;hairline=0xff2c2e33;
   pill=0xfff5f5f2;muted=0xffa8abb3;tint=0xff22242a;zebra=0xff1c1e22;
   tick=0xff3a3d44;line2=0xff4a4e57;shadow=0x00000000;
   blobShadow=0x00000000;scrollThumb=0xff4a4e57;BLOB[3]=0xfff5f5f2;
  }else{
   ink=0xff161513;bg=0xfff3f0ea;surf=0xffffffff;hairline=0xffe9e4da;
   pill=0xff161513;muted=0xff7a756c;tint=0xffede9e2;zebra=0xfff9f7f3;
   tick=0xffddd7cc;line2=0xffcfc8ba;shadow=0x12161513;
   blobShadow=0x2b161513;scrollThumb=0xffc9c2b4;BLOB[3]=0xff161513;
  }
 }
 long now(){return SystemClock.elapsedRealtime();}
 public void onCreate(Bundle state){
  super.onCreate(state);instance=this;
  pref=getSharedPreferences("orbit",0);
  left=pref.getBoolean("left",true);credit=pref.getInt("units",0);
  log=new File(getFilesDir(),"motion.vhrx");count=Core.count(log);
  sm=getSystemService(SensorManager.class);sensor=sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
  notes=new Notes(pref);restore();
  rot=sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
  if(rot==null)rot=sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
  lin=sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION);
  battery=getSystemService(BatteryManager.class);
  power=getSystemService(PowerManager.class);
  sigMotion=sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION);
  hud=new HUD();hud.setFocusable(true);hud.setFocusableInTouchMode(true);setContentView(hud);hud.requestFocus();refreshModelState();
  // 1.8.62: API key restored as alternative remote path, so
  // llmKey/llmBase/llmModel are kept. Still purge the removed
  // provider/mode-toggle settings from older builds (1.8.36/40).
  pref.edit().remove("provider").remove("llmMode")
   .remove("gwAddr").remove("gwToken").remove("gwDeviceToken")
   .remove("gwSeed").apply(); // 1.8.42: watch is the gateway, no client
  applyTheme(emergency());applyGateway();applyAssistant();
  Assistant.noveltyLoad(novelty,pref.getString("autoNovelty",""));
  lastAutoAt=pref.getLong("autoLastAsk",0);
  autoStartedAt=pref.getLong("autoStarted",0);
  if(autoStartedAt==0){autoStartedAt=System.currentTimeMillis();
   pref.edit().putLong("autoStarted",autoStartedAt).apply();}
  if(emergency()){startGps();startMesh();}
  applyWakeIntent(getIntent(),false);
  // Voice pack is fallback-only now: check files, do not unpack or
  // load the Vosk model at startup (system recognizer is primary).
  packOK=new File(localVoice(),".ready").isFile()
   &&new File(localVoice(),"am/final.mdl").isFile();
  applyWake();
 }
 // Internal wake-word hand-off only (Wake service -> Main). No adb /
 // No external config, command, or OAuth callback extras:
 // delivery. The extra is consumed and cleared.
 void applyWakeIntent(Intent intent,boolean fromNewIntent){
  if(intent==null)return;
  String cmd=intent.getStringExtra("wake_cmd");
  intent.removeExtra("wake_cmd");
  if(cmd==null||cmd.trim().isEmpty())return;
  setIntent(new Intent());
  if(fromNewIntent&&!resumed){
   Intent front=new Intent(this,Main.class);
   front.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
    |Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
    |Intent.FLAG_ACTIVITY_SINGLE_TOP);
   startActivity(front);
  }
  if(hud!=null){hud.invalidate();final String c=cmd.trim();
   hud.post(()->command(c));}
 }
 protected void onNewIntent(Intent intent){
  super.onNewIntent(intent);
  setIntent(intent);
  applyWakeIntent(intent,true);
 }
 final String hrp="android.permission.BODY_SENSORS",act="android.permission.ACTIVITY_RECOGNITION";
 Sensor hr,step,bar;
 int bpm;long foot,interval=550,changed;
 final Twin twin=new Twin(); // KCL/KH virtual-sensor field (Twin.java)
 final Pinn pinn=new Pinn(); // body PINN physics field (Pinn.java), warm-started
 boolean sitting,postureSeen,motionSeen;float pressure,base;
 void sensors(){
  if(!resumed||idle)return;
  boolean em=emergency();
  bar=sm.getDefaultSensor(Sensor.TYPE_PRESSURE);
  if(bar!=null)sm.registerListener(this,bar,
   em?5000000:1000000,em?10000000:2000000);
  // Heart-rate LED is a real drain: in emergency it runs only
  // while the SAT sensor variable is on (battery/heat solved).
  if(checkSelfPermission(hrp)==0&&(!em||refreshSat(false)[0])){
   hr=sm.getDefaultSensor(Sensor.TYPE_HEART_RATE);
   if(hr!=null)sm.registerListener(this,hr,
    em?5000000:1000000,em?10000000:2000000);}
  if(checkSelfPermission(act)==0){step=sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR);if(step!=null)sm.registerListener(this,step,50000);}
 }
 // Adaptive rates: full rate only while moving/calibrating/busy, half rate + batching when still.
 void registerMotion(){
  if(emergency()&&phase==0&&!hearing){
   // Emergency: 1Hz batched accel only. Rotation/linear streams
   // are shed; novelty + GPS duty cycle still get live motion.
   if(sensor!=null)sm.registerListener(this,sensor,1000000,5000000);
   if(lin!=null)sm.registerListener(this,lin,1000000,5000000);
   return;
  }
  if(sensor!=null)sm.registerListener(this,sensor,fastSensors?50000:200000,fastSensors?0:500000);
  if(rot!=null)sm.registerListener(this,rot,fastSensors?33333:100000,fastSensors?0:300000);
  if(lin!=null)sm.registerListener(this,lin,fastSensors?50000:200000,fastSensors?0:500000);
 }
 void setFastSensors(boolean fast){
  if(!resumed||fast==fastSensors)return;
  fastSensors=fast;sensorSwitch=now();
  if(sensor!=null)sm.unregisterListener(this,sensor);
  if(rot!=null)sm.unregisterListener(this,rot);
  if(lin!=null)sm.unregisterListener(this,lin);
  registerMotion();
 }
 void adaptSensors(){
  boolean want=phase>0||hearing; // motion alone (e.g. bus vibration) never forces fast sensors
  if(want!=fastSensors&&now()-sensorSwitch>2000)setFastSensors(want);
 }
 // VHRX page buffer: 16 records held in RAM, one flash write per page instead of per record.
 void queueLog(float x,float y,float m){
  logIdx[logN]=count++;logBuf[logN*3]=x;logBuf[logN*3+1]=y;logBuf[logN*3+2]=m;
  if(++logN>=16)flushLog();
 }
 void flushLog(){
  if(logN==0||io.isShutdown())return;
  final long[] idx=java.util.Arrays.copyOf(logIdx,logN);
  final float[] xyz=java.util.Arrays.copyOf(logBuf,logN*3);
  final int n=logN;logN=0;
  io.execute(()->{try{Core.storeBatch(log,idx,xyz,n);}catch(IOException err){failed=true;}});
 }
 double gait(){
  long dt=now()-foot;
  return foot==0||dt>interval*2?0:.78*sin(PI*dt/interval)*min(1.,2.-dt/(double)interval);
 }
 public void onResume(){super.onResume();resumed=true;idle=false;lastTouch=now();sigCooldown=60000;refreshModelState();sensors();if(startAfterPermission){startAfterPermission=false;startPulse();}
  fastSensors=phase>0;sensorSwitch=now();registerMotion();
  hud.invalidate();scheduleIdle();
  hud.removeCallbacks(autoCheck);hud.postDelayed(autoCheck,15000);
  registerReceiver(batRx,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
  showPendingBubble();
  recordBattery(registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED)));}
 public void onPause(){endPulse();boolean wasHearing=hearing;resumed=false;idle=true;bpm=0;base=pressure=0;foot=0;
  hud.removeCallbacks(idleCheck);hud.removeCallbacks(autoCheck);
  if(sigMotion!=null)try{sm.cancelTriggerSensor(sigListener,sigMotion);}catch(Exception ignored){}
  sm.unregisterListener(this);if(phase!=0){phase=0;restore();hud.setKeepScreenOn(false);}
  if(hearing){stopSystemVoice();hearing=listen=false;serial++;hud.setKeepScreenOn(false);}
  if(busy)cancel();
  flushLog();
  if(!busy&&q!=null)q.release();
  if(!wasHearing)releaseVoice(); // if hearing, voice completion releases it
  recordBattery(registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED)));
  try{unregisterReceiver(batRx);}catch(Exception ignored){}
  super.onPause();}
 public void onDestroy(){stopMesh();stopGps();unregisterNsd();if(gwServer!=null)gwServer.stop();cancel();stopSpeak();if(tts!=null){try{tts.shutdown();}catch(Exception ignored){}tts=null;}flushLog();releaseVoice();worker.shutdownNow();io.shutdown();super.onDestroy();}
 public void onTrimMemory(int level){super.onTrimMemory(level);if(level>=10){if(!busy&&q!=null)q.release();if(!hearing)releaseVoice();}}
 public void onAccuracyChanged(Sensor s,int accuracy){}
 public void onSensorChanged(SensorEvent e){
  float[] a=e.values;
  if(e.sensor==hr){bpm=e.accuracy>0&&a[0]>0?Math.round(a[0]):0;return;}
  if(e.sensor==step){long dt=now()-foot;if(dt>270&&dt<1100)interval=dt;foot=now();sitting=false;postureSeen=true;base=pressure;return;}
  if(e.sensor==bar){
   if(pressure==0)base=pressure=a[0];
   long bt=now();double bf=barAt==0?1:Math.min(10,(bt-barAt)/200.);barAt=bt;
   pressure+=(float)(1-Math.pow(1-.18,bf))*(a[0]-pressure);
   if(motion>.65)changed=now();
   float d=pressure-base;
   if(now()-changed<2700&&now()-foot>2000&&abs(d)>.052&&abs(d)<.12&&motion<.5){
    sitting=d>0;postureSeen=true;base=pressure;changed=0;
   }
   base+=(float)(1-Math.pow(1-.024,bf))*(pressure-base);return;
  }
  if(e.sensor==lin){motionSeen=true;motion=pose.accel(e.timestamp,a[0],a[1],a[2]);
   if(motion>peakMotion)peakMotion=motion;return;}
  if(e.sensor==rot){SensorManager.getRotationMatrixFromVector(pose.R,a);pose.update(e.timestamp);tune();return;}
  float amag=(float)sqrt(a[0]*a[0]+a[1]*a[1]+a[2]*a[2]);
  if(amag>peakAccel)peakAccel=amag;
  if(!ready){ax=x0=a[0];ay=y0=a[1];az=a[2];ready=true;}
  if(lin==null)motion=.83f*motion+.17f*(float)sqrt(pow(a[0]-ax,2)+pow(a[1]-ay,2)+pow(a[2]-az,2));
  ax+=.18f*(a[0]-ax);ay+=.18f*(a[1]-ay);az+=.18f*(a[2]-az);
  pose.gravity(ax,ay,az);
  if(now()-last>=150){
   graph[cursor%90]=motion;last=now();
   cursor=(cursor+1)%9000; // wrap: int overflow would index graph negatively
   if(cursor%6==0)queueLog(ax,ay,motion);
  }
  adaptSensors();
 }
 void note(String msg){flash=msg;stamp=now()+2400;hud.invalidate();}
 // Jelly speech bubble: model/proactive sentence + optional tap request.
 volatile String bubbleText="",bubbleAction="";volatile long bubbleUntil;
 void say(String text,String action){
  bubbleText=text==null?"":text;bubbleAction=action==null?"":action;
  bubbleUntil=now()+14000;hud.invalidate();
  if(!resumed&&!bubbleText.isEmpty())
   pref.edit().putString("pendingBubble",bubbleText)
    .putString("pendingAction",bubbleAction)
    .putLong("pendingAt",System.currentTimeMillis()).apply();
  if(Survival.speakGate(emergency(),talkMode(),
   bubbleText!=null&&!bubbleText.isEmpty()))speak(bubbleText);
 }
 // ---- Remote generation + voice conversation ----
 // Either path alone is enough (1.8.62): Sign in with ChatGPT
 // OAuth + Responses API (Auth.java), or an OpenAI-compatible
 // API key (Llm.java). Most recently configured wins, the other
 // is fallback. Black mode calls neither; on-device model only.
 boolean talkMode(){return pref.getBoolean("talk",false);}
 // ---- Decide core (1.8.46, scoped 1.8.47): Jev/Laya-style
 // probability over the app's real candidates. BLACK (emergency)
 // MODE ONLY: normal mode is GPT, untouched -- no rerank hint in
 // the GPT prompt, no local routing around GPT, no silent gate
 // skipping GPT, no distillation learning from GPT turns. In
 // black mode GPT is not called at all; Decide assists the
 // on-device local model (rerank / arg-free chunk / component
 // rerank) and learns from local outcomes. Cold start is uniform;
 // nothing ships pre-taught. Prototypes learned before 1.8.47
 // stay stored and are used in black mode.
 Decide.Head toolHead,compHead;
 synchronized Decide.Head toolHead(){
  if(toolHead==null){
   String[] ids=new String[Dyn.REGISTRY.length+1];
   int[] risks=new int[ids.length];
   for(int i=0;i<Dyn.REGISTRY.length;i++){
    ids[i]=Dyn.REGISTRY[i][0];
    risks[i]=ids[i].equals("relay")||ids[i].equals("node")?Decide.R_EXTERNAL
     :Agent.isAct(ids[i])?Decide.R_REVERSIBLE:Decide.R_OBSERVE;
   }
   ids[ids.length-1]="none";
   toolHead=new Decide.Head(ids,risks);
   toolHead.unpack(pref.getString("decideTool",""));
  }
  return toolHead;
 }
 synchronized Decide.Head compHead(){
  if(compHead==null){
   String[] ids=A2ui.CATALOG_TYPES.toArray(new String[0]);
   compHead=new Decide.Head(ids,null);
   compHead.unpack(pref.getString("decideComp",""));
  }
  return compHead;
 }
 void decideSave(){
  SharedPreferences.Editor e=pref.edit();
  if(toolHead!=null)e.putString("decideTool",toolHead.pack());
  if(compHead!=null)e.putString("decideComp",compHead.pack());
  e.apply();
 }
 static boolean decideArgFree(String id){
  return id.equals("none")||id.equals("device")||id.equals("pulse")
   ||id.equals("calibrate")||id.equals("undo");
 }
 static String decideTop(Decide.Head h,double[] p,int k){
  StringBuilder b=new StringBuilder();
  for(int idx:h.topk(p,k))
   b.append(h.cands.get(idx).id).append('=')
    .append(String.format(Locale.US,"%.2f",p[idx])).append(' ');
  return b.toString().trim();
 }
 String oauthAccess(){return pref.getString("oauthAccess","");}
 boolean oauthReady(){
  return !oauthAccess().isEmpty()
   &&Auth.planGranted(pref.getString("oauthScope",""));
 }
 boolean apiReady(){return Llm.configured(pref.getString("llmKey",""));}
 // Codex device-code login (1.8.63): third remote path.
 boolean deviceReady(){return !pref.getString("deviceAccess","").isEmpty()
   &&!pref.getString("deviceAccount","").isEmpty();}
 // Session context for interactive multi-turn work (games, dialogue):
 // last requests plus the open surface snapshot, so the model
 // continues state instead of restarting. Generic, no domain table.
 final ArrayList<String> sessionTurns=new ArrayList<>();
 synchronized void sessionAdd(String turn){
  if(turn==null||turn.trim().isEmpty())return;
  sessionTurns.add(turn.trim());
  while(sessionTurns.size()>8)sessionTurns.remove(0);
 }
 String sessionContext(A2ui.Surface base){
  StringBuilder b=new StringBuilder();
  synchronized(this){
   if(!sessionTurns.isEmpty()){
    b.append("\nsession (oldest first):\n");
    for(String t:sessionTurns)b.append("- ").append(t).append('\n');
   }
  }
  if(base!=null&&base.created){
   b.append("open screen state:\n");
   int shown=0;
   for(String cid:base.order){
    Map<String,Object> c=base.comps.get(cid);if(c==null)continue;
    String ty=Json.str(c.get("component"));
    StringBuilder line=new StringBuilder(cid).append(':').append(ty);
    for(String k:new String[]{"text","label","value","items","rows"}){
     String v=base.resolveString(c.get(k));
     if(v!=null&&!v.trim().isEmpty())
      line.append(' ').append(k).append('=')
       .append(v.replace('\n','/'));
    }
    if(line.length()>cid.length()+ty.length()+1&&shown<24){
     b.append(line).append('\n');shown++;
    }
   }
   String dm=Json.stringify(base.data);
   if(dm.length()>900)dm=dm.substring(0,900);
   b.append("dataModel: ").append(dm).append('\n');
  }
  return b.toString();
 }
 // Text-to-speech: Jelly speaks the model sentence / screen summary;
 // in talk mode it listens again when done (continuous dialogue).
 // Tap the character while speaking to barge in; stop button/word
 // still cancels everything.
 TextToSpeech tts;volatile boolean ttsReady,speaking;
 void initTts(){
  if(tts!=null)return;
  try{
   tts=new TextToSpeech(this,status->{
    ttsReady=status==TextToSpeech.SUCCESS;
    if(ttsReady){
     int r=tts.setLanguage(Locale.KOREAN);
     if(r==TextToSpeech.LANG_MISSING_DATA
      ||r==TextToSpeech.LANG_NOT_SUPPORTED)ttsReady=false;
     tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
      public void onStart(String id){speaking=true;}
      public void onDone(String id){
       speaking=false;
       runOnUiThread(()->{
        if(talkMode()&&resumed&&!busy&&!hearing)voice();
       });
      }
      public void onError(String id){speaking=false;}
     });
    }
   });
  }catch(Throwable t){tts=null;ttsReady=false;}
 }
 void speak(String text){
  if(text==null||text.trim().isEmpty())return;
  initTts();
  String clean=text.replaceAll("[#*_`>|]"," ").replaceAll("\\s+"," ").trim();
  if(clean.length()>220)clean=clean.substring(0,220);
  final String sayText=clean;
  hud.postDelayed(()->{
   if(tts!=null&&ttsReady){
    speaking=true;
    tts.speak(sayText,TextToSpeech.QUEUE_FLUSH,null,"doit");
   }
  },ttsReady?0:600);
 }
 void stopSpeak(){
  speaking=false;
  if(tts!=null)try{tts.stop();}catch(Exception ignored){}
 }
 String surfaceSummary(A2ui.Surface sf){
  if(sf==null||!sf.created)return "";
  StringBuilder b=new StringBuilder();int n=0;
  for(String cid:sf.order){
   Map<String,Object> c=sf.comps.get(cid);if(c==null)continue;
   String ty=Json.str(c.get("component"));
   String v="";
   if("Text".equals(ty))v=sf.resolveString(c.get("text"));
   else if("Stat".equals(ty))
    v=sf.resolveString(c.get("label"))+" "+sf.resolveString(c.get("value"));
   if(v!=null&&!v.trim().isEmpty()&&n<3){
    if(b.length()>0)b.append(". ");
    b.append(v.trim());n++;
   }
  }
  return b.toString();
 }

 // ---- Grok Bot chrome (1.8.68) ----
 // UI almost identical to the Grok Bot reference: warm
 // off-white, white rounded cards (large radius), vivid flat
 // blobs with capsule eyes, bold black type, black pill
 // badges. The difference is underneath, not on screen:
 // no cloud bot fleet -- the watch itself is the gateway,
 // body twin, dynamic-screen renderer and comms engines.
 // UI-only pass: no engine, tool or protocol change.
 // Character places: main (bots + Jelly), dynamic screen
 // (small Jelly), emergency (Jelly). No-character places:
 // settings and the GPT/API/OpenClaw QR dialogs -- off-white,
 // white rounded cards, black pill, bold type, vivid dot,
 // no character, no instruction copy.
 android.graphics.drawable.GradientDrawable pillBg(int fill,int stroke){
  android.graphics.drawable.GradientDrawable d=
   new android.graphics.drawable.GradientDrawable();
  d.setColor(fill);d.setCornerRadius(999f);
  if(stroke!=0)d.setStroke(2,stroke);
  return d;
 }
 Button pillBtn(String text,int fill,int fg,int stroke){
  Button b=new Button(this);
  b.setText(text);b.setTextSize(15);b.setAllCaps(false);
  b.setTextColor(fg);b.setTypeface(Typeface.DEFAULT_BOLD);
  b.setBackground(pillBg(fill,stroke));
  b.setPadding(20,11,20,11);b.setMinHeight(0);b.setMinimumHeight(0);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
  lp.setMargins(0,0,0,8);b.setLayoutParams(lp);
  return b;
 }
 // Connection button: vivid dot + name only (+ check).
 Button connectBtn(String name,int dot,boolean ready,
   boolean primary,View.OnClickListener click){
  // List row inside the white card (Grok Bot list), not a
  // stacked pill: vivid dot, bold name, quiet check/chevron.
  Button b=new Button(this);
  b.setAllCaps(false);b.setTextSize(17);b.setTextColor(ink);
  b.setTypeface(Typeface.DEFAULT_BOLD);
  b.setBackgroundColor(0x00000000);
  b.setGravity(Gravity.CENTER_VERTICAL|Gravity.LEFT);
  b.setPadding(10,10,10,10);b.setMinHeight(0);b.setMinimumHeight(0);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
  lp.setMargins(0,0,0,0);b.setLayoutParams(lp);
  String text="\u25cf   "+Auth.connectLabel(name,ready)
   +(ready?"":"   \u203a");
  android.text.SpannableString sp=new android.text.SpannableString(text);
  sp.setSpan(new android.text.style.ForegroundColorSpan(
    dot),0,1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  if(!ready)sp.setSpan(new android.text.style.ForegroundColorSpan(muted),
   text.length()-1,text.length(),
   android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  b.setText(sp);b.setOnClickListener(click);
  return b;
 }
 View rowDivider(){
  View v=new View(this);
  v.setBackgroundColor(hairline);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,1);
  lp.setMargins(34,0,6,0);v.setLayoutParams(lp);
  return v;
 }
 LinearLayout cardBox(){
  LinearLayout card=new LinearLayout(this);
  card.setOrientation(LinearLayout.VERTICAL);
  android.graphics.drawable.GradientDrawable d=
   new android.graphics.drawable.GradientDrawable();
  d.setColor(surf);d.setCornerRadius(28f);d.setStroke(1,hairline);
  card.setBackground(d);card.setPadding(18,10,18,10);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
  lp.setMargins(0,0,0,14);card.setLayoutParams(lp);
  return card;
 }
 LinearLayout dialogBox(){
  applyTheme(emergency());
  LinearLayout box=new LinearLayout(this);
  box.setOrientation(LinearLayout.VERTICAL);
  box.setBackgroundColor(bg);box.setPadding(42,22,42,14);
  box.setGravity(Gravity.CENTER_HORIZONTAL);
  return box;
 }
 TextView titleView(String text){
  TextView t=new TextView(this);
  t.setText(text);t.setTextSize(20);t.setTextColor(ink);
  t.setTypeface(Typeface.DEFAULT_BOLD);t.setGravity(Gravity.CENTER);
  t.setPadding(0,0,0,16);
  return t;
 }
 TextView mutedView(String text,int sz){
  TextView t=new TextView(this);
  t.setText(text);t.setTextSize(sz);t.setTextColor(muted);
  t.setGravity(Gravity.CENTER);t.setPadding(0,8,0,4);
  return t;
 }
 // QR on a white card, black modules in both themes.
 ImageView qrView(String content,int px)throws Exception{
  boolean[][] qr=Qr.encode(content);
  int n=qr.length,scale=Math.max(3,px/n),quiet=4;
  Bitmap bmp=Bitmap.createBitmap((n+2*quiet)*scale,
   (n+2*quiet)*scale,Bitmap.Config.ARGB_8888);
  bmp.eraseColor(0xffffffff);
  for(int y=0;y<n;y++)for(int x=0;x<n;x++)if(qr[y][x])
   for(int dy=0;dy<scale;dy++)for(int dx=0;dx<scale;dx++)
    bmp.setPixel((x+quiet)*scale+dx,(y+quiet)*scale+dy,0xff000000);
  ImageView iv=new ImageView(this);iv.setImageBitmap(bmp);
  android.graphics.drawable.GradientDrawable d=
   new android.graphics.drawable.GradientDrawable();
  d.setColor(0xffffffff);d.setCornerRadius(28f);
  d.setStroke(1,hairline);
  iv.setBackground(d);iv.setPadding(18,18,18,18);
  iv.setClipToOutline(true);
  return iv;
 }
 void styleDlg(AlertDialog dlg){
  if(dlg.getWindow()!=null){
   android.graphics.drawable.GradientDrawable win=
    new android.graphics.drawable.GradientDrawable();
   win.setColor(bg);win.setCornerRadius(40f);
   dlg.getWindow().setBackgroundDrawable(win);
  }
  for(int id:new int[]{AlertDialog.BUTTON_POSITIVE,
      AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL}){
   Button btn=dlg.getButton(id);
   if(btn==null)continue;
   boolean pos=id==AlertDialog.BUTTON_POSITIVE;
   btn.setTextColor(pos?bg:ink);btn.setTextSize(15);
   btn.setTypeface(Typeface.DEFAULT_BOLD);
   btn.setBackground(pillBg(pos?pill:surf,pos?0:hairline));
  }
 }
 // API key entry by QR (1.8.65): watch shows a QR of its
 // own LAN page; submitting base/model/key there finishes
 // on the watch. GPT is the device-code button instead --
 // no loopback paste step anywhere in settings.
 volatile boolean apiBusy;
 volatile AlertDialog apiDlg;
 String lanIp(){
  ArrayList<String> urls=gwUrls();
  if(urls.isEmpty())return "";
  String u=urls.get(0); // ws://<ip>:18789/
  int a=u.indexOf("//")+2,b=u.indexOf(':',a);
  return b>a?u.substring(a,b):"";
 }
 void startApiQr(){
  if(apiBusy){note("\u2026");return;}
  apiBusy=true;note("\u2026");
  new Thread(()->{
   java.net.ServerSocket server=null;
   try{
    long exp=System.currentTimeMillis()+600000;
    String token=Auth.randomToken().substring(0,16);
    server=new java.net.ServerSocket(Auth.CALLBACK_PORT,4);
    server.setSoTimeout(5000);
    String ip=lanIp();
    runOnUiThread(()->showApiQr(ip,token));
    boolean done=false;
    while(!done&&System.currentTimeMillis()<exp){
     java.net.Socket sock;
     try{sock=server.accept();}
     catch(java.net.SocketTimeoutException t){continue;}
     try{done=apiServe(sock,token);}
     catch(Exception e){android.util.Log.w("DoIt","api "+e.getMessage());}
     finally{try{sock.close();}catch(Exception ignored){}}
    }
    if(!done&&!apiReady())runOnUiThread(()->note("\u26a0 API"));
   }catch(Exception e){
    android.util.Log.w("DoIt","api "+e.getMessage());
    if(!apiReady())runOnUiThread(()->note("\u26a0 API"));
   }finally{
    apiBusy=false;
    if(server!=null)try{server.close();}catch(Exception ignored){}
    runOnUiThread(()->{
     if(apiDlg!=null){try{apiDlg.dismiss();}catch(Exception ignored){}
      apiDlg=null;}
     hud.invalidate();});
   }
  },"do-api").start();
 }
 // One HTTP request on the API listener. Returns true only
 // when the key was saved. Unknown paths get 404 and the
 // listener stays up until the attempt expires.
 boolean apiServe(java.net.Socket sock,String token)throws Exception{
  sock.setSoTimeout(10000);
  BufferedReader br=new BufferedReader(new InputStreamReader(
    sock.getInputStream(),"UTF-8"));
  String requestLine=br.readLine();
  if(requestLine==null)return false;
  String[] parts=requestLine.split(" ");
  String method=parts.length>0?parts[0]:"";
  String target=parts.length>1?parts[1]:"/";
  int len=0;String line;
  while((line=br.readLine())!=null&&!line.isEmpty()){
   if(line.toLowerCase(Locale.US).startsWith("content-length:"))
    try{len=Integer.parseInt(line.substring(15).trim());}
    catch(Exception ignored){}
  }
  String body="";
  if(len>0&&len<65536){
   char[] buf=new char[len];int got=0;
   while(got<len){int n=br.read(buf,got,len-got);if(n<0)break;got+=n;}
   body=new String(buf,0,got);
  }
  String path=target;int qm=path.indexOf('?');
  if(qm>=0)path=path.substring(0,qm);
  OutputStream out=sock.getOutputStream();
  if("GET".equals(method)&&path.equals("/"+token+"/")){
   httpReply(out,200,Auth.apiPage(token,
    pref.getString("llmBase",""),pref.getString("llmModel","")));
   return false;
  }
  if("POST".equals(method)&&path.equals("/"+token+"/api")){
   boolean ok=saveApiKey(Llm.parseApiForm(body));
   httpReply(out,200,"<!doctype html><body style='font-family:"
    +"sans-serif;background:#f2f2f0;color:#111;text-align:center;"
    +"font-size:64px;margin-top:80px'>"+(ok?"\u2713":"\u26a0")+"</body>");
   return ok;
  }
  httpReply(out,404,"<!doctype html><body>\u26a0</body>");
  return false;
 }
 void httpReply(OutputStream out,int code,String html)throws Exception{
  byte[] b=html.getBytes("UTF-8");
  String head="HTTP/1.1 "+code+(code==200?" OK":" Not Found")
   +"\r\nContent-Type: text/html; charset=utf-8"
   +"\r\nContent-Length: "+b.length
   +"\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
  out.write(head.getBytes("UTF-8"));out.write(b);out.flush();
 }
 // API QR dialog: no character, title + QR card only.
 void showApiQr(String ip,String token){
  LinearLayout box=dialogBox();
  box.addView(titleView("API"));
  if(!ip.isEmpty()){
   try{box.addView(qrView(Auth.qrLoginUrl(ip,token),224));}
   catch(Exception e){note("\u26a0 QR");}
   box.addView(mutedView(Auth.qrLoginUrl(ip,token)+"\n10:00",11));
  }else{
   TextView info=mutedView("Wi-Fi \u25cb",14);
   info.setTextColor(red);box.addView(info);
  }
  ScrollView scroll=new ScrollView(this);scroll.addView(box);
  scroll.setBackgroundColor(bg);
  apiDlg=new AlertDialog.Builder(this).setTitle("")
   .setView(scroll).setPositiveButton("\u2713",null).show();
  styleDlg(apiDlg);
 }
 // API key from the phone QR page: verify against the
 // provider's /models first (bad key/base stores nothing),
 // discover the model when none was entered, then store.
 // The key itself is never logged or shown.
 boolean saveApiKey(Map<String,String> cfg){
  try{
   if(cfg==null)throw new IOException("E_API_EMPTY_KEY");
   String discovered=Llm.fetchFirstModel(cfg.get("base"),cfg.get("key"));
   String model=cfg.get("model");
   if(model==null||model.isEmpty())model=discovered;
   if(model==null||model.isEmpty())throw new IOException("E_API_MODEL");
   pref.edit().putString("llmBase",cfg.get("base"))
    .putString("llmKey",cfg.get("key"))
    .putString("llmModel",model)
    .putString("remotePref","api").apply();
   runOnUiThread(()->{note("✓ API");hud.invalidate();});
   return true;
  }catch(Exception e){
   android.util.Log.w("DoIt","api "+e.getMessage());
   runOnUiThread(()->note("⚠ API"));
   return false;
  }
 }
 // Claim the pending attempt (state match + not expired), exchange
 // the code, verify the ID token, require the plan scope, store.
 boolean finishChatGptOAuth(Map<String,String> cb){
  try{
   String state,nonce,verifier,savedClient;
   synchronized(this){
    state=pref.getString("oauthPendState","");
    nonce=pref.getString("oauthPendNonce","");
    verifier=pref.getString("oauthPendVerifier","");
    savedClient=pref.getString("oauthPendClient","");
    long exp=pref.getLong("oauthPendExp",0);
    if(state.isEmpty()||System.currentTimeMillis()>exp
     ||cb==null||!state.equals(cb.get("state"))
     ||cb.containsKey("error")||cb.get("code")==null)
     throw new IOException("E_OAUTH_CALLBACK");
    pref.edit().remove("oauthPendState").remove("oauthPendNonce")
     .remove("oauthPendVerifier").remove("oauthPendClient")
     .remove("oauthPendExp").apply();
   }
   String clientId=cb.get("client_id");
   if(clientId==null||clientId.isEmpty())clientId=savedClient;
   if(clientId==null||clientId.isEmpty())
    throw new IOException("E_OAUTH_NO_CLIENT");
   if(!savedClient.isEmpty()&&!savedClient.equals(clientId))
    throw new IOException("E_OAUTH_CLIENT_MISMATCH");
   Map<String,String> tok=Auth.exchange(clientId,cb.get("code"),verifier);
   String idToken=tok.get("id_token");
   if(idToken==null||!Auth.verifyIdToken(idToken,clientId,nonce))
    throw new IOException("E_OAUTH_ID_TOKEN");
   if(!Auth.planGranted(tok.get("scope")))
    throw new IOException("E_OAUTH_NO_PLAN_SCOPE");
   long exp=3600;
   try{exp=Long.parseLong(tok.getOrDefault("expires_in","3600"));}
   catch(Exception ignored){}
   pref.edit()
    .putString("oauthClient",clientId)
    .putString("oauthAccess",tok.get("access_token"))
    .putString("oauthRefresh",tok.getOrDefault("refresh_token",""))
    .putString("oauthId",idToken)
    .putString("oauthScope",tok.getOrDefault("scope",""))
    .putString("remotePref","gpt")
    .putLong("oauthExp",System.currentTimeMillis()+exp*1000).apply();
   runOnUiThread(()->{note("✓");hud.invalidate();});
   return true;
  }catch(Exception e){
   android.util.Log.w("DoIt","oauth "+e.getMessage());
   runOnUiThread(()->note("⚠"));
   return false;
  }
 }
 // Fresh plan access token, refreshing near expiry (rotating refresh).
 String freshOAuthAccess()throws IOException{
  String access=oauthAccess();
  long exp=pref.getLong("oauthExp",0);
  if(!access.isEmpty()&&System.currentTimeMillis()<exp-300000)return access;
  String client=pref.getString("oauthClient","");
  String refresh=pref.getString("oauthRefresh","");
  if(client.isEmpty()||refresh.isEmpty())throw new IOException("E_OAUTH_EXPIRED");
  Map<String,String> tok=Auth.refresh(client,refresh);
  long ttl=3600;
  try{ttl=Long.parseLong(tok.getOrDefault("expires_in","3600"));}
  catch(Exception ignored){}
  SharedPreferences.Editor e=pref.edit()
   .putString("oauthAccess",tok.get("access_token"))
   .putString("oauthScope",tok.getOrDefault("scope",
    pref.getString("oauthScope","")))
   .putLong("oauthExp",System.currentTimeMillis()+ttl*1000);
  if(tok.containsKey("refresh_token"))
   e.putString("oauthRefresh",tok.get("refresh_token"));
  if(tok.containsKey("id_token"))e.putString("oauthId",tok.get("id_token"));
  e.apply();
  return tok.get("access_token");
 }
 // Codex device-code login (1.8.63): watch shows a short code
 // + QR of the verification page; wearer enters the code on the
 // phone (ChatGPT settings -> security -> device-code login must
 // be enabled); watch polls and finishes by itself. No LAN page,
 // no copying a dead 127.0.0.1 address. Undocumented flow: if it
 // breaks, official ChatGPT QR and API key paths still work.
 volatile boolean deviceBusy,deviceCancel;
 volatile AlertDialog deviceDlg;
 void startDeviceCode(){
  if(deviceBusy){note("…");return;}
  deviceBusy=true;deviceCancel=false;note("…");
  new Thread(()->{
   boolean done=false;
   try{
    Map<String,String> grant=Auth.requestDeviceCode();
    String userCode=grant.get("user_code");
    long intervalMs=Long.parseLong(grant.get("interval"))*1000L;
    long deadline=System.currentTimeMillis()+Auth.DEVICE_TTL_MS;
    runOnUiThread(()->showDeviceCode(userCode));
    while(!deviceCancel&&System.currentTimeMillis()<deadline){
     Thread.sleep(Math.min(intervalMs,
      Math.max(0,deadline-System.currentTimeMillis())));
     if(deviceCancel||System.currentTimeMillis()>=deadline)break;
     Map<String,String> approved=null;
     try{approved=Auth.pollDeviceCode(
       grant.get("device_auth_id"),userCode);}
     catch(java.io.IOException transientErr){
      // Poll is idempotent: a transient network error must not
      // kill a 15-minute login. Exchange below is single-use
      // and is never retried.
      if(String.valueOf(transientErr.getMessage())
        .startsWith("E_DEVICE_HTTP_4"))throw transientErr;
      continue;
     }
     if(approved==null)continue;
     if(System.currentTimeMillis()>=deadline)break;
     Map<String,String> tok=Auth.exchangeDeviceCode(
      approved.get("authorization_code"),approved.get("code_verifier"));
     String account=Auth.accountId(tok.get("id_token"));
     if(account.isEmpty())account=Auth.accountId(tok.get("access_token"));
     long exp=Auth.jwtExpMs(tok.get("access_token"));
     if(exp==0){
      long ttl=3600;
      try{ttl=Long.parseLong(tok.getOrDefault("expires_in","3600"));}
      catch(Exception ignored){}
      exp=System.currentTimeMillis()+ttl*1000;
     }
     pref.edit()
      .putString("deviceAccess",tok.get("access_token"))
      .putString("deviceRefresh",tok.getOrDefault("refresh_token",""))
      .putString("deviceId",tok.getOrDefault("id_token",""))
      .putString("deviceAccount",account)
      .putString("remotePref","code")
      .putLong("deviceExp",exp).apply();
     done=true;break;
    }
    if(done)runOnUiThread(()->{note("✓ GPT");hud.invalidate();});
    else if(!deviceCancel)runOnUiThread(()->note("⚠ GPT"));
   }catch(Exception e){
    android.util.Log.w("DoIt","device "+e.getMessage());
    if(!deviceCancel)runOnUiThread(()->note("⚠ GPT"));
   }finally{
    deviceBusy=false;
    runOnUiThread(()->{
     if(deviceDlg!=null){try{deviceDlg.dismiss();}catch(Exception ignored){}
      deviceDlg=null;}
     hud.invalidate();});
   }
  },"do-device").start();
 }
 void showDeviceCode(String userCode){
  LinearLayout box=dialogBox();
  box.addView(titleView("GPT"));
  try{box.addView(qrView(Auth.DEVICE_VERIFY,212));}
  catch(Exception e){note("\u26a0 QR");}
  TextView codeView=new TextView(this);
  codeView.setText(userCode);codeView.setTextSize(23);
  codeView.setLetterSpacing(0.08f);
  codeView.setTextColor(ink);codeView.setGravity(Gravity.CENTER);
  codeView.setTypeface(Typeface.DEFAULT_BOLD);
  codeView.setPadding(0,18,0,2);box.addView(codeView);
  TextView leftView=mutedView("15:00",11);box.addView(leftView);
  long shownAt=System.currentTimeMillis();
  Runnable tickCount=new Runnable(){public void run(){
   long left=Auth.DEVICE_TTL_MS-(System.currentTimeMillis()-shownAt);
   if(left<0)left=0;
   leftView.setText(String.format(Locale.US,"%d:%02d",
    left/60000,(left/1000)%60));
   if(left>0&&deviceDlg!=null&&deviceDlg.isShowing())
    leftView.postDelayed(this,1000);
  }};leftView.post(tickCount);
  ScrollView scroll=new ScrollView(this);scroll.addView(box);
  scroll.setBackgroundColor(bg);
  deviceDlg=new AlertDialog.Builder(this).setTitle("")
   .setView(scroll)
   .setNegativeButton("\u00d7",(a,b)->deviceCancel=true)
   .show();
  deviceDlg.setOnCancelListener(d->deviceCancel=true);
  styleDlg(deviceDlg);
 }
 // Fresh device-code access token, refreshing near expiry.
 String freshDeviceAccess()throws IOException{
  String access=pref.getString("deviceAccess","");
  long exp=pref.getLong("deviceExp",0);
  if(!access.isEmpty()&&System.currentTimeMillis()<exp-300000)return access;
  String refresh=pref.getString("deviceRefresh","");
  if(refresh.isEmpty())throw new IOException("E_DEVICE_EXPIRED");
  Map<String,String> tok=Auth.refreshDevice(refresh);
  long newExp=Auth.jwtExpMs(tok.get("access_token"));
  if(newExp==0)newExp=System.currentTimeMillis()+3600000L;
  SharedPreferences.Editor e=pref.edit()
   .putString("deviceAccess",tok.get("access_token"))
   .putLong("deviceExp",newExp);
  if(tok.containsKey("refresh_token"))
   e.putString("deviceRefresh",tok.get("refresh_token"));
  if(tok.containsKey("id_token"))e.putString("deviceId",tok.get("id_token"));
  String account=Auth.accountId(tok.get("id_token"));
  if(account.isEmpty())account=Auth.accountId(tok.get("access_token"));
  if(!account.isEmpty())e.putString("deviceAccount",account);
  e.apply();
  return tok.get("access_token");
 }
 void home(){
  endPulse();stopSpeak();surface=new A2ui.Surface();dynScroll=0;angle=0;
  synchronized(this){sessionTurns.clear();}
  hud.invalidate();
  maybeProactive();
 }
 void showPendingBubble(){
  long at=pref.getLong("pendingAt",0);
  String text=pref.getString("pendingBubble","");
  String action=pref.getString("pendingAction","");
  if(at==0||text.isEmpty())return;
  pref.edit().remove("pendingBubble").remove("pendingAction")
   .remove("pendingAt").apply();
  if(System.currentTimeMillis()-at<=6L*3600*1000)say(text,action);
 }
 // 24h assistant holder service: on when Do is on or emergency.
 void applyAssistant(){
  Intent a=new Intent(this,AssistantSvc.class);
  try{
   if(pref.getBoolean("wake24",false)||emergency())
    startForegroundService(a);else stopService(a);
  }catch(Exception e){android.util.Log.w("DoIt","assistant "+e.getMessage());}
 }
 long assistantTickMs(){
  refreshSat(false);
  return Assistant.tickMs(lastNoveltyZ,
   motionSeen&&motion>0.8f,lastBatPct,lastTempC10,emergency());
 }
 void assistantTick(){
  sosTick();
  autonomousCheck();
  if(!emergency())maybeProactive();
 }
 // Hermes-style pre-work on open/home (see Dyn.proactiveDue for scope):
 // one model pass proposes the next useful request as a bubble; tapping
 // the bubble runs it through the normal command path.
 volatile boolean proactiveBusy;
 volatile int lastBatPct=100,lastTempC10=250;
 // SAT policy must be computed from the live state, not reused from
 // the last user request (1.8.38 audit: autonomous/proactive gates
 // read a stale policy computed with idle=false,busy=true).
 boolean[] refreshSat(boolean busyNow){
  Intent bat=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
  int lvl=bat==null?100:bat.getIntExtra(BatteryManager.EXTRA_LEVEL,100);
  int scale=bat==null?100:bat.getIntExtra(BatteryManager.EXTRA_SCALE,100);
  lastBatPct=scale>0?lvl*100/scale:100;
  lastTempC10=bat==null?250:bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,250);
  satPolicy=Sat.policy(lastBatPct,lastTempC10,idle,busyNow,emergency());
  return satPolicy;
 }
 void maybeProactive(){
  if(emergency()||proactiveBusy||busy||!gptReady()||!refreshSat(false)[4])return; // SAT gate
  long last=pref.getLong("lastProactive",0);
  if(!Dyn.proactiveDue(last,System.currentTimeMillis()))return;
  proactiveBusy=true;
  worker.execute(()->{
   try{
    String skills=pref.getString("skills","");
    String out=genGpt("Output exactly two lines, no prose: line1 one short Korean "
     +"sentence Jelly says first, line2 the request to run if tapped. Base it "
     +"only on the accumulated skills below; if none, stay silent by "
     +"outputting only -.",
     "skills:\n"+(skills.isEmpty()?"(none)":skills),120);
    String[] pr=Dyn.parseProactive(out);
    pref.edit().putLong("lastProactive",System.currentTimeMillis()).apply();
    if(pr!=null)runOnUiThread(()->{if(!surface.created)say(pr[0],pr[1]);});
   }finally{proactiveBusy=false;}
  });
 }
 void cancel(){stopSystemVoice();stopSpeak();serial++;if(q!=null)q.stop=true;busy=false;if(hud!=null)hud.setKeepScreenOn(false);}
 // ---- Autonomous realtime assistant (1.8.24) ----
 // The app only measures. A generic novelty check (deviation from
 // each channel's own baseline, no named event, no scenario, no
 // phrase) plus a slow heartbeat decide WHEN to ask; the model
 // receives raw measured values and decides WHAT the situation is
 // and whether to stay silent, speak first, or act by itself.
 final Dyn.Novelty novelty=new Dyn.Novelty();
 volatile float peakMotion,peakAccel;volatile long lastAutoAt,autoStartedAt;
 volatile boolean autoBusy;int resolveDepth;
 volatile double lastNoveltyZ;
 final Runnable autoCheck=new Runnable(){public void run(){
  if(!resumed)return;
  sosTick();
  autonomousCheck();
  hud.postDelayed(this,emergency()?60000:15000);
 }};
 String measuredSnapshot(double maxZ){
  int bat=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
  String time=android.text.format.DateFormat.format("HH:mm:ss",System.currentTimeMillis()).toString();
  StringBuilder b=new StringBuilder("measured:\n");
  b.append("time=").append(time).append(" battery=").append(bat).append("%\n");
  if(motionSeen)b.append("motion=").append(String.format(Locale.US,"%.2f",motion))
   .append(" peakMotion=").append(String.format(Locale.US,"%.2f",peakMotion))
   .append(" peakAccel=").append(String.format(Locale.US,"%.2f",peakAccel)).append("\n");
  b.append(bpm>0?"bpm="+bpm+"\n":"bpm=unmeasured\n");
  b.append(twinLine()).append("\n");
  if(pressure>0)b.append("pressure=").append(String.format(Locale.US,"%.2f",pressure))
   .append("hPa pressureDelta=").append(String.format(Locale.US,"%.3f",pressure-base)).append("\n");
  if(postureSeen)b.append("posture=").append(sitting?"sitting":"standing").append("\n");
  if(foot>0)b.append("sinceStepSec=").append((now()-foot)/1000)
   .append(" stepIntervalMs=").append(interval).append("\n");
  b.append("idleSec=").append(Math.max(0,(now()-lastTouch)/1000))
   .append(" screen=").append(surface.created?"open":"home")
   .append(" noveltyZ=").append(String.format(Locale.US,"%.1f",maxZ)).append("\n");
  if(emergency())b.append(survivalLine()).append("\n")
   .append(linkReport()).append("\n");
  if(!dynIntent.isEmpty())b.append("lastRequest=").append(dynIntent).append("\n");
  b.append(Assistant.journalLine(pref.getString("autoJournal",""),
   System.currentTimeMillis())).append("\n");
  String skills=pref.getString("skills","");
  if(!skills.isEmpty())b.append("skills:\n").append(skills).append("\n");
  return b.toString();
 }
 void autonomousCheck(){
  // Observe first, gate second (1.8.38 audit): the novelty baseline
  // must keep tracking while busy/idle/SAT-gated, or it freezes and
  // the first value after the gate opens reads as a false spike.
  // Peaks are per-tick: reset after observing so one spike cannot
  // contaminate the baseline tick after tick.
  double z=0;
  // In idle without the wake listener the accel is unregistered and
  // motion is a stale repeat; observing it would shrink the baseline
  // variance and fake a spike on wake. Skip stale channels.
  boolean motionLive=motionSeen&&(!idle||pref.getBoolean("wake24",false));
  if(motionLive){z=Math.max(z,novelty.observe("motion",motion));
   z=Math.max(z,novelty.observe("peak",peakMotion));}
  if(bpm>0)z=Math.max(z,novelty.observe("bpm",bpm));
  if(pressure>0&&!idle)z=Math.max(z,novelty.observe("pressure",pressure));
  float seenPeak=peakMotion,seenAccel=peakAccel;
  peakMotion=0;peakAccel=0;
  boolean black=emergency();
  if(autoBusy||busy||hearing||phase>0)return;
  if(!black&&!gptReady())return;
  long since=lastAutoAt==0?Long.MAX_VALUE/2:System.currentTimeMillis()-lastAutoAt;
  if(autoStartedAt==0)autoStartedAt=System.currentTimeMillis();
  if(lastAutoAt==0)since=System.currentTimeMillis()-autoStartedAt;
  lastNoveltyZ=z;
  pref.edit().putString("autoNovelty",Assistant.noveltySave(novelty)).apply();
  int failures=pref.getInt("autoFailures",0);
  long lastFail=pref.getLong("autoLastFail",0);
  if(!Assistant.due(System.currentTimeMillis(),lastAutoAt,
    autoStartedAt,z,failures,lastFail))return;
  // Fresh SAT from live battery/heat/idle. Idle alone no longer
  // swallows a strong deviation; low battery (<25%) and heat
  // (>40.0C) still gate every autonomous model pass.
  boolean satOk=refreshSat(false)[4];
  boolean strong=Dyn.strongNovelty(z)&&lastBatPct>=25&&lastTempC10<=400;
  if(!Survival.autoAllowed(black,gptReady(),satOk,strong,
   lastBatPct,lastTempC10))return;
  peakMotion=seenPeak;peakAccel=seenAccel; // snapshot reports the tick peak
  // Normal mode is GPT alone (1.8.47): no local Decide gate may
  // skip or shape this call. Black mode never calls GPT: the
  // on-device speaking agent judges the same measured snapshot
  // itself and may stay silent, speak first, or act (1.8.52).
  String snap=measuredSnapshot(z);
  peakMotion=0;peakAccel=0;
  autoBusy=true;lastAutoAt=System.currentTimeMillis();
  pref.edit().putLong("autoLastAsk",lastAutoAt).apply();
  worker.execute(()->{
   try{
    String out;
    if(black){
     if(q==null)q=load();
     if(q!=null)q.stop=false;
     String[] buf={""};
     if(q!=null)q.gen(Dyn.autonomousPrompt(),snap,90,
      zz->{if(!zz.isEmpty())buf[0]=zz;});
     out=buf[0];
    }else out=genGpt(Dyn.autonomousPrompt(),snap,160);
    String[] r=Dyn.parseAutonomous(out);
    android.util.Log.i("DoIt","autonomous: "+(r==null?"-":r[0]));
    long nowMs=System.currentTimeMillis();
    if(r==null){
     pref.edit().putInt("autoFailures",
       pref.getInt("autoFailures",0)+1)
      .putLong("autoLastFail",nowMs)
      .putString("autoJournal",Assistant.journalAdd(
        pref.getString("autoJournal",""),nowMs,"fail",false)).apply();
     return;
    }
    pref.edit().putInt("autoFailures",0)
     .putString("autoJournal",Assistant.journalAdd(
       pref.getString("autoJournal",""),nowMs,r[0],true)).apply();
    if(r[0].equals("silent"))return;
    if(Assistant.duplicate(pref.getString("autoDedup",""),
      r[0],r[1],r[2],nowMs))return;
    pref.edit().putString("autoDedup",
     Assistant.dedupRecord(r[0],r[1],r[2],nowMs)).apply();
    runOnUiThread(()->{
     if(busy||hearing)return;
     if(r[0].equals("act")){if(!r[1].isEmpty())say(r[1],"");command(r[2]);}
     else say(r[1],r[2]);
    });
   }catch(Exception e){android.util.Log.w("DoIt","auto "+e.getMessage());}
   finally{autoBusy=false;}
  });
 }
 // A failed step goes back to the model with the real error; it
 // resolves by another way itself (bounded depth). Returns true
 // when the model took over (act dispatched or sentence shown).
 boolean resolveProblem(String intent,String facts,String err){
  if(!gptReady()||resolveDepth>=2)return false;
  String[] r=Dyn.parseAutonomous(genGpt(Dyn.resolvePrompt(),
   "goal: "+intent+"\nerror: "+err+"\ndata:\n"+facts,160));
  android.util.Log.i("DoIt","resolve: "+(r==null?"-":r[0]));
  if(r==null||r[0].equals("silent"))return false;
  if(r[0].equals("act")){
   if(r[2].equals(intent))return false; // never loop the same request
   resolveDepth++;
   runOnUiThread(()->{if(!r[1].isEmpty())say(r[1],"");dynScreen(r[2]);});
   return true;
  }
  runOnUiThread(()->say(r[1],r[2]));
  return true;
 }
 // 24h "Do" wake listen (foreground mic service, see Wake.java).
 void applyWake(){
  Intent w=new Intent(this,Wake.class);
  try{
   if(pref.getBoolean("wake24",false)
    &&checkSelfPermission("android.permission.RECORD_AUDIO")==0){
    if(!packOK)prepare();
    startForegroundService(w);
   }else stopService(w);
  }catch(Exception e){android.util.Log.w("DoIt","wake "+e.getMessage());}
 }
 // GPT-style voice stop while generating: on-device stop-word listen.
 volatile int stopSerial;
 void armStopListen(int genId){
  if(!packOK||checkSelfPermission("android.permission.RECORD_AUDIO")!=0)return;
  int sid=++stopSerial;voskTouched=true;
  new Thread(()->{
   try{
    boolean hit=Voice.hearStop(localVoice().getPath(),
     ()->busy&&genId==serial&&sid==stopSerial);
    if(hit)runOnUiThread(()->{if(busy&&genId==serial){cancel();note("■");hud.invalidate();}});
   }catch(Exception ignored){}
  },"do-stop").start();
 }
 public void onBackPressed(){touchActivity();if(hearing||phase>0){stopSystemVoice();hearing=listen=false;serial++;if(phase>0)restore();phase=0;hud.setKeepScreenOn(false);}else if(busy||pulse!=null||surface.created){cancel();home();}else super.onBackPressed();}
 boolean startAfterPermission; Pulse pulse;
 void endPulse(){if(pulse!=null){pulse.stop();pulse=null;}}
 void startPulse(){touchActivity();
  if(checkSelfPermission(hrp)!=0){requestPermissions(new String[]{hrp},11);return;}
  endPulse();pulse=new Pulse(this);pulse.start();hud.invalidate();
  Pulse current=pulse;
  hud.postDelayed(()->{if(resumed&&pulse==current){endPulse();touchActivity();hud.invalidate();}},60000);
 }
 // Silent input: long-press the character, or say the keyboard op. Same command() path as speech.
 void type(){
  EditText field=new EditText(this);field.setSingleLine(true);
  field.setHint("");field.setTextColor(ink);field.setHintTextColor(muted);
  field.setTextSize(14);field.setPadding(36,22,36,22);
  field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
  android.graphics.drawable.GradientDrawable pill=
   new android.graphics.drawable.GradientDrawable();
  pill.setColor(surf);pill.setCornerRadius(60f);pill.setStroke(2,hairline);
  field.setBackground(pill);
  LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
  box.setBackgroundColor(bg);box.setPadding(36,16,36,4);box.addView(field);
  AlertDialog d=new AlertDialog.Builder(this).setTitle("").setView(box)
   .setPositiveButton("✓",(a,b)->command(field.getText().toString()))
   .setNegativeButton("×",null).create();
  field.setOnEditorActionListener((v,k,e)->{d.dismiss();command(field.getText().toString());return true;});
  d.show();
  if(d.getWindow()!=null){
   android.graphics.drawable.GradientDrawable win=
    new android.graphics.drawable.GradientDrawable();
   win.setColor(bg);win.setCornerRadius(56f);
   d.getWindow().setBackgroundDrawable(win);
   d.getWindow().setSoftInputMode(
    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
  }
  field.requestFocus();
  field.post(()->{
   android.view.inputmethod.InputMethodManager imm=
    getSystemService(android.view.inputmethod.InputMethodManager.class);
   if(imm!=null)imm.showSoftInput(field,
    android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
  });
 }
 boolean wake,pendingWake,waiting;
 // Voice: watch system recognizer first (Google/Samsung service on
 // Wear OS, ko-KR, partial results). It is light: no model in the app
 // is loaded for a normal tap, and Korean/noise quality is the system
 // service's, usually far above the small Vosk pack. Honest limits:
 // the default service may stream audio to a server (Android docs),
 // offline Korean depends on a downloaded pack on that watch, and a
 // watch with no recognition service returns unavailable. So Vosk
 // stays as fallback for service/network/language errors and for the
 // long-press wake-word listen, which system recognition is not
 // meant for (continuous use). Once the real watch confirms the
 // system path, the 83MB ko.zip + libvosk can be dropped.
 SpeechRecognizer sysRec;int sysId=-1;
 void stopSystemVoice(){
  sysId=-1;
  if(sysRec!=null){try{sysRec.cancel();}catch(Exception ignored){}
   try{sysRec.destroy();}catch(Exception ignored){}sysRec=null;}
 }
 void voice(){voice(false);}
 void voice(boolean armed){
  pendingWake=armed;
  if(speaking)stopSpeak(); // barge-in: tap character, Jelly stops, listens
  if(busy){cancel();note("■");return;}
  if(phase>0||hearing){onBackPressed();return;}
  if(checkSelfPermission("android.permission.RECORD_AUDIO")!=0){
   requestPermissions(new String[]{"android.permission.RECORD_AUDIO"},8);return;}
  if(!armed&&SpeechRecognizer.isRecognitionAvailable(this))voiceSystem();
  else voiceVosk(armed);
 }
 void voiceSystem(){
  final int id=++serial;sysId=id;hearing=true;waiting=false;
  hud.setKeepScreenOn(true);note("…");hud.invalidate();
  try{
   sysRec=SpeechRecognizer.createSpeechRecognizer(this);
   sysRec.setRecognitionListener(new RecognitionListener(){
    boolean live(){return id==sysId&&hearing;}
    void done(){if(id==sysId){sysId=-1;
     if(sysRec!=null){try{sysRec.destroy();}catch(Exception ignored){}sysRec=null;}}
     hearing=listen=false;hud.setKeepScreenOn(false);}
    void fallback(int err){
     if(!live())return;
     android.util.Log.i("DoIt","voice system error="+err+" -> vosk");
     done();hearing=true; // hold the tap across the short mic handoff
     hud.postDelayed(()->{if(resumed&&hearing&&sysId==-1){
      hearing=false;voiceVosk(false);}},350);
    }
    public void onReadyForSpeech(Bundle b){if(live()){listen=true;hud.invalidate();}}
    public void onBeginningOfSpeech(){if(live()){listen=true;hud.invalidate();}}
    public void onRmsChanged(float v){}
    public void onBufferReceived(byte[] b){}
    public void onEndOfSpeech(){if(live()){listen=false;hud.invalidate();}}
    public void onError(int err){
     if(!live())return;
     // 6 timeout / 7 no-match: nobody spoke or nothing matched.
     // Re-listening with Vosk would just repeat the silence.
     if(err==6||err==7){done();touchActivity();note("⚠");return;}
     fallback(err); // network/server/language/busy/audio/permission
    }
    public void onResults(Bundle b){
     if(!live())return;
     ArrayList<String> r=b==null?null:
      b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
     String z="";
     if(r!=null)for(String t:r)if(t!=null&&!t.trim().isEmpty()){z=t.trim();break;}
     done();touchActivity();
     if(z.isEmpty())note("⚠");else command(z);
    }
    public void onPartialResults(Bundle b){
     if(!live()||b==null)return;
     ArrayList<String> r=b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
     if(r!=null&&!r.isEmpty()&&r.get(0)!=null&&!r.get(0).trim().isEmpty()){
      String t=r.get(0).trim();
      note(t.length()>18?t.substring(t.length()-18):t);
     }
    }
    public void onEvent(int e,Bundle b){}
   });
   Intent it=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
   it.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
   it.putExtra(RecognizerIntent.EXTRA_LANGUAGE,"ko-KR");
   it.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE,"ko-KR");
   it.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true);
   it.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,3);
   it.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,1200L);
   it.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,800L);
   // No EXTRA_PREFER_OFFLINE: API-first, and an offline Korean pack
   // may not exist on the watch. The service may still answer
   // on-device; if it cannot, the error path falls back to Vosk.
   sysRec.startListening(it);
   // Watchdog: some services hang without an error callback.
   hud.postDelayed(()->{if(id==sysId&&hearing){
    android.util.Log.i("DoIt","voice system watchdog -> vosk");
    stopSystemVoice();hearing=false;listen=false;
    hud.setKeepScreenOn(false);if(resumed)voiceVosk(false);}},25000);
  }catch(Throwable t){
   android.util.Log.w("DoIt","voice system start",t);
   stopSystemVoice();hearing=listen=false;hud.setKeepScreenOn(false);
   voiceVosk(false);
  }
 }
 void voiceVosk(boolean armed){
  pendingWake=armed;
  if(!packOK){prepare();note("⚠");return;}
  voskTouched=true;
  int id=++serial;hearing=true;waiting=armed;hud.setKeepScreenOn(true);note("…");
  worker.execute(()->{
   String msg="";
   try{msg=Voice.hear(localVoice().getPath(),()->hearing&&id==serial,armed,()->runOnUiThread(()->{if(id==serial){listen=true;hud.invalidate();}}),()->runOnUiThread(()->{if(id==serial){waiting=false;hud.invalidate();}}));}
   catch(Throwable t){android.util.Log.e("DoIt","Voice load",t);}
   String z=msg;
   runOnUiThread(()->{if(id!=serial)return;hearing=listen=false;hud.setKeepScreenOn(false);if(!resumed){releaseVoice();return;}touchActivity();if(z.isEmpty())note("⚠");else command(z);});
  });
 }
 public void onRequestPermissionsResult(int r,String[] a,int[] g){super.onRequestPermissionsResult(r,a,g);if(r==11){if(g.length>0&&g[0]==0){if(resumed)startPulse();else startAfterPermission=true;}else note("⚠");return;}if(r==12){if(emergency())startGps();return;}if(r==13){if(emergency())startMesh();return;}if(r==9){sensors();return;}if(r==8&&g.length>0&&g[0]==0)voice(pendingWake);else note("⚠");}
 // Dynamic screen: A2UI v1.0 messages generated per intent by the model;
 // the app owns only this empty surface and the native renderer in HUD.
 volatile A2ui.Surface surface=new A2ui.Surface();
 volatile String dynIntent="";
 volatile float viewYaw,viewZoom=1;
 float dynScroll;

 // ---- Watch IS the OpenClaw gateway (1.8.42) ----
 // GwServer listens on 18789 (public protocol v4). The phone app
 // pairs with a setup code (QR on this watch, 10 min, single device)
 // or host+token with approval tapped here; then it holds a
 // per-device token. chat.send from the phone runs the same agent
 // pipeline as voice on the watch and the screen shows on the watch.
 GwServer gwServer;android.net.nsd.NsdManager nsd;Object nsdListener;
 volatile CountDownLatch gwChatLatch;volatile String gwChatReply="";
 boolean gwEnabled(){return pref.getBoolean("gwOn",true);}
 boolean gwRunning(){return gwServer!=null&&gwServer.isRunning();}
 String gwState(){
  if(!gwEnabled())return "off";
  if(!gwRunning())return "error";
  return "on clients="+gwServer.clientCount();
 }
 // ---- Emergency mode (1.8.43): disaster / no internet ----
 // Black screen, character stays. Gateway stays on for family
 // phones on the same LAN/hotspot (no internet needed), GPS is
 // duty-cycled and broadcast to paired phones, generation goes
 // offline-first (on-device model), proactive/frame rate shed.
 boolean emergency(){return pref.getBoolean("emergency",false);}
 volatile double emLat,emLng,emAcc;volatile long emLocAt;
 android.location.LocationManager locMgr;
 android.location.LocationListener locListener;
 // Mesh store-forward (Mesh.java): packets survive restart in
 // prefs, ride BLE beacons + gateway LAN, dedup by content ID.
 final Mesh mesh=new Mesh();boolean meshLoaded;
 final java.util.HashMap<String,Long> meshPeerAt=new java.util.HashMap<>();
 int meshSeq;long meshSosAt;long gpsIntervalMs;
 // SOS session (1.8.58): numbered, ack-tracked, retransmitted
 // on Sos tiers; cancel packet on exit. Sends never count as
 // delivery; ackCount is acks actually received.
 int sosSeq;long sosStartedAt;int sosSends;
 final java.util.HashSet<String> sosAckedBy=new java.util.HashSet<>();
 double sosLastLat,sosLastLng;
 void sosAck(int seq,String from){
  if(seq!=sosSeq||sosStartedAt<=0)return;
  synchronized(sosAckedBy){sosAckedBy.add(from==null?"":from);}
  runOnUiThread(()->{note("SOS ✓"+sosAckedBy.size());hud.invalidate();});
 }
 int sosAckCount(){synchronized(sosAckedBy){return sosAckedBy.size();}}
 String sosLine(){
  int bat=battery==null?-1:battery.getIntProperty(
   BatteryManager.BATTERY_PROPERTY_CAPACITY);
  return Sos.report(sosSeq,sosStartedAt,meshSosAt,sosAckCount(),
   sosSends,System.currentTimeMillis(),bat);
 }
 void meshLoad(){
  if(meshLoaded)return;meshLoaded=true;
  mesh.restore(pref.getString("meshStore",""),System.currentTimeMillis());
 }
 void meshSave(){pref.edit().putString("meshStore",mesh.serialize()).apply();}
 int meshPeers(){
  long t=System.currentTimeMillis();int n=0;
  synchronized(meshPeerAt){
   meshPeerAt.values().removeIf(at->t-at>600000);
   n=meshPeerAt.size();
  }
  return n+(gwRunning()?gwServer.clientCount():0);
 }
 // Own SOS packet: measured values only. No fix -> no coordinates
 // in the body, so a relay can never plot an invented position.
 void meshSos(boolean force){
  meshLoad();
  long t=System.currentTimeMillis();
  int bat=battery==null?-1:battery.getIntProperty(
   BatteryManager.BATTERY_PROPERTY_CAPACITY);
  boolean movedNow=emLocAt>0&&Sos.moved(sosLastLat,sosLastLng,
   emLat,emLng,emAcc);
  if(!force&&!movedNow&&!Sos.due(t,sosStartedAt,meshSosAt,bat,
   sosAckCount()>0))return;
  meshSosAt=t;sosSends++;
  if(emLocAt>0){sosLastLat=emLat;sosLastLng=emLng;}
  String body=Sos.body(sosSeq,t/1000,bat,emLocAt>0,emLat,emLng,
   emAcc,bpm);
  if(mesh.offer(new Mesh.Packet("sos",body,Mesh.DEFAULT_TTL,t),t))meshSave();
  bleAdvertise();pushEmergency();
 }
 void sosTick(){
  if(emergency()&&sosStartedAt>0)meshSos(false);
 }
 void setEmergency(boolean on){
  pref.edit().putBoolean("emergency",on).apply();
  applyTheme(on);
  if(on&&!gwEnabled()){
   pref.edit().putBoolean("gwOn",true).apply();
  }
  applyGateway();applyAssistant();
  // dim the panel hard; character + dynamic screen stay, on black
  try{
   android.view.WindowManager.LayoutParams lp=getWindow().getAttributes();
   lp.screenBrightness=on?0.08f:-1f;
   getWindow().setAttributes(lp);
  }catch(Exception ignored){}
  refreshSat(false); // SAT solves gps/mesh/body for this state
  if(on){
   meshLoad();
   sosSeq=pref.getInt("sosSeq",0)+1;
   pref.edit().putInt("sosSeq",sosSeq).apply();
   sosStartedAt=System.currentTimeMillis();sosSends=0;
   synchronized(sosAckedBy){sosAckedBy.clear();}
   sosLastLat=0;sosLastLng=0;meshSosAt=0;
   startGps();startMesh();meshSos(true);
  }else{
   // explicit cancel so carriers/relays can drop this SOS
   if(sosStartedAt>0){
    long t=System.currentTimeMillis();
    meshLoad();
    if(mesh.offer(new Mesh.Packet("sos-cancel",
     Sos.cancelBody(sosSeq,t/1000),Mesh.DEFAULT_TTL,t),t))meshSave();
   }
   sosStartedAt=0;
   stopGps();stopMesh();
  }
  pushEmergency();
  note(on?"SOS":"○");
  hud.invalidate();
 }
 // Measured transport presence for SatLink ladder: live gateway
 // clients, BLE peers seen in 10min. net/lora/phone-sat have no
 // live probe on this watch, so they stay false rather than guessed;
 // a paired phone arrives as a gateway client.
 int blePeers(){
  long t=System.currentTimeMillis();int n=0;
  synchronized(meshPeerAt){
   meshPeerAt.values().removeIf(at->t-at>600000);
   n=meshPeerAt.size();
  }
  return n;
 }
 boolean netPresent(){
  try{
   android.net.ConnectivityManager cm=
    getSystemService(android.net.ConnectivityManager.class);
   if(cm==null)return false;
   android.net.Network net=cm.getActiveNetwork();
   if(net==null)return false;
   android.net.NetworkCapabilities cap=cm.getNetworkCapabilities(net);
   return cap!=null&&cap.hasCapability(
    android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
  }catch(Exception e){return false;}
 }
 boolean[] linkPresent(){
  // Measured only: net = active network w/ internet capability,
  // gateway = live clients, ble = peers heard in 10min (not
  // gateway clients). lora/phone-sat have no live probe: false.
  return new boolean[]{netPresent(),
   gwRunning()&&gwServer.clientCount()>0,blePeers()>0,false,false};
 }
 String linkReport(){
  long age=emLocAt>0?System.currentTimeMillis()-emLocAt:-1;
  return SatLink.report(linkPresent(),age,emAcc);
 }
 void pushEmergency(){
  int bat=battery==null?-1:battery.getIntProperty(
   BatteryManager.BATTERY_PROPERTY_CAPACITY);
  gw().emSosSeq=sosSeq;gw().setEmergency(emergency(),emLat,emLng,emAcc,bat);
 }
 // Adaptive GPS duty cycle, SAT-gated: moving + charged = 30s,
 // still or low battery = 2-5min, passive provider piggybacks on
 // other apps' fixes for free. No network provider (it needs the
 // internet this mode assumes is gone). Re-registers only when
 // the solved interval actually changes.
 long gpsWantedMs(){
  boolean[] sat=refreshSat(false);
  if(!sat[5])return 0;
  if(lastBatPct<15)return 300000;
  if(lastBatPct<25)return 120000;
  return motion>0.8f?30000:60000;
 }
 void startGps(){
  try{
   if(checkSelfPermission("android.permission.ACCESS_FINE_LOCATION")!=0){
    requestPermissions(new String[]{
     "android.permission.ACCESS_FINE_LOCATION"},12);
    return;
   }
   long want=gpsWantedMs();
   if(want==0){stopGps();return;}
   if(locMgr==null)
    locMgr=getSystemService(android.location.LocationManager.class);
   if(locMgr==null)return;
   if(locListener==null){
    locListener=new android.location.LocationListener(){
     public void onLocationChanged(android.location.Location l){
      emLat=l.getLatitude();emLng=l.getLongitude();
      emAcc=l.hasAccuracy()?l.getAccuracy():0;
      emLocAt=System.currentTimeMillis();
      pushEmergency();meshSos(false);hud.invalidate();
      startGps(); // re-solve duty cycle from live motion/battery
     }
     public void onProviderEnabled(String p){}
     public void onProviderDisabled(String p){}
     public void onStatusChanged(String p,int st,Bundle b){}
    };
   }
   if(want==gpsIntervalMs&&emLocAt>0)return; // already at solved rate
   gpsIntervalMs=want;
   try{locMgr.removeUpdates(locListener);}catch(Exception ignored){}
   for(String provider:new String[]{
     android.location.LocationManager.GPS_PROVIDER,
     android.location.LocationManager.PASSIVE_PROVIDER}){
    try{
     android.location.Location last=locMgr.getLastKnownLocation(provider);
     if(last!=null&&emLocAt==0){
      emLat=last.getLatitude();emLng=last.getLongitude();
      emAcc=last.hasAccuracy()?last.getAccuracy():0;
      emLocAt=last.getTime();
     }
     locMgr.requestLocationUpdates(provider,want,25,locListener);
    }catch(Exception ignored){}
   }
  }catch(Exception ignored){}
 }
 void stopGps(){
  gpsIntervalMs=0;
  try{
   if(locMgr!=null&&locListener!=null)
    locMgr.removeUpdates(locListener);
  }catch(Exception ignored){}
 }
 String emGpsText(){
  if(emLocAt==0)return "GPS …";
  long ageMin=(System.currentTimeMillis()-emLocAt)/60000;
  return String.format(Locale.US,"%.5f, %.5f",emLat,emLng)
   +(ageMin>=2?" ("+ageMin+"m)":"");
 }
 // ---- BLE SOS beacon + scan (mesh transport 1) ----
 // Low-power advertising of the 20-byte Mesh beacon; scanning in
 // short SAT-gated windows. Graceful no-op where the watch has
 // no advertiser or permission is denied: gateway LAN still works.
 android.bluetooth.le.BluetoothLeAdvertiser bleAdv;
 android.bluetooth.le.BluetoothLeScanner bleScan;
 android.bluetooth.le.AdvertiseCallback bleAdvCb;
 android.bluetooth.le.ScanCallback bleScanCb;
 boolean bleScanning;
 final Runnable bleScanWindow=new Runnable(){public void run(){
  if(!emergency())return;
  bleScanOnce();
  if(hud!=null)hud.postDelayed(this,lastBatPct<25?120000:60000);
 }};
 void startMesh(){
  if(!refreshSat(false)[6])return; // SAT mesh gate (battery floor)
  bleAdvertise();
  if(hud!=null){hud.removeCallbacks(bleScanWindow);
   hud.postDelayed(bleScanWindow,2000);}
  wifiDirectDiscover();
 }
 void stopMesh(){
  if(hud!=null)hud.removeCallbacks(bleScanWindow);
  try{
   if(bleAdv!=null&&bleAdvCb!=null)bleAdv.stopAdvertising(bleAdvCb);
  }catch(Exception ignored){}
  try{
   if(bleScan!=null&&bleScanCb!=null&&bleScanning)
    bleScan.stopScan(bleScanCb);
  }catch(Exception ignored){}
  bleScanning=false;
 }
 boolean blePerm(String perm){
  return android.os.Build.VERSION.SDK_INT<31
   ||checkSelfPermission(perm)==0;
 }
 void bleAdvertise(){
  if(!emergency())return;
  try{
   if(!blePerm("android.permission.BLUETOOTH_ADVERTISE")){
    requestPermissions(new String[]{
     "android.permission.BLUETOOTH_ADVERTISE",
     "android.permission.BLUETOOTH_SCAN",
     "android.permission.BLUETOOTH_CONNECT"},13);
    return;
   }
   android.bluetooth.BluetoothManager bm=
    getSystemService(android.bluetooth.BluetoothManager.class);
   if(bm==null||bm.getAdapter()==null||!bm.getAdapter().isEnabled())return;
   bleAdv=bm.getAdapter().getBluetoothLeAdvertiser();
   if(bleAdv==null)return; // no advertiser on this watch: honest no-op
   int bat=battery==null?-1:battery.getIntProperty(
    BatteryManager.BATTERY_PROPERTY_CAPACITY);
   String head=mesh.catalog().isEmpty()?""
    :mesh.catalog().get(mesh.catalog().size()-1);
   byte[] payload=Mesh.beacon(emLocAt>0,emLat,emLng,
    emLocAt>0?(int)Math.round(emAcc):-1,bat,Mesh.DEFAULT_TTL,
    ++meshSeq,head);
   android.bluetooth.le.AdvertiseSettings settings=
    new android.bluetooth.le.AdvertiseSettings.Builder()
     .setAdvertiseMode(android.bluetooth.le.AdvertiseSettings
       .ADVERTISE_MODE_LOW_POWER)
     .setTxPowerLevel(android.bluetooth.le.AdvertiseSettings
       .ADVERTISE_TX_POWER_LOW)
     .setConnectable(false).build();
   android.bluetooth.le.AdvertiseData data=
    new android.bluetooth.le.AdvertiseData.Builder()
     .setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
     .addManufacturerData(0xFFFE,payload).build();
   if(bleAdvCb==null)bleAdvCb=
    new android.bluetooth.le.AdvertiseCallback(){};
   try{bleAdv.stopAdvertising(bleAdvCb);}catch(Exception ignored){}
   bleAdv.startAdvertising(settings,data,bleAdvCb);
  }catch(Exception ignored){}
 }
 void bleScanOnce(){
  try{
   if(!blePerm("android.permission.BLUETOOTH_SCAN"))return;
   android.bluetooth.BluetoothManager bm=
    getSystemService(android.bluetooth.BluetoothManager.class);
   if(bm==null||bm.getAdapter()==null||!bm.getAdapter().isEnabled())return;
   bleScan=bm.getAdapter().getBluetoothLeScanner();
   if(bleScan==null)return;
   if(bleScanCb==null)bleScanCb=new android.bluetooth.le.ScanCallback(){
    public void onScanResult(int type,
      android.bluetooth.le.ScanResult r){
     try{
      if(r.getScanRecord()==null)return;
      byte[] raw=r.getScanRecord().getManufacturerSpecificData(0xFFFE);
      Mesh.Beacon bc=Mesh.parseBeacon(raw);
      if(bc==null)return;
      String peerKey=bc.idHead;
      try{String addr=r.getDevice().getAddress();
       if(addr!=null&&!addr.isEmpty())peerKey="ble:"+addr;}catch(Exception ignored){}
      synchronized(meshPeerAt){
       meshPeerAt.put(peerKey,System.currentTimeMillis());
      }
      // A heard SOS becomes a carried packet (store-forward) with
      // stable origin identity, so re-hearing it dedups (1.8.55).
      Mesh.Packet pkt=Mesh.fromBeacon(bc,System.currentTimeMillis());
      meshLoad();
      if(mesh.offer(pkt,System.currentTimeMillis()))meshSave();
      runOnUiThread(()->hud.invalidate());
     }catch(Exception ignored){}
    }
   };
   android.bluetooth.le.ScanSettings settings=
    new android.bluetooth.le.ScanSettings.Builder()
     .setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_POWER)
     .build();
   java.util.List<android.bluetooth.le.ScanFilter> filters=
    new ArrayList<>();
   filters.add(new android.bluetooth.le.ScanFilter.Builder()
    .setManufacturerData(0xFFFE,new byte[0],new byte[0]).build());
   bleScanning=true;
   bleScan.startScan(filters,settings,bleScanCb);
   if(hud!=null)hud.postDelayed(()->{
    try{if(bleScan!=null&&bleScanning)bleScan.stopScan(bleScanCb);}
    catch(Exception ignored){}
    bleScanning=false;
   },8000); // 8s window, then radio sleeps until next cycle
  }catch(Exception ignored){bleScanning=false;}
 }
 // ---- Wi-Fi Direct discovery (mesh transport 2) ----
 // Discovery only: count reachable peers for the family picture.
 // Data still rides the gateway LAN once a group/hotspot exists;
 // we never claim a connection we did not make.
 android.net.wifi.p2p.WifiP2pManager wifiP2p;
 android.net.wifi.p2p.WifiP2pManager.Channel wifiP2pCh;
 volatile int wifiPeers;
 void wifiDirectDiscover(){
  try{
   if(wifiP2p==null){
    wifiP2p=getSystemService(android.net.wifi.p2p.WifiP2pManager.class);
    if(wifiP2p!=null)
     wifiP2pCh=wifiP2p.initialize(this,getMainLooper(),null);
   }
   if(wifiP2p==null||wifiP2pCh==null)return;
   wifiP2p.discoverPeers(wifiP2pCh,
    new android.net.wifi.p2p.WifiP2pManager.ActionListener(){
     public void onSuccess(){
      wifiP2p.requestPeers(wifiP2pCh,peers->{
       wifiPeers=peers==null?0:peers.getDeviceList().size();
       if(hud!=null)hud.invalidate();
      });
     }
     public void onFailure(int reason){wifiPeers=0;}
    });
  }catch(Exception ignored){}
 }
 synchronized GwServer gw(){
  if(gwServer==null){
   gwServer=new GwServer(new GwServer.Store(){
    public String load(){return pref.getString("gwStore","");}
    public void save(String json){
     pref.edit().putString("gwStore",json).apply();}
   },new GwServer.Agent(){
    public String chat(String sessionKey,String message)throws Exception{
     return gatewayChat(message);
    }
    public void abort(String sessionKey){
     runOnUiThread(()->cancel());
    }
   },new GwServer.Listener(){
    public void onPairing(String requestId,String label){
     runOnUiThread(()->{note("●");say(label,"");hud.invalidate();});
    }
    public void onClients(int n){
     runOnUiThread(()->hud.invalidate());
    }
    public void onSosAck(int seq,String deviceId){
     sosAck(seq,deviceId);
    }
   });
  }
  return gwServer;
 }
 void applyGateway(){
  try{
   if(gwEnabled()){
    boolean ok=gw().start(GwServer.PORT);
    if(ok){registerNsd();
     try{startForegroundService(new Intent(this,GwSvc.class));}
     catch(Exception ignored){}}
    android.util.Log.i("DoIt","gateway "+(ok?"on":"bind failed"));
   }else{
    unregisterNsd();
    if(gwServer!=null)gwServer.stop();
    try{stopService(new Intent(this,GwSvc.class));}catch(Exception ignored){}
   }
  }catch(Throwable t){
   android.util.Log.w("DoIt","gateway "+t.getMessage());
  }
  if(hud!=null)hud.invalidate();
 }
 void registerNsd(){
  try{
   if(nsdListener!=null)return;
   nsd=getSystemService(android.net.nsd.NsdManager.class);
   if(nsd==null)return;
   android.net.nsd.NsdServiceInfo info=new android.net.nsd.NsdServiceInfo();
   info.setServiceName("DoIt");
   info.setServiceType("_openclaw-gw._tcp");
   info.setPort(GwServer.PORT);
   info.setAttribute("role","gateway");
   info.setAttribute("displayName","DoIt");
   info.setAttribute("gatewayPort",String.valueOf(GwServer.PORT));
   info.setAttribute("transport","gateway");
   android.net.nsd.NsdManager.RegistrationListener l=
    new android.net.nsd.NsdManager.RegistrationListener(){
     public void onServiceRegistered(android.net.nsd.NsdServiceInfo i){}
     public void onRegistrationFailed(android.net.nsd.NsdServiceInfo i,int e){
      nsdListener=null;}
     public void onServiceUnregistered(android.net.nsd.NsdServiceInfo i){
      nsdListener=null;}
     public void onUnregistrationFailed(android.net.nsd.NsdServiceInfo i,int e){
      nsdListener=null;}
    };
   nsdListener=l;
   nsd.registerService(info,android.net.nsd.NsdManager.PROTOCOL_DNS_SD,l);
  }catch(Throwable t){nsdListener=null;}
 }
 void unregisterNsd(){
  try{
   if(nsd!=null&&nsdListener!=null)
    nsd.unregisterService(
     (android.net.nsd.NsdManager.RegistrationListener)nsdListener);
  }catch(Throwable ignored){}
  nsdListener=null;
 }
 // LAN addresses the phone can dial, best first (private IPv4).
 ArrayList<String> gwUrls(){
  ArrayList<String> urls=new ArrayList<>();
  try{
   java.util.Enumeration<java.net.NetworkInterface> ifs=
    java.net.NetworkInterface.getNetworkInterfaces();
   while(ifs.hasMoreElements()){
    java.net.NetworkInterface ni=ifs.nextElement();
    if(!ni.isUp()||ni.isLoopback())continue;
    java.util.Enumeration<java.net.InetAddress> addrs=ni.getInetAddresses();
    while(addrs.hasMoreElements()){
     java.net.InetAddress a=addrs.nextElement();
     if(a instanceof java.net.Inet4Address&&a.isSiteLocalAddress())
      urls.add("ws://"+a.getHostAddress()+":"+GwServer.PORT+"/");
    }
   }
  }catch(Exception ignored){}
  return urls;
 }
 // Phone chat -> same dynamic-screen agent as voice; reply is the
 // model prose + screen summary. Serialised: one agent run at a time.
 synchronized String gatewayChat(String message)throws Exception{
  String msg=message==null?"":message.trim();
  if(msg.isEmpty())throw new Exception("E_EMPTY");
  if(msg.length()>400)msg=msg.substring(0,400);
  long waitEnd=System.currentTimeMillis()+30000;
  while(busy&&System.currentTimeMillis()<waitEnd)Thread.sleep(200);
  if(busy)throw new Exception("E_BUSY");
  gwChatReply="";
  CountDownLatch latch=new CountDownLatch(1);
  gwChatLatch=latch;
  final String fmsg=msg;
  runOnUiThread(()->{touchActivity();dynScreen(fmsg);});
  boolean done=latch.await(180,TimeUnit.SECONDS);
  gwChatLatch=null;
  if(!done)throw new Exception("E_TIMEOUT");
  String reply=gwChatReply.trim();
  if(reply.isEmpty())
   throw new Exception(gptReady()?"E_AGENT":"E_SIGNIN");
  return reply;
 }
 // Resource pressure governor (Virt.java): live battery/heat/heap
 // decide parallel lanes, frame cadence and the VHRX spill budget,
 // so background work sheds load before the foreground or the
 // thermals do. Physical capacity is unchanged (see Governor).
 Governor.Plan governor(){
  Runtime rt=Runtime.getRuntime();
  double heap=rt.maxMemory()>0
   ?(double)(rt.totalMemory()-rt.freeMemory())/rt.maxMemory():0;
  return Governor.plan(lastBatPct,lastTempC10,heap,emergency());
 }
 Vhrx spillVhrx;long spillSeq;
 // Oversized tool data spills into VHRX sparse space (2^256 logical,
 // journal-backed) instead of RAM/prompt; head+tail stay visible.
 String spillReport(String report,int budget){
  if(report==null||report.length()<=budget)return report==null?"":report;
  try{
   if(spillVhrx==null)spillVhrx=newVhrx();
   long seq=++spillSeq;
   java.math.BigInteger addr=java.math.BigInteger.valueOf(seq)
    .shiftLeft(24);
   spillVhrx.journalWrite(addr,report.getBytes("UTF-8"));
   return Governor.spillView(report,budget,"page "+seq);
  }catch(Exception e){
   return Governor.spillView(report,budget,"unavailable");
  }
 }
 // Settings (1.8.68): Grok Bot list, no character here. Exactly three
 // connection buttons -- GPT / API / OpenClaw -- in one
 // white card, then Do / voice / OpenClaw switches in a
 // second card, then SOS. Grok Bot chrome only.
 void settings(){
  applyTheme(emergency());
  LinearLayout box=new LinearLayout(this);
  box.setOrientation(LinearLayout.VERTICAL);
  box.setBackgroundColor(bg);box.setPadding(42,24,42,28);
  LinearLayout connect=cardBox();
  connect.addView(connectBtn("GPT",blue,
   deviceReady()||oauthReady(),true,v->startDeviceCode()));
  connect.addView(rowDivider());
  connect.addView(connectBtn("API",teal,apiReady(),false,
   v->startApiQr()));
  connect.addView(rowDivider());
  boolean clawOn=gwRunning()&&gwServer.clientCount()>0;
  connect.addView(connectBtn("OpenClaw",purple,clawOn,false,
   v->pairPhone()));
  box.addView(connect);
  android.content.res.ColorStateList swThumb=
   new android.content.res.ColorStateList(
    new int[][]{{android.R.attr.state_checked},{}},new int[]{surf,surf});
  android.content.res.ColorStateList swTrack=
   new android.content.res.ColorStateList(
    new int[][]{{android.R.attr.state_checked},{}},new int[]{pill,tick});
  LinearLayout switches=cardBox();
  switches.setPadding(26,6,22,6);
  Switch wakeSw=new Switch(this);wakeSw.setText("Do");
  wakeSw.setChecked(pref.getBoolean("wake24",false));
  wakeSw.setTextColor(ink);wakeSw.setTextSize(15);
  wakeSw.setThumbTintList(swThumb);wakeSw.setTrackTintList(swTrack);
  switches.addView(wakeSw);
  Switch talkSw=new Switch(this);talkSw.setText("\uC74C\uC131");
  talkSw.setThumbTintList(swThumb);talkSw.setTrackTintList(swTrack);
  talkSw.setChecked(talkMode());
  talkSw.setTextColor(ink);talkSw.setTextSize(15);
  switches.addView(talkSw);
  Switch gwSw=new Switch(this);gwSw.setText("OpenClaw");
  gwSw.setThumbTintList(swThumb);gwSw.setTrackTintList(swTrack);
  gwSw.setChecked(gwEnabled());gwSw.setTextColor(ink);
  gwSw.setTextSize(15);
  switches.addView(gwSw);
  box.addView(switches);
  // Pending pairing approvals are decided here, on the watch.
  if(gwServer!=null)for(Map<String,Object> r:gwServer.pairingList()){
   String status=Json.str(r.get("status"));
   String label=Json.str(r.get("label"));
   if(label.isEmpty())label=Json.str(r.get("clientId"));
   TextView row=new TextView(this);
   row.setText(("pending".equals(status)?"\u25cf? ":"\u25cf\u2713 ")+label
    +" \u00b7 "+Json.str(r.get("role")));
   row.setTextSize(12);row.setTextColor(ink);
   row.setPadding(4,4,4,2);box.addView(row);
   if("pending".equals(status)){
    LinearLayout btns=new LinearLayout(this);
    btns.setOrientation(LinearLayout.HORIZONTAL);
    String requestId=Json.str(r.get("requestId"));
    Button ok=pillBtn("\u2713",pill,bg,0);
    ok.setOnClickListener(v->{
     gw().pairingResolve(requestId,true);note("\u2713");settings();});
    Button no=pillBtn("\u00d7",surf,ink,hairline);
    no.setOnClickListener(v->{
     gw().pairingResolve(requestId,false);note("\u00d7");settings();});
    LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(0,-2,1f);
    blp.setMargins(0,2,6,6);ok.setLayoutParams(blp);
    LinearLayout.LayoutParams blp2=new LinearLayout.LayoutParams(0,-2,1f);
    blp2.setMargins(6,2,0,6);no.setLayoutParams(blp2);
    btns.addView(ok);btns.addView(no);box.addView(btns);
   }
  }
  Button sos=pillBtn(emergency()?"SOS \u2713":"SOS",surf,red,hairline);
  sos.setOnClickListener(v->{setEmergency(!emergency());settings();});
  box.addView(sos);
  ScrollView scroll=new ScrollView(this);scroll.addView(box);
  scroll.setBackgroundColor(bg);
  AlertDialog dlg=new AlertDialog.Builder(this).setTitle("").setView(scroll)
   .setPositiveButton("\u2713",(a,b)->{
    boolean gwChanged=gwSw.isChecked()!=gwEnabled();
    pref.edit().putBoolean("wake24",wakeSw.isChecked())
     .putBoolean("talk",talkSw.isChecked())
     .putBoolean("gwOn",gwSw.isChecked()).apply();
    if(gwChanged)applyGateway();
    if(talkSw.isChecked())initTts();else stopSpeak();
    applyWake();applyAssistant();hud.invalidate();})
   .setNegativeButton("\u00d7",null).show();
  styleDlg(dlg);
 }
 // OpenClaw pairing: fresh setup code (10 min, single
 // device) as QR + text. No character, title + QR card.
 void pairPhone(){
  if(!gwEnabled()){
   pref.edit().putBoolean("gwOn",true).apply();applyGateway();
  }
  ArrayList<String> urls=gwUrls();
  if(urls.isEmpty()){note("\u26a0");return;}
  String code=gw().newSetupCode(urls);
  String shared=gw().ensureSharedToken(pref.getString("gwShared",""));
  pref.edit().putString("gwShared",shared).apply();
  LinearLayout box=dialogBox();
  box.addView(titleView("OpenClaw"));
  try{box.addView(qrView(code,224));}
  catch(Exception e){note("\u26a0 QR");}
  box.addView(mutedView(urls.get(0)+"\n10:00",12));
  TextView codeView=new TextView(this);
  codeView.setText(code);codeView.setTextSize(9);
  codeView.setTextColor(ink);codeView.setTextIsSelectable(true);
  codeView.setPadding(0,2,0,4);box.addView(codeView);
  TextView manual=new TextView(this);
  manual.setText("\u25cf "+shared);
  manual.setTextSize(9);manual.setTextColor(muted);
  manual.setTextIsSelectable(true);box.addView(manual);
  ScrollView scroll=new ScrollView(this);scroll.addView(box);
  scroll.setBackgroundColor(bg);
  AlertDialog dlg=new AlertDialog.Builder(this).setTitle("")
   .setView(scroll).setPositiveButton("\u2713",null).show();
  styleDlg(dlg);
 }
 void command(String s){
  touchActivity();
  s=s.trim();if(s.isEmpty())return;
  cancel();
  s=s.replaceAll("[.?!]+$","").trim();
  endPulse();
  // Exact-match device controls only (input method / wrist setting, like
  // buttons). Every intent beyond these goes to the model: no keyword
  // routing, no domain branch, no fixed page.
  String op=Dyn.voiceOp(s);
  if(op!=null){voiceOp(op);return;}
  resolveDepth=0; // a fresh wearer request resets self-resolution
  dynScreen(s);
 }
 // Voice operation of the whole watch: view/scroll/zoom/rotate/mode and
 // device actions, without touching the model-generated surface.
 void voiceOp(String op){
  switch(op){
   case "settings":settings();return;
   case "emergency":setEmergency(!emergency());return;
   case "keyboard":type();return;
   case "left":case "right":
    left=op.equals("left");pref.edit().putBoolean("left",left).apply();
    restore();hud.invalidate();return;
   case "skills_reset":pref.edit().remove("skills").remove("decideTool").remove("decideComp").remove("decideAuto").apply();toolHead=compHead=null;note("↺");return;
   case "home":cancel();home();viewYaw=0;viewZoom=1;return;
   case "cancel":cancel();note("■");return;
   case "again":if(!dynIntent.isEmpty())dynScreen(dynIntent);return;
   case "scroll_down":dynScroll+=90;hud.invalidate();return;
   case "scroll_up":dynScroll=max(0,dynScroll-90);hud.invalidate();return;
   case "tab_next":hud.tabSel=(hud.tabSel+1)%8;hud.invalidate();return;
   case "tab_prev":hud.tabSel=(hud.tabSel+7)%8;hud.invalidate();return;
   case "zoom_in":viewZoom=min(2.4f,viewZoom*1.25f);hud.invalidate();return;
   case "zoom_out":viewZoom=max(.6f,viewZoom/1.25f);hud.invalidate();return;
   case "rotate_left":viewYaw-=30;hud.invalidate();return;
   case "rotate_right":viewYaw+=30;hud.invalidate();return;
   case "front":viewYaw=0;viewZoom=1;hud.invalidate();return;
   case "pulse":startPulse();return;
   case "calibrate":calibration();return;
   case "timer_cancel":deadline=0;hud.invalidate();return;
  }
 }
 void add(int n){credit=min(999999999,credit+max(0,n));pref.edit().putInt("units",credit).apply();}
 static final class ModelMissing extends Exception{ModelMissing(String m){super(m);}}
 volatile boolean extracting;
 // Persistent model state, shown on the storage page and exposed as
 // device.model. The completion note() lasts 2.4s; without this the user
 // cannot confirm whether installing Mini is safe, which is exactly how
 // the model was lost. pref mirrors the last verified external pair, but
 // refreshModelState() always re-derives from the actual files, so a
 // deleted/corrupt external model is never reported as ready.
 volatile String modelState="…"; // symbol only: ✓ ready, ○ embedded, … copying, × missing
 boolean externalPairValid(File extBin,File extTsv){
  if(extBin==null||!extBin.isFile()||extBin.length()<=1000000
   ||!extTsv.isFile()||extTsv.length()<=100)return false;
  try(InputStream in=new FileInputStream(extTsv)){
   Q.validateModel(in,extBin.length());return true;
  }catch(Exception e){return false;}
 }
 boolean embeddedPresent(){
  try{AssetFileDescriptor fd=getAssets().openFd("model.bin");
   long len=fd.getLength();fd.close();return len>1000000;
  }catch(Exception e){return false;}
 }
 void refreshModelState(){
  if(extracting)return; // progress state owns the display during copy
  File dir=getExternalFilesDir(null);
  File extBin=dir==null?null:new File(dir,"model.bin");
  File extTsv=dir==null?null:new File(dir,"model.tsv");
  if(externalPairValid(extBin,extTsv)){
   modelState="✓";
   if(pref!=null)pref.edit().putBoolean("modelExtReady",true)
    .putLong("modelExtBytes",extBin.length())
    .putLong("modelExtAt",System.currentTimeMillis())
    .remove("modelExtractError").apply();
  }else{
   if(pref!=null)pref.edit().putBoolean("modelExtReady",false).apply();
   String err=pref==null?null:pref.getString("modelExtractError",null);
   if(extBin!=null&&(extBin.exists()||extTsv.exists()))
    modelState="×";
   else if(dir!=null&&new File(dir,"model.bin.part").exists())
    modelState="…";
   else if(embeddedPresent())
    modelState="○";
   else modelState="×";
  }
  if(hud!=null)hud.invalidate();
 }
 Q load()throws Exception{
  // VHRX virtual RAM: 2^256 logical space, weights/KV/prefix/context
  // regions at BigInt bases. Physical RAM is bounded by L1/L2 caches;
  // weights backing is mmap (L3), hot pages are the OS page cache.
  // Model resolution must survive updates: external pair first (strictly
  // validated in Q), embedded fallback (repairs the external pair).
  File dir=getExternalFilesDir(null);
  File extBin=dir==null?null:new File(dir,"model.bin");
  File extTsv=dir==null?null:new File(dir,"model.tsv");
  boolean extOk=extBin!=null&&extBin.isFile()&&extBin.length()>1000000
   &&extTsv.isFile()&&extTsv.length()>100;
  boolean extPresent=extBin!=null&&(extBin.exists()||extTsv.exists());
  Exception extErr=null;
  if(extOk){
   try{verifyChecksum(extBin);Q qq=openModel(extBin,extTsv);refreshModelState();return qq;}
   catch(Exception e){extErr=e;} // corrupt external pair: fall through
  }
  boolean embBin=embeddedPresent();
  Q qq=null;Exception embErr=null;
  if(embBin){
   try{qq=openEmbedded();}catch(Exception e){embErr=e;}
  }
  if(qq==null){
   refreshModelState();
   String detail=embErr!=null?embErr.getMessage()
    :extErr!=null?extErr.getMessage():null;
   if(detail!=null&&detail.contains("bpe.bin"))
    throw new ModelMissing("E_APP_FILE");
   if(extPresent)
    throw new ModelMissing("E_MODEL_EXT");
   if(embBin)
    throw new ModelMissing("E_MODEL_EMB");
   throw new ModelMissing("E_MODEL_NONE");
  }
  refreshModelState();
  extractEmbeddedAsync(extBin,extTsv);
  return qq;
 }
 Vhrx newVhrx(){
  Vhrx vhrx=new Vhrx(Vhrx.parseSize("2^256"),16*1024*1024,16*1024*1024);
  vhrx.setJournal(new File(getFilesDir(),"context.vhrx.journal"));
  try{vhrx.replayJournal();}catch(Exception ignored){}
  return vhrx;
 }
 Q openModel(File bin,File tsv)throws Exception{
  ByteBuffer b;
  try(FileInputStream in=new FileInputStream(bin)){
   b=in.getChannel().map(FileChannel.MapMode.READ_ONLY,0,bin.length());
  }
  Vhrx vhrx=newVhrx();vhrx.mount("weights",Q.W_BASE,b,false);
  return new Q(vhrx,b,new FileInputStream(tsv),getAssets().open("bpe.bin"));
 }
 Q openEmbedded()throws Exception{
  AssetFileDescriptor fd=getAssets().openFd("model.bin");
  FileInputStream in=fd.createInputStream();
  ByteBuffer b=in.getChannel().map(FileChannel.MapMode.READ_ONLY,fd.getStartOffset(),fd.getLength());
  Vhrx vhrx=newVhrx();vhrx.mount("weights",Q.W_BASE,b,false);
  return new Q(vhrx,b,getAssets().open("model.tsv"),getAssets().open("bpe.bin"));
 }
 // One-time copy of the embedded model to the external files dir so a
 // later Mini update (no embedded model) does not lose the model.
 // Only called after the embedded fallback was used, i.e. the external
 // pair is absent or invalid, so it always (re)writes the pair: a corrupt
 // external model is repaired, never skipped because files exist.
 // The copy pauses while generation or voice capture is running, so the
 // first generation's speed/heat are not polluted by 869MB of flash I/O;
 // progress is in modelState (storage page + device.model) throughout.
 // .part is always recopied (same-size .part content is never trusted),
 // fsynced, pair-validated, then renamed tsv first and bin last as the
 // commit point. A crash between renames leaves a pair Q validation
 // rejects, and the next Large launch repairs it.
 void extractEmbeddedAsync(File extBin,File extTsv){
  if(extBin==null){
   modelState="×";
   if(pref!=null)pref.edit().putString("modelExtractError",modelState).apply();
   return;
  }
  synchronized(this){if(extracting)return;extracting=true;}
  try{
   io.execute(()->{
    String error=null;
    try{
     long need;
     try(AssetFileDescriptor fd=getAssets().openFd("model.bin")){need=fd.getLength();}
     File part=new File(extBin.getParent(),"model.bin.part");
     long reclaim=(extBin.isFile()?extBin.length():0)
      +(part.isFile()?part.length():0);
     android.os.StatFs st=new android.os.StatFs(extBin.getParent());
     // Final free space after replacing old/part with the model must
     // keep the 200MB reserve; replacing a corrupt pair is net-zero.
     if(st.getAvailableBytes()<need-reclaim+200L*1024*1024){
      error="×";
      return;
     }
     if(pref!=null)pref.edit().remove("modelExtractError").apply();
     part.delete();
     modelState="↓ 0%";
     String sha=copyAssetPaused("model.bin",part,need);
     if(part.length()!=need)throw new IOException("part size "+part.length());
     File tsvPart=new File(extBin.getParent(),"model.tsv.part");
     copyAssetPaused("model.tsv",tsvPart,-1);
     try(InputStream in=new FileInputStream(tsvPart)){
      Q.validateModel(in,part.length());
     }
     if(extTsv.exists())extTsv.delete();
     if(!tsvPart.renameTo(extTsv))throw new IOException("tsv rename");
     if(extBin.exists())extBin.delete();
     if(!part.renameTo(extBin))throw new IOException("bin rename");
     // Checksum sidecar: catches same-size corruption that structural
     // validation cannot. Written after the bin commit point.
     try(FileOutputStream fos=new FileOutputStream(
        new File(extBin.getParent(),"model.sha256"))){
      fos.write((sha+"\n").getBytes("UTF-8"));fos.getFD().sync();
     }
     if(pref!=null)pref.edit().putString("modelShaVerified",
      extBin.length()+":"+extBin.lastModified()+":"+sha).apply();
     syncDir(extBin.getParentFile());
    }catch(Exception e){
     error="×";
     new File(extBin.getParent(),"model.bin.part").delete();
     new File(extBin.getParent(),"model.tsv.part").delete();
    }finally{
     extracting=false;
     if(error!=null&&pref!=null)
      pref.edit().putString("modelExtractError",error).apply();
     refreshModelState();
     final String done=error;
     runOnUiThread(()->note(done==null
      ?"✓":done));
    }
   });
  }catch(RuntimeException e){extracting=false;}
 }
 // Copy an asset in chunks, pausing while generation/voice is active so
 // copy I/O never overlaps a generation measurement. Fsynced on close.
 String copyAssetPaused(String asset,File dst,long total)throws Exception{
  byte[] buf=new byte[262144];long done=0;int shownPct=-1;
  java.security.MessageDigest md=java.security.MessageDigest.getInstance("SHA-256");
  try(InputStream in=new BufferedInputStream(getAssets().open(asset));
      FileOutputStream fos=new FileOutputStream(dst);
      OutputStream out=new BufferedOutputStream(fos)){
   int n;while(true){
    while(busy||hearing)Thread.sleep(150);
    n=in.read(buf);if(n==-1)break;
    out.write(buf,0,n);md.update(buf,0,n);done+=n;
    if(total>0){
     int pct=(int)(done*100/total);
     if(pct!=shownPct){shownPct=pct;modelState="↓ "+pct+"%";
      runOnUiThread(()->hud.invalidate());}
    }
   }
   out.flush();fos.getFD().sync();
  }
  StringBuilder hex=new StringBuilder();
  for(byte b:md.digest())hex.append(String.format(Locale.US,"%02x",b));
  return hex.toString();
 }
 // Verify the external model against its sha256 sidecar, but only when
 // size/mtime changed since the last verified state (hashing 869MB on
 // every load would cost seconds and battery). No sidecar = legacy pair,
 // accepted on structural validation alone.
 void verifyChecksum(File extBin)throws Exception{
  File side=new File(extBin.getParent(),"model.sha256");
  if(!side.isFile())return;
  String want=new String(java.nio.file.Files.readAllBytes(side.toPath()),"UTF-8").trim();
  if(want.length()!=64)return;
  String stamp=extBin.length()+":"+extBin.lastModified()+":"+want;
  if(pref!=null&&stamp.equals(pref.getString("modelShaVerified","")))return;
  java.security.MessageDigest md=java.security.MessageDigest.getInstance("SHA-256");
  byte[] buf=new byte[262144];
  try(InputStream in=new BufferedInputStream(new FileInputStream(extBin))){
   int n;while((n=in.read(buf))!=-1)md.update(buf,0,n);
  }
  StringBuilder hex=new StringBuilder();
  for(byte b:md.digest())hex.append(String.format(Locale.US,"%02x",b));
  if(!hex.toString().equals(want))
   throw new IOException("E_CHECKSUM");
  if(pref!=null)pref.edit().putString("modelShaVerified",stamp).apply();
 }
 void syncDir(File dir){
  try(FileInputStream in=new FileInputStream(dir)){
   in.getChannel().force(true);
  }catch(Exception ignored){}
 }
 String twinLine(){
  twin.solve(motionSeen?motion:Double.NaN,bpm,left);
  return twin.report(left);
 }
 // PINN trains in bounded warm-start chunks on the request path
 // only (never in the autonomous snapshot: battery). 150 Adam
 // steps per stale call; weights persist across calls.
 String pinnLine(){
  twin.solve(motionSeen?motion:Double.NaN,bpm,left);
  if(pinn.stale(motionSeen?motion:Double.NaN,bpm,left))
   pinn.train(twin,motionSeen?motion:Double.NaN,bpm,left,150);
  return pinn.report();
 }
 // Measured battery samples for the survival horizon (no assumed
 // drain: unknown until real samples show one).
 final ArrayList<long[]> batSamples=new ArrayList<>();
 synchronized void batSample(int pct){
  long t=System.currentTimeMillis();
  if(!batSamples.isEmpty()){
   long[] last=batSamples.get(batSamples.size()-1);
   if(t-last[0]<60000&&last[1]==pct)return;
  }
  batSamples.add(new long[]{t,pct});
  while(batSamples.size()>48)batSamples.remove(0);
 }
 String survivalLine(){
  int bat=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
  batSample(bat);meshLoad();
  long age=emLocAt>0?System.currentTimeMillis()-emLocAt:-1;
  return Survival.report(emergency(),bat,
   Survival.horizonHours(batSamples),linkPresent(),meshPeers(),
   mesh.size(),age,emAcc,bpm,motionSeen)+" "+sosLine();
 }
 String deviceReport(Map<String,String> data){
  int bat=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
  String time=android.text.format.DateFormat.format("HH:mm:ss",System.currentTimeMillis()).toString();
  data.put("device.battery",bat+"%");if(!batteryEta(bat).isEmpty())data.put("device.batteryEta",batteryEta(bat));data.put("device.time",time);
  if(motionSeen)data.put("device.motion",String.format(Locale.US,"%.1f",motion));
  if(bpm>0)data.put("device.bpm",bpm+"");
  data.put("device.records",count+"");data.put("device.tokens",credit+"");
  data.put("device.model",modelState);data.put("device.mode",modeState());
  data.put("device.gateway",gwState());
  data.put("device.nodes",gwRunning()?gwServer.nodesReport():"nodes=gateway off");
  data.put("device.emergency",emergency()?"on":"off");
  data.put("device.mesh",mesh.report(meshPeers()));
  data.put("device.link",linkReport());
  data.put("device.survival",survivalLine());
  // City plan arithmetic (15km reference) + VHRX paging bounds:
  // planning numbers from City/Pager, labelled as estimates in
  // the report line; live peer count above is the measured part.
  City.Plan cityPlan=City.plan(15,2,"LONG_FAST",120);
  data.put("device.city",cityPlan.line());
  data.put("device.pager",Pager.plan(Pager.BIG[3],
   256L*1024*1024,300,30,640,32L<<30).line());
  if(emLocAt>0)data.put("device.gps",emGpsText());
  String eta=batteryEta(bat);
  return "device time="+time+" battery="+bat+"%"+(eta.isEmpty()?"":" eta="+eta)
   +(motionSeen?" motion="+data.get("device.motion"):"")
   +(bpm>0?" bpm="+bpm:" bpm=unmeasured")
   +(pressure>0?" pressure="+String.format(Locale.US,"%.1f",pressure)+"hPa":"")
   +(postureSeen?" posture="+(sitting?"sitting":"standing"):"")
   +" records="+count+" tokens="+credit+" model="+modelState+" mode="+modeState()+"\n"
   +twinLine()+"\n"+pinnLine()+"\n"
   +Sat.report(satPolicy)+"\n"+virt.report()+"\n"+governor().report()
   +"\ngateway="+gwState()+"\n"+data.get("device.nodes")+"\n"+bots.report()
   +"\n"+mesh.report(meshPeers())+" "+data.get("device.city")
   +" (estimate; city range needs external LoRa relays)"
   +"\npager "+data.get("device.pager")+"\n"+linkReport()
   +"\n"+data.get("device.survival");
 }
 // Intent -> model picks data tools -> app runs them for real -> model
 // emits A2UI v1.0 JSON messages -> native renderer draws the surface.
 // Follow-up speech while a surface is open patches it with
 // updateComponents/updateDataModel instead of rebuilding.
 // The prompt carries only the A2UI schema and catalog definition:
 // no example screen, example intent or domain name.
 static final String A2UI_SCHEMA=
  "You generate A2UI v1.0 screens. Output one compact JSON object only. No prose, no code fence.\n"
  +"Envelope keys: version=\"1.0\" and createSurface with surfaceId=\"main\", a components array "
  +"and a dataModel object. Patches use updateComponents {surfaceId,components} or updateDataModel {surfaceId,path,value} instead of createSurface; both may ride in one envelope.\n"
  +"components is a flat array; each item has id and component. A Column with id \"root\" is required; "
  +"put every id in root children. Children are id strings only. Never nest components. Never empty.\n"
  +"Catalog: Column Row List(children) Card(child) Tabs(tabs) Text(text,variant) Divider "
  +"Button(child,action) CheckBox(label,value,action) Slider(label,value,min,max,action) Image(url,description) Icon(name) "
  +"Stat(label,value) Chart(kind,values) Table(rows) Progress(label,value) Steps(items) Bots(items) Body/Body3D(yaw,pitch,layer,focus,zoom,label) Jelly(mood) Map(lat,lng,label). "
  +"variant: h1|h2|h3|body|caption. kind: line|bar; Chart values is comma-separated numbers. Progress value is a ratio 0-1. Tabs tabs is an array of {title,child} objects. Icon name is drawn as short text, so use one short symbol or word. Empty components are dropped before drawing. Body3D draws the wearer's live full-body medical 3D model (real anatomy OBJ, glass xray on light background by default); layer: xray|skin|skeleton|organs; yaw/pitch in degrees, omit for front view; focus: heart|brain|lungs|pelvis|shoulder|knee with zoom 1-3.4 to enlarge that part; label is a short leader-line caption for the focus. Jelly draws the character; mood: calm|listening|thinking|happy|alert|sleepy|curious|excited. Bots draws the agent bot list; items is one string, one bot per line as name|state|color|mood, color teal|purple|blue|black|red|orange; names and states come only from the data or the running work, never invented. "
  +"Map draws a real map at lat/lng from the data. Table rows is one string, cells split by | and rows by newline, first row is the header. Steps items is one string, one step per line as state|text, state done|now|next. When agent steps are in the data, bind Steps items to /agent/steps so the executed steps show with their real verdicts; report verified steps as done, unverified as requested, failed as not done.\n"
  +"Body3D only when the user asks for the body, anatomy or a health view; never as a default or home screen. "
  +"Image only with a real https url from the data; when image data is present the screen must contain an Image component bound to it, showing the photo itself, never a search button or a promise to search. Map only with real lat/lng from the data. "
  +"Every Button needs a child Text component with a non-empty label and action={\"event\":{\"userMessage\":\"...\"}}; the userMessage comes back verbatim as the next request. CheckBox/Slider action uses the same shape and the new value is appended. "
  +"Values are literals or {\"@path\":\"/a/b\"} bindings; copy binding paths exactly as given. "
  +"Visual first: include a drawn or interactive component (Chart/Map/Image/Table/Progress/Steps/Bots/Jelly/Body3D, a Button grid, Slider or CheckBox) whenever the data supports one; text only labels it. A title plus a sentence alone is rejected and regenerated. "
  +"At most "+A2ui.MAXCOMP+" components. Short Korean text. Never invent numbers, states, counts or ratios not in the data.";
 String gptModel(){return pref.getString("gptModel","");}
 boolean gptReady(){return oauthReady()||apiReady()||deviceReady();}
 String modeState(){return emergency()?"black_local":Llm.preferred(pref.getString("remotePref",""),apiReady(),oauthReady(),deviceReady());}
 // One generation call on the configured remote path: ChatGPT
 // subscription or API key, either alone enough; most recently
 // configured first, the other as fallback. Null on failure so
 // the caller can fall back honestly.
 String genGpt(String system,String user,int max){
  // Black mode never calls remote (offline-first, battery): the
  // on-device local model + Decide are the whole generator there.
  if(!Decide.gptApplies(emergency(),gptReady()))return null;
  String sys=Dyn.contract()+"\n"+system;
  String[] order=Llm.remoteOrder(pref.getString("remotePref",""),
   apiReady(),oauthReady(),deviceReady());
  for(String path:order){
   try{
    if(path.equals("api")){
     if(!apiReady())continue;
     String model=pref.getString("llmModel","").trim();
     if(model.isEmpty()){
      model=Llm.fetchFirstModel(pref.getString("llmBase",""),
       pref.getString("llmKey",""));
      if(model==null||model.isEmpty())throw new IOException("E_API_MODEL");
      pref.edit().putString("llmModel",model).apply();
     }
     return Llm.chat(pref.getString("llmKey",""),
      pref.getString("llmBase",""),model,sys,user,max);
    }
    if(path.equals("code")){
     if(!deviceReady())continue;
     String access=freshDeviceAccess();
     String account=pref.getString("deviceAccount","");
     String model=pref.getString("codeModel","").trim();
     if(model.isEmpty()){
      model=Auth.fetchCodexModel(access,account);
      if(model==null||model.isEmpty())throw new IOException("E_CODEX_MODEL");
      pref.edit().putString("codeModel",model).apply();
     }
     return Auth.codexChat(access,account,model,sys,user);
    }
    if(!oauthReady())continue;
    String access=freshOAuthAccess();
    String model=gptModel().trim();
    if(model.isEmpty()){
     model=Auth.fetchFirstModel(access);
     if(model==null||model.isEmpty())throw new IOException("E_OAUTH_MODEL");
     pref.edit().putString("gptModel",model).apply();
    }
    return Auth.responsesChat(access,model,sys,user,max);
   }catch(Exception e){
    android.util.Log.w("DoIt",path+" "+e.getMessage());
    // A cached model slug can be retired/gated: clear it once so
    // the next pass rediscovers from the live catalog instead of
    // failing forever on a stale identifier.
    if(path.equals("code")&&!pref.getString("codeModel","").isEmpty())
     pref.edit().remove("codeModel").apply();
    if(path.equals("api")&&!pref.getString("llmModel","").isEmpty()
      &&String.valueOf(e.getMessage()).contains("MODEL"))
     pref.edit().remove("llmModel").apply();
   }
  }
  return null;
 }
 // ---- Real agent execution (1.8.37) ----
 // Side-effect primitives run for real, then the resulting watch
 // state is read back and journaled with a verdict: verified only
 // when the read-back matches, unverified when it cannot be read
 // back (system alarm, physical buzz, opened panel), failed when
 // it did not happen. Reversible actions capture their inverse
 // from the prior state first, so !undo reverses the last one.
 final Agent.Undo undoStack=new Agent.Undo();
 int uiBrightness(){
  final int[] out={-1};final java.util.concurrent.CountDownLatch latch=
   new java.util.concurrent.CountDownLatch(1);
  runOnUiThread(()->{
   float b=getWindow().getAttributes().screenBrightness;
   out[0]=b<0?-1:Math.round(b*100);latch.countDown();});
  try{latch.await(2,java.util.concurrent.TimeUnit.SECONDS);}
  catch(Exception ignored){}
  return out[0];
 }
 void execAct(String name,String arg,int round,int id,
     StringBuilder rep,Map<String,String> data,Agent.Journal journal,
     String[] pendingAction,boolean recordUndo){
  String observed="";int verdict=Agent.UNVERIFIED;
  try{
   switch(name){
    case "timer":{
     long sec=60;
     try{sec=Math.max(0,Math.min(86400,Long.parseLong(arg.replaceAll("[^0-9]",""))));}
     catch(Exception ignored){}
     long prior=deadline>now()?(deadline-now()+999)/1000:0;
     if(recordUndo)undoStack.push("timer","timer",prior+"");
     if(sec==0){deadline=0;timerBuzzed=false;}
     else{deadline=now()+sec*1000;timerBuzzed=false;}
     long remain=deadline>now()?(deadline-now()+999)/1000:0;
     observed="remaining="+remain+"s";
     verdict=Agent.verifyNum(sec,remain,1);
     data.put("timer.seconds",remain+"");
     break;}
    case "alarm":{
     String[] hm=arg.split(":");
     int hh=Integer.parseInt(hm[0].trim()),mm=Integer.parseInt(hm[1].trim());
     if(hh<0||hh>23||mm<0||mm>59)throw new IllegalArgumentException("HH:MM");
     Intent ai=new Intent(android.provider.AlarmClock.ACTION_SET_ALARM)
      .putExtra(android.provider.AlarmClock.EXTRA_HOUR,hh)
      .putExtra(android.provider.AlarmClock.EXTRA_MINUTES,mm)
      .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI,true);
     if(ai.resolveActivity(getPackageManager())==null){
      observed="no clock app";verdict=Agent.FAILED;
     }else{
      runOnUiThread(()->{try{startActivity(ai);}catch(Exception ignored){}});
      String at=String.format(Locale.US,"%02d:%02d",hh,mm);
      observed="requested "+at;verdict=Agent.UNVERIFIED;
      data.put("alarm.time",at);
     }
     break;}
    case "vibrate":{
     long ms=1000;
     try{ms=Math.max(100,Math.min(10000,
      (long)(Double.parseDouble(arg.replaceAll("[^0-9.]",""))*1000)));}
     catch(Exception ignored){}
     Vibrator vb=(Vibrator)getSystemService(VIBRATOR_SERVICE);
     if(vb!=null&&vb.hasVibrator()){
      vb.vibrate(VibrationEffect.createOneShot(ms,VibrationEffect.DEFAULT_AMPLITUDE));
      observed="buzz "+ms+"ms";verdict=Agent.UNVERIFIED;
      data.put("vibrate.ms",ms+"");
     }else{observed="no vibrator";verdict=Agent.FAILED;}
     break;}
    case "torch":{
     boolean want=!arg.toLowerCase(Locale.ROOT).startsWith("off");
     if(recordUndo)undoStack.push("torch","torch",torchOn?"on":"off");
     torchOn=want;
     runOnUiThread(()->{hud.setKeepScreenOn(torchOn);hud.invalidate();});
     observed="torch="+(torchOn?"on":"off");
     verdict=Agent.verifyText(want?"on":"off",torchOn?"on":"off");
     data.put("torch.state",torchOn?"on":"off");
     break;}
    case "bright":{
     int bp=50;
     try{bp=Math.max(1,Math.min(100,Integer.parseInt(arg.replaceAll("[^0-9]",""))));}
     catch(Exception ignored){}
     int prior=uiBrightness();
     if(recordUndo&&prior>0)undoStack.push("bright","bright",prior+"");
     final int want=bp;
     final java.util.concurrent.CountDownLatch latch=
      new java.util.concurrent.CountDownLatch(1);
     runOnUiThread(()->{WindowManager.LayoutParams lp=getWindow().getAttributes();
      lp.screenBrightness=want/100f;getWindow().setAttributes(lp);
      latch.countDown();});
     latch.await(2,java.util.concurrent.TimeUnit.SECONDS);
     int back=uiBrightness();
     observed="brightness="+back;
     verdict=Agent.verifyNum(want,back,1);
     data.put("bright.percent",back+"");
     break;}
    case "volume":{
     int vp=50;
     try{vp=Math.max(0,Math.min(100,Integer.parseInt(arg.replaceAll("[^0-9]",""))));}
     catch(Exception ignored){}
     AudioManager am=(AudioManager)getSystemService(AUDIO_SERVICE);
     int max=am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
     int prior=max>0?Math.round(100f*am.getStreamVolume(
      AudioManager.STREAM_MUSIC)/max):-1;
     if(recordUndo&&prior>=0)undoStack.push("volume","volume",prior+"");
     am.setStreamVolume(AudioManager.STREAM_MUSIC,
      Math.round(vp/100f*max),0);
     int back=max>0?Math.round(100f*am.getStreamVolume(
      AudioManager.STREAM_MUSIC)/max):-1;
     observed="volume="+back;
     // stream steps are coarse on a watch: one step of tolerance
     verdict=Agent.verifyNum(vp,back,max>0?100.0/max+1:1);
     data.put("volume.percent",back+"");
     break;}
    case "open":{
     String panel=arg.trim().toLowerCase(Locale.ROOT);
     String act=null;
     switch(panel){
      case "wifi":act=android.provider.Settings.ACTION_WIFI_SETTINGS;break;
      case "bluetooth":act=android.provider.Settings.ACTION_BLUETOOTH_SETTINGS;break;
      case "display":act=android.provider.Settings.ACTION_DISPLAY_SETTINGS;break;
      case "sound":act=android.provider.Settings.ACTION_SOUND_SETTINGS;break;
      case "battery":act=android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS;break;
      case "apps":act=android.provider.Settings.ACTION_APPLICATION_SETTINGS;break;
      case "location":act=android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS;break;
      case "accessibility":act=android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS;break;
      case "date":act=android.provider.Settings.ACTION_DATE_SETTINGS;break;
     }
     if(act==null){observed="unknown panel "+panel;verdict=Agent.FAILED;}
     else{
      Intent si=new Intent(act);
      if(si.resolveActivity(getPackageManager())==null){
       observed="no settings panel "+panel;verdict=Agent.FAILED;
      }else{
       runOnUiThread(()->{try{startActivity(si);}catch(Exception ignored){}});
       observed="opened "+panel;verdict=Agent.UNVERIFIED;
       data.put("open.panel",panel);
      }
     }
     break;}
    case "wait":{
     long sec=1;
     try{sec=Math.max(0,Math.min(30,Long.parseLong(arg.replaceAll("[^0-9]",""))));}
     catch(Exception ignored){}
     long t0=now();
     while(now()-t0<sec*1000&&id==serial){
      Thread.sleep(Math.min(200,sec*1000-(now()-t0)));
     }
     long waited=(now()-t0+500)/1000;
     observed="waited="+waited+"s"+(id!=serial?" cancelled":"");
     verdict=id==serial?Agent.verifyNum(sec,waited,1):Agent.FAILED;
     break;}
    case "save":{
     int eq=arg.indexOf('=');
     if(eq<=0){observed="name=value";verdict=Agent.FAILED;break;}
     String key=arg.substring(0,eq).trim(),val=arg.substring(eq+1).trim();
     String prior=notes.apply("find",key,"");
     if(recordUndo)undoStack.push("save","save",
      key+"="+(prior.equals("not-found")?"":prior));
     if(val.isEmpty()){
      String r=notes.apply("delete",key,"");
      String back=notes.apply("find",key,"");
      observed="deleted "+key;
      verdict=r.equals("deleted")&&back.equals("not-found")
       ?Agent.VERIFIED:Agent.FAILED;
      data.put("note.saved",r);
     }else{
      String r=notes.apply("save",key,val);
      String back=notes.apply("find",key,"");
      observed="saved "+key;
      verdict=Agent.verifyText(val,back);
      data.put("note.saved",r);data.put("note.value",back);
     }
     break;}
    case "undo":{
     String[] inv=undoStack.pop();
     if(inv==null){observed="nothing to undo";verdict=Agent.FAILED;}
     else{
      StringBuilder sub=new StringBuilder();
      execAct(inv[1],inv[2],round,id,sub,data,journal,pendingAction,false);
      rep.append(sub);
      observed="undid "+inv[0];
      verdict=Agent.UNVERIFIED;
     }
     break;}
    case "node":{
     // Voice node operation through this watch's own OpenClaw
     // gateway (1.8.58): list paired nodes, or invoke one
     // declared command on a connected node and report its
     // real returned result. No node / not connected / command
     // never declared -> honest failure, nothing simulated.
     String a=arg.trim();
     if(!gwRunning()){
      observed="gateway off";verdict=Agent.FAILED;break;}
     if(a.isEmpty()||a.equals("list")){
      observed=gwServer.nodesReport();
      verdict=Agent.OBSERVED;
      data.put("node.list",observed);
      break;
     }
     String[] parts=a.split("\\s+",3);
     if(parts.length<2){
      observed="node list|<device> <command> {json}";
      verdict=Agent.FAILED;break;
     }
     Object params=null;
     if(parts.length>2&&!parts[2].trim().isEmpty()){
      try{params=Json.parse(parts[2].trim());}
      catch(Exception e){
       observed="params not json";verdict=Agent.FAILED;break;}
     }
     String r=gwServer.invokeLocal(parts[0],parts[1],params,30000);
     observed=r;
     verdict=r.startsWith("error ")?Agent.FAILED:Agent.UNVERIFIED;
     data.put("node.result",r);
     break;}
    case "relay":{
     // City emergency mesh: queue into the store-forward mesh and
     // fragment for a LoRa-class link. Queued != delivered: no
     // receipt exists, so the verdict stays unverified and the
     // frame count/airtime are the observed facts.
     String text=arg.trim();
     if(text.isEmpty()){observed="empty";verdict=Agent.FAILED;break;}
     meshLoad();
     long t=System.currentTimeMillis();
     boolean fresh=mesh.offer(new Mesh.Packet("relay",text,
      Mesh.DEFAULT_TTL,t),t);
     if(fresh)meshSave();
     byte[] bytes=text.getBytes("UTF-8");
     int frames=City.fragment(City.msgId("relay",text,t),
      City.PRIO_FAMILY,Mesh.DEFAULT_TTL,0,bytes,true).size();
     double air=frames*City.airtimeSec(City.FRAME_MAX,"LONG_FAST");
     int reps=1; // no measured channel margin here: no invented reps
     int sym=Chirp.use(bytes); // byte=CSS symbol, 3-path verified
     observed="queued frames="+frames+" symbols="+sym+"/"+bytes.length
      +" reps~"+reps+" airtime~"
      +String.format(Locale.US,"%.1f",air)+"s peers="+meshPeers()
      +(fresh?"":" duplicate");
     verdict=Agent.UNVERIFIED;
     data.put("relay.frames",frames+"");
     data.put("relay.peers",meshPeers()+"");
     break;}
    case "pulse":pendingAction[0]="pulse";
     observed="measurement started";verdict=Agent.UNVERIFIED;break;
    case "calibrate":pendingAction[0]="calibrate";
     observed="calibration started";verdict=Agent.UNVERIFIED;break;
    default:observed="unknown";verdict=Agent.FAILED;
   }
  }catch(Exception e){
   observed="error "+e.getClass().getSimpleName()
    +(e.getMessage()==null?"":" "+e.getMessage());
   verdict=Agent.FAILED;
  }
  journal.add(round,name,arg,observed,verdict);
  rep.append(name).append(arg.isEmpty()?"":" "+arg)
   .append(" -> ").append(observed)
   .append(" [").append(Agent.verdictName(verdict)).append("]\n");
  if(verdict==Agent.FAILED)rep.append(name).append(" error: ")
   .append(observed).append('\n');
 }
 void dynScreen(String intent){
  if(intent.isEmpty()||intent.length()>400){note("⚠");return;}
  boolean patch=surface.created&&surface.valid();
  A2ui.Surface base=patch?surface.copy():new A2ui.Surface();
  dynScroll=0;busy=true;dynIntent=intent;
  // Previous surface stays on screen until the new one is valid:
  // no blank flash, no size bounce.
  int id=++serial;hud.setKeepScreenOn(true);hud.invalidate();armStopListen(id);
  worker.execute(()->{
   Map<String,String> data=new HashMap<>();StringBuilder report=new StringBuilder();
   String[] pendingAction={null};
   ArrayList<String> toolsUsed=new ArrayList<>();
   try{
    boolean black=emergency(); // snapshot: one request, one mode
    boolean api=Decide.gptApplies(black,gptReady());
    if(!api&&q==null)q=load();
    if(id!=serial)return;
    if(q!=null)q.stop=false;
    Intent bat=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    int lvl=bat==null?100:bat.getIntExtra(BatteryManager.EXTRA_LEVEL,100);
    int scale=bat==null?100:bat.getIntExtra(BatteryManager.EXTRA_SCALE,100);
    int pct=scale>0?lvl*100/scale:100;
    int temp=bat==null?250:bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,250);
    if(!lowPower&&(pct<25||temp>400))lowPower=true;
    else if(lowPower&&pct>=28&&temp<=380)lowPower=false;
    // SAT policy decides the execution configuration for this request.
    satPolicy=Sat.policy(pct,temp,false,true,black);
    if(q!=null)q.threads=satPolicy[3]?2:1;
    String hint=Skills.hint(pref.getString("skills",""),intent);
    // Agent loop: act -> observe -> verify -> decide. Every round's
    // journal (observed results + verdicts) goes back to the model,
    // which chooses the next step itself or stops with !none when
    // the goal is actually done. Action-only rounds continue too:
    // a manipulation is not finished until its result is observed.
    ArrayList<String[]> toolList=new ArrayList<>();
    java.util.HashMap<String,Integer> toolCounts=new java.util.HashMap<>();
    Agent.Journal journal=new Agent.Journal();
    int fetchN=0;
    int maxRounds=Agent.maxRounds(api,lowPower);
    for(int round=0;round<maxRounds;round++){
    // Decide round 0, BLACK MODE ONLY: rerank candidates for the
    // local model, or skip its generated tool phase entirely when
    // a confident arg-free chunk (one decision = whole tool
    // phase) routes local. Normal mode: GPT prompt untouched.
    String decideHint="";String decidePhase=null;
    if(round==0&&Decide.applies(black)){
     Decide.Head dh=toolHead();double[] dp=dh.probs(intent);
     int db=dh.argmax(dp);String did=dh.cands.get(db).id;
     int dr=Decide.route(dp[db],Decide.Head.margin(dp),
      dh.cands.get(db).risk,dh.cands.get(db).samples(),api);
     data.put("decide.tool",did);
     data.put("decide.p",String.format(Locale.US,"%.2f",dp[db]));
     data.put("decide.route",Decide.routeName(dr));
     report.append("decide tool=").append(did).append(" p=")
      .append(String.format(Locale.US,"%.2f",dp[db]))
      .append(" route=").append(Decide.routeName(dr))
      .append(" entropy=")
      .append(String.format(Locale.US,"%.2f",Decide.Head.entropy(dp)))
      .append("\n");
     if(dr==Decide.SELF&&decideArgFree(did))
      decidePhase=did.equals("none")?"!none":"!"+did;
     else if(dh.samples()>=3)
      decideHint="\ndecide rerank (candidates only, compose the "
       +"argument yourself, ignore if wrong): "+decideTop(dh,dp,3);
    }
    String toolUser=intent+(hint==null?"":"\n"+hint)+decideHint
     +(round==0?"":"\njournal so far:\n"+journal.lines()
       +"data so far:\n"+report
       +"\nDecide the next step from these observations: request "
       +"more tools, fix a failed step another way, or output !none "
       +"only when the goal is done.");
    String phase1=decidePhase!=null?decidePhase
     :genGpt(Dyn.toolPrompt(),toolUser,220);
    if(phase1==null&&api)phase1=genGpt(Dyn.toolPrompt(),toolUser,220); // transient failure: retry tool phase once
    if(phase1==null&&api)phase1="!none"; // GPT mode: screen phase retries; never load local
    android.util.Log.i("DoIt","tool phase: "+phase1);
    if(phase1==null){
     if(q==null)q=load();
     String[] out={""};
     q.gen(Dyn.toolPrompt(),toolUser,90,z->{if(!z.isEmpty())out[0]=z;});
     phase1=out[0];
    }
    if(id!=serial)return;
    // Independent network tools run as parallel bots on virtual CPU
    // lanes when the SAT policy allows; each bot writes its own
    // data/report buffers, merged back in submission order. Local
    // side-effect tools stay serial in the same order.
    toolList=Dyn.tools(phase1);
    // Repeat guard: the same step may legitimately repeat across
    // rounds (act, wait, act again), but not endlessly.
    toolList.removeIf(t->{
     String k=t[0]+"\n"+t[1];
     int c=toolCounts.getOrDefault(k,0)+1;toolCounts.put(k,c);
     return c>3;});
    ArrayList<String> botNames=new ArrayList<>();
    ArrayList<Bots.Job> botJobs=new ArrayList<>();
    ArrayList<Map<String,String>> botData=new ArrayList<>();
    ArrayList<StringBuilder> botReport=new ArrayList<>();
    ArrayList<Integer> botIndex=new ArrayList<>();
    StringBuilder[] reports=new StringBuilder[toolList.size()];
    for(int i=0;i<toolList.size();i++){
     String[] t=toolList.get(i);toolsUsed.add(t[0]);reports[i]=new StringBuilder();
     if(t[0].equals("fetch")||t[0].equals("web")||t[0].equals("image")||t[0].equals("map")){
      final String name=t[0],arg=t[1];
      final String key=name.equals("fetch")?(++fetchN==1?"fetch":"fetch"+fetchN):name;
      Map<String,String> bd=new HashMap<>();StringBuilder br=new StringBuilder();
      botNames.add(name);botData.add(bd);botReport.add(br);botIndex.add(i);
      botJobs.add(()->{
       if(name.equals("fetch"))Dyn.fetch(arg,bd,br,key);
       else if(name.equals("web"))Dyn.web(arg,bd,br);
       else if(name.equals("image"))Dyn.image(arg,bd,br);
       else Dyn.map(arg,bd,br);
      });
     }
    }
    bots.runAll(botNames,botJobs,satPolicy[3],governor().maxParallel);
    for(int k=0;k<botNames.size();k++){
     data.putAll(botData.get(k));
     reports[botIndex.get(k)].append(botReport.get(k));
     String br=botReport.get(k).toString();
     boolean failed=br.contains(" error");
     journal.add(round,botNames.get(k),
      toolList.get(botIndex.get(k))[1],
      failed?"error":"data",failed?Agent.FAILED:Agent.OBSERVED);
    }
    for(int i=0;i<toolList.size();i++){
     String[] t=toolList.get(i);
     if(Agent.isAct(t[0])){
      execAct(t[0],t[1],round,id,reports[i],data,journal,pendingAction,true);
     }else switch(t[0]){
      case "fetch":case "web":case "image":case "map":break; // ran as bots above
      case "device":reports[i].append(deviceReport(data));
       journal.add(round,"device","","state",Agent.OBSERVED);break;
      case "find":{
       try{
        String r=notes.apply("find",t[1],"");
        reports[i].append("find ").append(t[1]).append(": ").append(r).append("\n");
        data.put("note.value",r);
        journal.add(round,"find",t[1],
         r.equals("not-found")?"not-found":"value",
         r.equals("not-found")?Agent.FAILED:Agent.OBSERVED);
       }catch(Exception e){
        reports[i].append("find error\n");
        journal.add(round,"find",t[1],"error",Agent.FAILED);
       }
       break;}
      case "signal":{
       // Donguk's equivalence, one call: text bytes -> CSS symbols
       // (N=256), verified plain + carrier-shifted + OFDM grid.
       // Empty argument self-checks all 256 symbols.
       String r=Chirp.report(t[1].trim().getBytes("UTF-8"));
       reports[i].append(r).append("\n");
       data.put("signal.report",r);
       journal.add(round,"signal",t[1],"computed",Agent.OBSERVED);
       break;}
      case "recall":{
       java.util.List<String[]> docs=notes.corpus();
       java.util.List<Integer> hits=Rag.rank(t[1],docs,3);
       if(hits.isEmpty()){
        reports[i].append("recall: no saved match (corpus=")
         .append(docs.size()).append(")\n");
        journal.add(round,"recall",t[1],"no-match",Agent.FAILED);
       }else{
        StringBuilder rb=new StringBuilder();
        for(int h:hits)rb.append(docs.get(h)[0]).append(": ")
         .append(docs.get(h)[1]).append("\n");
        reports[i].append(rb);data.put("recall.text",rb.toString().trim());
        journal.add(round,"recall",t[1],"hits="+hits.size(),Agent.OBSERVED);
       }
       break;}
     }
     report.append(reports[i]);
     if(id!=serial)return;
    }
    // Live progress: real step verdicts as symbols, no fixed wording.
    if(journal.anyAct()){
     final String flash=journal.flash();
     runOnUiThread(()->{if(id==serial)note(flash);});
    }
    if(!bots.bots.isEmpty())report.append(bots.report());
    if(!Agent.shouldContinue(round,maxRounds,toolList.size(),api))break;
    } // agent rounds
    if(!journal.steps.isEmpty()){
     report.append(journal.summary()).append("\n");
     data.put("agent.steps",journal.stepsItems());
     data.put("agent.summary",journal.summary());
    }
    android.util.Log.i("DoIt","tool report: "+report);
    // Every requested tool failed and produced no data: hand the
    // real errors back to the model to resolve another way itself,
    // before showing the wearer a dead end.
    if(api&&journal.anyFailed()&&journal.count(Agent.VERIFIED)==0
       &&journal.count(Agent.OBSERVED)==0&&data.size()<=2
       &&resolveProblem(intent,report.toString(),"tool"))return;
    data.put("device.mode",modeState());
    LinkedHashMap<String,Object> model=A2ui.dataModel(data);
    String facts=report.length()==0?"(no tool data)"
     :spillReport(report.toString(),governor().spillBytes);
    String bindPaths=model.isEmpty()?"":"\nbind paths: "+String.join(" ",A2ui.paths(model,""));
    StringBuilder prevB=new StringBuilder();
    if(patch){
     prevB.append("\ncurrent:");
     for(String cid:base.order){
      Map<String,Object> c=base.comps.get(cid);
      prevB.append(' ').append(cid).append(':')
       .append(c==null?"?":Json.str(c.get("component")));
     }
     prevB.append("\nOutput an updateComponents/updateDataModel patch only.");
     prevB.append(sessionContext(base));
    }
    String prev=prevB.toString();
    String allowed=intent+"\n"+facts+"\n"+String.join(" ",data.values())
     +"\n"+prev;
    // Number guard grounds claims in fetched/measured data. With no
    // data tool in play the screen is model-created content (rules,
    // state, calculation), where its numbers are the creation itself.
    boolean guardTmp=false;
    for(String t:toolsUsed)if(t.equals("fetch")||t.equals("web")
     ||t.equals("image")||t.equals("map")||t.equals("device")
     ||t.equals("find"))guardTmp=true;
    final boolean guardNumbers=guardTmp;
    int used=0;
    A2ui.Surface built=null;String err="";String screenProse="";
    for(int attempt=0;attempt<2;attempt++){
     String compHint="";
     if(Decide.applies(black)&&compHead().samples()>=3){
      double[] cp=compHead().probs(intent);
      compHint="\ndecide rerank components (candidates only): "
       +decideTop(compHead(),cp,3);
     }
     String user=(attempt==0?"":"error: "+err+"\n")
      +"request: "+intent+"\ndata:\n"+facts+bindPaths+prev+compHint
      +(attempt==0?"":"\nOutput A2UI JSON only.");
     String schema=api?A2UI_SCHEMA:A2UI_SCHEMA
      +"\nLocal speaking agent: first line is one short Korean "
      +"sentence Jelly speaks aloud, then the A2UI JSON object. "
      +"The sentence is yours, from the data only.";
     String out=genGpt(schema,user,900);
     if(out==null&&api){err="E_API";built=null;continue;}
     if(out==null){
      if(q==null)q=load();
      // CTX budget: shrink facts by lines until schema+tail+cap fits.
      String f=facts;
      while(q.encode(schema).size()+q.encode(user).size()+280>Q.CTX-4
          &&f.length()>40){
       int cut=f.lastIndexOf('\n',f.length()-2);
       f=cut>40?f.substring(0,cut+1):f.substring(0,f.length()/2);
       user=(attempt==0?"":"error: "+err+"\n")
        +"request: "+intent+"\ndata:\n"+f+bindPaths+prev+compHint
        +(attempt==0?"":"\nOutput A2UI JSON only.");
      }
      String[] buf={""};
      used+=q.gen(schema,user,attempt==0?260:220,z->{
       if(z.isEmpty()||id!=serial)return;buf[0]=z;
       A2ui.Surface part=buildSurface(base,z,model);
       if(part!=null&&part.valid()
        &&(!guardNumbers||part.inventedNumbers(allowed).isEmpty()))
        runOnUiThread(()->{if(id==serial){surface=part;hud.invalidate();}});
      });
      out=buf[0];
     }
     if(id!=serial)return;
     built=buildSurface(base,out,model);
     screenProse=A2ui.prose(out);
     if(built!=null&&!built.prose.isEmpty())
      screenProse=(screenProse.isEmpty()?"":screenProse+" ")+built.prose;
     if(built!=null&&built.valid()){
      ArrayList<String> bad=guardNumbers
       ?built.inventedNumbers(allowed):new ArrayList<>();
      if(bad.isEmpty()){
       // Visual data fetched but not shown = the request stops
       // halfway (photo asked, search button shown). Retry once.
       boolean hasImage=false,hasMap=false;
       for(String cid:built.order){Map<String,Object> cc=built.comps.get(cid);
        String ty=cc==null?null:Json.str(cc.get("component"));
        if("Image".equals(ty))hasImage=true;
        if("Map".equals(ty))hasMap=true;}
       if(attempt==0&&data.containsKey("image.url")&&!hasImage){
        err="image data present: include an Image component bound to /image/url";continue;}
       if(attempt==0&&!built.visual()){
        err="text-only screen: compose a visual workspace (chart/map/image/table/progress/steps/button grid/slider) from the data, text only as short labels";continue;}
       if(attempt==0&&data.containsKey("map.lat")&&!hasMap){
        err="map data present: include a Map component bound to /map/lat and /map/lng";continue;}
       break;
      }
      err="invented numbers: "+String.join(" ",bad);
      if(attempt==1)built.scrubNumbers(allowed);
     }else{
      err=built==null?"E_JSON":String.join("; ",built.errors);
      if(err.isEmpty())err="E_EMPTY";
      if(err.length()>120)err=err.substring(0,120);
     }
    }
    boolean ok=built!=null&&built.valid();
    // No app-composed fallback screen: on generation failure the
    // previous surface (or home characters) stays, symbol only.
    A2ui.Surface done=ok?built:base;
    // Skill-spec gate: only a valid, number-clean surface is accumulated.
    StringBuilder comps=new StringBuilder();
    if(ok)for(String cid:done.order){
     Map<String,Object> c=done.comps.get(cid);
     if(c!=null)comps.append(Json.str(c.get("component"))).append(' ');
    }
    pref.edit().putString("skills",Skills.record(
     pref.getString("skills",""),intent,
     String.join(",",toolsUsed),comps.toString().trim(),ok)).apply();
    // Distill this outcome into the decision heads, BLACK MODE
    // ONLY: local tools that ran, primary component that rendered,
    // failed steps as negative labels. Normal GPT turns teach
    // Decide nothing. Verified outcome only, never a guess.
    if(Decide.applies(black))try{
     Decide.Head dh=toolHead();
     if(toolsUsed.isEmpty())dh.learn(intent,"none",ok);
     else for(String t:new LinkedHashSet<>(toolsUsed))
      dh.learn(intent,t,ok);
     for(Agent.Step st:journal.steps)
      if(st.verdict==Agent.FAILED)dh.learn(intent,st.name,false);
     if(ok)for(String cid:done.order){
      Map<String,Object> c=done.comps.get(cid);
      String ty=c==null?null:Json.str(c.get("component"));
      if(ty!=null&&!ty.equals("Column")&&!ty.equals("Row")){
       compHead().learn(intent,ty,true);break;}
     }
     decideSave();
    }catch(Exception ignored){}
    final int tokens=used;
    // Screen generation failed after retries: the model resolves
    // it another way itself; ⚠ only if it cannot.
    boolean resolved=!ok&&api&&resolveProblem(intent,facts,err);
    final String said=ok?screenProse:"";
    if(gwChatLatch!=null){
     String sum=ok?surfaceSummary(done):"";
     gwChatReply=(said.isEmpty()?"":said+"\n")+sum;
    }
    if(ok){
     sessionAdd(intent);
     String sum=surfaceSummary(done);
     if(!sum.isEmpty())sessionAdd("screen: "+sum);
    }
    runOnUiThread(()->{if(id==serial){surface=done;dynScroll=0;add(tokens);if(!ok&&!resolved)note("⚠");
     if(!said.isEmpty())say(said,"");
     else if(ok&&(talkMode()||emergency())){
      String sum=surfaceSummary(done);
      if(!sum.isEmpty())speak(sum);
      else voice();
     }
     hud.invalidate();
     if("pulse".equals(pendingAction[0]))startPulse();
     else if("calibrate".equals(pendingAction[0]))calibration();}});
   }catch(Throwable t){
    runOnUiThread(()->{if(id==serial){note("⚠");hud.invalidate();}});
   }finally{
    CountDownLatch gl=gwChatLatch;
    if(gl!=null)gl.countDown();
    runOnUiThread(()->{if(id==serial){busy=false;hud.setKeepScreenOn(false);touchActivity();hud.invalidate();}});
   }
  });
 }
 // Apply model messages onto a copy of the base surf, then merge real
 // tool data through updateDataModel so bound values are the measured ones,
 // whatever the model put in its own dataModel.
 A2ui.Surface buildSurface(A2ui.Surface base,String modelOut,LinkedHashMap<String,Object> model){
  ArrayList<Map<String,Object>> msgs=A2ui.extract(modelOut);
  if(msgs.isEmpty())return null;
  A2ui.Surface s=base.copy();
  for(Map<String,Object> m:msgs){
   if(m.containsKey("createSurface")&&s.created){
    Map<String,Object> del=new LinkedHashMap<>();
    Map<String,Object> body=new LinkedHashMap<>();
    body.put("surfaceId",s.surfaceId);del.put("deleteSurface",body);
    s.apply(del);
   }
   s.apply(m);
  }
  if(s.created){
   for(Map.Entry<String,Object> e:model.entrySet()){
    Map<String,Object> upd=new LinkedHashMap<>();
    Map<String,Object> body=new LinkedHashMap<>();
    body.put("surfaceId",s.surfaceId);body.put("path","/"+e.getKey());
    body.put("value",e.getValue());upd.put("updateDataModel",body);
    s.apply(upd);
   }
  }
  s.sanitizeRaw();
  s.repair();
  s.pruneEmpty();
  return s;
 }
 class HUD extends View{
  Paint p=new Paint(3);Canvas c;float density,dx,dy,lx,ly,pinch;long touch,lastJellyTap;boolean held,dragBody;
  Runnable dotHold;
  String rowsFor=null;ArrayList<String> rowsCache=null;
  final Path bodyPath=new Path();
  Body body=new Body(new Body.Pen(){
   public void poly(float[] xy,int n,int color){
    bodyPath.reset();bodyPath.moveTo(xy[0],xy[1]);
    for(int i=1;i<n;i++)bodyPath.lineTo(xy[i*2],xy[i*2+1]);
    bodyPath.close();
    p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(color);
    c.drawPath(bodyPath,p);
   }
   public void dot(float x,float y,float r,int color){
    p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(color);
    c.drawCircle(x,y,r,p);
   }
   public void seg(float x,float y,float u,float v,int color,float w){
    p.setStyle(Paint.Style.STROKE);p.setShader(null);p.setColor(color);
    p.setStrokeWidth(w);c.drawLine(x,y,u,v,p);
   }
  });
  HUD(){super(Main.this);
   try{body.load(getAssets().open("body.bin"));}
   catch(Exception e){android.util.Log.w("DoIt","body asset "+e.getMessage());}
  }
  // Type scale (400-unit round face, 1.8.23): clock 26, h1 22,
  // h2 20, h3 17, body 15, caption 12, button 15, stat 19/14.
  // One step down from 1.8.22 across the board: short model text
  // no longer fills the face. Bold from h3 up, never body.
  void font(int sz){p.setTextSize(sz);p.setLetterSpacing(sz<=13?.04f:0f);
   p.setTypeface(sz>=15?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);}
  void label(String s,float x,float y,int sz,int color){
   p.setStyle(Paint.Style.FILL);p.setTextAlign(Paint.Align.CENTER);p.setColor(color);font(sz);c.drawText(s,x,y,p);
  }
  // One-line text never suddenly grows or clips: shrink to fit the
  // box first, then ellipsize at the minimum size. Measuring and
  // drawing always use the same font (the old wrap measured regular
  // and drew bold, so long titles overflowed their card).
  int fitSize(String text,int base,int min,float maxW){
   for(int sz=base;sz>min;sz--){font(sz);if(p.measureText(text)<=maxW)return sz;}
   return min;
  }
  String ellipsize(String text,int sz,float maxW){
   font(sz);if(p.measureText(text)<=maxW)return text;
   String t=text;
   while(t.length()>1&&p.measureText(t+"…")>maxW)t=t.substring(0,t.length()-1);
   return t+"…";
  }
  void fitLabel(String text,float x,float y,int base,int min,float maxW,int color){
   int sz=fitSize(text,base,min,maxW);label(ellipsize(text,sz,maxW),x,y,sz,color);
  }
  void fitLeft(String text,float x,float y,int base,int min,float maxW,int color){
   int sz=fitSize(text,base,min,maxW);leftText(ellipsize(text,sz,maxW),x,y,sz,color);
  }
  void fitRight(String text,float x,float y,int base,int min,float maxW,int color){
   int sz=fitSize(text,base,min,maxW);rightText(ellipsize(text,sz,maxW),x,y,sz,color);
  }
  void line(float x,float y,float u,float v,int color,float w){p.setStyle(Paint.Style.STROKE);p.setShader(null);p.setStrokeCap(Paint.Cap.ROUND);p.setColor(color);p.setStrokeWidth(w);c.drawLine(x,y,u,v,p);}
  void arc(float r,float a,float b,int color,float w){
   p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(w);p.setColor(color);c.drawArc(-r,-r,r,r,a,b,false,p);
  }
  String fmt(float f){if(!Float.isFinite(f))return "-";long t=Math.round(f*10f);long a=Math.abs(t);return (t<0?"-":"")+(a/10)+"."+(a%10);}
  void trace(float x,float y,float w,float h){
   float prev=y;
   for(int i=0;i<90;i++){
    float yy=y-min(1,graph[(cursor+i)%90]/8)*h;
    if(i>0)line(x+(i-1)*w/89,prev,x+i*w/89,yy,teal,1.6f);prev=yy;
   }
  }
  // Grok Bot style character: flat vivid solid blob, white capsule
  // eyes, no gradient/mouth. Mood = color + eye shape, always moving.
  final int[] MOODC={teal,blue,purple,orange,red,purple,blue,red}; // sleepy purple: visible on black and off-white
  int mood(){
   if(listen||hearing)return Emo.LISTEN;
   if(speaking)return Emo.EXCITED;
   if(busy)return Emo.THINK;
   if(deadline>0&&deadline-now()<60000)return Emo.ALERT;
   if(idle)return Emo.SLEEPY;
   if(!bubbleText.isEmpty()&&now()<bubbleUntil)return Emo.CURIOUS;
   return Emo.CALM;
  }
  // Emotion transition state (Jelly only): face blends over 450ms.
  int emoPrev=Emo.CALM,emoCur=Emo.CALM;long emoSince;
  float gazeTx,gazeTy;long gazeUntil;
  // Character colours change at random: every ~5s each character
  // picks a new vivid palette colour (seeded hash, so no two bots
  // sync) and blends to it over 0.7s. State moods (listening /
  // thinking / alert / sleepy) keep their colour; calm and happy
  // Jelly is the random one.
  int paletteAt(int seed,long slot){
   long h=(slot+1)*2654435761L^(seed*40503L);
   h^=h>>>13;h*=0x5bd1e995L;h^=h>>>15;
   int[] soft={0,1,2,5}; // teal/purple/blue/orange at rest
  return BLOB[soft[(int)Math.floorMod(h,soft.length)]];
  }
  int randomColor(int seed){
   long period=5200,slot=now()/period;float f=(now()%period)/700f;
   int cur=paletteAt(seed,slot);
   if(f>=1||slot==0)return cur;
   int prev=paletteAt(seed,slot-1);
   float k=f*f*(3-2*f);
   int r=(int)(((prev>>16)&255)*(1-k)+((cur>>16)&255)*k);
   int g=(int)(((prev>>8)&255)*(1-k)+((cur>>8)&255)*k);
   int b=(int)((prev&255)*(1-k)+(cur&255)*k);
   return 0xff000000|(r<<16)|(g<<8)|b;
  }
  void jelly(float cx,float cy,float s){jelly(cx,cy,s,mood());}
  // Serious surfaces: same silhouette, monochrome, still. No
  // random colour, hop, sway or mood theatre off the main screen.
  void seriousMark(float cx,float cy,float s){
   blob(cx,cy,s,ink,Emo.CALM,99);
  }
  int jellyColor(){int m=mood();
   return (m==0||m==3||m==6||m==7)?randomColor(7):MOODC[max(0,min(7,m))];}
  void jelly(float cx,float cy,float s,int mood){
   int col=(mood==0||mood==3||mood==6||mood==7)
    ?randomColor(7):MOODC[max(0,min(7,mood))];
   blob(cx,cy,s,col,mood,3); // fixed seed: same character, changing face
  }
  // Main-screen bots at play: each wanders its own little orbit,
  // hops now and then, tilts as it moves, and changes colour at
  // random on its own clock. Positions stay inside the round face
  // and clear of Jelly in the centre.
  void playBot(float cx,float cy,float s,int seed){
   double t=now()/1000.0;
   float ox=(float)(sin(t*.53+seed)*9+sin(t*1.31+seed*2.7)*4);
   float oy=(float)(cos(t*.71+seed*1.3)*7);
   float vel=(float)(cos(t*.53+seed)*8.5+cos(t*1.31+seed*2.7)*7.9);
   float phase=(float)((t*0.42+seed*0.37)%1.0);
   float[] hp=Emo.hopPhysics(phase);
   oy-=hp[0]*8;
   // Bots live their own little emotional life: curious glances,
   // happy at hop peak, excited now and then, sleepy when idle.
   long slot=(now()/7000+seed)%5;
   int md=idle?Emo.SLEEPY:hp[0]>.75?Emo.HAPPY
    :slot==0?Emo.CURIOUS:slot==3?Emo.EXCITED:Emo.CALM;
   c.save();c.rotate((float)(sin(t*.9+seed)*3)+vel*.25f,cx+ox,cy+oy);
   blob(cx+ox,cy+oy,s,randomColor(seed),md,seed);
   c.restore();
  }
  void blob(float cx,float cy,float s,int color,int mood,int seed){
   double t=now()/1000.0+seed;
   // Emotion parameters, blended on Jelly mood transitions.
   Emo.P ep;
   if(seed==3){
    if(mood!=emoCur){emoPrev=emoCur;emoCur=mood;emoSince=now();}
    float k=Emo.smooth((now()-emoSince)/450f);
    ep=Emo.blend(Emo.of(emoPrev),Emo.of(emoCur),k);
   }else ep=Emo.of(mood);
   float breathe=seed==99?0:(float)sin(t*ep.breathHz*2*PI);
   float sqx=1+ep.breathAmp*breathe+min(.08f,motion*.012f);
   float sqy=1-ep.breathAmp*1.1f*breathe;
   float bob=seed==99?0:-.05f*s*(.5f+.5f*(float)sin(t*ep.breathHz*2*PI+.6));
   if(ep.hop>0){
    float phase=(float)((t*(0.55+0.35*ep.hop))%1.0);
    float[] hp=Emo.hopPhysics(phase);
    bob-=hp[0]*22*s*ep.hop;sqy*=hp[1];sqx/=max(.8f,hp[1]);
   }
   if(mood==Emo.SLEEPY)bob+=.06f*s*(float)sin(t*1.9); // head nod
   if(mood==Emo.ALERT)cx+=(float)sin(now()/28.0)*1.6f*s; // tense shake
   float w=92*s*sqx,h=94*s*sqy;
   p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(blobShadow);
   float shw=44*s*(1+bob/(s*10));
   c.drawOval(cx-shw,cy+88*s,cx+shw,cy+98*s,p);
   c.save();
   float nod=mood==Emo.SLEEPY?(float)sin(t*1.9)*3:0;
   c.rotate(ep.lean+nod,cx,cy+bob);
   // Grok Bot blob outline: asymmetric silhouette (Emo.blobR),
   // flat solid fill, smooth closed curve -- never a circle.
   int N=48;float[] bx=new float[N],by=new float[N];
   for(int i=0;i<N;i++){
    double a=i*2*PI/N,wob=Emo.blobR(a,seed);
    bx[i]=cx+(float)(cos(a)*w*wob);by[i]=cy+bob+(float)(sin(a)*h*wob);
   }
   Path bp=new Path();bp.moveTo(bx[0],by[0]);
   for(int i=0;i<N;i++){ // Catmull-Rom -> cubic Bezier
    int i0=(i+N-1)%N,i1=i,i2=(i+1)%N,i3=(i+2)%N;
    bp.cubicTo(bx[i1]+(bx[i2]-bx[i0])/6,by[i1]+(by[i2]-by[i0])/6,
     bx[i2]-(bx[i3]-bx[i1])/6,by[i2]-(by[i3]-by[i1])/6,bx[i2],by[i2]);
   }
   bp.close();p.setColor(color);c.drawPath(bp,p);
   // gaze: saccade fixations, or look at the wearer's touch
   float[] sac=seed==99?new float[]{0,0}:Emo.saccade(seed,now());
   float gazeX=sac[0]*ep.gazeAmp*s,gazeY=sac[1]*ep.gazeAmp*.45f*s;
   if(seed==3&&now()<gazeUntil){
    gazeX=gazeTx*13*s;gazeY=gazeTy*7*s;
   }
   if(mood==Emo.THINK){gazeX=7*s;gazeY=-8*s;} // eyes up-side, thinking
   float blink=seed==99?0:Emo.blink(mood,seed,now());
   float wink=seed==99?0:Emo.wink(mood,seed,now());
   float ey=cy+bob-8*s+gazeY,ex=30*s*sqx;
   p.setColor(seed==99&&darkTheme?bg:eyeWhite);
   for(int sgn=-1;sgn<=1;sgn+=2){
    float eh=ep.eyeH*s,ew=ep.eyeW*s;
    if(mood==Emo.CURIOUS)eh*=sgn<0?1.18f:0.88f; // one eye wider
    float close=blink;
    if(wink!=0&&(wink<0)==(sgn<0))close=max(close,abs(wink));
    eh*=max(.06f,1-close*.94f);
    float exx=cx+sgn*ex+gazeX;
    c.save();c.rotate(ep.tilt+ep.brow*sgn,exx,ey);
    c.drawRoundRect(exx-ew/2,ey-eh/2,exx+ew/2,ey+eh/2,ew/2,ew/2,p);
    c.restore();
   }
   // Grok Bot face: capsule eyes only, no mouth/cheeks.
   c.restore();
   // listening: sound arcs pulsing beside the head
   if(mood==Emo.LISTEN&&s>.4f){
    p.setStyle(Paint.Style.STROKE);p.setColor(blue);
    for(int i=0;i<2;i++){
     float rr=(108+i*20)*s;
     float a=0.35f+0.3f*(float)sin(now()/240.0-i*1.2);
     p.setColor(((int)(max(0,a)*255)<<24)|0x1e8cff);
     p.setStrokeWidth(4*s);
     c.drawArc(cx-rr,cy+bob-rr,cx+rr,cy+bob+rr,-38,76,false,p);
     c.drawArc(cx-rr,cy+bob-rr,cx+rr,cy+bob+rr,142,76,false,p);
    }
   }
   // thinking: three dots orbiting above the head
   if(mood==Emo.THINK&&s>.4f){
    p.setStyle(Paint.Style.FILL);
    for(int i=0;i<3;i++){
     double a=t*2.4+i*2*PI/3;
     float dx=cx+(float)cos(a)*46*s,dy=cy+bob-104*s+(float)sin(a)*10*s;
     p.setColor(i==0?purple:i==1?blue:teal);
     c.drawCircle(dx,dy,(5+2*(float)sin(a*2))*s,p);
    }
   }
  }
  protected void onDraw(Canvas canvas){
   c=canvas;density=min(getWidth(),getHeight())/400f;
   if(torchOn){c.drawColor(0xffffffff);return;}
   boolean em=emergency();applyTheme(em);
   c.drawColor(bg); // emergency bg is true black, dynamic screen included
   c.save();c.translate(getWidth()/2f,getHeight()/2f);c.scale(density,density);
   int bat=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
   // Reference UI (fixed): plain off-ink, no ring/ticks around the edge.
   long minute=System.currentTimeMillis()/60000;
   if(minute!=clockMinute){clockMinute=minute;clockText=android.text.format.DateFormat.format("HH:mm",System.currentTimeMillis()).toString();}
   // Always-on status: time, battery + ETA, model/API state. Nothing else
   // is fixed; the centre is the model-generated surface.
   label(clockText,0,-152,27,ink);
   {String eta=batteryEta(bat);label(eta.isEmpty()?bat+"%":bat+"% · "+eta,0,-131,12,muted);}
   // state as dots only, no small print: model (teal=ready), GPT
   // (blue=signed in), gateway server (purple=on, filled brighter with a phone)
   p.setStyle(Paint.Style.FILL);p.setShader(null);
   boolean gw=gwEnabled();
   p.setColor("✓".equals(modelState)?teal:orange);
   c.drawCircle(gw?-20:-12,-114,3.8f,p);
   p.setColor(gptReady()?blue:tick);
   c.drawCircle(gw?0:12,-114,3.8f,p);
   if(gw){p.setColor(gwRunning()&&gwServer.clientCount()>0?purple:tick);c.drawCircle(20,-114,3.8f,p);}
   if(extracting)label(modelState,0,-91,11,muted);
   if(pulse!=null){pulse.draw(this);jelly(0,160,0.26f);}
   else if(surface.created&&!surface.comps.isEmpty()){a2uiDraw();jelly(0,160,0.26f);}
   else if(em){
    // Emergency: black screen, Jelly stays, essentials only.
    label("SOS",0,-88,17,red);
    line(-54,-72,54,-72,hairline,1);
    seriousMark(0,28,0.56f);
    label(emGpsText(),0,128,13,ink);
    label("● "+(gwRunning()?gwServer.clientCount():0)+"  ◆ "+meshPeers(),0,152,13,muted);
    label("#"+sosSeq+" ✓"+sosAckCount()+" ↑"+sosSends,0,104,13,muted);
   }
   else{
    // Main screen is the blob characters only. The medical body is
    // not home decoration: it appears only when requested, as a
    // Body3D dynamic screen. Centre Jelly carries the live mood;
    // the surrounding bots are the agent family, always moving.
    playBot(-124,8,0.34f,11);
    playBot(124,2,0.36f,23);
    playBot(-102,114,0.32f,37);
    playBot(104,112,0.33f,41);
    // Jelly plays too: gentle sway and hop in the centre.
    {double t=now()/1000.0;
     float jx=(float)sin(t*.47)*7;
     float hop=(float)max(0,sin(t*1.55));
     jelly(jx,30-hop*hop*hop*9,0.74f);}
    // Voice is a tap on the character, silent input is a
    // long-press on the character. The visible gear (top right,
    // drawn last) opens settings; the stop button below carries
    // Jelly's current colour, never black.
   }
   // Return-to-main detection: an untouched dynamic screen for 90s
   // returns to the characters by itself (swipe/back/voice/double-tap
   // Jelly also return immediately).
   if(surface.created&&!busy&&!hearing&&now()-lastTouch>90000){
    surface=new A2ui.Surface();dynScroll=0;lastTouch=now();maybeProactive();
   }
   long sec=(deadline-now()+999)/1000;
   String msg=phase>0?(phase==1?"↓ ":"→ ")+max(1,4-(now()-cal)/1000)
    :busy?"■":extracting?modelState:now()<stamp?flash:listen?"●"
    :deadline>0?(sec<=0?"0:00":String.format(Locale.US,"%d:%02d",sec/60,sec%60)):null;
   if(!bubbleText.isEmpty()&&now()<bubbleUntil){
    // Speech bubble above Jelly with a tail; tap runs bubbleAction.
    java.util.ArrayList<String> rows=wrap(bubbleText,14,216);
    int shown=min(3,rows.size());
    float bh=shown*19+16,by=surface.created?58-bh:-84;
    p.setStyle(Paint.Style.FILL);p.setShader(null);
    p.setColor(surf);c.drawRoundRect(-108,by,108,by+bh,20,20,p);
    p.setStyle(Paint.Style.STROKE);p.setColor(hairline);p.setStrokeWidth(1);
    c.drawRoundRect(-108,by,108,by+bh,20,20,p);
    for(int i=0;i<shown;i++)leftText(rows.get(i),-94,by+22+i*19,14,ink);
   }else if(msg!=null){
    font(14);float mw=max(52,min(170,p.measureText(msg)+32));
    float pcx=0,pcy=109; // long flash: centred, above the small Jelly
    if(mw<=76&&(surface.created||pulse!=null)){pcx=-94;pcy=140;}
    else if(mw<=76)pcy=142; // main: below Jelly, between the bots
    // Grok Bot black pill badge for live state.
    p.setStyle(Paint.Style.FILL);p.setShader(null);
    p.setColor(pill);c.drawRoundRect(pcx-mw/2,pcy-16,pcx+mw/2,pcy+16,16,16,p);
    label(msg,pcx,pcy+5,14,bg);
   }
   // The one button: stop, while generating/listening. Coloured to
   // match Jelly right now (never black), white square inside.
   // Tap = cancel (voice stop-word also works).
   if(busy||hearing){
    boolean serious=surface.created||pulse!=null||emergency();
    int sc=serious?pill:jellyColor();if(!serious&&sc==pill)sc=red;
    p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(shadow);
    c.drawCircle(102,143,24,p);p.setColor(sc);c.drawCircle(102,140,24,p);
    p.setStyle(Paint.Style.STROKE);p.setColor(eyeWhite);p.setStrokeWidth(2);
    c.drawCircle(102,140,23,p);
    p.setStyle(Paint.Style.FILL);p.setColor(eyeWhite);
    c.drawRoundRect(94,132,110,148,3,3,p);
   }
   // Visible settings button (1.8.61): gear, top right, always
   // drawn (main, dynamic screen, emergency). Tap opens settings;
   // the old long-press on the status dots still works too.
   {
    // Quiet gear: muted glyph on the background, no disc.
    // Touch target stays generous (see touch handler).
    p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(muted);
    c.save();c.translate(128,-128);
    for(int i=0;i<8;i++){
     c.save();c.rotate(i*45f);
     c.drawRoundRect(-2.2f,-11f,2.2f,-6.5f,1.4f,1.4f,p);
     c.restore();
    }
    c.drawCircle(0,0,7.4f,p);
    p.setColor(bg);c.drawCircle(0,0,3.2f,p);
    c.restore();
   }
   c.restore();c=null;
   if(deadline>0&&now()>=deadline&&!timerBuzzed){timerBuzzed=true;
    try{Vibrator vb=(Vibrator)getSystemService(VIBRATOR_SERVICE);
     if(vb!=null)vb.vibrate(VibrationEffect.createWaveform(
      new long[]{0,300,150,300},-1));}catch(Exception ignored){}}
   if(deadline>0&&now()-deadline>60000)deadline=0;
   if(resumed&&!idle&&power!=null&&!power.isInteractive())enterIdle();
   if(resumed&&(!idle||deadline>0))postInvalidateDelayed(idle?1000:frameDelay());
  }
  // Interaction rects in surface coordinates: [x0,y0,x1,y1] + action payload.
  final ArrayList<float[]> actRect=new ArrayList<>();
  // Live Scene engine state: one simulation per surface, rebuilt
  // only when the model declaration changes (key = declaration JSON).
  Scene scene;String sceneKey="";float[] sceneRect;boolean sceneTouch;
  float sceneLastX,sceneLastY;long sceneLastMs;
  final ArrayList<String[]> actKind=new ArrayList<>(); // {kind, payload...}
  float dynContentH;
  int tabSel;
  ArrayList<String> wrap(String text,int sz,float width){
   ArrayList<String> rows=new ArrayList<>();font(sz);
   for(String a:text.split("\n")){
    while(!a.isEmpty()){
     int n=max(1,p.breakText(a,true,width,null));rows.add(a.substring(0,n));a=a.substring(n);
    }
   }
   if(rows.isEmpty())rows.add("");
   return rows;
  }
  void leftText(String text,float x,float y,int sz,int color){
   p.setStyle(Paint.Style.FILL);p.setTextAlign(Paint.Align.LEFT);p.setColor(color);
   font(sz);c.drawText(text,x,y,p);
  }
  void rightText(String text,float x,float y,int sz,int color){
   p.setStyle(Paint.Style.FILL);p.setTextAlign(Paint.Align.RIGHT);p.setColor(color);
   font(sz);c.drawText(text,x,y,p);
  }
  // Native A2UI renderer: catalog component kinds only. Structure, content
  // and data come entirely from the model-generated surface.
  int sceneColor(String name,int idx){
   if(name==null)return BLOB[Math.floorMod(idx,BLOB.length)];
   switch(name.trim().toLowerCase(java.util.Locale.ROOT)){
    case "teal":return teal;case "purple":return purple;
    case "blue":return blue;case "red":return red;
    case "orange":return orange;case "black":return pill;
    case "white":return eyeWhite;
    default:
     if(name.matches("#[0-9a-fA-F]{6}"))
      return 0xff000000|Integer.parseInt(name.substring(1),16);
     return BLOB[Math.floorMod(idx,BLOB.length)];
   }
  }
  int shade(int col,double f){ // f<1 darken, f>1 lighten to white
   int r=(col>>16)&255,g=(col>>8)&255,b=col&255;
   if(f<=1){r*=f;g*=f;b*=f;}else{double t=Math.min(1,f-1);
    r+=(255-r)*t;g+=(255-g)*t;b+=(255-b)*t;}
   return 0xff000000|(r<<16)|(g<<8)|b;}
  int alpha(int col,int a){return (a<<24)|(col&0xffffff);}
  boolean sceneHit(float x,float y){
   return scene!=null&&sceneRect!=null&&surface.created
    &&x-200>=sceneRect[0]&&x-200<=sceneRect[2]
    &&y-200>=sceneRect[1]&&y-200<=sceneRect[3];
  }
  double[] sceneNorm(float x,float y){
   float sw=sceneRect[2]-sceneRect[0],sh=sceneRect[3]-sceneRect[1];
   float unit=Math.min(sw,sh)/2;
   return new double[]{((x-200)-(sceneRect[0]+sw/2))/unit,
    ((y-200)-(sceneRect[1]+sh/2))/unit};
  }
  void a2uiDraw(){
   actRect.clear();actKind.clear();
   A2ui.Surface sf=surface;
   if(sf==null||!sf.created||sf.comps.isEmpty()){dynContentH=0;return;}
   // Viewport ends at y=130; the small Jelly below (centre 162,
   // top ~134) owns its own zone, so content can never slide
   // under or overlap it. Overflow scrolls inside the viewport.
   c.save();c.clipRect(-200,-94,200,130);
   float h=drawComp(sf,"root",-132,-86-dynScroll,264,0);
   dynContentH=h;
   float maxScroll=Math.max(0,h-218);
   if(dynScroll>maxScroll){ // surface shrank under a scrolled view: redraw clamped
    dynScroll=maxScroll;actRect.clear();actKind.clear();
    dynContentH=drawComp(sf,"root",-132,-86-dynScroll,264,0);
   }
   c.restore();
   if(maxScroll>0){ // quiet scroll thumb on the right chord
    float trackH=180,thumbH=max(28,trackH*218/max(218,h));
    float ty=-78+(trackH-thumbH)*(dynScroll/maxScroll);
    p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(tint);
    c.drawRoundRect(148,-78,151,102,1.5f,1.5f,p);
    p.setColor(scrollThumb);c.drawRoundRect(148,ty,151,ty+thumbH,1.5f,1.5f,p);
   }
  }
  // Draws one component at (x,y) with the given width; returns its height.
  float drawComp(A2ui.Surface sf,String id,float x,float y,float w,int depth){
   Map<String,Object> comp=sf.comps.get(id);
   if(comp==null||depth>8)return 0;
   String type=Json.str(comp.get("component"));
   if(type==null)return 0;
   switch(type){
    case "Column":case "List":{
     float cy=y;int n=0;
     for(String child:A2ui.Surface.childIds(comp)){
      if(++n>64)break;
      float hh=drawComp(sf,child,x,cy,w,depth+1);
      cy+=hh+(hh==0?0:8); // no phantom gap for missing children
     }
     return cy-y;
    }
    case "Row":{
     java.util.List<String> kids=A2ui.Surface.childIds(comp);
     if(kids.isEmpty())return 0;
     int nk=min(8,kids.size());
     float cw=w/nk,mh=0;
     for(int i=0;i<nk;i++)
      mh=max(mh,drawComp(sf,kids.get(i),x+i*cw,y,cw-4,depth+1));
     return mh+4;
    }
    case "Card":{
     String child=Json.str(comp.get("child"));
     if(child==null||sf.comps.get(child)==null||sf.emptyComp(sf.comps.get(child)))return 0;
     // measure pass (actions rolled back), then shadow+surface, then draw
     int ar=actRect.size(),ak=actKind.size();
     float inner=child==null?0:drawComp(sf,child,x+20,y+16,w-40,depth+1);
     while(actRect.size()>ar)actRect.remove(actRect.size()-1);
     while(actKind.size()>ak)actKind.remove(actKind.size()-1);
     p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(shadow);
     c.drawRoundRect(x,y+2,x+w,y+inner+30,26,26,p);
     p.setColor(surf);c.drawRoundRect(x,y,x+w,y+inner+28,26,26,p);
     if(child!=null)drawComp(sf,child,x+20,y+16,w-40,depth+1);
     p.setStyle(Paint.Style.STROKE);p.setColor(hairline);p.setStrokeWidth(1);
     c.drawRoundRect(x,y,x+w,y+inner+28,26,26,p);
     return inner+28;
    }
    case "Tabs":{
     java.util.List<Object> tabs=Json.arr(comp.get("tabs"));
     if(tabs==null||tabs.isEmpty())return 0;
     int nt=min(8,tabs.size());
     int sel=max(0,min(tabSel,nt-1));
     float tw=w/nt;
     for(int i=0;i<nt;i++){
      Map<String,Object> t=Json.obj(tabs.get(i));
      String title=t==null?"":sf.resolveString(t.get("title"));
      if(i==sel){p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(pill);
       c.drawRoundRect(x+tw*i+4,y+1,x+tw*(i+1)-4,y+25,12,12,p);}
      fitLabel(title,x+tw*i+tw/2,y+17,13,10,tw-14,i==sel?bg:muted);
      actRect.add(new float[]{x+tw*i,y,x+tw*(i+1),y+26});
      actKind.add(new String[]{"tab",String.valueOf(i)});
     }
     line(x,y+26,x+w,y+26,hairline,1);
     Map<String,Object> t=Json.obj(tabs.get(sel));
     String child=t==null?null:Json.str(t.get("child"));
     float inner=child==null?0:drawComp(sf,child,x,y+32,w,depth+1);
     return 32+inner;
    }
    case "Text":{
     if(sf.resolveString(comp.get("text")).trim().isEmpty())return 0;
     String variant=Json.str(comp.get("variant"));
     int sz="h1".equals(variant)?24:"h2".equals(variant)?20:"h3".equals(variant)?17
      :"caption".equals(variant)?12:15;
     int color="caption".equals(variant)?muted:ink;
     // Long headings step down instead of suddenly filling the
     // card: shrink until the text fits in two lines (min 15).
     String txt=sf.resolveString(comp.get("text"));
     while(sz>14&&wrap(txt,sz,w).size()>2)sz-=1;
     float cy=y;
     for(String row:wrap(txt,sz,w)){
      label(row,x+w/2,cy+sz,sz,color);cy+=Math.round(sz*1.22f);
     }
     return cy-y+2;
    }
    case "Divider":{
     line(x+10,y+6,x+w-10,y+6,hairline,1);
     return 14;
    }
    case "Stat":{
     if(sf.resolveString(comp.get("value")).trim().isEmpty())return 0;
     String lab=sf.resolveString(comp.get("label"));
     String val=sf.resolveString(comp.get("value"));
     int vsz=fitSize(val,19,12,w*.58f);
     font(vsz);float vw=p.measureText(ellipsize(val,vsz,w*.58f));
     fitLeft(lab,x,y+19,13,10,max(24,w-vw-14),muted);
     rightText(ellipsize(val,vsz,w*.58f),x+w,y+19,vsz,ink);
     return 30;
    }
    case "Chart":{
     float[] v=sf.resolveNumbers(comp.get("values"));
     if(v.length<2)return 0;
     float lo=v[0],hi=v[0];
     for(float f:v){lo=min(lo,f);hi=max(hi,f);}
     float span=max(1e-6f,hi-lo),h=44,top=y+6;
     line(x,top+h,x+w,top+h,hairline,1);
     if("bar".equals(Json.str(comp.get("kind")))){
      float bw=w/v.length;
      p.setStyle(Paint.Style.FILL);p.setColor(teal);
      for(int i=0;i<v.length;i++){
       float bh=max(2,(v[i]-lo)/span*h);
       c.drawRoundRect(x+i*bw+1,top+h-bh,x+(i+1)*bw-1,top+h,3,3,p);
      }
     }else{
      for(int g=1;g<4;g++)line(x,top+h*g/4,x+w,top+h*g/4,tint,1);
      Path area=new Path();float px=0,py=0;
      for(int i=0;i<v.length;i++){
       float xx=x+w*i/max(1,v.length-1),yy=top+h-(v[i]-lo)/span*h;
       if(i==0)area.moveTo(xx,top+h);
       area.lineTo(xx,yy);px=xx;py=yy;
      }
      area.lineTo(px,top+h);area.close();
      p.setStyle(Paint.Style.FILL);
      p.setShader(new android.graphics.LinearGradient(0,top,0,top+h,
       0x2e00bfa5,0x0000bfa5,android.graphics.Shader.TileMode.CLAMP));
      c.drawPath(area,p);p.setShader(null);
      for(int i=0;i<v.length;i++){
       float xx=x+w*i/max(1,v.length-1),yy=top+h-(v[i]-lo)/span*h;
       if(i>0)line(px,py,xx,yy,teal,2.4f);px=xx;py=yy;
      }
      p.setStyle(Paint.Style.FILL);p.setColor(teal);c.drawCircle(px,py,4.5f,p);
      p.setStyle(Paint.Style.STROKE);p.setColor(eyeWhite);p.setStrokeWidth(2);
      c.drawCircle(px,py,4.5f,p);
     }
     leftText(fmt(lo),x,top+h+16,12,muted);
     rightText(fmt(hi),x+w,top+h+16,12,muted);
     return h+24;
    }
    case "Table":{
     String rows=sf.resolveString(comp.get("rows"));
     String[] lines=rows.split("\n");float cy=y+5;
     int maxCols=0;for(String ln:lines)maxCols=max(maxCols,ln.split("\\|",-1).length);
     if(maxCols==0)return 0;
     float cw=w/maxCols;
     for(int r=0;r<min(8,lines.length);r++){
      String[] cells=lines[r].split("\\|",-1);
      if(r==0||r%2==0){p.setStyle(Paint.Style.FILL);p.setShader(null);
       p.setColor(r==0?tint:zebra);
       c.drawRoundRect(x,cy-15,x+w,cy+6,10,10,p);}
      for(int ci=0;ci<cells.length;ci++){
       String cell=cells[ci].trim();
       boolean num=cell.matches("^[+-]?[0-9][0-9,.:%°]*$");
       if(num&&r>0)fitRight(cell,x+cw*(ci+1)-8,cy,13,10,cw-12,ink);
       else fitLabel(cell,x+cw*ci+cw/2,cy,r==0?12:13,10,cw-10,r==0?muted:ink);
      }
      cy+=21;
      if(r<min(8,lines.length)-1)line(x+6,cy-15,x+w-6,cy-15,hairline,1);
     }
     return cy-y+2;
    }
    case "Steps":{
     String items=sf.resolveString(comp.get("items"));
     String[] lines=items.split("\\n");
     int total=0;for(String ln:lines){int b=ln.indexOf('|');
      if(!(b>0?ln.substring(b+1):ln).trim().isEmpty())total++;}
     total=min(6,total);if(total==0)return 0;
     // Reference UI (fixed): Steps sit on a white rounded card.
     p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(shadow);
     c.drawRoundRect(x,y+3,x+w,y+total*27+13,24,24,p);
     p.setColor(surf);c.drawRoundRect(x,y,x+w,y+total*27+10,24,24,p);
     float cy=y+10;int shown=0;
     for(String ln:lines){
      if(shown>=6)break;
      int bar=ln.indexOf('|');
      String st=bar>0?ln.substring(0,bar).trim():"next";
      String tx=bar>0?ln.substring(bar+1).trim():ln.trim();
      if(tx.isEmpty())continue;
      float cx2=x+24,cy2=cy+8;
      if(shown>0)line(cx2,cy2-20,cx2,cy2-8,hairline,2);
      p.setStyle(Paint.Style.FILL);p.setShader(null);
      p.setColor("done".equals(st)?teal:"now".equals(st)?blue:tick);
      c.drawCircle(cx2,cy2,"now".equals(st)?7:6,p);
      if("done".equals(st)){
       line(cx2-3.5f,cy2,cx2-1,cy2+3,eyeWhite,2);
       line(cx2-1,cy2+3,cx2+4,cy2-3.5f,eyeWhite,2);
      }else if("now".equals(st)){
       p.setStyle(Paint.Style.STROKE);p.setColor(blue);p.setStrokeWidth(2);
       float rr=10+3*(float)Math.sin(now()/280.0);
       c.drawCircle(cx2,cy2,rr,p);
      }
      fitLeft(tx,x+44,cy2+5,14,10,w-58,"next".equals(st)?muted:ink);
      cy+=27;shown++;
     }
     return shown==0?0:cy-y+4;
    }
    case "Progress":{
     double ratio=sf.resolveNumber(comp.get("value"),0);
     ratio=max(0,min(1,ratio));
     fitLeft(sf.resolveString(comp.get("label")),x,y+14,13,10,w,muted);
     line(x,y+26,x+w,y+26,tint,6);
     line(x,y+26,x+(float)(w*ratio),y+26,teal,5);
     return 40;
    }
    case "Button":{
     String text=sf.buttonText(comp);
     if(text.isEmpty())return 0; // never draw a blank pill
     // Reference UI (fixed): short centred black pill sized to its
     // label. In a narrow grid cell (model-made game board) the same
     // pill would tile into a wall of black blocks, so grid cells
     // use the light tint surface with ink text; the lone action
     // button keeps the black pill. Colour follows layout width
     // only -- no content or domain branch.
     boolean grid=w<100;
     int bsz=fitSize(text,15,11,w-56);
     font(bsz);float bw=min(w-16,p.measureText(ellipsize(text,bsz,w-56))+48),bx=x+(w-bw)/2;
     p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(shadow);
     c.drawRoundRect(bx,y+5,bx+bw,y+39,17,17,p);
     p.setColor(grid?tint:pill);
     c.drawRoundRect(bx,y+2,bx+bw,y+36,17,17,p);
     if(grid){p.setStyle(Paint.Style.STROKE);p.setColor(hairline);
      p.setStrokeWidth(1);c.drawRoundRect(bx,y+2,bx+bw,y+36,17,17,p);}
     label(ellipsize(text,bsz,w-56),x+w/2,y+24,bsz,grid?ink:bg);
     actRect.add(new float[]{bx,y+2,bx+bw,y+36});
     actKind.add(new String[]{"action",sf.actionIntent(comp)});
     return 38;
    }
    case "CheckBox":{
     boolean on=sf.resolveBool(comp.get("value"));
     p.setStyle(Paint.Style.STROKE);p.setColor(line2);p.setStrokeWidth(1.4f);
     c.drawRoundRect(x+4,y+4,x+26,y+26,6,6,p);
     if(on){line(x+8,y+15,x+13,y+21,teal,2.4f);line(x+13,y+21,x+23,y+8,teal,2.4f);}
     fitLeft(sf.resolveString(comp.get("label")),x+36,y+20,15,10,w-44,ink);
     String path=A2ui.Surface.boundPath(comp.get("value"));
     if(path!=null){
      actRect.add(new float[]{x,y,x+w,y+32});
      actKind.add(new String[]{"toggle",path,sf.actionIntent(comp)});
     }
     return 36;
    }
    case "Slider":{
     double minv=sf.resolveNumber(comp.get("min"),0);
     double maxv=sf.resolveNumber(comp.get("max"),100);
     double val=sf.resolveNumber(comp.get("value"),minv);
     double ratio=maxv>minv?max(0,min(1,(val-minv)/(maxv-minv))):0;
     fitLeft(sf.resolveString(comp.get("label")),x,y+14,13,10,w*.7f,muted);
     fitRight(fmt((float)val),x+w,y+14,13,10,w*.28f,ink);
     line(x,y+28,x+w,y+28,tint,6);
     line(x,y+28,x+(float)(w*ratio),y+28,teal,5);
     p.setStyle(Paint.Style.FILL);p.setColor(teal);
     c.drawCircle(x+(float)(w*ratio),y+28,7,p);
     String path=A2ui.Surface.boundPath(comp.get("value"));
     if(path!=null){
      actRect.add(new float[]{x,y,x+w,y+40});
      actKind.add(new String[]{"slider",path,String.valueOf(minv),String.valueOf(maxv),sf.actionIntent(comp)});
     }
     return 44;
    }
    case "Body":
    case "Body3D":{
     // Real medical OBJ model on the same light UI. No dark panel.
     float cx=x+w/2,top=y+2,h=176;
     String layerName=sf.resolveString(comp.get("layer"));
     body.layer="skin".equals(layerName)?0
      :"skeleton".equals(layerName)?2:"organs".equals(layerName)?3:4;
     boolean glass=body.layer==4;
     p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(surf);
     c.drawRoundRect(x+6,top-2,x+w-6,top+h+6,22,22,p);
     p.setStyle(Paint.Style.STROKE);p.setColor(hairline);p.setStrokeWidth(1.2f);
     c.drawRoundRect(x+6,top-2,x+w-6,top+h+6,22,22,p);
     p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setShader(null);
     for(int r=0;r<3;r++){p.setColor(r==0?tick:hairline);
      c.drawOval(cx-62+r*17,top+h-14+r*5,cx+62-r*17,top+h+10-r*5,p);}
     p.setStyle(Paint.Style.FILL);p.setColor(shadow);
     c.drawOval(cx-40,top+h-4,cx+40,top+h+8,p);
     body.dark=darkTheme;body.pulse=bpm>0?sin(now()*bpm*2*PI/60000.0):0;
     twin.solve(motionSeen?motion:Double.NaN,bpm,left);
     if(pinn.trained){ // PINN phi at the same 12 joints, cached weights only (no training in draw)
      int[] jn={4,6,8,5,7,9,10,12,14,11,13,15};double[] fv=new double[12];double fm=1e-9;
      for(int i=0;i<12;i++){fv[i]=pinn.eval(Twin.N[jn[i]][0],Twin.N[jn[i]][1],Twin.N[jn[i]][2])[0];fm=max(fm,abs(fv[i]));}
      for(int i=0;i<12;i++)fv[i]/=fm;body.field=fv;
     }else body.field=twin.maxAbs>1e-9?new double[]{
      twin.phi[4]/twin.maxAbs,twin.phi[6]/twin.maxAbs,twin.phi[8]/twin.maxAbs,
      twin.phi[5]/twin.maxAbs,twin.phi[7]/twin.maxAbs,twin.phi[9]/twin.maxAbs,
      twin.phi[10]/twin.maxAbs,twin.phi[12]/twin.maxAbs,twin.phi[14]/twin.maxAbs,
      twin.phi[11]/twin.maxAbs,twin.phi[13]/twin.maxAbs,twin.phi[15]/twin.maxAbs}:null; // unmeasured: still, no invented heartbeat
     body.focus=sf.resolveString(comp.get("focus"));
     double zoomIn=sf.resolveNumber(comp.get("zoom"),0);
     body.zoom=(zoomIn>0?zoomIn:(!body.focus.isEmpty()?2.3:1))*viewZoom;
     double elevation=pose.init?pose.elevation():-PI/2;
     body.seat+=.32*((sitting?1:0)-body.seat);
     c.save();
     {Path clip=new Path();
      clip.addRoundRect(x+6,top-2,x+w-6,top+h+6,22,22,Path.Direction.CW);
      c.clipPath(clip);}
     c.translate(cx,top+h/2-4);c.scale(1.0f,1.0f);
     double yawDeg=sf.resolveNumber(comp.get("yaw"),0);
     double pitchDeg=sf.resolveNumber(comp.get("pitch"),4);
     body.draw(angle+(yawDeg+viewYaw)*PI/180,pitchDeg*PI/180,elevation,pose.init?pose.heading():0,gait(),left);
     String tag=sf.resolveString(comp.get("label"));
     if(!tag.isEmpty()&&body.anchor!=null){
      float ax=body.anchor[0],ay=body.anchor[1];
      float lx=min(ax+64,86),ly=ay-26;
      body.pen.seg(ax,ay,lx,ly,muted,1.1f);
      body.pen.dot(ax,ay,2.4f,pill);
      p.setStyle(Paint.Style.FILL);p.setTextAlign(Paint.Align.LEFT);
      p.setColor(ink);font(13);
      c.drawText(ellipsize(tag,13,92),lx+5,ly+5,p);
     }
     c.restore();
     return h+8;
    }
    case "Jelly":{
     int md=Emo.moodOf(sf.resolveString(comp.get("mood")));
     jelly(x+w/2,y+62,.58f,md);
     return 132;
    }
    case "Bots":{
     String items=sf.resolveString(comp.get("items"));
     String[] rows=items.isEmpty()?new String[0]:items.split("\n");
     float rh=48,by=y;
     for(int i=0;i<rows.length;i++){
      String[] f=rows[i].split("\\|",-1);
      String name=f.length>0?f[0].trim():"",state=f.length>1?f[1].trim():"";
      String col=f.length>2?f[2].trim():"",mdn=f.length>3?f[3].trim():"";
      int ci="purple".equals(col)?1:"blue".equals(col)?2:"black".equals(col)?3
       :"red".equals(col)?4:"orange".equals(col)?5:0;
      int md=Emo.moodOf(mdn);
      p.setStyle(Paint.Style.FILL);p.setShader(null);p.setColor(surf);
      c.drawRoundRect(x,by,x+w,by+rh-6,28,28,p);
      p.setStyle(Paint.Style.STROKE);p.setColor(hairline);p.setStrokeWidth(1);
      c.drawRoundRect(x,by,x+w,by+rh-6,28,28,p);
      blob(x+30,by+(rh-6)/2,.19f,BLOB[ci],md,ci*11+i*3+1);
      float stateW=0;
      if(!state.isEmpty()){font(12);
       stateW=min(92,p.measureText(ellipsize(state,12,70))+20);}
      String sub=f.length>4?f[4].trim():"";
      if(sub.isEmpty())
       fitLeft(name,x+60,by+(rh-6)/2+6,17,11,max(30,w-72-stateW),ink);
      else{
       fitLeft(name,x+60,by+(rh-6)/2-1,17,11,max(30,w-72-stateW),ink);
       fitLeft(sub,x+60,by+(rh-6)/2+15,11,9,max(30,w-72-stateW),muted);
      }
      if(!state.isEmpty()){
       float tw=stateW;
       p.setStyle(Paint.Style.FILL);p.setColor(pill);
       c.drawRoundRect(x+w-tw-10,by+(rh-6)/2-14,x+w-10,by+(rh-6)/2+14,14,14,p);
       label(ellipsize(state,12,70),x+w-tw/2-10,by+(rh-6)/2+4,12,bg);
      }
      if(!name.isEmpty()){actRect.add(new float[]{x,by,x+w,by+rh-6});
       actKind.add(new String[]{"action",name});}
      by+=rh;
     }
     return max(8,rows.length*rh);
    }
    case "Map":{
     double lat=sf.resolveNumber(comp.get("lat"),Double.NaN);
     double lng=sf.resolveNumber(comp.get("lng"),Double.NaN);
     String labelText=sf.resolveString(comp.get("label"));
     float mh=120;
     p.setStyle(Paint.Style.FILL);p.setColor(tint);
     c.drawRoundRect(x,y,x+w,y+mh,20,20,p);
     Bitmap[] tiles=(Double.isNaN(lat)||Double.isNaN(lng))?null:mapTiles(lat,lng);
     if(tiles!=null&&tiles[0]!=null){
      c.save();Path clip=new Path();
      clip.addRoundRect(x,y,x+w,y+mh,20,20,Path.Direction.CW);c.clipPath(clip);
      for(int i=0;i<4;i++)if(tiles[i]!=null)
       c.drawBitmap(tiles[i],null,new RectF(x+(i%2)*w/2,y+(i/2)*mh/2,
        x+(i%2+1)*w/2,y+(i/2+1)*mh/2),p);
      c.restore();
     }else{
      // Placeholder roads on the tint card, clipped to the card:
      // unclipped lines spilled past the rounded corners (capture).
      c.save();Path clip=new Path();
      clip.addRoundRect(x,y,x+w,y+mh,20,20,Path.Direction.CW);c.clipPath(clip);
      p.setStyle(Paint.Style.STROKE);p.setColor(line2);p.setStrokeWidth(7);
      for(int i=0;i<5;i++)c.drawLine(x+i*w/4,y,x+i*w/4-30,y+mh,p);
      for(int i=0;i<4;i++)c.drawLine(x,y+i*mh/3,x+w,y+i*mh/3-14,p);
      c.restore();
     }
     p.setStyle(Paint.Style.FILL);p.setColor(pinShadow);
     c.drawOval(x+w/2-10,y+mh/2+12,x+w/2+10,y+mh/2+20,p);
     Path pin=new Path();pin.moveTo(x+w/2,y+mh/2+14);
     pin.lineTo(x+w/2-9,y+mh/2-4);pin.lineTo(x+w/2+9,y+mh/2-4);pin.close();
     p.setColor(pill);c.drawPath(pin,p);
     c.drawCircle(x+w/2,y+mh/2-8,10,p);
     p.setColor(eyeWhite);c.drawCircle(x+w/2,y+mh/2-8,4.5f,p);
     if(!labelText.isEmpty())fitLabel(labelText,x+w/2,y+mh+19,12,10,w-16,muted);
     return mh+(labelText.isEmpty()?8:30);
    }
    case "Image":{
     String url=sf.resolveString(comp.get("url"));
     String desc=sf.resolveString(comp.get("description"));
     Bitmap bmp=url.startsWith("https://")?imageBitmap(url):null;
     float ih=132;
     if(bmp!=null){
      c.save();Path clip=new Path();
      clip.addRoundRect(x+10,y+2,x+w-10,y+ih,18,18,Path.Direction.CW);c.clipPath(clip);
      float fw=w-20,fh=ih-2,sc=max(fw/bmp.getWidth(),fh/bmp.getHeight());
      float dw=bmp.getWidth()*sc,dh=bmp.getHeight()*sc;
      c.drawBitmap(bmp,null,new RectF(x+10+(fw-dw)/2,y+2+(fh-dh)/2,
       x+10+(fw+dw)/2,y+2+(fh+dh)/2),p);
      if(!desc.isEmpty()){
       p.setStyle(Paint.Style.FILL);p.setColor(scrim);
       c.drawRect(x+10,y+ih-26,x+w-10,y+ih,p);
       fitLeft(desc,x+20,y+ih-8,12,10,w-44,eyeWhite);
      }
      c.restore();
     }else{
      p.setStyle(Paint.Style.STROKE);p.setColor(hairline);p.setStrokeWidth(1.2f);
      c.drawRoundRect(x+10,y+2,x+w-10,y+ih,18,18,p);
      fitLabel(desc.isEmpty()?"…":desc,x+w/2,y+ih/2+5,12,10,w-36,muted);
     }
     return ih+10;
    }
    case "Scene":{
     // Interactive simulation workspace, drawn at full richness:
     // declared backdrop gradient + starfield, fading tapered trails,
     // spring links, field pulse rings, shaded spheres with bands,
     // rings and glow. The model declares; the app integrates and
     // renders every frame. No bare circles on a blank grid unless
     // the declaration itself asks for grid:true.
     float sh=210,sx=x+2,sy=y+2,sw=w-4;
     Scene sc=scene;
     String key=Json.stringify(comp);
     if(sc==null||!key.equals(sceneKey)){sc=Scene.parse(comp,sf);scene=sc;sceneKey=key;}
     if(sc==null)return 0;
     sc.step(now());
     sceneRect=new float[]{sx,sy,sx+sw,sy+sh};
     boolean darkBg=!sc.bg.isEmpty();
     int bgTop=darkBg?sceneColor(sc.bg,3):surf;
     int bgBot=sc.bg2.isEmpty()?shade(bgTop,darkBg?0.55:0.97):sceneColor(sc.bg2,3);
     p.setStyle(Paint.Style.FILL);
     p.setShader(new android.graphics.LinearGradient(0,sy,0,sy+sh,bgTop,bgBot,
      android.graphics.Shader.TileMode.CLAMP));
     c.drawRoundRect(sx,sy,sx+sw,sy+sh,24,24,p);p.setShader(null);
     c.save();Path clip=new Path();
     clip.addRoundRect(sx,sy,sx+sw,sy+sh,24,24,Path.Direction.CW);c.clipPath(clip);
     float cxm=sx+sw/2,cym=sy+sh/2,unit=Math.min(sw,sh)/2;
     // deterministic starfield (declared count), gentle twinkle
     for(int i=0;i<sc.stars;i++){
      long hsh=(i+1)*2654435761L;hsh^=hsh>>13;
      float px=sx+(hsh%1000)/1000f*sw,py=sy+((hsh/1000)%1000)/1000f*sh;
      double tw=0.45+0.55*Math.abs(Math.sin(now()/900.0+i*1.7));
      p.setStyle(Paint.Style.FILL);
      p.setColor(alpha(0xffffff,(int)(70+150*tw)));
      c.drawCircle(px,py,(hsh%7==0)?1.9f:1.1f,p);
     }
     if(sc.grid){
      p.setStyle(Paint.Style.STROKE);
      p.setColor(darkBg?0x33ffffff:hairline);p.setStrokeWidth(1);
      for(int g=-1;g<=1;g++){c.drawLine(cxm+g*unit/2,sy,cxm+g*unit/2,sy+sh,p);
       c.drawLine(sx,cym+g*unit/2,sx+sw,cym+g*unit/2,p);}
     }
     // point-field pulse rings
     for(Scene.Field fd:sc.fields)if("point".equals(fd.kind)){
      float fx=cxm+(float)fd.x*unit,fy=cym+(float)fd.y*unit;
      for(int r2=0;r2<3;r2++){
       float rr=((now()/14+r2*26)%78)+6;
       p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.4f);
       p.setColor(alpha(darkBg?0xffffff:purple,(int)(90*(1-rr/84))));
       c.drawCircle(fx,fy,rr,p);}
     }
     // spring links as coils
     for(Scene.Link lk:sc.links){
      Scene.Body A=sc.bodies.get(lk.a),B=sc.bodies.get(lk.b);
      float ax2=cxm+(float)A.x*unit,ay2=cym+(float)A.y*unit;
      float bx2=cxm+(float)B.x*unit,by2=cym+(float)B.y*unit;
      int lc=lk.color.isEmpty()?(darkBg?0xffcfd8ff:muted):sceneColor(lk.color,0);
      p.setStyle(Paint.Style.STROKE);p.setColor(alpha(lc,200));
      p.setStrokeWidth(2);p.setStrokeCap(Paint.Cap.ROUND);
      Path coil=new Path();coil.moveTo(ax2,ay2);
      float dx2=bx2-ax2,dy2=by2-ay2,len=max(1,(float)Math.hypot(dx2,dy2));
      float nx2=-dy2/len,ny2=dx2/len;
      for(int i2=1;i2<14;i2++){float t=i2/14f;
       float off=(i2%2==0?1:-1)*4.5f*(float)Math.sin(t*Math.PI);
       coil.lineTo(ax2+dx2*t+nx2*off,ay2+dy2*t+ny2*off);}
      coil.lineTo(bx2,by2);c.drawPath(coil,p);
     }
     for(Scene.Seg sg:sc.segs){
      p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.ROUND);
      p.setColor(alpha(darkBg?0xffffff:ink,225));p.setStrokeWidth(5);
      c.drawLine(cxm+(float)sg.x1*unit,cym+(float)sg.y1*unit,
       cxm+(float)sg.x2*unit,cym+(float)sg.y2*unit,p);
      p.setColor(alpha(teal,160));p.setStrokeWidth(1.6f);
      c.drawLine(cxm+(float)sg.x1*unit,cym+(float)sg.y1*unit-2,
       cxm+(float)sg.x2*unit,cym+(float)sg.y2*unit-2,p);
     }
     int bi=0;
     for(Scene.Body b:sc.bodies){
      int col=sceneColor(b.color,bi);
      int col2=b.color2.isEmpty()?shade(col,0.45):sceneColor(b.color2,bi);
      bi++;
      float bx=cxm+(float)b.x*unit,by=cym+(float)b.y*unit;
      float br=max(3,(float)b.r*unit);
      // fading tapered trail
      if(sc.trails&&b.trail.size()>1){
       int n=b.trail.size(),i2=0;double[] prev=null;
       p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.ROUND);
       for(double[] tp:b.trail){
        if(prev!=null){float f=(float)i2/n;
         p.setStrokeWidth(0.6f+br*0.55f*f);
         p.setColor(alpha(col,(int)(18+190*f*f)));
         c.drawLine(cxm+(float)prev[0]*unit,cym+(float)prev[1]*unit,
          cxm+(float)tp[0]*unit,cym+(float)tp[1]*unit,p);}
        prev=tp;i2++;
       }
      }
      // glow halo
      if(b.glow>0){
       float gr=br*(2.1f+(float)b.glow*1.1f);
       p.setStyle(Paint.Style.FILL);
       p.setShader(new android.graphics.RadialGradient(bx,by,gr,
        new int[]{alpha(col,150),alpha(col,42),alpha(col,0)},
        new float[]{0f,0.45f,1f},android.graphics.Shader.TileMode.CLAMP));
       c.drawCircle(bx,by,gr,p);p.setShader(null);
      }
      // ring, back half
      if(b.ring>0){
       p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.ROUND);
       for(int r2=0;r2<3;r2++){
        float rw=br*(1.55f+(float)b.ring*0.42f)+r2*3.2f;
        p.setStrokeWidth(2.6f-r2*0.6f);
        p.setColor(alpha(shade(col,1.45),205-r2*55));
        c.drawArc(new RectF(bx-rw,by-rw*0.34f,bx+rw,by+rw*0.34f),
         180,180,false,p);}
      }
      // shaded sphere: radial light from upper-left to declared shade
      p.setStyle(Paint.Style.FILL);
      p.setShader(new android.graphics.RadialGradient(
       bx-br*0.42f,by-br*0.46f,br*1.85f,
       new int[]{shade(col,1.75),col,col2,shade(col2,0.55)},
       new float[]{0f,0.38f,0.78f,1f},android.graphics.Shader.TileMode.CLAMP));
      c.drawCircle(bx,by,br,p);p.setShader(null);
      // surface bands, clipped to the sphere
      if(b.bands>0){
       c.save();Path bc=new Path();
       bc.addCircle(bx,by,br,Path.Direction.CW);c.clipPath(bc);
       for(int i2=0;i2<b.bands;i2++){
        float yy=by-br+2*br*(i2+0.5f)/b.bands;
        p.setStyle(Paint.Style.FILL);
        p.setColor(alpha(i2%2==0?shade(col,1.35):shade(col,0.62),86));
        c.drawRect(bx-br,yy-br/b.bands*0.42f,bx+br,yy+br/b.bands*0.42f,p);}
       // terminator re-shade over bands
       p.setShader(new android.graphics.RadialGradient(
        bx-br*0.42f,by-br*0.46f,br*1.85f,
        new int[]{0x00000000,0x00000000,0x66000000},
        new float[]{0f,0.55f,1f},android.graphics.Shader.TileMode.CLAMP));
       c.drawCircle(bx,by,br,p);p.setShader(null);
       c.restore();
      }
      // rim light + specular
      p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.3f);
      p.setColor(alpha(shade(col,1.8),150));
      c.drawArc(new RectF(bx-br,by-br,bx+br,by+br),105,150,false,p);
      p.setStyle(Paint.Style.FILL);p.setColor(alpha(0xffffff,215));
      c.drawCircle(bx-br*0.38f,by-br*0.42f,max(1.2f,br*0.16f),p);
      // ring, front half
      if(b.ring>0){
       p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.ROUND);
       for(int r2=0;r2<3;r2++){
        float rw=br*(1.55f+(float)b.ring*0.42f)+r2*3.2f;
        p.setStrokeWidth(2.6f-r2*0.6f);
        p.setColor(alpha(shade(col,1.5),225-r2*55));
        c.drawArc(new RectF(bx-rw,by-rw*0.34f,bx+rw,by+rw*0.34f),
         0,180,false,p);}
      }
      if(sc.vectors&&(Math.abs(b.vx)>0.02||Math.abs(b.vy)>0.02)){
       float ex=bx+(float)b.vx*unit*0.22f,ey=by+(float)b.vy*unit*0.22f;
       p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2);
       p.setColor(alpha(darkBg?0xffffff:ink,190));
       c.drawLine(bx,by,ex,ey,p);
       double ang=Math.atan2(ey-by,ex-bx);
       c.drawLine(ex,ey,ex-(float)(7*Math.cos(ang-0.45)),
        ey-(float)(7*Math.sin(ang-0.45)),p);
       c.drawLine(ex,ey,ex-(float)(7*Math.cos(ang+0.45)),
        ey-(float)(7*Math.sin(ang+0.45)),p);
      }
      if(!b.label.isEmpty()){
       font(11);float tw=p.measureText(b.label)+16;
       float lx=min(max(bx-tw/2,sx+4),sx+sw-tw-4),ly=by+br+6;
       if(ly+18>sy+sh)ly=by-br-24;
       p.setStyle(Paint.Style.FILL);
       p.setColor(darkBg?0xcc101828:0xe6ffffff);
       c.drawRoundRect(lx,ly,lx+tw,ly+18,9,9,p);
       fitLabel(b.label,lx+tw/2,ly+13,11,9,tw-8,darkBg?0xffffffff:ink);
      }
     }
     c.restore();
     p.setStyle(Paint.Style.STROKE);
     p.setColor(darkBg?0x44ffffff:hairline);p.setStrokeWidth(1);
     c.drawRoundRect(sx,sy,sx+sw,sy+sh,24,24,p);
     String cap=sf.resolveString(comp.get("label"));
     if(!cap.isEmpty())fitLabel(cap,x+w/2,sy+sh+18,12,10,w-16,muted);
     return sh+(cap.isEmpty()?8:28);
    }
    case "Icon":{
     fitLabel(sf.resolveString(comp.get("name")),x+w/2,y+19,13,10,w-16,ink);
     return 28;
    }
    default:return 0;
   }
  }
  // Async bitmap cache for Image/Map: https only, sampled decode, one
  // fetch per URL, placeholder until ready (previous frame stays).
  final java.util.HashMap<String,Bitmap> bmpCache=new java.util.HashMap<>();
  final java.util.HashSet<String> bmpPending=new java.util.HashSet<>();
  Bitmap imageBitmap(String url){return fetchBitmap(url,url);}
  Bitmap[] mapTiles(double lat,double lng){
   int z=15;double n=Math.pow(2,z);
   int tx=(int)((lng+180)/360*n);
   double r=Math.toRadians(lat);
   int ty=(int)((1-Math.log(Math.tan(r)+1/Math.cos(r))/Math.PI)/2*n);
   Bitmap[] out=new Bitmap[4];
   for(int i=0;i<4;i++){
    int ax=tx-1+(i%2),ay=ty-1+(i/2);
    String url="https://tile.openstreetmap.org/"+z+"/"+ax+"/"+ay+".png";
    out[i]=fetchBitmap("map:"+ax+"/"+ay,url);
   }
   return out;
  }
  Bitmap fetchBitmap(String key,String url){
   if(emergency())return null; // offline: no tile/photo radio spend
   Bitmap b=bmpCache.get(key);
   if(b!=null||bmpPending.contains(key))return b;
   if(bmpCache.size()>24)bmpCache.clear();
   bmpPending.add(key);
   io.execute(()->{
    try{
     java.net.HttpURLConnection conn=
      (java.net.HttpURLConnection)new java.net.URL(url).openConnection();
     conn.setConnectTimeout(6000);conn.setReadTimeout(8000);
     conn.setRequestProperty("User-Agent","DoItWatch/1.8");
     try(InputStream in=conn.getInputStream()){
      BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=2;
      Bitmap bmp=BitmapFactory.decodeStream(in,null,o);
      if(bmp!=null)runOnUiThread(()->{bmpCache.put(key,bmp);hud.invalidate();});
     }finally{conn.disconnect();}
    }catch(Exception ignored){}
    finally{bmpPending.remove(key);}
   });
   return null;
  }
  long frameDelay(){
   if(emergency()&&!busy&&!listen)return governor().frameMs;
   if(phase>0||busy||listen)return 110;
   // Governor cadence: under heat/battery/heap pressure the render
   // loop slows first, before thermals force it (foreground input
   // and generation keep their slice).
   long base=governor().frameMs;
   if(now()<stamp||deadline>0)return base;
   if(pulse!=null)return Math.max(200,base);
   return base;
  }
  // Touch coords are 0..400; draw coords are centred. Home Jelly is
  // at draw (0,48); on a surface/pulse it shrinks to (0,162).
  boolean onJelly(float x,float y){
   if(surface.created||pulse!=null)
    return hypot(x-200,y-362)<=38;
   return hypot(x-200,y-248)<=80;
  }
  boolean surfaceHasBody(){
   if(!surface.created)return false;
   for(java.util.Map<String,Object> comp:surface.comps.values()){
    String t=Json.str(comp.get("component"));
    if("Body3D".equals(t)||"Body".equals(t))return true;
   }
   return false;
  }
  // Rotating bezel / crown: scroll the surface, or rotate the body
  // model when one is on screen. Same view state as voice ops.
  public boolean onGenericMotionEvent(MotionEvent e){
   if(e.getAction()==MotionEvent.ACTION_SCROLL){
    float v=e.getAxisValue(MotionEvent.AXIS_SCROLL);
    if(v!=0){touchActivity();
     if(surfaceHasBody())viewYaw+=v*18;
     else if(surface.created)dynScroll=max(0,min(max(0,dynContentH-218),dynScroll-v*46));
     invalidate();return true;}
   }
   return super.onGenericMotionEvent(e);
  }
  public boolean onTouchEvent(MotionEvent e){
   if(torchOn){if(e.getAction()==0){torchOn=false;setKeepScreenOn(false);invalidate();}return true;}
   float x=e.getX()/density,y=e.getY()/density;
   // Scene gesture owns touches inside the simulation card: swipe
   // throws, drag carries, hold attracts/repels, tap spawns -- as
   // declared by the model. Never swipe-home/scroll from inside.
   if(sceneTouch||(e.getAction()==0&&sceneHit(x,y))){
    double[] n=sceneNorm(x,y);
    if(e.getAction()==0){sceneTouch=true;dx=lx=x;dy=ly=y;touch=now();
     sceneLastX=x;sceneLastY=y;sceneLastMs=now();touchActivity();
     scene.touch(n[0],n[1],true);invalidate();return true;}
    if(e.getAction()==2){double dt=Math.max(16,now()-sceneLastMs)/1000.0;
     float sw=sceneRect[2]-sceneRect[0],sh=sceneRect[3]-sceneRect[1];
     double unit=Math.min(sw,sh)/2;
     scene.move(n[0],n[1],(x-sceneLastX)/unit/dt*0.55,(y-sceneLastY)/unit/dt*0.55);
     sceneLastX=x;sceneLastY=y;sceneLastMs=now();touchActivity();
     invalidate();return true;}
    if(e.getAction()==1||e.getActionMasked()==MotionEvent.ACTION_CANCEL){
     sceneTouch=false;scene.touch(n[0],n[1],false);
     double dist=hypot(x-dx,y-dy);
     if(e.getAction()==1&&dist>24){
      double[] n0=sceneNorm(dx,dy);
      scene.swipe(n0[0],n0[1],n[0],n[1],Math.max(0.05,(now()-touch)/1000.0));
     }else if(e.getAction()==1&&now()-touch<480)scene.tap(n[0],n[1]);
     touchActivity();invalidate();return true;}
    return true;
   }
   if(e.getAction()==0){dx=lx=x;dy=ly=y;touch=now();held=false;dragBody=false;touchActivity();
    gazeTx=max(-1,min(1,(x-200)/140f));gazeTy=max(-1,min(1,(y-248)/140f));
    gazeUntil=now()+2600;
    // Long-press the two status dots = settings (the visible gear
    // button at top right is the primary path; voice works too).
    if(abs(x-200)<=58&&y>=78&&y<=130){
     dotHold=()->{held=true;settings();};
     postDelayed(dotHold,550);
    }else if(onJelly(x,y)){
     // Long-press the character = keyboard (silent input). A short
     // tap still speaks; long-press elsewhere still arms wake listen.
     dotHold=()->{held=true;type();};
     postDelayed(dotHold,550);
    }
   }
   if(e.getAction()==2&&now()-lastTouch>5000)touchActivity();
   if(e.getPointerCount()>1){
    // Pinch: zoom the body/dynamic view (same viewZoom as voice).
    if(dotHold!=null){removeCallbacks(dotHold);dotHold=null;}
    held=true;
    float px=e.getX(0)/density-e.getX(1)/density;
    float py=e.getY(0)/density-e.getY(1)/density;
    float d=(float)hypot(px,py);
    if(pinch>0&&d>0){viewZoom=max(.6f,min(2.4f,viewZoom*d/pinch));invalidate();}
    pinch=d;touchActivity();return true;
   }
   pinch=0;
   if(e.getActionMasked()==MotionEvent.ACTION_CANCEL){
    if(dotHold!=null){removeCallbacks(dotHold);dotHold=null;}
    held=true;return true;}
   if(e.getAction()==2&&surfaceHasBody()&&hypot(x-dx,y-dy)>15){
    // Drag on the body screen rotates the model instead of the
    // swipe-home gesture; vertical drag still scrolls on release
    // only when it was not a body drag.
    dragBody=true;held=true;
    if(dotHold!=null){removeCallbacks(dotHold);dotHold=null;}
    viewYaw+=(x-lx)*.9f;lx=x;ly=y;invalidate();return true;
   }
   lx=x;ly=y;
   if(hypot(x-dx,y-dy)>15){held=true;
    if(dotHold!=null){removeCallbacks(dotHold);dotHold=null;}}
   if(e.getAction()==1){
    if(dotHold!=null){removeCallbacks(dotHold);dotHold=null;}
    // Visible gear button (drawn at 126,-124): tap = settings.
    if(hypot(x-326,y-76)<=30&&now()-touch<650&&hypot(x-dx,y-dy)<=15){
     settings();return true;}
    if(phase>0)return true;
    if(abs(x-dx)>55&&!dragBody){cancel();home();return true;} // swipe: back to jelly (body drag rotates instead)
    if(abs(y-dy)>48&&!dragBody){
     if(surface.created)dynScroll=max(0,min(max(0,dynContentH-218),dynScroll+(dy-y)));
     else angle+=(y>dy?.6f:-.6f);
     hud.invalidate();return true;
    }
    if(held)return true;
    if((busy||hearing)&&hypot(x-302,y-340)<=34&&now()-touch<650){
     cancel();hearing=listen=false;note("■");hud.invalidate();return true;}
    if(!bubbleText.isEmpty()&&now()<bubbleUntil&&!bubbleAction.isEmpty()
        &&abs(x-200)<=116&&y>=(surface.created?200+64-84:200-84)&&y<=200+(surface.created?64:-84)+84){
     String act=bubbleAction;bubbleText="";bubbleAction="";command(act);return true;
    }
    if(surface.created&&onJelly(x,y)&&now()-touch<480){
     if(now()-lastJellyTap<650){lastJellyTap=0;cancel();home();return true;}
     lastJellyTap=now();
    }
    if(pulse!=null&&now()-touch<480){endPulse();hud.invalidate();return true;}
    if(surface.created&&now()-touch<480){
     for(int i=0;i<actRect.size();i++){
      float[] r=actRect.get(i);
      if(x-200>=r[0]&&x-200<=r[2]&&y-200>=r[1]&&y-200<=r[3]){
       String[] a=actKind.get(i);
       if(a[0].equals("action")){if(!a[1].isEmpty())command(a[1]);}
       else if(a[0].equals("tab")){tabSel=Integer.parseInt(a[1]);hud.invalidate();}
       else if(a[0].equals("toggle")){
        boolean cur=surface.resolveBool(new java.util.LinkedHashMap<String,Object>(){{put("@path",a[1]);}});
        Json.pointerSet(surface.data,a[1],!cur);hud.invalidate();
        if(a.length>2&&a[2]!=null&&!a[2].isEmpty())
         command(a[2]+" = "+(!cur));
       }else if(a[0].equals("slider")){
        double minv=Double.parseDouble(a[2]),maxv=Double.parseDouble(a[3]);
        double cur=surface.resolveNumber(new java.util.LinkedHashMap<String,Object>(){{put("@path",a[1]);}},minv);
        double next=cur+(maxv-minv)/10;
        if(next>maxv)next=minv;
        Json.pointerSet(surface.data,a[1],next);hud.invalidate();
        if(a.length>4&&a[4]!=null&&!a[4].isEmpty())
         command(a[4]+" = "+fmt((float)next));
       }
       return true;
      }
     }
    }
    // Voice is a tap on the character only. Taps elsewhere do
    // nothing (buttons/bubble/swipe/scroll handled above).
    if(now()-touch<480&&onJelly(x,y))voice();
   }
   return true;
  }
 }
}
