package dev.doit.orbit;
import java.util.*;
// Test-only: spec samples live here, never in the app. Not packaged in APK.
class DynTest{
 static void check(boolean ok,String name){
  if(!ok)throw new AssertionError(name);
  System.out.println("PASS "+name);
 }
 public static void main(String[] args){
  String pu=System.getProperty("https.proxyUser");
  if(pu!=null)java.net.Authenticator.setDefault(new java.net.Authenticator(){
   protected java.net.PasswordAuthentication getPasswordAuthentication(){
    return new java.net.PasswordAuthentication(pu,System.getProperty("https.proxyPassword","").toCharArray());
   }});

  ArrayList<String[]> t=Dyn.tools("!fetch https://api.example.com/v1/x?a=1&b=2\n!device\n!fetch https://api.example.com/v1/x?a=1&b=2\n!bogus x\n!none");
  check(t.size()==2&&t.get(0)[1].equals("https://api.example.com/v1/x?a=1&b=2"),"tools fetch dedup/filter");
  check(Dyn.tools("fetch https://api.example.com/x").size()==1,"tools fetch bare");
  check(Dyn.tools("{\"tool\":\"fetch\",\"arg\":\"https://api.example.com/x\"}").size()==1,"tools fetch json-ish");
  check(Dyn.tools("!fetch <url>").isEmpty(),"tools fetch placeholder dropped");
  check(Dyn.tools("!fetch https://a.example.com/1 / !device").size()==2,"tools fetch one-line multi");
  check(Dyn.tools("!weather 서울").isEmpty()&&Dyn.tools("!quote 삼성전자").isEmpty(),
   "no domain tools in registry");
  check(Dyn.contract().contains("fetch=GET")&&Dyn.toolPrompt().contains("!fetch https-url"),
   "contract/prompt list fetch");
  check(!Dyn.contract().toLowerCase().contains("weather")
   &&!Dyn.toolPrompt().toLowerCase().contains("weather"),"no weather in prompt");
  check(Dyn.fetchUrlOk("https://api.example.com/v1/x"),"fetch url public ok");
  check(!Dyn.fetchUrlOk("http://api.example.com/x"),"fetch url http refused");
  check(!Dyn.fetchUrlOk("https://localhost/x")&&!Dyn.fetchUrlOk("https://127.0.0.1/x")
   &&!Dyn.fetchUrlOk("https://192.168.0.1/x")&&!Dyn.fetchUrlOk("https://10.0.0.1/x"),
   "fetch url private refused");
  Map<String,String> fd=new HashMap<>();StringBuilder fr=new StringBuilder();
  check(Dyn.fetchApply("{\"temp\":4.3,\"series\":[1,2,3]}",
   "https://api.example.com/x",fd,fr,"fetch"),"fetch json applies");
  check(fr.toString().contains("4.3")&&"https://api.example.com/x".equals(fd.get("fetch.url")),
   "fetch body is facts");
  check(!Dyn.fetchApply("  ","https://api.example.com/x",new HashMap<>(),
   new StringBuilder(),"fetch"),"fetch empty honest");
  StringBuilder hr=new StringBuilder();
  check(Dyn.fetchApply("<html><head><style>x{}</style></head><body><p>hello 12</p>"
   +"<script>evil()</script></body></html>","https://example.com/",
   new HashMap<>(),hr,"fetch")&&hr.toString().contains("hello 12")
   &&!hr.toString().contains("evil"),"fetch html reduced to text");
  check(Dyn.tools("주가 삼성전자").isEmpty(),"tools unknown name dropped");
  check(Dyn.tools("!image 바다").size()==1,"tools image line");
  check(Dyn.tools("image 바다").size()==1,"tools image bare");
  check(Dyn.contract().contains("image=photo"),"contract lists image tool");
  check(Dyn.toolPrompt().contains("!image query"),"tool prompt lists image");
  check(Dyn.tools("!alarm 07:30\n!vibrate 2\n!torch on\n!bright 80").size()==4,"watch tools parse");
  check(Dyn.contract().contains("alarm=set"),"contract lists watch tools");
  // 1.8.39 contract audit: manipulation, limits, generated catalog.
  String ct=Dyn.contract();
  check(ct.contains("tap the character to speak")
   &&ct.contains("long-press the character for keyboard")
   &&ct.contains("tap the gear button")&&ct.contains("GPT, API, OpenClaw")
   &&ct.contains("double-tap the character")
   &&ct.contains("rotating bezel")&&ct.contains("pinch zooms")
   &&ct.contains("stop button")&&ct.contains("speech bubble"),
   "contract wearer manipulation");
  check(ct.contains("at most "+Dyn.MAXTOOLS+" tools per round")
   &&ct.contains("at most "+Agent.maxRounds(true,false)+" tool rounds")
   &&ct.contains("wait at most 30")&&ct.contains("86400")
   &&ct.contains("at most "+A2ui.MAXCOMP+" components")
   &&ct.contains("public https only"),"contract limits from constants");
  boolean allComps=true;
  for(String c:A2ui.CATALOG_TYPES)if(!ct.contains(c))allComps=false;
  check(allComps&&ct.contains("Body3D"),"contract catalog generated complete");
  check(ct.contains("device, pulse, calibrate and undo take no argument")
   &&ct.contains("save is name=value"),"contract argument shapes");
  check(!ct.contains("예를")&&!ct.toLowerCase().contains("example")
   &&!Dyn.toolPrompt().toLowerCase().contains("example"),
   "contract carries no example");
  check(Dyn.toolPrompt().contains("At most "+Dyn.MAXTOOLS+" tools"),
   "tool prompt cap");
  if(args.length>0&&args[0].equals("live")){
   Map<String,String> d=new HashMap<>();StringBuilder r=new StringBuilder();
   Dyn.fetch("https://api.open-meteo.com/v1/forecast?latitude=37.57&longitude=126.98&current=temperature_2m",
    d,r,"fetch");
   System.out.print(r);
   check(r.toString().contains("temperature_2m"),"live fetch composed url");
   StringBuilder r2=new StringBuilder();
   Dyn.web("서울 날씨",d,r2);
   System.out.print(r2);
   check(r2.length()>0,"live web report");
   Map<String,String> d3=new HashMap<>();StringBuilder r3=new StringBuilder();
   Dyn.fetch("https://nonexistent.invalid.example/x",d3,r3,"fetch");
   System.out.print(r3);
   check(r3.toString().contains("error"),"live fetch honest failure");
   Map<String,String> d4=new HashMap<>();StringBuilder r4=new StringBuilder();
   Dyn.image("바다",d4,r4);
   System.out.print(r4);
   check(d4.getOrDefault("image.url","").startsWith("https://"),"live image url");
  }
  // Voice operation: every watch control by speech; content goes to model.
  String[][] ops={{"설정","settings"},{"키보드 열어줘","keyboard"},{"왼손","left"},
   {"오른손","right"},
   {"홈","home"},{"닫아줘","home"},{"멈춰","cancel"},{"다시 해줘","again"},
   {"아래로 스크롤","scroll_down"},{"위로 올려","scroll_up"},{"다음 탭","tab_next"},
   {"이전","tab_prev"},{"확대해줘","zoom_in"},{"더 작게","zoom_out"},
   {"왼쪽으로 돌려","rotate_left"},{"오른쪽 회전","rotate_right"},{"정면으로","front"},
   {"심박 재줘","pulse"},{"자세 보정해줘","calibrate"},{"타이머 취소","timer_cancel"},
   {"스킬 초기화","skills_reset"}};
  int ok=0;for(String[] c:ops)if(c[1].equals(Dyn.voiceOp(c[0])))ok++;
  check(ok==ops.length,"voice ops "+ok+"/"+ops.length);
  String[] content={"심장 확대해줘","삼성전자 주가 보여줘","서울역 지도 보여줘",
   "내일 일정 정리해줘","골격 레이어로 바꿔줘","연구 결과 표로 보여줘"};
  int toModel=0;for(String c:content)if(Dyn.voiceOp(c)==null)toModel++;
  check(toModel==content.length,"content to model "+toModel+"/"+content.length);
  check(Dyn.proactiveDue(0,1000),"proactive first due");
  check(!Dyn.proactiveDue(1000,1000+3600000),"proactive not due 1h");
  check(Dyn.proactiveDue(1000,1000+6L*3600000),"proactive due 6h");
  String[] pr=Dyn.parseProactive("먼저 확인할게요\n삼성전자 주가 보여줘");
  check(pr!=null&&pr[1].contains("주가"),"proactive parse");
  check(Dyn.parseProactive("한 줄만")==null,"proactive reject one line");
  System.out.println("PASS DynTest");
 }
}
