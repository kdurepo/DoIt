package dev.doit.orbit;
import com.samsung.android.service.health.tracking.*;
import com.samsung.android.service.health.tracking.data.*;
import java.util.*;

final class Pulse implements ConnectionListener,HealthTracker.TrackerEventListener {
 final Main app;
 HealthTrackingService service;HealthTracker tracker;
 volatile boolean active;
 final int[] wave=new int[100];int at,n,status;long lastDraw;
 String state="…";
 Pulse(Main owner){app=owner;}
 void start(){
  active=true;
  try{service=new HealthTrackingService(this,app);service.connectService();}
  catch(Exception ex){error("⚠");}
 }
 void stop(){
  active=false;
  try{if(tracker!=null)tracker.unsetEventListener();}catch(Exception ignored){}
  try{if(service!=null)service.disconnectService();}catch(Exception ignored){}
  service=null;tracker=null;
 }
 public void onConnectionSuccess(){
  app.runOnUiThread(()->{
   if(!active)return;
   try{
    tracker=service.getHealthTracker(HealthTrackerType.PPG_CONTINUOUS, Collections.singleton(PpgType.GREEN));
    state="●";tracker.setEventListener(this);
   }catch(Exception e){error("⚠");}
  });
 }
 void error(String msg){app.runOnUiThread(()->{if(active){state=msg;stop();app.hud.invalidate();}});}
 public void onConnectionEnded(){error("⚠");}
 public void onConnectionFailed(HealthTrackerException e){error("⚠");}
 public void onError(HealthTracker.TrackerError e){
  String name=e.toString();
  android.util.Log.w("DoIt","pulse "+name);error("⚠");
 }
 public void onFlushCompleted(){}
 public void onDataReceived(List<DataPoint> list){
  if(!active)return;
  int[] points=new int[list.size()*2];int pn=0;
  for(DataPoint p:list){
   Integer g=p.getValue(ValueKey.PpgSet.PPG_GREEN),s=p.getValue(ValueKey.PpgSet.GREEN_STATUS);
   if(g!=null&&s!=null){points[pn++]=g;points[pn++]=s;}
  }
  final int total=pn;
  app.runOnUiThread(()->{
   if(!active)return;
   for(int i=0;i<total;i+=2){
    status=points[i+1];wave[at]=points[i];at=(at+1)%100;n=Math.min(100,n+1);
   }
   if(n>0)state=""+status;
   long t=System.currentTimeMillis();
   if(t-lastDraw>=200){lastDraw=t;app.hud.invalidate();}
  });
 }
 void draw(Main.HUD h){
  if(!active||n<2)return;
  int lo=wave[0],hi=lo;
  for(int i=1;i<n;i++){lo=Math.min(lo,wave[i]);hi=Math.max(hi,wave[i]);}
  float y=0;
  for(int i=0;i<n;i++){
   float v=65-75f*(wave[(at+100-n+i)%100]-lo)/Math.max(1,hi-lo);
   if(i>0)h.line(-124+(i-1)*2.5f,y,-124+i*2.5f,v,Main.teal,2);
   y=v;
  }
 }
}
