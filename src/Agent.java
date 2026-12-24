package dev.doit.orbit;
import java.util.*;
// Real-agent loop core (1.8.37): act -> observe -> verify -> decide
// the next step, until the model itself says the goal is done.
// Pure logic only: no Android, no domain name, no phrase. The app
// executes generic primitives and reads the resulting state back;
// whether a step worked is a measured verdict, never an assumption.
// A step that cannot be read back is reported UNVERIFIED as-is, so
// the model (and the screen) can never claim it as done.
final class Agent{
 static final int OBSERVED=0,VERIFIED=1,UNVERIFIED=2,FAILED=3;
 static String verdictName(int v){
  return v==VERIFIED?"verified":v==UNVERIFIED?"unverified"
   :v==FAILED?"failed":"observed";
 }
 // Tools that change watch state (side effects) vs tools that only
 // read. Names only; execution lives in Main.execAct.
 static boolean isAct(String name){
  return name.equals("timer")||name.equals("alarm")
   ||name.equals("vibrate")||name.equals("torch")
   ||name.equals("bright")||name.equals("volume")
   ||name.equals("open")||name.equals("wait")
   ||name.equals("save")||name.equals("undo")
   ||name.equals("pulse")||name.equals("calibrate")
   ||name.equals("relay")||name.equals("node");
 }
 static boolean isObserve(String name){
  return name.equals("fetch")||name.equals("web")
   ||name.equals("image")||name.equals("map")
   ||name.equals("device")||name.equals("find")
   ||name.equals("signal")||name.equals("recall")
   ||name.equals("gateway"); // delegation reply is data; gateway-side effects stay unverified here
 }
 // Round budget: the model decides when to stop (!none / no tools);
 // this only bounds cost. Low power / local model get fewer rounds.
 static int maxRounds(boolean api,boolean lowPower){
  if(!api)return 2;
  return lowPower?3:6;
 }
 // Continue while tools actually ran and budget remains. An empty
 // tool list is the model saying the goal is done (or needs nothing).
 static boolean shouldContinue(int round,int maxRounds,
     int ranTools,boolean api){
  return api&&ranTools>0&&round+1<maxRounds;
 }
 // Read-back verification helpers.
 static int verifyNum(double expected,double observed,double tol){
  if(Double.isNaN(observed))return FAILED;
  return Math.abs(expected-observed)<=tol?VERIFIED:FAILED;
 }
 static int verifyText(String expected,String observed){
  if(observed==null)return FAILED;
  return expected.equals(observed)?VERIFIED:FAILED;
 }
 // One executed step: what ran, what was read back, the verdict.
 static final class Step{
  final int round,verdict;final String name,arg,observed;
  Step(int round,String name,String arg,String observed,int verdict){
   this.round=round;this.name=name;this.arg=arg;
   this.observed=observed;this.verdict=verdict;
  }
  String line(){
   return "step r"+round+" "+name+(arg.isEmpty()?"":" "+arg)
    +" -> "+observed+" ["+verdictName(verdict)+"]";
  }
 }
 // Task journal: every step of one request, in order. Fed back to
 // the model each round (so it decides the next action from real
 // observations) and into the screen facts (so the final screen
 // shows only what actually happened).
 static final class Journal{
  final ArrayList<Step> steps=new ArrayList<>();
  void add(int round,String name,String arg,String observed,int verdict){
   if(steps.size()<40)steps.add(new Step(round,name,arg,observed,verdict));
  }
  int count(int verdict){
   int n=0;for(Step s:steps)if(s.verdict==verdict)n++;return n;
  }
  boolean anyAct(){
   for(Step s:steps)if(isAct(s.name))return true;return false;
  }
  boolean anyFailed(){return count(FAILED)>0;}
  String lines(){
   StringBuilder b=new StringBuilder();
   for(Step s:steps)b.append(s.line()).append('\n');
   return b.toString();
  }
  String summary(){
   if(steps.isEmpty())return "";
   return "journal steps="+steps.size()
    +" verified="+count(VERIFIED)
    +" unverified="+count(UNVERIFIED)
    +" failed="+count(FAILED)
    +" observed="+count(OBSERVED);
  }
  // Steps-component items (state|text per line) from real execution:
  // done = verified/observed, now = unverified (requested, result
  // not read back), next = failed (needs another way). Text is the
  // tool name and its read-back value only; no invented wording.
  String stepsItems(){
   StringBuilder b=new StringBuilder();
   for(Step s:steps){
    String state=s.verdict==FAILED?"next"
     :s.verdict==UNVERIFIED?"now":"done";
    b.append(state).append('|').append(s.name);
    if(!s.observed.isEmpty())b.append(' ').append(s.observed);
    b.append('\n');
   }
   return b.toString().trim();
  }
  // Live progress flash: tool names with a verdict symbol only.
  String flash(){
   StringBuilder b=new StringBuilder();
   for(Step s:steps){
    if(b.length()>0)b.append(" · ");
    b.append(s.name).append(' ')
     .append(s.verdict==FAILED?"✕"
      :s.verdict==UNVERIFIED?"…":"✓");
   }
   String f=b.toString();
   return f.length()>42?f.substring(f.length()-42):f;
  }
 }
 // Undo stack: inverse primitives captured from the state BEFORE an
 // action changed it. Only reversible actions push an inverse;
 // the rest are honestly not undoable and push nothing.
 static final class Undo{
  final ArrayList<String[]> stack=new ArrayList<>(); // [label,tool,arg]
  void push(String label,String tool,String arg){
   stack.add(new String[]{label,tool,arg});
   while(stack.size()>12)stack.remove(0);
  }
  String[] pop(){
   return stack.isEmpty()?null:stack.remove(stack.size()-1);
  }
  int size(){return stack.size();}
 }
}
