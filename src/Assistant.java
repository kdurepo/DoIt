package dev.doit.orbit;
import java.util.*;
// Durable 24h assistant state (1.8.67). Pure logic: checkpoint,
// adaptive tick, failure backoff, speak/act dedup and a bounded
// journal. No situation table, no fixed sentence, no domain word:
// the model still decides silent/say/act from measured values.
// This layer only makes that decision survive process death,
// reboot and repeated ticks without nagging or spinning.
final class Assistant{
 static final long HEARTBEAT_MS=30L*60*1000;
 static final long DEDUP_MS=6L*3600*1000;
 static final int JOURNAL_MAX=24;
 // Tick from measured state only: sharp deviation or motion asks
 // sooner; still/low-battery/hot stretches the loop. Bounds keep
 // the sensor duty cycle honest on a watch battery.
 static long tickMs(double z,boolean moving,int batPct,int tempC10,
   boolean black){
  if(tempC10>400||(batPct>=0&&batPct<15))return black?120000:300000;
  if(z>=6)return 15000;
  if(moving)return black?30000:60000;
  return black?60000:120000;
 }
 // Exponential backoff after a failed model pass, capped. A
 // success resets it; strong deviation may still break through
 // in Main, heat/low-battery may not.
 static long backoffMs(int failures){
  if(failures<=0)return 0;
  long ms=60000L<<Math.min(5,failures-1);
  return Math.min(30L*60*1000,ms);
 }
 static boolean due(long now,long lastAsk,long startedAt,double z,
   int failures,long lastFailAt){
  if(lastFailAt>0&&now-lastFailAt<backoffMs(failures)&&z<8)return false;
  long since=lastAsk>0?now-lastAsk:
   startedAt>0?now-startedAt:HEARTBEAT_MS;
  return Dyn.shouldAsk(z,since);
 }
 static String hash(String s){
  long h=0xcbf29ce484222325L;
  String t=s==null?"":s.trim().toLowerCase(Locale.ROOT)
   .replaceAll("\\s+"," ");
  for(int i=0;i<t.length();i++){h^=t.charAt(i);h*=0x100000001b3L;}
  return String.format(Locale.US,"%016x",h);
 }
 // Same sentence/action inside the dedup window is not repeated.
 // A changed action is a new decision even with the same sentence.
 static boolean duplicate(String stored,String mode,String say,
   String act,long now){
  if(stored==null||stored.isEmpty())return false;
  String[] f=stored.split("\\|",-1);
  if(f.length<3)return false;
  long at;try{at=Long.parseLong(f[2]);}catch(Exception e){return false;}
  if(now-at<0||now-at>DEDUP_MS)return false;
  return f[0].equals(hash(mode+"|"+say))&&f[1].equals(hash(act));
 }
 static String dedupRecord(String mode,String say,String act,long now){
  return hash(mode+"|"+say)+"|"+hash(act)+"|"+now;
 }
 // Bounded journal: time|mode|result-hash only. No raw sensor
 // stream, no credential, no invented outcome; the model reads
 // what it last decided and whether the pass succeeded.
 static String journalAdd(String stored,long now,String mode,
   boolean ok){
  ArrayList<String> rows=new ArrayList<>();
  if(stored!=null)for(String r:stored.split("\n"))
   if(!r.trim().isEmpty())rows.add(r.trim());
  rows.add(now+"|"+mode+"|"+(ok?"ok":"fail"));
  while(rows.size()>JOURNAL_MAX)rows.remove(0);
  return String.join("\n",rows);
 }
 static String journalLine(String stored,long now){
  if(stored==null||stored.trim().isEmpty())return "journal=none";
  String[] rows=stored.trim().split("\n");
  int say=0,act=0,silent=0,fail=0;
  for(String r:rows){
   if(r.contains("|say|"))say++;
   else if(r.contains("|act|"))act++;
   else if(r.contains("|silent|"))silent++;
   if(r.endsWith("|fail"))fail++;
  }
  long last=0;try{last=Long.parseLong(rows[rows.length-1]
   .split("\\|")[0]);}catch(Exception ignored){}
  return "journal passes="+rows.length+" silent="+silent
   +" say="+say+" act="+act+" fail="+fail
   +" lastAgoSec="+(last>0?Math.max(0,(now-last)/1000):-1);
 }
 // Novelty baseline checkpoint: name=mean,var,n;... so a restart
 // does not reset the baseline and fake a spike (or lose one).
 static String noveltySave(Dyn.Novelty n){
  StringBuilder b=new StringBuilder();
  for(Map.Entry<String,double[]> e:n.ch.entrySet()){
   if(b.length()>0)b.append(';');
   double[] s=e.getValue();
   b.append(e.getKey()).append('=')
    .append(String.format(Locale.US,"%.6f,%.6f,%.0f",s[0],s[1],s[2]));
  }
  return b.toString();
 }
 static void noveltyLoad(Dyn.Novelty n,String stored){
  if(stored==null)return;
  for(String part:stored.split(";")){
   int eq=part.indexOf('=');if(eq<=0)continue;
   String[] v=part.substring(eq+1).split(",");
   if(v.length<3)continue;
   try{
    double mean=Double.parseDouble(v[0]);
    double var=Math.max(0,Double.parseDouble(v[1]));
    double cnt=Math.max(0,Double.parseDouble(v[2]));
    if(Double.isFinite(mean)&&Double.isFinite(var))
     n.ch.put(part.substring(0,eq),new double[]{mean,var,cnt});
   }catch(Exception ignored){}
  }
 }
}
