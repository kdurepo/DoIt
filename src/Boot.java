package dev.doit.orbit;
import android.content.*;
// Reboot resume for the 24h assistant / wake listener / gateway.
// Only restarts what the wearer already enabled; platform may
// still gate foreground-service start from boot, in which case
// opening the app once restores everything (stated honestly).
public class Boot extends BroadcastReceiver{
 public void onReceive(Context c,Intent i){
  if(i==null||!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction()))
   return;
  SharedPreferences p=c.getSharedPreferences("orbit",0);
  boolean assistant=p.getBoolean("wake24",false)
   ||p.getBoolean("emergency",false);
  try{
   if(assistant)c.startForegroundService(
    new Intent(c,AssistantSvc.class));
  }catch(Exception ignored){}
  try{
   if(p.getBoolean("wake24",false)
     &&c.checkSelfPermission("android.permission.RECORD_AUDIO")==0)
    c.startForegroundService(new Intent(c,Wake.class));
  }catch(Exception ignored){}
  try{
   if(p.getBoolean("gwOn",false))
    c.startForegroundService(new Intent(c,GwSvc.class));
  }catch(Exception ignored){}
 }
}
