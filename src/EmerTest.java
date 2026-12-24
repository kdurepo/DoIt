package dev.doit.orbit;
import java.util.*;
// 1.8.44 emergency: SAT engine emergency clauses, mesh
// store-forward/dedup/TTL/anti-entropy, BLE beacon codec,
// governor emergency cadence. Pure logic, no radio claims.
public class EmerTest{
 static int n;
 static void check(boolean ok,String name){
  n++;if(!ok)throw new AssertionError(name);
  System.out.println("ok "+name);
 }
 public static void main(String[] a){
  long now=1700000000000L;
  // SAT: emergency solves gps+mesh on, proactive/fft off
  boolean[] em=Sat.policy(80,250,false,false,true);
  check(em[5]&&em[6],"sat emergency gps+mesh on");
  check(!em[4]&&!em[2],"sat emergency proactive+fft off");
  check(em[0],"sat emergency sensor on");
  check(Sat.satisfies(Sat.policyClauses(80,250,false,false,true),em),
   "sat emergency assignment satisfies CNF");
  // SAT: normal mode gps/mesh off (privacy + battery)
  boolean[] nm=Sat.policy(90,250,false,false);
  check(!nm[5]&&!nm[6],"sat normal gps+mesh off");
  // SAT: dying battery sheds gps first, then mesh
  boolean[] low=Sat.policy(10,250,false,false,true);
  check(!low[5]&&low[6],"sat 10% gps off mesh on");
  boolean[] dead=Sat.policy(5,250,false,false,true);
  check(!dead[5]&&!dead[6],"sat 5% gps+mesh off");
  // SAT: emergency idle still keeps gps/mesh (that is the point)
  boolean[] idle=Sat.policy(80,250,true,false,true);
  check(idle[5]&&idle[6]&&!idle[4],"sat emergency idle keeps gps+mesh");
  // SAT: heat sheds parallel in emergency
  boolean[] hot=Sat.policy(80,420,false,true,true);
  check(!hot[3],"sat emergency heat parallel off");
  // SAT: old indices keep meaning
  boolean[] hotN=Sat.policy(90,420,false,true);
  check(!hotN[1]&&!hotN[3],"sat normal heat hires+parallel off");
  check(Sat.report(em).contains("gps=1"),"sat report names gps");
  // Mesh: offer, dedup, relay TTL/hops, expiry
  Mesh m=new Mesh();
  Mesh.Packet p1=new Mesh.Packet("sos","SOS bat=80%",7,now);
  check(m.offer(p1,now),"mesh offer new");
  check(!m.offer(p1,now),"mesh dedup same id");
  Mesh.Packet p2=new Mesh.Packet("sos","SOS bat=79%",7,now+1000);
  check(m.offer(p2,now+1000),"mesh distinct packet");
  check(!p1.id.equals(p2.id),"mesh ids differ");
  ArrayList<Mesh.Packet> rel=m.relayable(now+2000);
  check(rel.size()==2&&rel.get(0).ttl==6&&rel.get(0).hops==1,
   "mesh relay ttl-1 hops+1");
  check(rel.get(0).id.equals(p1.id),"mesh relay keeps identity");
  Mesh.Packet old=new Mesh.Packet("sos","old",7,now-Mesh.MAX_AGE_MS-1);
  check(!m.offer(old,now),"mesh expired refused");
  Mesh.Packet spent=new Mesh.Packet("sos","spent",0,now);
  check(m.offer(spent,now),"mesh ttl0 stored");
  boolean spentRelayed=false;
  for(Mesh.Packet r:m.relayable(now))if(r.id.equals(spent.id))spentRelayed=true;
  check(!spentRelayed,"mesh ttl0 not relayed");
  // Anti-entropy: catalog exchange transfers only the difference
  Mesh other=new Mesh();other.offer(p1,now);
  check(m.missingFrom(other.catalog()).isEmpty(),
   "mesh missingFrom subset empty");
  ArrayList<Mesh.Packet> send=m.toSend(other.catalog(),now);
  check(send.size()==1&&send.get(0).id.equals(p2.id),
   "mesh toSend only missing");
  check(other.missingFrom(m.catalog()).size()==2,
   "mesh peer missing two");
  // Persistence roundtrip (restart survival)
  String ser=m.serialize();
  Mesh back=new Mesh();back.restore(ser,now+3000);
  check(back.size()==m.size(),"mesh serialize roundtrip size");
  check(back.catalog().contains(p1.id),"mesh roundtrip identity");
  // Bounded store
  Mesh big=new Mesh();
  for(int i=0;i<Mesh.MAX_PACKETS+20;i++)
   big.offer(new Mesh.Packet("k","body"+i,7,now+i),now+i);
  check(big.size()==Mesh.MAX_PACKETS,"mesh store bounded");
  // Beacon codec: fix, no-fix honesty, garbage refusal
  byte[] bc=Mesh.beacon(true,35.87170,128.62477,12,82,7,513,p1.id);
  check(bc.length==20,"beacon fits BLE advertisement");
  Mesh.Beacon parsed=Mesh.parseBeacon(bc);
  check(parsed!=null&&parsed.hasFix,"beacon parse fix");
  check(Math.abs(parsed.lat-35.87170)<0.00002
   &&Math.abs(parsed.lng-128.62477)<0.00002,"beacon coords roundtrip");
  check(parsed.accM==12&&parsed.battery==82&&parsed.ttl==7
   &&parsed.seq==513,"beacon fields roundtrip");
  check(p1.id.startsWith(parsed.idHead),"beacon id head matches");
  Mesh.Beacon nofix=Mesh.parseBeacon(
   Mesh.beacon(false,35.0,128.0,-1,-1,7,1,p1.id));
  check(nofix!=null&&!nofix.hasFix&&nofix.lat==0&&nofix.accM==-1
   &&nofix.battery==-1,"beacon no-fix carries no position");
  check(Mesh.parseBeacon(new byte[20])==null,"beacon garbage refused");
  check(Mesh.parseBeacon(null)==null,"beacon null refused");
  // Governor emergency cadence
  Governor.Plan g=Governor.plan(80,250,0.2,true);
  check(g.frameMs==500&&g.maxParallel==1&&g.deferBackground,
   "governor emergency 500ms single lane defer");
  Governor.Plan gLow=Governor.plan(20,250,0.2,true);
  check(gLow.frameMs==800,"governor emergency low battery 800ms");
  Governor.Plan gNorm=Governor.plan(90,250,0.2);
  check(gNorm.frameMs==170&&gNorm.maxParallel==4,
   "governor normal unchanged");
  System.out.println("EmerTest PASS "+n);
 }
}
