package dev.doit.orbit;
import java.nio.file.*;
import java.util.*;
// 1.8.68: Grok Bot UI almost identical, engines untouched.
// Core difference stays underneath: cloud bot fleet replaced
// by the watch itself (gateway/body/dynamic/comms on-device).
public class Final1868Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  Path dir=Files.exists(Paths.get("work/Main.java"))
   ?Paths.get("work"):Paths.get(".");
  String main=new String(Files.readAllBytes(dir.resolve("Main.java")),"UTF-8");
  String manifest=new String(Files.readAllBytes(
   dir.resolve("AndroidManifest.xml")),"UTF-8");
  ok(manifest.contains("1.8.68")&&manifest.contains("versionCode=\"75\""),
   "version 1.8.68/75");
  // Grok Bot reference tokens
  ok(main.contains("bg=0xfff3f0ea"),"warm off-white bg");
  ok(main.contains("teal=0xff00bfa5")&&main.contains("purple=0xff8b5cf6")
   &&main.contains("blue=0xff1e8cff"),"vivid blob palette");
  ok(main.contains("eyeWhite=0xffffffff"),"white capsule eyes");
  ok(main.contains("sz>=15?Typeface.DEFAULT_BOLD"),"bold black type");
  ok(main.contains("d.setCornerRadius(28f)"),"large card radius");
  ok(main.contains("d.setCornerRadius(999f)"),"full pill buttons");
  ok(main.contains("Grok Bot black pill badge"),"black pill badge");
  ok(main.contains("jelly(jx,30-hop*hop*hop*9,0.74f)"),"main Jelly proportion");
  ok(main.contains("jelly(0,160,0.26f)"),"dynamic bottom Jelly");
  ok(main.contains("float rh=48"),"bots list row height");
  int connect=main.split("connectBtn\\(\"").length-1;
  ok(connect==3,"exactly 3 connection buttons "+connect);
  ok(main.contains("connectBtn(\"GPT\"")&&main.contains("connectBtn(\"API\"")
   &&main.contains("connectBtn(\"OpenClaw\""),"GPT/API/OpenClaw only");
  // Engines: every file still present, none removed in UI pass
  String[] engines={"Body","Twin","Pinn","Chirp","City","Mesh","SatLink",
   "Scene","A2ui","Agent","Assistant","AssistantSvc","Bots","Decide",
   "Vhrx","Virt","Sat","Sos","Survival","Rag","Pager","Gateway",
   "GwServer","Auth","Llm","Dyn","Skills","Emo","Qr","Wake","Voice",
   "Pulse","Pose","Core","Notes","Boot","GwSvc"};
  for(String e:engines)
   ok(Files.exists(dir.resolve(e+".java")),"engine present "+e);
  // Engine behaviour spot checks (real classes, not stubs)
  int all=0;
  for(int sym=0;sym<256;sym++)
   if(Chirp.decode(Chirp.encode(sym))==sym)all++;
  ok(all==256,"chirp direct equivalence 256/256");
  Twin twin=new Twin();twin.solve(3.0,72,true);
  Pinn pinn=new Pinn();
  ok(pinn.train(twin,3.0,72,true,200),"pinn trains");
  ok(Assistant.tickMs(7,false,80,250,false)==15000,"24h assistant tick");
  ok(main.contains("Body3D")&&main.contains("Scene")
   &&main.contains("signal")||main.contains("Chirp"),
   "dynamic/body/comms wired in Main");
  ok(manifest.contains("AssistantSvc")&&manifest.contains("BOOT_COMPLETED"),
   "watch-resident service+boot");
  System.out.println("Final1868 PASS "+n);
 }
}
