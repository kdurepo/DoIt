package dev.doit.orbit;
import android.app.*;
import android.content.*;
import android.hardware.*;
import android.os.*;
// 24h assistant holder (1.8.67): foreground service keeps the
// process and a low-rate motion stream alive between Activity
// resumes, then hands each tick to Main's autonomous check (the
// model decides silent/say/act; this service classifies nothing).
// Honest limits: Wear OS can still kill it under memory pressure,
// foreground-service start from boot is platform-gated, and the
// sensor + model passes cost real battery. SAT/battery/heat gates
// in Main still bound every model pass.
public class AssistantSvc extends Service implements SensorEventListener{
 final Handler h=new Handler(Looper.getMainLooper());
 SensorManager sm;Sensor accel,lin;boolean run;
 float ax,ay,az;boolean ready;
 final Runnable tick=new Runnable(){public void run(){
  if(!run)return;
  Main m=Main.instance;
  long next=120000;
  if(m!=null){
   try{m.assistantTick();next=m.assistantTickMs();}
   catch(Exception e){android.util.Log.w("DoIt","assistant "+e.getMessage());}
  }else{
   // Process was restarted without the Activity: bring Main up
   // once so auth/model/sensors exist, without stealing focus
   // repeatedly (only when no instance has ever been created).
   try{
    Intent i=new Intent(AssistantSvc.this,Main.class);
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    startActivity(i);
   }catch(Exception ignored){}
   next=60000;
  }
  h.postDelayed(this,Math.max(15000,next));
 }};
 public IBinder onBind(Intent i){return null;}
 public int onStartCommand(Intent i,int f,int id){
  NotificationManager nm=getSystemService(NotificationManager.class);
  nm.createNotificationChannel(new NotificationChannel(
   "assistant","DoIt",NotificationManager.IMPORTANCE_LOW));
  Intent open=new Intent(this,Main.class);
  PendingIntent pi=PendingIntent.getActivity(this,0,open,
   PendingIntent.FLAG_IMMUTABLE);
  Notification n=new Notification.Builder(this,"assistant")
   .setSmallIcon(android.R.drawable.presence_online)
   .setContentTitle("DoIt").setContentIntent(pi)
   .setOngoing(true).build();
  try{startForeground(9,n,
   android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);}
  catch(Exception e){try{startForeground(9,n);}catch(Exception ignored){}}
  if(!run){
   run=true;
   sm=getSystemService(SensorManager.class);
   if(sm!=null){
    accel=sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
    lin=sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION);
    // 1Hz, 5s batch: novelty stream only, not a fast sensor loop.
    if(accel!=null)sm.registerListener(this,accel,1000000,5000000);
    if(lin!=null)sm.registerListener(this,lin,1000000,5000000);
   }
   h.removeCallbacks(tick);h.postDelayed(tick,15000);
  }
  return START_STICKY;
 }
 public void onDestroy(){
  run=false;h.removeCallbacks(tick);
  if(sm!=null)sm.unregisterListener(this);
  super.onDestroy();
 }
 public void onAccuracyChanged(Sensor s,int a){}
 public void onSensorChanged(SensorEvent e){
  Main m=Main.instance;if(m==null)return;
  float[] a=e.values;
  if(e.sensor==lin){
   float mag=(float)Math.sqrt(a[0]*a[0]+a[1]*a[1]+a[2]*a[2]);
   m.motionSeen=true;m.motion=mag;
   if(mag>m.peakMotion)m.peakMotion=mag;
   return;
  }
  float mag=(float)Math.sqrt(a[0]*a[0]+a[1]*a[1]+a[2]*a[2]);
  if(mag>m.peakAccel)m.peakAccel=mag;
  if(!ready){ax=a[0];ay=a[1];az=a[2];ready=true;return;}
  if(lin==null){
   float d=(float)Math.sqrt(Math.pow(a[0]-ax,2)
    +Math.pow(a[1]-ay,2)+Math.pow(a[2]-az,2));
   m.motionSeen=true;m.motion=.83f*m.motion+.17f*d;
   if(m.motion>m.peakMotion)m.peakMotion=m.motion;
  }
  ax+=.18f*(a[0]-ax);ay+=.18f*(a[1]-ay);az+=.18f*(a[2]-az);
 }
}
