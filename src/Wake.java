package dev.doit.orbit;
import android.app.*;
import android.content.*;
import android.os.*;
// 24h wake-word listen: foreground service (microphone type) running
// the on-device Vosk wake loop for "Do" (두/도/do). On wake it brings
// Main forward with the spoken command. Honest limits: the mic and
// the small recognizer run continuously, so battery cost is real
// (measure on device); Wear OS may kill the service under memory
// pressure or after reboot until the app is opened again; mic
// permission must be granted first. No audio leaves the watch in
// this loop; only the wake word + following command are decoded.
public class Wake extends Service{
 volatile boolean run;
 Thread th;
 public IBinder onBind(Intent i){return null;}
 public int onStartCommand(Intent i,int f,int id){
  NotificationManager nm=getSystemService(NotificationManager.class);
  nm.createNotificationChannel(new NotificationChannel(
   "do","Do",NotificationManager.IMPORTANCE_LOW));
  Notification n=new Notification.Builder(this,"do")
   .setSmallIcon(android.R.drawable.presence_audio_online)
   .setContentTitle("Do").setOngoing(true).build();
  try{startForeground(7,n,
   android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);}
  catch(Exception e){startForeground(7,n);}
  if(th==null||!th.isAlive()){
   run=true;
   th=new Thread(()->{
    java.io.File root=new java.io.File(getFilesDir(),"vosk-ko-022");
    while(run){
     try{
      if(!new java.io.File(root,".ready").isFile()){Thread.sleep(5000);continue;}
      String cmd=Voice.hear(root.getPath(),()->run,true,()->{},()->{});
      if(!run)break;
      if(cmd!=null&&!cmd.trim().isEmpty()){
       Intent m=new Intent(this,Main.class);
       m.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
        |Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
       m.putExtra("wake_cmd",cmd.trim());
       startActivity(m);
       Thread.sleep(3000); // let Main own the mic for the reply
      }
     }catch(Exception e){
      try{Thread.sleep(3000);}catch(Exception ignored){}
     }
    }
   },"do-wake");
   th.setDaemon(true);th.start();
  }
  return START_STICKY;
 }
 public void onDestroy(){run=false;super.onDestroy();}
}
