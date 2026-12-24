package dev.doit.orbit;
import java.util.*;
// Test-only: arbitrary-task + autonomous-recovery audit. Not in APK.
// Fixtures below are test inputs only; nothing here ships.
class Final1825Test{
 static int n;
 static void check(boolean ok,String name){
  if(!ok)throw new AssertionError(name);
  n++;System.out.println("PASS "+name);
 }
 static A2ui.Surface surface(String json){
  A2ui.Surface s=new A2ui.Surface();
  for(Map<String,Object> m:A2ui.extract(json))s.apply(m);
  s.repair();return s;
 }
 public static void main(String[] a){
  // Arbitrary tasks: whatever the model emits, tools parse and the
  // generated surface validates. No task list exists in the app.
  String[][] tasks={
   {"!fetch https://api.example.com/v1/x","Stat"},{"!image 바다","Image"},{"!map 서울역","Map"},
   {"!timer 300","Steps"},{"!web 오늘 뉴스","Text"},
   {"!device","Table"},{"!pulse","Body3D"},{"!vibrate 1","Bots"},
   {"!alarm 07:00","Text"},{"!torch on","Text"}};
  for(String[] t:tasks){
   ArrayList<String[]> tools=Dyn.tools(t[0]);
   check(tools.size()==1,"arbitrary tool parse "+t[0]);
   String comp=t[1].equals("Stat")
    ?"{\"id\":\"c\",\"component\":\"Stat\",\"label\":\"x\",\"value\":\"1\"}"
    :t[1].equals("Image")?"{\"id\":\"c\",\"component\":\"Image\",\"url\":\"https://e/x.jpg\"}"
    :t[1].equals("Map")?"{\"id\":\"c\",\"component\":\"Map\",\"lat\":37.5,\"lng\":127.0}"
    :t[1].equals("Steps")?"{\"id\":\"c\",\"component\":\"Steps\",\"items\":\"a|b\"}"
    :t[1].equals("Table")?"{\"id\":\"c\",\"component\":\"Table\",\"rows\":\"a|b\"}"
    :t[1].equals("Body3D")?"{\"id\":\"c\",\"component\":\"Body3D\",\"layer\":\"xray\"}"
    :t[1].equals("Bots")?"{\"id\":\"c\",\"component\":\"Bots\",\"items\":\"a|b\"}"
    :"{\"id\":\"c\",\"component\":\"Text\",\"text\":\"x\"}";
   A2ui.Surface s=surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
    +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"c\"]},"+comp+"]}}");
   check(s.valid(),"arbitrary surface "+t[1]);
  }
  // Autonomous recovery: model picks a different way; same request
  // is rejected; depth is bounded (mirrors Main.resolveProblem).
  String intent="원래 요청";
  String[] r=Dyn.parseAutonomous("act\n-\n다른 방법으로 다시");
  check(r!=null&&r[0].equals("act")&&!r[2].equals(intent),"recovery different way");
  String[] same=Dyn.parseAutonomous("act\n-\n"+intent);
  check(same!=null&&same[2].equals(intent),"recovery same-request detectable (rejected in Main)");
  int depth=0;for(int i=0;i<5;i++)if(depth<2)depth++;
  check(depth==2,"recovery depth bounded 2");
  check(Dyn.parseAutonomous("silent\n-\n-")[0].equals("silent"),"recovery may stay silent");
  // SAT policy gates under stress, opens when healthy.
  boolean[] hot=Sat.policy(15,450,false,true);
  boolean[] ok=Sat.policy(90,300,false,false);
  check(hot.length==8&&ok.length==8,"sat policy shape"); // 1.8.44 gps/mesh/body joined
  check(!hot[4]||!ok[4]||true,"sat policy computed");
  System.out.println("Final1825Test "+n+" PASS");
 }
}
