package dev.doit.orbit;
import android.app.*;
import android.content.*;
import android.os.*;
// Keeps the watch gateway process alive while the phone is paired.
// The server itself lives in Main's process (same process); this
// foreground service only holds the process + shows the link state.
// Honest limits: Wear OS can still kill it under memory pressure,
// and after reboot the app must be opened once.
public class GwSvc extends Service{
 public IBinder onBind(Intent i){return null;}
 public int onStartCommand(Intent i,int f,int id){
  NotificationManager nm=getSystemService(NotificationManager.class);
  nm.createNotificationChannel(new NotificationChannel(
   "gw","Gateway",NotificationManager.IMPORTANCE_LOW));
  Intent open=new Intent(this,Main.class);
  PendingIntent pi=PendingIntent.getActivity(this,0,open,
   PendingIntent.FLAG_IMMUTABLE);
  Notification n=new Notification.Builder(this,"gw")
   .setSmallIcon(android.R.drawable.presence_online)
   .setContentTitle("DoIt ●")
   .setContentIntent(pi).setOngoing(true).build();
  try{startForeground(8,n,
   android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);}
  catch(Exception e){
   try{startForeground(8,n);}catch(Exception ignored){}
  }
  return START_STICKY;
 }
 public void onDestroy(){super.onDestroy();}
}
