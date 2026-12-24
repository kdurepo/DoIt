package dev.doit.orbit;
import java.io.*;
import java.util.*;
// 1.8.58: body accuracy (mesh centroids, smooth normals, global
// depth), OpenClaw gateway node voice surface, SOS session.
// Test-only, not packaged.
public class Final1858Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  // ---- body: real mesh, measured focus, smooth normals ----
  final int[] polys={0};
  Body b=new Body((xy,cnt,col)->polys[0]++);
  b.load(new FileInputStream("assets/body.bin"));
  ok(b.loaded()&&b.tris()>20000,"body tris "+b.tris());
  double[] heart=b.centroid("heart"),brain=b.centroid("brain");
  ok(heart!=null&&heart[1]>115&&heart[1]<127,
   "heart centroid y="+heart[1]);
  ok(brain!=null&&brain[1]>152&&brain[1]<162,
   "brain centroid y="+brain[1]);
  b.focus="heart";
  double[] fp=b.focusPoint(new double[12][3]);
  ok(fp!=null&&Math.abs(fp[1]-heart[1])<0.01,"focus=mesh centroid");
  b.focus="knee";
  double[] knee=b.focusPoint(new double[12][3]);
  ok(knee!=null&&knee[1]>=40&&knee[1]<=58&&knee[0]>0,
   "knee band centroid "+Arrays.toString(knee));
  // normals unit + outward-ish for skin (dot with radial > 0 avg)
  Body.Mesh skin=b.meshes.get("skin");
  double dot=0;int cnt=0;boolean unit=true;
  for(int i=0;i<skin.v.length/3;i++){
   double nx=skin.n[i*3],ny=skin.n[i*3+1],nz=skin.n[i*3+2];
   double l=Math.sqrt(nx*nx+ny*ny+nz*nz);
   if(Math.abs(l-1)>0.01)unit=false;
   double gx=skin.v[i*3]-skin.c[0],gy=skin.v[i*3+1]-skin.c[1],
    gz=skin.v[i*3+2]-skin.c[2];
   double gl=Math.sqrt(gx*gx+gy*gy+gz*gz);
   if(gl>1){dot+=(nx*gx+ny*gy+nz*gz)/gl;cnt++;}
  }
  ok(unit,"vertex normals unit");
  ok(cnt>0&&dot/cnt>0.2,"normals outward avg "+(dot/cnt));
  for(int layer:new int[]{0,2,3,4}){
   b.layer=layer;b.focus="";polys[0]=0;
   b.draw(0.6,0.1,0,0,0,true);
   ok(polys[0]>1000,"layer "+layer+" polys "+polys[0]);
  }
  b.layer=4;b.dark=true;polys[0]=0;b.draw(0,0,0,0,0,true);
  ok(polys[0]>1000,"black body polys "+polys[0]);

  // ---- gateway node voice surface ----
  ok(Dyn.REGISTRY.length==22,"tools 22");
  ok(Dyn.known("node")&&Agent.isAct("node"),"node tool act");
  String contract=Dyn.contract();
  ok(contract.contains("!node")&&contract.contains("declared commands"),
   "contract node voice");
  ok(!contract.contains("controlling the phone"),
   "contract no stale node ban");
  GwServer gw=new GwServer(null,null,null);
  ok(gw.nodesReport().equals("nodes=none paired"),"nodes none honest");
  ok(gw.resolveNode("x")==null,"resolve unknown null");
  String r=gw.invokeLocal("x","camera.snap",null,1000);
  ok(r.startsWith("error unknown"),"invoke unknown honest: "+r);
  ok(Arrays.asList(GwServer.METHODS).contains("emergency.ack"),
   "emergency.ack method");
  ok(GwServer.VERSION.equals("1.8.59"),"gw version");

  // ---- SOS session ----
  String body=Sos.body(7,1700000000L,55,true,35.87,128.62,12,72);
  ok(body.startsWith("SOS ")&&body.contains("#7"),"sos body "+body);
  ok(body.getBytes("UTF-8").length<=160,"sos cap bytes");
  String noFix=Sos.body(7,1700000000L,55,false,0,0,0,0);
  ok(!noFix.contains("35."),"sos no invented fix");
  ok(Sos.ackSeq(Sos.ackBody(7,"abcd"))==7,"ack parse");
  ok(Sos.ackSeq("ACK #x")==-1&&Sos.ackSeq("hello")==-1,"ack reject");
  ok(Sos.cancelSeq(Sos.cancelBody(7,1700000000L))==7,"cancel parse");
  ok(Sos.intervalMs(0,80,false)==30000,"tier fresh 30s");
  ok(Sos.intervalMs(600000,80,false)==60000,"tier 10m 60s");
  ok(Sos.intervalMs(3600000,80,false)==180000,"tier 1h 180s");
  ok(Sos.intervalMs(0,80,true)==300000,"acked update 300s");
  ok(Sos.intervalMs(0,10,false)==90000,"low battery x3");
  ok(Sos.due(31000,1000,1000,80,false),"due after interval");
  ok(!Sos.due(20000,1000,1000,80,false),"not due early");
  ok(!Sos.moved(35.87,128.62,35.8701,128.6201,10),"small move no");
  ok(Sos.moved(35.87,128.62,35.88,128.62,10),"1km move yes");
  ok(Sos.report(0,0,0,0,0,0,80).equals("sos=off"),"report off");
  ok(Sos.report(7,1000,1000,2,3,2000,80).contains("ack=2"),
   "report ack count");
  System.out.println("Final1858Test ALL PASS "+n);
 }
}
