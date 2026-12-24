package dev.doit.orbit;
import java.util.*;
import java.util.concurrent.*;
// Parallel bot workers: independent jobs (data tools) run at the same
// time on virtual CPU lanes, each bot's name/state coming only from
// the real job it ran. Results keep submission order. The bot list
// is reported to the model as data, so a Bots screen shows actual
// running work, never invented agents.
final class Bots{
 static final String[] COLORS={"teal","purple","blue","black","red","orange"};
 static final class Bot{
  final String name,color;volatile String state="next";volatile long ms;
  Bot(String n,int i){name=n;color=COLORS[i%COLORS.length];}
  String line(){return name+"|"+state+"|"+color+"|"
   +("done".equals(state)?"happy":"error".equals(state)?"alert":"thinking");}
 }
 interface Job{void run()throws Exception;}
 final ArrayList<Bot> bots=new ArrayList<>();
 final Virt virt;
 Bots(Virt virt){this.virt=virt;}
 // Run jobs in parallel when allowed, serially otherwise. Either way
 // every bot ends done/error with its real elapsed time.
 void runAll(List<String> names,List<Job> jobs,boolean parallel){
  runAll(names,jobs,parallel,4);
 }
 // maxParallel is the governor lane budget under resource pressure:
 // fewer concurrent bots, same submission-order results.
 void runAll(List<String> names,List<Job> jobs,boolean parallel,int maxParallel){
  bots.clear();
  for(int i=0;i<names.size();i++)bots.add(new Bot(names.get(i),i));
  if(virt!=null)for(Bot b:bots)virt.submit(b.name,false,1);
  if(parallel&&jobs.size()>1){
   ExecutorService pool=Executors.newFixedThreadPool(
    Math.max(1,Math.min(jobs.size(),maxParallel)));
   ArrayList<Future<?>> futs=new ArrayList<>();
   for(int i=0;i<jobs.size();i++){
    final int k=i;
    futs.add(pool.submit(()->{runOne(k,jobs.get(k));return null;}));
   }
   for(Future<?> f:futs){try{f.get();}catch(Exception ignored){}}
   pool.shutdown();
  }else{
   for(int i=0;i<jobs.size();i++)runOne(i,jobs.get(i));
  }
  if(virt!=null)virt.runAll();
 }
 void runOne(int i,Job job){
  Bot b=bots.get(i);b.state="now";
  long t0=System.currentTimeMillis();
  try{job.run();b.state="done";}
  catch(Exception e){b.state="error";}
  b.ms=System.currentTimeMillis()-t0;
 }
 String report(){
  if(bots.isEmpty())return "";
  StringBuilder b=new StringBuilder("bots\n");
  for(Bot bot:bots)b.append(bot.line()).append(" ms=").append(bot.ms).append('\n');
  return b.toString();
 }
}
