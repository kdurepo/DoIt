package dev.doit.orbit;
import java.util.*;
// 1.8.57: rich Scene (no simplification): backdrop/stars/glow/ring/
// bands/trails declared, mutual n-body gravity, spring links.
public class Final1857Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 static A2ui.Surface surf(String json){
  A2ui.Surface s=new A2ui.Surface();
  for(Map<String,Object> m:A2ui.extract(json))s.apply(m);
  s.repair();s.pruneEmpty();return s;
 }
 static Scene sceneOf(A2ui.Surface s){
  for(Map<String,Object> c:s.comps.values())
   if("Scene".equals(Json.str(c.get("component"))))return Scene.parse(c,s);
  return null;
 }
 public static void main(String[] a){
  String contract=Dyn.contract();
  ok(contract.contains("mutual")&&contract.contains("stars")
   &&contract.contains("glow")&&contract.contains("ring")
   &&contract.contains("bands")&&contract.contains("links"),
   "contract declares rich scene grammar");
  ok(contract.contains("bare flat circles"),
   "contract forbids simplified scene");

  // Rich declaration parses fully.
  A2ui.Surface s1=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"gesture\":\"drag\","
   +"\"bg\":\"#0b1026\",\"bg2\":\"#1b0f2e\",\"stars\":140,\"trails\":true,"
   +"\"trailLen\":90,\"mutual\":0.02,\"bounds\":false,\"collide\":false,"
   +"\"bodies\":["
   +"{\"x\":0,\"y\":0,\"r\":0.16,\"m\":60,\"color\":\"#ffb340\",\"glow\":2,\"label\":\"A\"},"
   +"{\"x\":0.55,\"y\":0,\"vy\":-1.05,\"r\":0.07,\"m\":1,\"color\":\"#3fa9ff\","
   +"\"color2\":\"#123a7a\",\"bands\":4,\"label\":\"B\"},"
   +"{\"x\":-0.8,\"y\":0.2,\"vy\":0.82,\"r\":0.09,\"m\":2,\"color\":\"#d9a05b\","
   +"\"ring\":1.4,\"bands\":6,\"label\":\"C\"}]}]}}");
  ok(s1.valid()&&s1.visual(),"rich scene valid+visual");
  Scene sc=sceneOf(s1);
  ok(sc!=null&&sc.stars==140&&sc.trailLen==90&&sc.mutual>0,
   "rich props parsed");
  ok(sc.bodies.get(0).glow==2&&sc.bodies.get(2).ring>1
   &&sc.bodies.get(1).bands==4,"body visual props parsed");
  // Mutual gravity: planets actually move and stay bound, trails grow.
  double x0=sc.bodies.get(1).x,y0=sc.bodies.get(1).y;
  for(int i=0;i<240;i++)sc.step(1000+i*16);
  double moved=Math.hypot(sc.bodies.get(1).x-x0,sc.bodies.get(1).y-y0);
  double rad=Math.hypot(sc.bodies.get(1).x,sc.bodies.get(1).y);
  ok(moved>0.25,"planet visibly moves moved="+moved);
  ok(rad>0.25&&rad<1.1,"planet stays bound r="+rad);
  ok(sc.bodies.get(1).trail.size()>40,
   "trail accumulates "+sc.bodies.get(1).trail.size());

  // Spring links hold a chain together under a field.
  A2ui.Surface s2=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"gesture\":\"drag\","
   +"\"bodies\":[{\"x\":-0.5,\"y\":-0.6,\"r\":0.06,\"fixed\":true},"
   +"{\"x\":-0.2,\"y\":-0.2,\"r\":0.06},{\"x\":0.1,\"y\":0.1,\"r\":0.06},"
   +"{\"x\":0.4,\"y\":0.35,\"r\":0.06}],"
   +"\"links\":[{\"a\":0,\"b\":1,\"k\":6},{\"a\":1,\"b\":2,\"k\":6},"
   +"{\"a\":2,\"b\":3,\"k\":6}],"
   +"\"fields\":[{\"kind\":\"uniform\",\"ax\":0,\"ay\":1.6}]}]}}");
  Scene ch=sceneOf(s2);
  ok(ch!=null&&ch.links.size()==3,"links parsed");
  for(int i=0;i<300;i++)ch.step(1000+i*16);
  double span=Math.hypot(ch.bodies.get(3).x-ch.bodies.get(0).x,
   ch.bodies.get(3).y-ch.bodies.get(0).y);
  ok(span<1.6&&Double.isFinite(span),"chain stays linked span="+span);
  ok(ch.bodies.get(3).y>-0.2,"chain swings down y="+ch.bodies.get(3).y);

  // Caps still enforced on rich props.
  A2ui.Surface s3=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"stars\":99999,"
   +"\"bodies\":[{\"x\":0,\"y\":0,\"r\":0.1,\"glow\":99,\"ring\":99,\"bands\":99}]}]}}");
  Scene cap=sceneOf(s3);
  ok(cap!=null&&cap.stars<=240&&cap.bodies.get(0).glow<=3
   &&cap.bodies.get(0).bands<=12,"rich caps enforced");
  System.out.println("Final1857Test PASS "+n);
 }
}
