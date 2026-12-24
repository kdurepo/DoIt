package dev.doit.orbit;
import java.util.*;
// Test-only fixtures. Not packaged in the APK. No API key, no network:
// Fixture JSON only; no API-key path ships.
class FinalTest{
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
 public static void main(String[] args)throws Exception{
  // Empty structure is not a valid screen.
  check(!surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[]}]}}").valid(),
   "empty root invalid");
  check(!surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t\"]},"
   +"{\"id\":\"t\",\"component\":\"Text\",\"text\":\"\"}]}}").valid(),
   "empty text invalid");
  // Nested components flatten; orphans reattach under root.
  A2ui.Surface nested=surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":["
   +"{\"id\":\"t\",\"component\":\"Text\",\"text\":\"제목\"}]},"
   +"{\"id\":\"orphan\",\"component\":\"Stat\",\"label\":\"값\",\"value\":\"모르는 값\"}]}}");
  check(nested.valid()&&nested.reachable().contains("orphan"),"nested flatten + orphan");
  // Invented numbers: flagged, then scrubbed; real/bound numbers pass.
  A2ui.Surface fake=surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"s\"]},"
   +"{\"id\":\"s\",\"component\":\"Stat\",\"label\":\"잔액\",\"value\":\"12,345\"}]}}");
  check(fake.inventedNumbers("잔액 보여줘 quote 실패").size()==1,"invented number flagged");
  fake.scrubNumbers("잔액 보여줘 quote 실패");
  check(fake.resolveString(fake.comps.get("s").get("value")).equals("—"),
   "invented number scrubbed");
  A2ui.Surface real=surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"s\"]},"
   +"{\"id\":\"s\",\"component\":\"Stat\",\"label\":\"가격\",\"value\":\"186,200\"}]}}");
  check(real.inventedNumbers("quote 현재가 186,200원").isEmpty(),"real number passes");
  // Tool contract: new tools parse tolerantly, placeholders rejected.
  ArrayList<String[]> t=Dyn.tools("- !map 서울역\n!timer 300\n!save 이름=값\n!find 이름\n!pulse\n!quote <종목명>");
  check(t.size()==5&&t.get(0)[0].equals("map"),"tool registry parse");
  check(Dyn.toolPrompt().contains("!calibrate"),"tool prompt from registry");
  // Skill gate: only successes accumulate; hint is structure only.
  String stored=Skills.record("","토큰 잔액 보여줘","device","Column Stat",true);
  check(Skills.hint(stored,"토큰 잔액")!=null,"skill hint after success");
  String failed=Skills.record("","토큰 잔액 보여줘","device","Column",false);
  check(Skills.hint(failed,"토큰 잔액")==null,"failed screen not accumulated");
  // Medical Body3D layers + Jelly are catalog components, valid alone.
  for(String layer:new String[]{"xray","skin","skeleton","organs"}){
   A2ui.Surface b=surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
    +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"b\"]},"
    +"{\"id\":\"b\",\"component\":\"Body3D\",\"layer\":\""+layer+"\",\"yaw\":38}]}}");
   check(b.valid()&&layer.equals(b.resolveString(b.comps.get("b").get("layer"))),
    "Body3D layer "+layer);
  }
  A2ui.Surface j=surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"j\"]},"
   +"{\"id\":\"j\",\"component\":\"Jelly\",\"mood\":\"happy\"}]}}");
  check(j.valid(),"Jelly component valid");
  // Glass xray default + focus/zoom/label call shape.
  A2ui.Surface x=surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"b\"]},"
   +"{\"id\":\"b\",\"component\":\"Body3D\",\"focus\":\"heart\",\"zoom\":2.3,\"label\":\"x\"}]}}");
  check(x.valid()&&"heart".equals(x.resolveString(x.comps.get("b").get("focus")))
   &&Math.abs(x.resolveNumber(x.comps.get("b").get("zoom"),0)-2.3)<1e-9,
   "Body3D focus zoom label");
  // Body geometry builds for every layer incl. xray, markers emitted.
  for(int layer:new int[]{0,2,3,4}){
   int[] polys={0},dots={0};
   Body body=new Body(new Body.Pen(){
    public void poly(float[] xy,int n,int color){polys[0]++;}
    public void dot(float x,float y,float r,int color){dots[0]++;}
   });
   body.load(new java.io.FileInputStream("assets/body.bin"));
   check(body.loaded()&&body.tris()>15000,"real OBJ asset tris "+body.tris());
   body.layer=layer;body.focus="heart";body.zoom=2.3;
   body.draw(0,.07,-1.4,0,0,true);
   check(polys[0]>800,"Body layer "+layer+" polys "+polys[0]);
   if(layer==4)check(dots[0]>=12&&body.anchor!=null,"xray markers+anchor "+dots[0]);
  }
  A2ui.Surface steps=surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"w\"]},"
   +"{\"id\":\"w\",\"component\":\"Steps\",\"items\":\"done|a\\nnow|b\\nnext|c\"}]}}");
  check(steps.valid(),"Steps catalog valid");
  A2ui.Surface bots=surface("{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"bt\"]},"
   +"{\"id\":\"bt\",\"component\":\"Bots\",\"items\":\"a|run|teal|thinking\\nb|wait|orange|calm\"}]}}");
  check(bots.valid(),"Bots catalog valid");

  // App contract: every registry tool, catalog component and voice op
  // is named; unavailable capabilities are named as unavailable.
  String contract=Dyn.contract();
  int named=0;
  for(String[] tool:Dyn.REGISTRY)if(contract.contains("!"+tool[0]))named++;
  check(named==Dyn.REGISTRY.length,"contract tools "+named+"/"+Dyn.REGISTRY.length);
  named=0;
  for(String c:A2ui.CATALOG_TYPES)if(contract.contains(c))named++;
  check(named==A2ui.CATALOG_TYPES.size(),
   "contract components "+named+"/"+A2ui.CATALOG_TYPES.size());
  named=0;
  for(String op:Dyn.VOICE_OPS)if(contract.contains(op))named++;
  check(named==Dyn.VOICE_OPS.length,"contract voice ops "+named+"/"+Dyn.VOICE_OPS.length);
  check(contract.contains("Not available")&&contract.contains("unpaired or")
   &&contract.contains("itself the OpenClaw gateway")
   &&contract.contains("never ask for"),"contract unavailable + credential rule");
  check(contract.contains("Body3D")&&contract.contains("never as a default"),
   "contract body on request only");
  check(!Dyn.known("phone")&&Dyn.tools("!phone open x").isEmpty()
   &&!Dyn.toolPrompt().contains("phone"),"phone tool removed");
  System.out.println("FinalTest PASS "+n);
 }
}
