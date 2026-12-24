package dev.doit.orbit;
import java.math.BigInteger;
import java.util.*;
// SAT policy + VHRX virtualization + parallel bots. No network/key.
class Core1817Test{
 static int n;
 static void check(boolean ok,String name){
  if(!ok)throw new AssertionError(name);
  n++;System.out.println("PASS "+name);
 }
 public static void main(String[] args)throws Exception{
  // DPLL: satisfiable and unsatisfiable CNF.
  boolean[] out=new boolean[2];
  check(Sat.solve(Arrays.asList(new int[]{1,2},new int[]{-1,2}),2,out)&&out[1],
   "sat dpll sat");
  check(!Sat.solve(Arrays.asList(new int[]{1},new int[]{-1}),1,new boolean[1]),
   "sat dpll unsat");
  // Policy: normal state enables parallel+proactive; heat disables
  // hires/parallel; low battery disables proactive; idle is quiet.
  boolean[] normal=Sat.policy(90,250,false,true);
  check(normal[3]&&normal[4]&&normal[0],"sat policy normal parallel");
  boolean[] hot=Sat.policy(90,420,false,true);
  check(!hot[1]&&!hot[3],"sat policy heat blocks hires/parallel");
  boolean[] low=Sat.policy(20,250,false,false);
  check(!low[4]&&!low[2],"sat policy low battery blocks proactive/fft");
  boolean[] idle=Sat.policy(90,250,true,false);
  check(!idle[1]&&!idle[2]&&!idle[4],"sat policy idle quiet");
  check(Sat.satisfies(Sat.policyClauses(90,420,false,true),hot),
   "sat policy satisfies cnf");
  // Virt: time-sharing finishes all tiles, fairness bounded, lanes.
  Virt v=new Virt(2,1,4);
  v.submit("a",false,10);v.submit("b",false,10);v.submit("c",true,8);
  check(v.runAll()==3&&v.pending()==0,"virt all tiles finish");
  check(v.fairness()>0.9,"virt fairness "+v.fairness());
  check(v.report().contains("cpu=2"),"virt report");
  // Checkpoint into VHRX virtual RAM by snapshot name.
  Vhrx vhrx=new Vhrx(Vhrx.parseSize("2^256"),1<<20,1<<20);
  vhrx.write(BigInteger.valueOf(4096),"state".getBytes("UTF-8"));
  check(Virt.checkpoint(vhrx,"a").equals("virt-a"),"virt checkpoint name");
  check(new String(vhrx.read(BigInteger.valueOf(4096),5),"UTF-8").equals("state"),
   "vhrx bigint read/write");
  // Bots: parallel jobs really overlap and keep real states/order.
  Virt v2=new Virt(2,1,4);Bots bots=new Bots(v2);
  List<String> order=Collections.synchronizedList(new ArrayList<>());
  long t0=System.currentTimeMillis();
  bots.runAll(Arrays.asList("quote","web","map"),Arrays.asList(
   ()->{Thread.sleep(300);order.add("quote");},
   ()->{Thread.sleep(300);order.add("web");},
   ()->{Thread.sleep(300);order.add("map");}),true);
  long elapsed=System.currentTimeMillis()-t0;
  check(elapsed<700,"bots parallel overlap "+elapsed+"ms");
  check(bots.bots.stream().allMatch(b->b.state.equals("done")),"bots all done");
  check(bots.report().contains("quote|done|teal"),"bots report real state");
  // Serial mode + error state.
  Bots b2=new Bots(null);
  b2.runAll(Arrays.asList("x"),Arrays.asList(
   ()->{throw new Exception("boom");}),false);
  check(b2.bots.get(0).state.equals("error"),"bots error state");
  System.out.println("Core1817Test PASS "+n);
 }
}
