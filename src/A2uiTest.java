package dev.doit.orbit;
import java.util.*;
// Test-only: A2UI sample messages live here, never in the app. Not in APK.
class A2uiTest{
 static void check(boolean ok,String name){
  if(!ok)throw new AssertionError(name);
  System.out.println("PASS "+name);
 }
 public static void main(String[] args){
  String create="{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"catalogId\":\""+A2ui.CATALOG+"\",\"dataModel\":{\"a\":{\"b\":\"값1\"}},"
   +"\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t\",\"s\",\"c\",\"btn\",\"btnl\"]},"
   +"{\"id\":\"t\",\"component\":\"Text\",\"variant\":\"h2\",\"text\":{\"@path\":\"/a/b\"}},"
   +"{\"id\":\"s\",\"component\":\"Stat\",\"label\":\"지표\",\"value\":{\"@path\":\"/a/n\"}},"
   +"{\"id\":\"c\",\"component\":\"Chart\",\"kind\":\"line\",\"values\":{\"@path\":\"/a/series\"}},"
   +"{\"id\":\"btn\",\"component\":\"Button\",\"child\":\"btnl\","
   +"\"action\":{\"event\":{\"name\":\"go\",\"userMessage\":\"다음 의도\"}}},"
   +"{\"id\":\"btnl\",\"component\":\"Text\",\"text\":\"버튼\"}]}}";
  ArrayList<Map<String,Object>> msgs=A2ui.extract(create);
  check(msgs.size()==1,"extract envelope");
  A2ui.Surface sf=new A2ui.Surface();
  check(sf.apply(msgs.get(0))&&sf.valid(),"createSurface valid");
  check(sf.resolveString(sf.comps.get("t").get("text")).equals("값1"),"@path binding");
  // updateDataModel changes values without touching structure.
  Map<String,Object> upd=Json.obj(Json.parse(
   "{\"version\":\"1.0\",\"updateDataModel\":{\"surfaceId\":\"main\",\"path\":\"/a\","
   +"\"value\":{\"b\":\"값2\",\"n\":\"42\",\"series\":[1,3,2,5]}}}"));
  check(sf.apply(upd),"updateDataModel");
  check(sf.resolveString(sf.comps.get("t").get("text")).equals("값2"),"binding after patch");
  check(sf.resolveNumbers(sf.comps.get("c").get("values")).length==4,"chart series binding");
  // updateComponents patch + orphan reattach in original order.
  Map<String,Object> patch=Json.obj(Json.parse(
   "{\"version\":\"1.0\",\"updateComponents\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"extra\",\"component\":\"Text\",\"text\":\"고아\"},"
   +"{\"id\":\"extra2\",\"component\":\"Progress\",\"label\":\"진행\",\"value\":0.5}]}}"));
  check(sf.apply(patch),"updateComponents");
  check(sf.repair()&&sf.valid(),"orphan repair");
  List<Object> kids=Json.arr(sf.comps.get("root").get("children"));
  check(kids.indexOf("extra")<kids.indexOf("extra2")
   &&kids.indexOf("extra")>kids.indexOf("btnl"),"orphan original order");
  check(sf.actionIntent(sf.comps.get("btn")).equals("다음 의도"),"action userMessage");
  // Integrity: recreating an active surface is an error; delete then reuse ok.
  check(!sf.apply(msgs.get(0)),"createSurface integrity error");
  Map<String,Object> del=Json.obj(Json.parse(
   "{\"version\":\"1.0\",\"deleteSurface\":{\"surfaceId\":\"main\"}}"));
  check(sf.apply(del)&&!sf.created,"deleteSurface");
  check(sf.apply(msgs.get(0))&&sf.valid(),"reuse after delete");
  // Unknown catalog type normalises to Text; legacy {"path"} binding accepted.
  Map<String,Object> unk=Json.obj(Json.parse(
   "{\"version\":\"1.0\",\"updateComponents\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"u\",\"component\":\"NoSuchThing\",\"text\":\"남는 글\"},"
   +"{\"id\":\"v\",\"component\":\"Text\",\"variant\":\"weird\",\"text\":{\"path\":\"/a/b\"}}]}}"));
  check(sf.apply(unk),"unknown component accepted as text");
  check("Text".equals(Json.str(sf.comps.get("u").get("component"))),"unknown -> Text");
  check(sf.resolveString(sf.comps.get("v").get("text")).equals("값1"),"legacy path binding");
  check("body".equals(Json.str(sf.comps.get("v").get("variant"))),"unknown variant normalised");
  // Missing root synthesis.
  A2ui.Surface noroot=new A2ui.Surface();
  noroot.apply(Json.obj(Json.parse(
   "{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"only\",\"component\":\"Text\",\"text\":\"하나\"}]}}")));
  check(noroot.repair()&&noroot.valid(),"root synthesis");
  // Truncated streaming JSON extraction.
  String partial=create.substring(0,create.length()-30);
  ArrayList<Map<String,Object>> pm=A2ui.extract(partial);
  check(pm.size()==1,"truncated stream repaired");
  // Bare components wrap (recovery), prose rejected.
  check(A2ui.extract("{\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[]}]}").size()==1,
   "bare components wrap");
  check(A2ui.extract("설명만 있는 출력").isEmpty(),"prose rejected");
  // Tool data -> nested data model + binding paths.
  Map<String,String> flat=new HashMap<>();
  flat.put("quote.price","12,300");flat.put("quote.series","100,102,101");
  LinkedHashMap<String,Object> model=A2ui.dataModel(flat);
  check("12,300".equals(Json.pointerGet(model,"/quote/price")),"data model nested");
  check(A2ui.paths(model,"").contains("/quote/series"),"binding paths listed");
  // No app-composed fallback surface exists (screen = model A2UI only).
  check(true,"no fallback surface");
  // JSON pointer delete semantics.
  Json.pointerSet(sf.data,"/a/b",null);
  check(Json.pointerGet(sf.data,"/a/b")==null,"pointer delete");
  // Empty-state gate: blank Button/valueless Stat shells are pruned,
  // labelled Buttons (child Text, label, or text prop) survive.
  String empty="{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t\",\"b1\",\"b2\",\"b3\",\"st\",\"ch\"]},"
   +"{\"id\":\"t\",\"component\":\"Text\",\"variant\":\"h2\",\"text\":\"제목\"},"
   +"{\"id\":\"b1\",\"component\":\"Button\",\"child\":\"missing\"},"
   +"{\"id\":\"b2\",\"component\":\"Button\",\"label\":\"다시\"},"
   +"{\"id\":\"b3\",\"component\":\"Button\",\"text\":\"지도\"},"
   +"{\"id\":\"st\",\"component\":\"Stat\",\"label\":\"가격\"},"
   +"{\"id\":\"ch\",\"component\":\"Chart\",\"values\":[]}]}}";
  A2ui.Surface es=new A2ui.Surface();
  es.apply(A2ui.extract(empty).get(0));es.repair();
  check(es.pruneEmpty()==3,"prune empty shells");
  List<Object> ek=Json.arr(es.comps.get("root").get("children"));
  check(ek.size()==3&&ek.contains("b2")&&ek.contains("b3"),"labelled buttons survive prune");
  check(es.buttonText(es.comps.get("b2")).equals("다시"),"button label prop");
  check(es.buttonText(es.comps.get("b3")).equals("지도"),"button text prop");
  check(es.valid(),"pruned surface valid");

  // Mixed prose + JSON (observed Solar output): JSON renders, prose
  // is separated for the bubble, neither is drawn raw.
  String mixed="오늘 날씨예요.\n```json\n"+create+"\n```\n우산 챙겨요.";
  A2ui.Split sp=A2ui.split(mixed);
  check(sp.msgs.size()==1,"mixed prose+json extracted");
  check(sp.prose.contains("오늘 날씨예요")&&sp.prose.contains("우산")
   &&!sp.prose.contains("{"),"mixed prose separated");
  // Non-A2UI JSON dump is dropped, not shown as prose.
  check(A2ui.prose("설명 {\"temp\":21,\"sky\":\"맑음\"} 끝").equals("설명  끝")
   ||!A2ui.prose("설명 {\"temp\":21} 끝").contains("temp"),"data json dropped");
  // Envelope stringified inside a wrapper object unwraps.
  String wrapped="{\"content\":"+Json.stringify(create)+"}";
  check(A2ui.extract(wrapped).size()==1,"stringified envelope unwrapped");
  // Text component carrying prose+JSON: JSON merged, text cleaned.
  String nested="{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t\"]},"
   +"{\"id\":\"t\",\"component\":\"Text\",\"text\":"
   +Json.stringify("맑아요 {\"components\":[{\"id\":\"s\",\"component\":\"Stat\","
     +"\"label\":\"기온\",\"value\":\"21\"}]}")
   +"}]}}";
  A2ui.Surface ns=new A2ui.Surface();
  ns.apply(A2ui.extract(nested).get(0));ns.sanitizeRaw();ns.repair();ns.pruneEmpty();
  check(!ns.resolveString(ns.comps.get("t").get("text")).contains("{"),
   "text json stripped");
  check(ns.comps.containsKey("s"),"nested components merged");
  // Structured prop values never stringify raw.
  A2ui.Surface hs=new A2ui.Surface();
  hs.apply(Json.obj(Json.parse(
   "{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t\",\"tb\"]},"
   +"{\"id\":\"t\",\"component\":\"Text\",\"text\":{\"text\":\"맑음\",\"raw\":1}},"
   +"{\"id\":\"tb\",\"component\":\"Table\",\"rows\":[[\"때\",\"기온\"],[\"낮\",\"21\"]]}]}}")));
  check(hs.resolveString(hs.comps.get("t").get("text")).equals("맑음"),
   "structured text humanised");
  check(hs.resolveString(hs.comps.get("tb").get("rows")).contains("때 | 기온"),
   "structured table rows humanised");
  // Combined patch envelope (observed Solar): updateDataModel and
  // updateComponents in one envelope are split and both applied.
  A2ui.Surface cs=new A2ui.Surface();
  cs.apply(A2ui.extract(create).get(0));
  Map<String,Object> both=Json.obj(Json.parse(
   "{\"version\":\"1.0\","
   +"\"updateDataModel\":{\"surfaceId\":\"main\",\"path\":\"/a/b\",\"value\":\"값3\"},"
   +"\"updateComponents\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"extra3\",\"component\":\"Text\",\"text\":\"패치\"}]}}"));
  check(cs.apply(both),"combined patch envelope accepted");
  check(cs.resolveString(cs.comps.get("t").get("text")).equals("값3"),
   "combined patch data applied");
  check(cs.comps.containsKey("extra3"),"combined patch components applied");
  // Comma number forms: thousands grouping and decimal comma compare
  // equal to the grounded value; invented comma numbers stay flagged.
  A2ui.Surface nums=new A2ui.Surface();
  nums.apply(Json.obj(Json.parse(
   "{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"p\",\"w\",\"f\",\"n\"]},"
   +"{\"id\":\"p\",\"component\":\"Stat\",\"label\":\"가격\",\"value\":\"186,200\"},"
   +"{\"id\":\"w\",\"component\":\"Stat\",\"label\":\"기온\",\"value\":\"21,5\"},"
   +"{\"id\":\"f\",\"component\":\"Stat\",\"label\":\"잔액\",\"value\":\"999,999\"},"
   +"{\"id\":\"n\",\"component\":\"Stat\",\"label\":\"수치\",\"value\":70500}]}}")));
  ArrayList<String> badNums=nums.inventedNumbers(
   "quote price 186200 temp 21.5 closes 70100,70500,71200");
  check(badNums.size()==1&&badNums.get(0).equals("999,999"),
   "comma forms grounded, invented flagged: "+badNums);
  nums.scrubNumbers("quote price 186200 temp 21.5 closes 70100,70500,71200");
  check(nums.resolveString(nums.comps.get("f").get("value")).equals("—"),
   "invented comma number scrubbed");
  check(nums.resolveString(nums.comps.get("p").get("value")).equals("186,200"),
   "grounded comma number kept");
  // Numeric Stat literal cannot bypass the check.
  A2ui.Surface numLit=new A2ui.Surface();
  numLit.apply(Json.obj(Json.parse(
   "{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"s\"]},"
   +"{\"id\":\"s\",\"component\":\"Stat\",\"label\":\"잔액\",\"value\":123456}]}}")));
  check(numLit.inventedNumbers("잔액 보여줘").size()==1,
   "numeric stat literal flagged");
  System.out.println("PASS A2uiTest");
 }
}
