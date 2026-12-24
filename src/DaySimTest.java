package dev.doit.orbit;
import java.util.*;
import java.io.*;
// Test-only: one-day simulation (1.8.38 logic). Not packaged in APK.
// Sensor streams and the model decision are SIMULATED inputs; the
// code under test is the shipped logic itself: Dyn.Novelty,
// Dyn.shouldAsk, Sat.policy, Agent journal/verify/round budget.
// Tick = 15s, the same cadence as Main.autoCheck.
class DaySimTest{
 static Random rng=new Random(20261223L);
 static double g(double mu,double sd){return mu+rng.nextGaussian()*sd;}
 // hour -> [motion,bpm,idleProb,busyProb]
 static double[] profile(double h){
  if(h<6.5)return new double[]{0.05,52,0.98,0.0};        // sleep, charging
  if(h<7.5)return new double[]{0.6,78,0.2,0.3};          // wake up
  if(h<9)return new double[]{1.4,96,0.05,0.2};           // commute walk
  if(h<12)return new double[]{0.25,72,0.55,0.45};        // work
  if(h<13)return new double[]{0.9,88,0.1,0.25};          // lunch walk
  if(h<18)return new double[]{0.25,73,0.55,0.45};        // work
  if(h<19)return new double[]{2.6,138,0.0,0.35};         // exercise
  if(h<22.5)return new double[]{0.4,70,0.6,0.3};         // evening
  return new double[]{0.08,55,0.95,0.0};                 // wind down
 }
 public static void main(String[] a)throws Exception{
  Dyn.Novelty nov=new Dyn.Novelty();
  double battery=a.length>0?45:62,temp=31.0,pressure=1013.0;
  long lastAsk=-900000; // ms since day start; heartbeat from start
  int asks=0,askNovel=0,askHeart=0,silent=0,say=0,act=0;
  int satOffProactive=0,ticks=0;
  double[] satOn=new double[5];
  double drainDay=0,chargeDay=0,minBat=100,maxTemp=0;
  // injected events: tick -> [channel, value]
  Map<Integer,double[]> events=new HashMap<>();
  events.put(7*240+40,new double[]{0,7.5});     // 07:10 sharp motion spike
  events.put(10*240+120,new double[]{1,128});   // 10:30 bpm jump at desk
  events.put(14*240,new double[]{2,-6.0});      // 14:00 pressure drop step
  events.put(18*240+100,new double[]{0,9.0});   // 18:25 exercise peak spike
  events.put(21*240+160,new double[]{1,118});   // 21:40 bpm jump evening
  int eventsSeen=0,eventsAsked=0;
  StringBuilder hourly=new StringBuilder();
  int[] hAsk=new int[24];double[] hBat=new double[24],hTemp=new double[24];
  for(int tick=0;tick<5760;tick++){
   ticks++;
   double h=tick/240.0;int hh=(int)h;
   double[] p=profile(h);
   boolean idle=rng.nextDouble()<p[2];
   boolean busy=!idle&&rng.nextDouble()<p[3];
   double motion=Math.max(0,g(p[0],p[0]*0.35+0.02));
   double peak=motion*g(1.5,0.3);
   boolean bpmMeasured=rng.nextDouble()<0.7;
   double bpm=g(p[1],3);
   pressure+=g(0,0.004);
   double[] ev=events.get(tick);
   if(ev!=null){
    eventsSeen++;
    if(ev[0]==0){motion=ev[1];peak=ev[1]*1.6;}
    if(ev[0]==1){bpm=ev[1];bpmMeasured=true;}
    if(ev[0]==2)pressure+=ev[1];
   }
   // shipped novelty logic, same channels as Main.autonomousCheck
   double z=0;
   z=Math.max(z,nov.observe("motion",motion));
   z=Math.max(z,nov.observe("peak",peak));
   if(bpmMeasured)z=Math.max(z,nov.observe("bpm",bpm));
   z=Math.max(z,nov.observe("pressure",pressure));
   // shipped SAT policy
   boolean[] sat=Sat.policy((int)Math.round(battery),(int)(temp*10),idle,busy);
   for(int i=0;i<5;i++)if(sat[i])satOn[i]++;
   long nowMs=tick*15000L;
   boolean ask=false;
   // shipped gate: SAT proactive, or strong novelty with battery/heat ok
   boolean gate=sat[4]||(Dyn.strongNovelty(z)&&battery>=25&&temp<=40.0);
   if(!gate){if(Dyn.shouldAsk(z,nowMs-lastAsk))satOffProactive++;}
   else if(Dyn.shouldAsk(z,nowMs-lastAsk))ask=true;
   if(ask){
    asks++;hAsk[hh]++;
    if(z>=4.0)askNovel++;else askHeart++;
    if(ev!=null)eventsAsked++;
    lastAsk=nowMs;
    // SIMULATED model decision (stub, not an LLM): strong deviation
    // sometimes speaks/acts, heartbeat almost always silent.
    double r=rng.nextDouble();
    if(z>=8&&r<0.5)act++;else if(z>=4&&r<0.45)say++;else silent++;
    battery-=0.012; // one model call, assumed cost
   }
   // battery / thermal model (assumptions, stated in report)
   boolean charging=a.length==0&&h<6.5;
   double load=0.55; // base %/h: watch + wake listen
   for(int i=0;i<5;i++)if(sat[i])load+=0.10*Sat.ENERGY[i];
   if(busy)load+=0.9;
   if(charging){double c=Math.min(100-battery,14.0/240);battery+=c;chargeDay+=c;}
   else{double d=load/240;battery-=d;drainDay+=d;}
   battery=Math.max(0,Math.min(100,battery));
   minBat=Math.min(minBat,battery);
   double heatTarget=charging?33:(busy?38.5:(idle?31.5:34.5));
   if(sat[3])heatTarget+=1.5;
   temp+=(heatTarget-temp)*0.01+g(0,0.01);
   maxTemp=Math.max(maxTemp,temp);
   hBat[hh]=battery;hTemp[hh]=Math.max(hTemp[hh],temp);
  }
  // ---- agent tasks across the day (scripted tool outcomes) ----
  // Each task: rounds of generic tools; read-back verified with
  // Agent.verifyNum; injected failures must recover next round.
  int tasks=0,taskDone=0,rounds=0,steps=0,verified=0,unverified=0,
      failed=0,observed=0,recovered=0,undoUsed=0;
  String[] taskNames={"timer","bright","volume","torch","save","fetch",
   "timer","volume","bright","save","map","timer","torch","volume",
   "fetch","bright","save","timer","volume","image","bright","save",
   "timer","undo"};
  for(int t=0;t<taskNames.length;t++){
   tasks++;
   Agent.Journal j=new Agent.Journal();
   Agent.Undo undo=new Agent.Undo();
   boolean lowPower=t>=20; // evening low battery rounds
   int maxR=Agent.maxRounds(true,lowPower);
   boolean injectFail=(t%5==2);       // first attempt fails
   boolean done=false;int round=0;
   while(round<maxR&&!done){
    rounds++;
    String tool=taskNames[t];
    if(round>0&&injectFail){tool="fetch";} // different way, recovery
    double expected=50,readback=expected;
    int verdict;
    if(injectFail&&round==0){
     verdict=Agent.FAILED;readback=Double.NaN;
    }else if(tool.equals("torch")||tool.equals("undo")){
     verdict=Agent.UNVERIFIED;
     if(tool.equals("undo"))undoUsed++;
    }else if(!Agent.isAct(tool)){
     verdict=Agent.OBSERVED;
    }else{
     verdict=Agent.verifyNum(expected,readback,1.0);
     undo.push(tool,tool,"50");
    }
    j.add(round,tool,"",Agent.verdictName(verdict),verdict);
    steps++;
    if(verdict==Agent.VERIFIED)verified++;
    else if(verdict==Agent.UNVERIFIED)unverified++;
    else if(verdict==Agent.FAILED)failed++;
    else observed++;
    if(verdict!=Agent.FAILED){
     done=true;
     if(injectFail&&round>0)recovered++;
    }
    if(!Agent.shouldContinue(round,maxR,1,true)&&!done)break;
    round++;
   }
   if(done)taskDone++;
  }
  for(int hh=0;hh<24;hh++)
   hourly.append(String.format(Locale.US,"%d,%d,%.1f,%.1f%n",
     hh,hAsk[hh],hBat[hh],hTemp[hh]));
  PrintWriter w=new PrintWriter(new FileWriter(
    System.getProperty("daysim.out","/tmp/daysim-hourly.csv")));
  w.print(hourly);w.close();
  System.out.printf(Locale.US,
   "ticks=%d asks=%d novel=%d heart=%d silent=%d say=%d act=%d%n",
   ticks,asks,askNovel,askHeart,silent,say,act);
  System.out.printf(Locale.US,
   "events=%d eventsAskedSameTick=%d satBlockedAsks=%d%n",
   eventsSeen,eventsAsked,satOffProactive);
  System.out.printf(Locale.US,
   "satOnPct sensor=%.0f hires=%.0f fft=%.0f parallel=%.0f proactive=%.0f%n",
   satOn[0]/ticks*100,satOn[1]/ticks*100,satOn[2]/ticks*100,
   satOn[3]/ticks*100,satOn[4]/ticks*100);
  System.out.printf(Locale.US,
   "battery end=%.1f min=%.1f drain=%.1f charge=%.1f maxTemp=%.1f%n",
   battery,minBat,drainDay,chargeDay,maxTemp);
  System.out.printf(Locale.US,
   "tasks=%d done=%d rounds=%d steps=%d verified=%d unverified=%d failed=%d observed=%d recovered=%d undo=%d%n",
   tasks,taskDone,rounds,steps,verified,unverified,failed,observed,
   recovered,undoUsed);
  if(asks==0||taskDone!=tasks)throw new AssertionError("day sim");
  System.out.println("DaySimTest ALL PASS");
 }
}
