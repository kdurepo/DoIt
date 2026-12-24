package dev.doit.orbit;
import java.util.*;
// Test-only: agent loop/journal/undo fixtures. Not packaged in APK.
class AgentTest{
 static void check(boolean ok,String name){
  if(!ok)throw new AssertionError(name);
  System.out.println("PASS "+name);
 }
 public static void main(String[] args){
  // Act vs observe classification covers the whole registry.
  int classified=0;
  for(String[] t:Dyn.REGISTRY)
   if(Agent.isAct(t[0])^Agent.isObserve(t[0]))classified++;
  check(classified==Dyn.REGISTRY.length,
   "registry classified "+classified+"/"+Dyn.REGISTRY.length);
  check(Agent.isAct("timer")&&Agent.isAct("undo")&&Agent.isAct("wait")
   &&Agent.isObserve("fetch")&&Agent.isObserve("device"),
   "act/observe names");
  // New generic primitives parse; domain tools still absent.
  check(Dyn.tools("!volume 40\n!open wifi\n!wait 5\n!undo").size()==4,
   "generic act tools parse");
  check(Dyn.tools("!weather x").isEmpty()&&Dyn.tools("!quote x").isEmpty(),
   "no domain tools");
  check(Dyn.contract().contains("verified")&&Dyn.contract().contains("undo=reverse"),
   "contract agent loop");
  // Round budget + continuation: action-only rounds continue,
  // empty tool list (model done) stops, budget caps.
  check(Agent.maxRounds(true,false)==6&&Agent.maxRounds(true,true)==3
   &&Agent.maxRounds(false,false)==2,"round budget");
  check(Agent.shouldContinue(0,6,1,true),"act round continues");
  check(!Agent.shouldContinue(0,6,0,true),"model done stops");
  check(!Agent.shouldContinue(5,6,2,true),"budget caps loop");
  check(!Agent.shouldContinue(0,2,1,false),"local single round");
  // Read-back verification verdicts.
  check(Agent.verifyNum(300,299,1)==Agent.VERIFIED,"verify timer readback");
  check(Agent.verifyNum(80,40,1)==Agent.FAILED,"verify mismatch failed");
  check(Agent.verifyNum(80,Double.NaN,1)==Agent.FAILED,"verify nan failed");
  check(Agent.verifyText("on","on")==Agent.VERIFIED
   &&Agent.verifyText("on","off")==Agent.FAILED,"verify text");
  // Multi-step journal: act, wait, act, one unverified, one failed.
  Agent.Journal j=new Agent.Journal();
  j.add(0,"torch","on","torch=on",Agent.VERIFIED);
  j.add(0,"wait","5","waited=5s",Agent.VERIFIED);
  j.add(1,"vibrate","1","buzz 1000ms",Agent.UNVERIFIED);
  j.add(1,"open","bogus","unknown panel bogus",Agent.FAILED);
  j.add(2,"fetch","https://api.example.com/x","data",Agent.OBSERVED);
  check(j.count(Agent.VERIFIED)==2&&j.count(Agent.UNVERIFIED)==1
   &&j.count(Agent.FAILED)==1&&j.count(Agent.OBSERVED)==1,
   "journal verdict counts");
  check(j.anyAct()&&j.anyFailed(),"journal flags");
  check(j.summary().contains("steps=5")&&j.summary().contains("verified=2"),
   "journal summary");
  String items=j.stepsItems();
  check(items.contains("done|torch torch=on")
   &&items.contains("now|vibrate buzz 1000ms")
   &&items.contains("next|open unknown panel bogus"),
   "journal steps items honest states");
  check(j.flash().contains("vibrate …")&&j.flash().contains("open ✕"),
   "journal flash symbols");
  check(j.lines().contains("[verified]")&&j.lines().contains("[failed]"),
   "journal lines for model");
  // Undo stack: LIFO, capped, empty pop is null (honest failure).
  Agent.Undo u=new Agent.Undo();
  check(u.pop()==null,"undo empty null");
  u.push("torch","torch","off");
  u.push("bright","bright","50");
  check(u.pop()[1].equals("bright")&&u.pop()[1].equals("torch"),
   "undo LIFO");
  for(int i=0;i<20;i++)u.push("volume","volume",i+"");
  check(u.size()==12,"undo capped");
  System.out.println("PASS AgentTest");
 }
}
