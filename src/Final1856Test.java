package dev.doit.orbit;
import java.util.*;
// 1.8.56: interactive Scene component (declarative simulation the
// model composes, the app integrates, touch plays) + core framework
// audit (LoRa chirp codec, city mesh, body twin/PINN present).
public class Final1856Test{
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
  // Catalog + contract carry Scene, generated from the registry.
  ok(A2ui.CATALOG_TYPES.contains("Scene"),"catalog has Scene");
  String contract=Dyn.contract();
  ok(contract.contains("Scene")&&contract.contains("bodies")
   &&contract.contains("fields")&&contract.contains("gesture"),
   "contract declares Scene schema");
  ok(contract.contains("impulse")&&contract.contains("spawn")
   &&contract.contains("attract"),"contract declares gestures");

  // Uniform field: body accelerates and bounces inside bounds.
  A2ui.Surface s1=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"gesture\":\"impulse\","
   +"\"bodies\":[{\"x\":0,\"y\":-0.8,\"r\":0.1,\"color\":\"red\"}],"
   +"\"fields\":[{\"kind\":\"uniform\",\"ax\":0,\"ay\":2.0}]}]}}");
  ok(s1.valid()&&s1.visual(),"scene surface valid+visual");
  Scene sc=sceneOf(s1);ok(sc!=null&&sc.bodies.size()==1,"scene parsed");
  double y0=sc.bodies.get(0).y;
  for(int i=0;i<60;i++)sc.step(1000+i*16);
  ok(sc.bodies.get(0).y>y0+0.2,"uniform field moves body down");
  for(int i=60;i<600;i++)sc.step(1000+i*16);
  ok(Math.abs(sc.bodies.get(0).y)<=0.9+1e-9,"bounds keep body inside");
  ok(sc.energy()>=0,"energy finite");

  // Swipe impulse throws the nearest body.
  sc.bodies.get(0).vx=0;sc.bodies.get(0).vy=0;
  sc.swipe(sc.bodies.get(0).x,sc.bodies.get(0).y,
   sc.bodies.get(0).x+0.8,sc.bodies.get(0).y-0.8,0.2);
  ok(sc.bodies.get(0).vx>0.5&&sc.bodies.get(0).vy<-0.5,"swipe throws body");

  // Point well: tangential velocity stays bound (orbit-like).
  A2ui.Surface s2=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"trails\":true,\"bounds\":false,"
   +"\"bodies\":[{\"x\":0.55,\"y\":0,\"vx\":0,\"vy\":0.87,\"r\":0.06}],"
   +"\"fields\":[{\"kind\":\"point\",\"x\":0,\"y\":0,\"strength\":0.42,\"soft\":0.08}]}]}}");
  Scene orb=sceneOf(s2);
  double rMin=9,rMax=0;
  for(int i=0;i<900;i++){orb.step(2000+i*16);
   double r=Math.hypot(orb.bodies.get(0).x,orb.bodies.get(0).y);
   if(i>60){rMin=Math.min(rMin,r);rMax=Math.max(rMax,r);}}
  ok(rMax<1.1&&rMin>0.2,"point well keeps body bound r="+rMin+".."+rMax);
  ok(orb.bodies.get(0).trail.size()>10,"trails recorded");

  // Collision: equal bodies exchange velocity, momentum conserved.
  A2ui.Surface s3=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"restitution\":1,"
   +"\"bodies\":[{\"x\":-0.4,\"y\":0,\"vx\":0.8,\"r\":0.1,\"m\":1},"
   +"{\"x\":0.4,\"y\":0,\"vx\":-0.8,\"r\":0.1,\"m\":1}]}]}}");
  Scene col=sceneOf(s3);
  double minVx=9,maxVx=-9;
  for(int i=0;i<120;i++){col.step(3000+i*16);
   minVx=Math.min(minVx,col.bodies.get(0).vx);
   maxVx=Math.max(maxVx,col.bodies.get(1).vx);}
  ok(minVx<-0.5&&maxVx>0.5,
   "elastic collision exchanges velocity");

  // Segment wall reflects.
  A2ui.Surface s4=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"restitution\":0.9,"
   +"\"bodies\":[{\"x\":0,\"y\":-0.5,\"vy\":1.2,\"r\":0.08}],"
   +"\"segments\":[{\"x1\":-0.8,\"y1\":0.3,\"x2\":0.8,\"y2\":0.3}]}]}}");
  Scene wall=sceneOf(s4);boolean reflected=false;
  for(int i=0;i<180;i++){wall.step(4000+i*16);
   if(wall.bodies.get(0).vy<-0.3)reflected=true;}
  ok(reflected,"segment wall reflects body");

  // Spawn + drag + attract gestures.
  A2ui.Surface s5=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"gesture\":\"spawn\",\"spawnR\":0.09,"
   +"\"bodies\":[]} ]}}");
  Scene sp=sceneOf(s5);ok(sp!=null,"spawn-only scene kept");
  sp.tap(0.2,-0.2);sp.tap(-0.3,0.1);
  ok(sp.bodies.size()==2,"tap spawns bodies");
  A2ui.Surface s6=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"gesture\":\"drag\","
   +"\"bodies\":[{\"x\":0,\"y\":0,\"r\":0.12}]}]}}");
  Scene dr=sceneOf(s6);
  dr.touch(0,0,true);dr.move(0.5,-0.5,1.5,-1.5);
  for(int i=0;i<10;i++)dr.step(5000+i*16);
  ok(Math.abs(dr.bodies.get(0).x-0.5)<0.05,"drag carries body");
  dr.touch(0.5,-0.5,false);
  for(int i=10;i<40;i++)dr.step(5000+i*16);
  ok(dr.bodies.get(0).x>0.55,"release keeps velocity");

  // Empty scene is pruned, never a hollow shell.
  A2ui.Surface s7=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\",\"t\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"bodies\":[]},"
   +"{\"id\":\"t\",\"component\":\"Text\",\"text\":\"x\"}]}}");
  ok(sceneOf(s7)==null||!s7.reachable().contains("sc")
   ||s7.emptyComp(s7.comps.get("sc")),"empty scene pruned/empty");

  // Caps: hostile declarations stay bounded.
  StringBuilder many=new StringBuilder();
  for(int i=0;i<200;i++){if(i>0)many.append(',');
   many.append("{\"x\":0,\"y\":0,\"r\":0.05}");}
  A2ui.Surface s8=surf("{\"createSurface\":{\"surfaceId\":\"main\",\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"sc\"]},"
   +"{\"id\":\"sc\",\"component\":\"Scene\",\"bodies\":["+many+"]}]} }");
  Scene cap=sceneOf(s8);
  ok(cap!=null&&cap.bodies.size()<=Scene.MAXB,"body cap enforced");

  // Core framework audit: LoRa codec roundtrip, city frame, twin.
  byte[] msg="SOS".getBytes(java.nio.charset.StandardCharsets.UTF_8);
  ok(Chirp.use(msg)==msg.length,"chirp use roundtrip");
  ok(Chirp.decode(Chirp.carrier(Chirp.carrier(Chirp.encode(37),1),-1))==37,
   "chirp carrier decision");
  ok(new Twin()!=null&&new Pinn()!=null,"twin+pinn present");
  System.out.println("PASS "+n);
 }
}
