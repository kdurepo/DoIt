package dev.doit.orbit;
import java.nio.file.*;
// 1.8.66: natural Grok Bot pass -- warm off-white, smaller
// characters with whitespace, near-vertical capsule eyes,
// soft shadow, quiet gear, list-row connections, mono switch.
public class Final1866Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  Path mp=Files.exists(Paths.get("work/Main.java"))
   ?Paths.get("work/Main.java"):Paths.get("Main.java");
  String main=new String(Files.readAllBytes(mp),"UTF-8");
  Path ep=mp.getParent()==null?Paths.get("Emo.java")
   :mp.getParent().resolve("Emo.java");
  String emo=new String(Files.readAllBytes(ep),"UTF-8");
  ok(main.contains("bg=0xfff3f0ea"),"warm off-white bg");
  ok(main.contains("blobShadow=0x2b161513"),"soft blob shadow");
  ok(!main.contains("blobShadow=0xff111111"),"no solid black shadow");
  ok(main.contains("playBot(-124,8,0.34f")
   &&main.contains("jelly(jx,30-hop*hop*hop*9,0.74f)"),
   "reference main proportions");
  ok(!main.contains("playBot(-86,-50"),"no fifth crowding bot");
  ok(main.contains("int[] soft={0,1,2,5}"),"calm colours vivid soft only");
  ok(emo.contains("new P(30,16,-11"),"calm eyes near-vertical");
  ok(!emo.contains(",-24,")&&!emo.contains(",-28,")
   &&!emo.contains(",-40,"),"no harsh eye tilt");
  ok(main.contains("Quiet gear: muted glyph"),"quiet gear, no disc");
  ok(main.contains("rowDivider()"),"list-row dividers");
  int connect=main.split("connectBtn\\(\"").length-1;
  ok(connect==3,"exactly 3 connection buttons, got "+connect);
  ok(main.contains("new int[]{pill,tick}"),"mono switch track");
  ok(main.contains("pillBtn(emergency()?\"SOS"),
   "sos quiet row present");
  String page=Auth.apiPage("tok","","");
  ok(page.contains("#f4f1ec")&&page.contains("border-radius:20px"),
   "phone api page warm card");
  System.out.println("Final1866 PASS "+n);
 }
}
