package dev.doit.orbit;
import java.util.*;
// SAT execution policy. Boolean variables for watch features, CNF
// constraints from battery/heat/idle/busy, DPLL solver, then the
// satisfying assignment with the best utility-minus-energy score.
// Honest scope: this chooses a feature configuration; it does not
// control hardware current directly.
final class Sat{
 // 1.8.44: the engine Donguk gave earlier, extended in place.
 // Indices 0..4 keep their meaning; gps/mesh/body join the same
 // CNF so emergency power choices are solved, not hand-branched.
 static final String[] VARS={"sensor","hires","fft","parallel",
  "proactive","gps","mesh","body"};
 static final double[] ENERGY={1.0,1.6,1.2,1.4,0.7,1.8,0.8,1.1};
 static final double[] UTILITY={1.5,1.2,0.9,1.6,1.0,2.2,2.0,1.0};
 // DPLL with unit propagation. Literal: var index+1, negative = not.
 static boolean solve(List<int[]> clauses,int nVars,boolean[] out){
  return dpll(clauses,new Boolean[nVars],out);
 }
 static boolean dpll(List<int[]> clauses,Boolean[] a,boolean[] out){
  // unit propagation
  boolean changed=true;
  while(changed){
   changed=false;
   for(int[] c:clauses){
    int unassigned=0,last=0;boolean sat=false;
    for(int lit:c){
     int v=Math.abs(lit)-1;
     if(a[v]==null){unassigned++;last=lit;}
     else if(a[v]==(lit>0)){sat=true;break;}
    }
    if(sat)continue;
    if(unassigned==0)return false;
    if(unassigned==1){a[Math.abs(last)-1]=last>0;changed=true;}
   }
  }
  int pick=-1;
  for(int i=0;i<a.length;i++)if(a[i]==null){pick=i;break;}
  if(pick<0){
   for(int i=0;i<a.length;i++)out[i]=a[i];
   return true;
  }
  for(boolean val:new boolean[]{true,false}){
   Boolean[] b=a.clone();b[pick]=val;
   if(dpll(clauses,b,out))return true;
  }
  return false;
 }
 static boolean satisfies(List<int[]> clauses,boolean[] a){
  for(int[] c:clauses){
   boolean sat=false;
   for(int lit:c)if(a[Math.abs(lit)-1]==(lit>0)){sat=true;break;}
   if(!sat)return false;
  }
  return true;
 }
 // Policy CNF from live state. tempC10 = tenths of a degree C.
 static List<int[]> policyClauses(int batteryPct,int tempC10,boolean idle,boolean busy){
  return policyClauses(batteryPct,tempC10,idle,busy,false);
 }
 static List<int[]> policyClauses(int batteryPct,int tempC10,boolean idle,
   boolean busy,boolean emergency){
  List<int[]> c=new ArrayList<>();
  c.add(new int[]{-3,1});            // fft -> sensor
  c.add(new int[]{-4,2});            // parallel -> hires render path
  c.add(new int[]{-8,1});            // body twin -> sensor source
  if(!emergency){c.add(new int[]{-6});c.add(new int[]{-7});} // gps/mesh: emergency only
  else{
   c.add(new int[]{1});              // sensors stay measured
   c.add(new int[]{-5});             // no proactive model passes
   c.add(new int[]{-3});             // no fft
   if(batteryPct>=12)c.add(new int[]{6}); else c.add(new int[]{-6});
   if(batteryPct>=8)c.add(new int[]{7}); else c.add(new int[]{-7});
   if(batteryPct<50)c.add(new int[]{-2}); // hires off under half
   if(batteryPct<40||tempC10>400)c.add(new int[]{-4});
   if(batteryPct<25)c.add(new int[]{-8}); // body render shed last-ish
  }
  if(tempC10>400){c.add(new int[]{-2});c.add(new int[]{-4});} // heat: no hires/parallel
  if(batteryPct<25){c.add(new int[]{-5});c.add(new int[]{-3});} // low battery
  if(batteryPct<15)c.add(new int[]{-4});
  if(idle){c.add(new int[]{-2});c.add(new int[]{-3});c.add(new int[]{-5});}
  if(busy&&tempC10<=400)c.add(new int[]{2}); // work in front: hires on
  if(!idle&&batteryPct>=25)c.add(new int[]{1}); // awake: sensors on
  return c;
 }
 // Best satisfying assignment by utility - 0.55*energy. Feasibility of
 // every candidate is decided by the SAT solver's clause check.
 static boolean[] policy(int batteryPct,int tempC10,boolean idle,boolean busy){
  return policy(batteryPct,tempC10,idle,busy,false);
 }
 static boolean[] policy(int batteryPct,int tempC10,boolean idle,
   boolean busy,boolean emergency){
  List<int[]> clauses=policyClauses(batteryPct,tempC10,idle,busy,emergency);
  boolean[] probe=new boolean[VARS.length];
  if(!solve(clauses,VARS.length,probe)){
   // relax the busy->hires demand rather than fail open
   clauses.removeIf(cl->cl.length==1&&cl[0]==2);
   if(!solve(clauses,VARS.length,probe))return new boolean[VARS.length];
  }
  boolean[] best=null;double bestScore=-1e18;
  for(int mask=0;mask<(1<<VARS.length);mask++){
   boolean[] a=new boolean[VARS.length];
   double score=0;
   for(int i=0;i<VARS.length;i++){
    a[i]=(mask>>i&1)==1;
    if(a[i])score+=UTILITY[i]-0.55*ENERGY[i];
   }
   if(satisfies(clauses,a)&&score>bestScore){bestScore=score;best=a;}
  }
  return best==null?probe:best;
 }
 static String report(boolean[] p){
  StringBuilder b=new StringBuilder("sat");
  for(int i=0;i<VARS.length;i++)b.append(' ').append(VARS[i]).append('=').append(p[i]?1:0);
  return b.toString();
 }
}
