package dev.doit.orbit;
import java.nio.file.*;
// 1.8.65: no instruction copy on buttons/dialogs, exactly
// three connection buttons (GPT/API/OpenClaw), character
// places vs no-character places, Grok Bot chrome.
public class Final1865Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  ok(Auth.connectLabel("GPT",false).equals("GPT"),"GPT button");
  ok(Auth.connectLabel("API",false).equals("API"),"API button");
  ok(Auth.connectLabel("OpenClaw",true).equals("OpenClaw \u2713"),
   "OpenClaw button check");
  String page=Auth.apiPage("tok","https://x.test/v1","m-1");
  ok(page.contains("#f4f1ec")&&page.contains("border-radius:999px"),
   "api page grok chrome");
  ok(!page.contains("GPT")&&!page.contains("127.0.0.1")
   &&!page.contains("/return"),"api page no gpt/loopback");
  ok(page.contains("type=password")&&!page.contains("secret"),
   "key field only, never rendered");
  Path mp=Files.exists(Paths.get("work/Main.java"))
   ?Paths.get("work/Main.java"):Paths.get("Main.java");
  String main=new String(Files.readAllBytes(mp),"UTF-8");
  // No instruction copy anywhere in shipped UI strings.
  String decoded=main.replace("\\uD3F0 \\uCE74\\uBA54\\uB77C","CAMERA")
   .replace("\\uCE74\\uBA54\\uB77C","CAMERA");
  ok(!decoded.contains("CAMERA"),"no camera instruction copy");
  ok(!main.contains("GPT\\u00b7API")&&!main.contains("GPT\\u00b7API QR"),
   "no combined gpt-api button");
  int connect=main.split("connectBtn\\(\"").length-1;
  ok(connect==3,"exactly 3 connection buttons, got "+connect);
  ok(main.contains("connectBtn(\"GPT\"")
   &&main.contains("connectBtn(\"API\"")
   &&main.contains("connectBtn(\"OpenClaw\""),"gpt/api/openclaw only");
  // Character places stay; settings/QR dialogs have none.
  ok(main.contains("playBot(-124")&&main.contains("jelly(0,160"),
   "character main cute, dynamic reference jelly");
  String settings=main.substring(main.indexOf("void settings(){"),
   main.indexOf("void pairPhone(){"));
  ok(!settings.contains("jelly(")&&!settings.contains("playBot("),
   "no character in settings");
  String apiDlg=main.substring(main.indexOf("void showApiQr"),
   main.indexOf("// API key from"));
  ok(!apiDlg.contains("jelly("),"no character in api qr");
  System.out.println("Final1865 PASS "+n);
 }
}
