package dev.doit.orbit;
import java.util.*;
// VHRX virtualization layer: physical-independent virtual CPU/GPU
// lanes with time-sharing. Work is submitted as tiles with a cost;
// the scheduler grants round-robin slices per lane so no tenant
// starves, whatever physical core actually runs it. Virtual RAM is
// Vhrx (BigInt addresses); a checkpoint is a Vhrx snapshot, so a
// tenant's state can migrate by name. Honest limit: total physical
// compute/bandwidth is unchanged; this is isolation + fairness.
final class Virt{
 static final class Tile{
  final String tenant;final boolean gpu;long cost,done;
  Tile(String t,boolean g,long c){tenant=t;gpu=g;cost=c;}
 }
 final int cpuLanes,gpuLanes;final long slice;
 final ArrayDeque<Tile> cpuQ=new ArrayDeque<>(),gpuQ=new ArrayDeque<>();
 final HashMap<String,Long> granted=new HashMap<>();
 long slices;
 Virt(int cpuLanes,int gpuLanes,long slice){
  this.cpuLanes=Math.max(1,cpuLanes);this.gpuLanes=Math.max(1,gpuLanes);
  this.slice=Math.max(1,slice);
 }
 synchronized void submit(String tenant,boolean gpu,long cost){
  (gpu?gpuQ:cpuQ).add(new Tile(tenant,gpu,Math.max(1,cost)));
 }
 synchronized int pending(){return cpuQ.size()+gpuQ.size();}
 // Grant one time slice on each lane. Returns tiles finished now.
 synchronized ArrayList<Tile> tick(){
  ArrayList<Tile> finished=new ArrayList<>();
  for(int lane=0;lane<cpuLanes;lane++)grant(cpuQ,finished);
  for(int lane=0;lane<gpuLanes;lane++)grant(gpuQ,finished);
  return finished;
 }
 void grant(ArrayDeque<Tile> q,ArrayList<Tile> finished){
  Tile t=q.poll();if(t==null)return;
  long g=Math.min(slice,t.cost-t.done);
  t.done+=g;slices++;
  granted.merge(t.tenant,g,Long::sum);
  if(t.done>=t.cost)finished.add(t);else q.add(t); // round-robin tail
 }
 // Run until all queued tiles finish. Bounded to avoid a stuck queue.
 synchronized int runAll(){
  int done=0,guard=0;
  while(pending()>0&&guard++<100000)done+=tick().size();
  return done;
 }
 // Jain fairness over granted slices per tenant, 1.0 = perfectly fair.
 synchronized double fairness(){
  if(granted.isEmpty())return 1.0;
  double sum=0,sq=0;
  for(long v:granted.values()){sum+=v;sq+=(double)v*v;}
  return sq==0?1.0:(sum*sum)/(granted.size()*sq);
 }
 // Checkpoint tenant state into VHRX virtual RAM by snapshot name.
 static String checkpoint(Vhrx vhrx,String tenant){
  String name="virt-"+tenant;
  vhrx.snapshot(name);
  return name;
 }
 synchronized String report(){
  return "virt cpu="+cpuLanes+" gpu="+gpuLanes+" slices="+slices
   +" tenants="+granted.size()
   +(granted.isEmpty()?"":" fairness="+String.format(Locale.US,"%.2f",fairness()));
 }
}
// Resource pressure governor: when battery/heat/heap pressure rises,
// background lanes narrow and defer, the frame cadence slows, and
// oversized working data spills into VHRX sparse space instead of
// RAM -- so the foreground interaction keeps its slice and the watch
// does not heat up chasing background work. Honest limit: total
// physical compute, bandwidth and storage are unchanged; pressure
// is shed by deferring and spilling, never by inventing capacity.
// Foreground performance is protected by admission control, not by
// making the hardware faster.
final class Governor{
 static final class Plan{
  int maxParallel;long frameMs;boolean deferBackground;
  int spillBytes;double pressure;
  String report(){
   return "governor pressure="+String.format(Locale.US,"%.2f",pressure)
    +" parallel="+maxParallel+" frameMs="+frameMs
    +" defer="+(deferBackground?1:0)+" spillBytes="+spillBytes;
  }
 }
 static Plan plan(int batteryPct,int tempC10,double heapRatio){
  return plan(batteryPct,tempC10,heapRatio,false);
 }
 static Plan plan(int batteryPct,int tempC10,double heapRatio,
   boolean emergency){
  double heat=Math.max(0,(tempC10-350)/150.0);        // 35C..50C
  double batt=batteryPct>=40?0:(40-batteryPct)/40.0;  // below 40%
  double heap=Math.max(0,(heapRatio-.55)/.45);        // above 55%
  double pressure=Math.min(1,Math.max(heat,Math.max(batt,heap)));
  Plan p=new Plan();p.pressure=pressure;
  p.maxParallel=pressure>.66?1:pressure>.33?2:4;
  p.frameMs=pressure>.66?340:pressure>.33?240:170;
  p.deferBackground=pressure>.5;
  p.spillBytes=pressure>.66?2000:pressure>.33?4000:6000;
  if(emergency){
   // Emergency cadence: the character and dynamic screen stay
   // alive on the same renderer, just at OLED-friendly rates.
   // Background work always defers; foreground keeps its slice.
   p.maxParallel=1;
   p.frameMs=batteryPct<25?800:500;
   p.deferBackground=true;
   p.spillBytes=Math.min(p.spillBytes,1500);
  }
  return p;
 }
 // Working data beyond the spill budget leaves RAM for VHRX sparse
 // space; the prompt keeps head+tail plus the spill reference.
 static String spillView(String data,int budget,String ref){
  if(data==null||data.length()<=budget)return data==null?"":data;
  int head=budget*3/5,tail=budget-head;
  return data.substring(0,head)
   +"\n[spilled "+data.length()+" chars to VHRX "+ref+"]\n"
   +data.substring(data.length()-tail);
 }
}
