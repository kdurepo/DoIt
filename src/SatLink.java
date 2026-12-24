package dev.doit.orbit;
// Satellite / disaster transport ladder. Pure logic, no Android.
//
// Hardware truth this encodes: a Galaxy Watch receives GNSS
// (position from satellites, receive-only) but has no satellite
// transmitter. Satellite messaging, where it exists, lives in the
// phone (carrier NTN/D2D service) or an external terminal. So the
// watch agent's job is: measure position by GNSS, compress the
// emergency packet to one short message, and hand it to the best
// transport that is actually present right now -- never claim a
// satellite send the watch cannot make.
final class SatLink{
 // Transport ids, best first. Presence is measured by the caller
 // (live socket / peer count / paired gateway client), never assumed.
 static final String[] LADDER={"net","gateway","ble","lora","phone-sat","store"};
 // Pick the first present transport. present[i] aligns with LADDER
 // minus the last entry: store-forward is always available.
 static String pick(boolean[] present){
  for(int i=0;i<LADDER.length-1;i++)
   if(present!=null&&i<present.length&&present[i])return LADDER[i];
  return "store";
 }
 // One short message (<=160 UTF-8 bytes, single SMS/NTN segment):
 // measured values only. No fix -> no coordinates at all.
 static String packet(long epochSec,int batPct,boolean hasFix,
   double lat,double lng,double accM,int bpm,String text){
  StringBuilder b=new StringBuilder("SOS ");
  b.append(epochSec);
  if(batPct>=0)b.append(" b").append(batPct);
  if(hasFix)b.append(String.format(java.util.Locale.US,
   " %.5f,%.5f a%d",lat,lng,Math.round(accM)));
  if(bpm>0)b.append(" h").append(bpm);
  if(text!=null&&!text.trim().isEmpty())
   b.append(' ').append(text.trim().replaceAll("\\s+"," "));
  String s=b.toString();
  // Cap is 160 UTF-8 BYTES (one SMS/NTN segment), not chars:
  // Korean text at 160 chars was 352 bytes (1.8.55 fix).
  while(s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>160
   &&s.length()>0)s=s.substring(0,s.length()-1);
  return s;
 }
 // GNSS fix quality from age + accuracy, for duty-cycle decisions.
 // 0 none, 1 stale/coarse, 2 usable, 3 fresh/precise.
 static int fixQuality(long ageMs,double accM){
  if(ageMs<0)return 0;
  if(ageMs<=120000&&accM>0&&accM<=20)return 3;
  if(ageMs<=900000&&accM>0&&accM<=100)return 2;
  return 1;
 }
 // Measured transport history: EWMA success + latency per ladder
 // entry. Picking uses expected delivery time from measurements;
 // with no history the ladder order is the prior, store last.
 static final class LinkStats{
  final double[] ok=new double[LADDER.length];
  final double[] ms=new double[LADDER.length];
  final int[] n=new int[LADDER.length];
  synchronized void record(String name,boolean success,long latencyMs){
   for(int i=0;i<LADDER.length;i++)if(LADDER[i].equals(name)){
    double k=n[i]==0?1:0.3;
    ok[i]+=k*((success?1:0)-ok[i]);
    if(latencyMs>0)ms[i]+=k*(latencyMs-ms[i]);
    n[i]++;return;}
  }
  synchronized String pickMeasured(boolean[] present){
   String best=null;double bestScore=Double.MAX_VALUE;
   for(int i=0;i<LADDER.length-1;i++){
    if(present==null||i>=present.length||!present[i])continue;
    double score=n[i]==0?1000.0*(i+1)
     :(ms[i]>0?ms[i]:1000)/Math.max(0.05,ok[i]);
    if(score<bestScore){bestScore=score;best=LADDER[i];}
   }
   return best==null?"store":best;
  }
 }
 // Report line for the model: measured transport + fix quality.
 // satTx is always "none" on this watch; phone-sat means a paired
 // phone client is present to relay, not that a satellite send
 // happened.
 static String report(boolean[] present,long fixAgeMs,double accM){
  return "link="+pick(present)+" gnss="+fixQuality(fixAgeMs,accM)
   +" satTx=none";
 }
}
