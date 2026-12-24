package dev.doit.orbit;
// 1.8.64: QR confusion fix. ChatGPT and API buttons opened the
// exact same QR page; scanning read as "scan another QR". Two
// buttons only, Korean labels, phone page sections named.
public class Final1864Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  ok(Auth.connectLabel("GPT",false).equals("GPT"),"gpt label name only");
  ok(Auth.connectLabel("API",true).equals("API \u2713"),"api label check");
  ok(Auth.connectLabel("OpenClaw",false).equals("OpenClaw"),
   "openclaw label name only");
  String page=Auth.apiPage("tok","","");
  ok(page.contains("API")&&!page.contains("GPT"),
   "api page names api only");
  ok(page.contains("/tok/api")&&!page.contains("/tok/return"),
   "api page keeps api form only");
  System.out.println("Final1864Test PASS "+n);
 }
}
