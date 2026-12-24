package dev.doit.orbit;
import java.util.*;
// Survival state, computed only from measured values (1.8.52).
// This is not a scenario table and holds no fixed sentence: it
// turns battery samples, GNSS fix age/accuracy, mesh peers/queue,
// measured transport presence and the Chirp/City link arithmetic
// into one state line the model (GPT normally, the on-device
// speaking agent in black mode) decides from. Anything unmeasured
// stays explicitly unknown; no coordinate, peer, horizon or
// delivery is invented.
final class Survival{
 // Battery horizon from measured samples [timeMs,pct]: linear
 // drain fit over the window. NaN when there is not enough
 // measured drain to say (flat, charging, too short).
 static double horizonHours(List<long[]> samples){
  if(samples==null||samples.size()<2)return Double.NaN;
  long t0=samples.get(0)[0],t1=samples.get(samples.size()-1)[0];
  double p0=samples.get(0)[1],p1=samples.get(samples.size()-1)[1];
  double hours=(t1-t0)/3600000.0;
  if(hours<0.25||p0-p1<1)return Double.NaN;
  double drainPerHour=(p0-p1)/hours;
  if(drainPerHour<=0)return Double.NaN;
  return p1/drainPerHour;
 }
 // SOS/relay transmission plan for a payload: City frames for a
 // LoRa-class link + Chirp repetition copies for the measured
 // peer situation. Queued is not delivered; this is airtime
 // arithmetic only, labelled as such by callers.
 static final class Plan{
  int frames,reps;double airSec,landProb;
  String line(){
   return "frames="+frames+" reps~"+reps+" airtime~"
    +String.format(Locale.US,"%.1f",airSec)+"s land="
    +(Double.isNaN(landProb)?"unknown":
      "~"+String.format(Locale.US,"%.2f",landProb)+" (estimate)");
  }
 }
 static Plan sosPlan(int payloadBytes,int peers){
  return sosPlan(payloadBytes,peers,Double.NaN);
 }
 // marginDb is a measured Chirp decision margin when a receiver
 // actually measured one; NaN means no channel measurement exists
 // here, so no landing probability is invented (reps=1 planning
 // copy, land=unknown). Peers alone never imply a probability.
 static Plan sosPlan(int payloadBytes,int peers,double marginDb){
  Plan p=new Plan();
  int bytes=Math.max(1,payloadBytes);
  p.frames=City.fragment(1,City.PRIO_SOS,Mesh.DEFAULT_TTL,0,
   new byte[bytes],true).size();
  if(Double.isNaN(marginDb)){p.reps=1;p.landProb=Double.NaN;}
  else{
   p.reps=Chirp.repsForMargin(marginDb,0.99,64);
   p.landProb=Chirp.repProb(Chirp.successFromMargin(marginDb),p.reps);
  }
  p.airSec=p.frames*p.reps*City.airtimeSec(City.FRAME_MAX,"LONG_FAST");
  return p;
 }
 // Speaking gate: normal mode speaks only in talk mode (GPT
 // persona); black mode the local agent speaks its own sentence
 // regardless, because in a disaster the wearer may not be able
 // to look at the face. Stop button/word still cancels.
 static boolean speakGate(boolean black,boolean talk,boolean hasText){
  return hasText&&(black||talk);
 }
 // Autonomous pass gate. Normal: GPT + SAT/strong-novelty as
 // before. Black: local agent, but heat and a near-empty battery
 // still stop it unless the deviation is strong; the model
 // itself decides silent/say/act from measured values.
 static boolean autoAllowed(boolean black,boolean gptReady,
   boolean satOk,boolean strong,int batPct,int tempC10){
  if(tempC10>400)return false;
  if(black)return batPct>=15||strong;
  return gptReady&&(satOk||strong);
 }
 // One measured state line. fixAgeMs<0 / bpm<=0 / horizon NaN
 // mean unmeasured and are reported that way.
 static String report(boolean black,int batPct,double horizonH,
   boolean[] present,int peers,int queued,long fixAgeMs,double accM,
   int bpm,boolean motionSeen){
  StringBuilder b=new StringBuilder("survival mode=");
  b.append(black?"black_local_speaking":"normal_gpt");
  b.append(" battery=").append(batPct).append('%');
  b.append(" horizon=").append(Double.isNaN(horizonH)?"unknown"
   :String.format(Locale.US,"%.1fh",horizonH));
  b.append(' ').append(SatLink.report(present,fixAgeMs,accM));
  b.append(" peers=").append(peers).append(" queued=").append(queued);
  b.append(bpm>0?" bpm="+bpm:" bpm=unmeasured");
  b.append(motionSeen?" motion=measured":" motion=unmeasured");
  return b.toString();
 }
}
