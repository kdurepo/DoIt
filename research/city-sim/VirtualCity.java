package dev.doit.orbit;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

// Virtual city communication test for DoIt 1.8.67.
// Uses the actual app classes: City (fragment/parse/Reasm/nextHop/
// Budget/plan/presetForRssi/airtime), Mesh (store-forward catalog
// anti-entropy), Chirp (Donguk codec), SatLink (ladder), Sos.
// The city, radios and channel are a model: every number printed
// is a simulation result under the stated assumptions, not a
// real-radio measurement. Watch-only LoRa TX remains impossible
// (no radio / no raw IQ); the backbone here is external LoRa
// relay nodes, citizens reach it via a paired bridge, and the
// BLE-only scenario is simulated separately with no LoRa at all.
public class VirtualCity{
 static final double LAT0=35.87,LNG0=128.62;
 static double lat(double yKm){return LAT0+yKm/111.0;}
 static double lng(double xKm){return LNG0+xKm/(111.0*Math.cos(Math.toRadians(LAT0)));}
 static String f(double v,int d){return String.format(Locale.US,"%."+d+"f",v);}

 static final class Node{
  int id;double x,y;boolean relay,alive=true,lora;
  int battery;double shadow; // per-node shadowing dB
  Node(int id,double x,double y,boolean relay,Random r){
   this.id=id;this.x=x;this.y=y;this.relay=relay;this.lora=relay;
   battery=relay?60+r.nextInt(41):20+r.nextInt(81);
   shadow=r.nextGaussian()*4;
  }
 }
 static final class CitySim{
  double diameterKm,interferenceDb,deadFrac;
  ArrayList<Node> relays=new ArrayList<>();
  ArrayList<double[]> zones=new ArrayList<>(); // x,y,r,extraDb building zones
  Random r;
  CitySim(double diameterKm,int relayCount,double deadFrac,
      double interferenceDb,long seed){
   this.diameterKm=diameterKm;this.deadFrac=deadFrac;
   this.interferenceDb=interferenceDb;r=new Random(seed);
   double R=diameterKm/2;
   // relays: jittered grid over the disc (planned placement)
   int side=(int)Math.ceil(Math.sqrt(relayCount*4/Math.PI));
   double step=diameterKm/side;
   int id=0;
   for(int i=0;i<side;i++)for(int j=0;j<side;j++){
    double x=-R+step*(i+0.5)+(r.nextDouble()-0.5)*step*0.7;
    double y=-R+step*(j+0.5)+(r.nextDouble()-0.5)*step*0.7;
    if(x*x+y*y>R*R)continue;
    relays.add(new Node(id++,x,y,true,r));
   }
   for(Node n:relays)if(r.nextDouble()<deadFrac)n.alive=false;
   for(int i=0;i<8;i++){ // dense building clusters
    double a=r.nextDouble()*2*Math.PI,d=R*Math.sqrt(r.nextDouble())*0.8;
    zones.add(new double[]{d*Math.cos(a),d*Math.sin(a),
      0.8+r.nextDouble()*1.4,6+r.nextDouble()*10});
   }
  }
  double zoneLoss(double x,double y){
   double s=0;for(double[] z:zones){
    double d=Math.hypot(x-z[0],y-z[1]);if(d<z[2])s=Math.max(s,z[3]);}
   return s;
  }
  // Urban link model (assumption, stated in report):
  // RSSI(d) = -95 -35*log10(d_km) - shadowing - building zone.
  // Preset chosen by the app's City.presetForRssi; sensitivity is
  // a planning figure per preset; interference raises the floor.
  // p = logistic((margin-6)/3), capped 0.99.
  static int sens(String preset){
   switch(preset){
    case "SHORT_FAST":return -120;
    case "MEDIUM_FAST":return -126;
    case "LONG_FAST":return -132;
    default:return -137;
   }
  }
  double rssi(Node a,Node b){
   double d=Math.max(0.05,Math.hypot(a.x-b.x,a.y-b.y));
   return -95-35*Math.log10(d)-Math.abs(a.shadow+b.shadow)/2
     -zoneLoss((a.x+b.x)/2,(a.y+b.y)/2);
  }
  double rssiPoint(double x,double y,Node b){
   double d=Math.max(0.05,Math.hypot(x-b.x,y-b.y));
   return -95-35*Math.log10(d)-Math.abs(b.shadow)/2
     -zoneLoss((x+b.x)/2,(y+b.y)/2);
  }
  double pFromRssi(double rssi){
   String preset=City.presetForRssi((int)Math.round(rssi));
   double margin=rssi-sens(preset)-interferenceDb;
   double p=1/(1+Math.exp(-(margin-6)/3.0));
   return Math.min(0.99,Math.max(0.001,p));
  }
  List<City.Neighbor> neighbors(Node from,long now){
   ArrayList<City.Neighbor> out=new ArrayList<>();
   for(Node n:relays){
    if(!n.alive||n==from)continue;
    double d=Math.hypot(n.x-from.x,n.y-from.y);
    if(d>4.5)continue;
    double rs=rssi(from,n);double p=pFromRssi(rs);
    if(p<0.05)continue;
    out.add(new City.Neighbor("r"+n.id,lat(n.y),lng(n.x),
      (int)Math.round(rs),n.battery,now).delivery(p));
   }
   return out;
  }
  Node byId(String id){
   int k=Integer.parseInt(id.substring(1));
   for(Node n:relays)if(n.id==k)return n;return null;
  }
 }
 static final class MsgResult{
  boolean delivered,ackDelivered;int hops,tx,frames,framesLost;
  double latencySec;boolean paritySaved;String route="";int failEntry,failHop,failFinal,failDead;
 }
 // Route one message frame by frame over the relay backbone.
 // Origin point attaches to its best relay (paired bridge);
 // destination is a point (rescue centre / family). Each frame
 // is gradient-routed with City.nextHop, up to 3 attempts/hop,
 // TTL from the frame header. Reassembly is City.Reasm, so one
 // lost frame can be rebuilt from the XOR parity frame.
 static MsgResult send(CitySim sim,double ox,double oy,
     double dx,double dy,byte[] data,int prio,Random r,
     boolean recordRoute){
  MsgResult res=new MsgResult();
  long now=System.currentTimeMillis();
  long id=City.msgId("m",new String(data,StandardCharsets.UTF_8),r.nextLong());
  ArrayList<byte[]> frames=City.fragment(id,prio,20,id^0x5eedL,data,true);
  res.frames=frames.size();
  City.Reasm reasm=new City.Reasm();
  byte[] joined=null;
  // origin attachment: strongest relay within 4.5km
  Node entry=null;double bestP=0;
  for(Node n:sim.relays){
   if(!n.alive)continue;
   double d=Math.hypot(n.x-ox,n.y-oy);if(d>4.5)continue;
   double p=sim.pFromRssi(sim.rssiPoint(ox,oy,n));
   if(p>bestP){bestP=p;entry=n;}
  }
  if(entry==null){res.framesLost=res.frames;res.failEntry=res.frames;return res;}
  for(byte[] fr:frames){
   City.Frame head=City.parse(fr);
   if(head==null){res.framesLost++;continue;}
   Node cur=entry;int ttl=head.ttl;boolean arrived=false;int lastFail=0;
   // entry hop (origin bridge -> entry relay), 3 attempts
   double entryRssi=sim.rssiPoint(ox,oy,entry);
   boolean in=false;
   for(int a=0;a<3&&!in;a++){
    res.tx++;res.latencySec+=City.airtimeSec(fr.length,
      City.presetForRssi((int)Math.round(entryRssi)))*1.5;
    if(r.nextDouble()<bestP)in=true;
   }
   if(!in){res.framesLost++;res.failEntry++;continue;}
   StringBuilder route=new StringBuilder();
   if(recordRoute)route.append(f(ox,2)).append(",").append(f(oy,2));
   while(ttl-->0){
    double distDest=Math.hypot(cur.x-dx,cur.y-dy);
    City.Neighbor nh0=distDest<1.8?null:City.nextHop(lat(cur.y),lng(cur.x),lat(dy),lng(dx),
      sim.neighbors(cur,now),now);
    if(distDest<1.8||(nh0==null&&distDest<4.5)){ // final hop: dest receiver in LoRa range, or gradient dead-end
     double rs=sim.rssiPoint(dx,dy,cur);
     double p=sim.pFromRssi(rs);boolean ok=false;
     for(int a=0;a<3&&!ok;a++){
      res.tx++;res.latencySec+=City.airtimeSec(fr.length,
        City.presetForRssi((int)Math.round(rs)))*1.5;
      if(r.nextDouble()<p)ok=true;
     }
     arrived=ok;if(!ok)lastFail=1;res.hops++;
     if(recordRoute)route.append(";").append(f(cur.x,2)).append(",")
       .append(f(cur.y,2)).append(";").append(f(dx,2)).append(",").append(f(dy,2));
     break;
    }
    City.Neighbor nh=nh0;
    if(nh==null){lastFail=2;break;} // hold: nobody closer (store-forward)
    Node nxt=sim.byId(nh.id);
    double rs=sim.rssi(cur,nxt);double p=sim.pFromRssi(rs);
    boolean ok=false;
    for(int a=0;a<3&&!ok;a++){
     res.tx++;res.latencySec+=City.airtimeSec(fr.length,
       City.presetForRssi((int)Math.round(rs)))*1.5;
     if(r.nextDouble()<p)ok=true;
    }
    if(!ok){lastFail=3;break;}
    if(recordRoute)route.append(";").append(f(cur.x,2)).append(",").append(f(cur.y,2));
    cur=nxt;res.hops++;
   }
   if(arrived){
    byte[] out=reasm.offer(City.parse(fr));
    if(out!=null)joined=out;
    if(res.route.isEmpty())res.route=route.toString();
   }else{res.framesLost++;if(lastFail==1)res.failFinal++;else if(lastFail==2)res.failDead++;else res.failHop++;}
  }
  res.delivered=joined!=null&&Arrays.equals(joined,data);
  res.paritySaved=res.delivered&&res.framesLost>0;
  if(res.delivered){
   // ack back along the reverse gradient (destination -> origin)
   byte[] ack=Sos.ackBody(7,"r"+entry.id).getBytes(StandardCharsets.UTF_8);
   MsgResult back=sendAck(sim,dx,dy,ox,oy,ack,r);
   res.ackDelivered=back.delivered;
   res.latencySec+=back.latencySec;res.tx+=back.tx;
  }
  return res;
 }
 // ack path without recursive ack-of-ack
 static MsgResult sendAck(CitySim sim,double ox,double oy,
     double dx,double dy,byte[] data,Random r){
  // reuse send() logic via a flag-free copy: temporarily mark by
  // sending with prio family and no further ack (data is ACK body,
  // send() would ack it again -> guard with thread-local depth)
  if(ackDepth>0)return new MsgResult();
  ackDepth++;
  try{return send(sim,ox,oy,dx,dy,data,City.PRIO_FAMILY,r,false);}
  finally{ackDepth--;}
 }
 static int ackDepth=0;

 static final class Agg{
  int n,delivered,ack,parity;long hops,tx,frames,framesLost,fE,fH,fF,fD;
  ArrayList<Double> lat=new ArrayList<>();
  void add(MsgResult m){
   n++;if(m.delivered){delivered++;lat.add(m.latencySec);
    hops+=m.hops;tx+=m.tx;if(m.ackDelivered)ack++;
    if(m.paritySaved)parity++;}
   frames+=m.frames;framesLost+=m.framesLost;fE+=m.failEntry;fH+=m.failHop;fF+=m.failFinal;fD+=m.failDead;
  }
  double pct(int a){return n==0?0:100.0*a/n;}
  double meanLat(){double s=0;for(double v:lat)s+=v;
   return lat.isEmpty()?0:s/lat.size();}
  double p95Lat(){if(lat.isEmpty())return 0;
   ArrayList<Double> c=new ArrayList<>(lat);Collections.sort(c);
   return c.get(Math.min(c.size()-1,(int)(c.size()*0.95)));}
  String line(String name){
   return String.format(Locale.US,
    "%-28s n=%d deliver=%.1f%% ack=%.1f%% paritySaved=%d hops=%.1f tx=%.1f latMean=%.1fs latP95=%.1fs frameLoss=%.1f%%",
    name,n,pct(delivered),pct(ack),parity,
    delivered==0?0:(double)hops/delivered,
    delivered==0?0:(double)tx/delivered,meanLat(),p95Lat(),
    frames==0?0:100.0*framesLost/frames);
  }
 }

 // ---- BLE-only store-forward (no LoRa anywhere) ----
 static double[] bleSim(int citizens,double loraFrac,int ttl,
     int minutes,long seed){
  Random r=new Random(seed);
  double R=7.5;
  double[] x=new double[citizens],y=new double[citizens];
  double[] tx=new double[citizens],ty=new double[citizens];
  boolean[] bridge=new boolean[citizens];
  Mesh[] store=new Mesh[citizens];
  for(int i=0;i<citizens;i++){
   double a=r.nextDouble()*2*Math.PI,d=R*Math.sqrt(r.nextDouble());
   x[i]=d*Math.cos(a);y[i]=d*Math.sin(a);
   tx[i]=x[i];ty[i]=y[i];bridge[i]=r.nextDouble()<loraFrac;
   store[i]=new Mesh();
  }
  long t0=1700000000000L;
  int origins=40,delivered=0;
  HashSet<Integer> originSet=new HashSet<>();
  while(originSet.size()<origins)originSet.add(r.nextInt(citizens));
  HashMap<String,Integer> originOf=new HashMap<>();
  for(int o:originSet){
   Mesh.Packet p=new Mesh.Packet("sos",
     Sos.body(o,t0/1000,50,true,lat(y[o]),lng(x[o]),20,0),ttl,t0);
   store[o].offer(p,t0);originOf.put(p.id,o);
  }
  HashSet<String> done=new HashSet<>();
  for(String pid:originOf.keySet())
   if(bridge[originOf.get(pid)]&&done.add(pid))delivered++;
  int exchanges=0;
  int ticks=minutes*6; // 10s tick
  double speed=1.4; // m/s walking
  for(int tick=0;tick<ticks;tick++){
   long now=t0+tick*10000L;
   for(int i=0;i<citizens;i++){
    double dx=tx[i]-x[i],dy=ty[i]-y[i],d=Math.hypot(dx,dy);
    if(d<0.05){
     double a=r.nextDouble()*2*Math.PI,dd=R*Math.sqrt(r.nextDouble());
     tx[i]=dd*Math.cos(a);ty[i]=dd*Math.sin(a);
    }else{
     double step=Math.min(d,speed*10/1000.0);
     x[i]+=dx/d*step;y[i]+=dy/d*step;
    }
   }
   for(int i=0;i<citizens;i++)for(int j=i+1;j<citizens;j++){
    if(Math.abs(x[i]-x[j])>0.12||Math.abs(y[i]-y[j])>0.12)continue;
    if(Math.hypot(x[i]-x[j],y[i]-y[j])>0.12)continue; // BLE 120m
    // catalog anti-entropy both ways (actual Mesh code)
    ArrayList<Mesh.Packet> toJ=store[i].toSend(store[j].catalog(),now);
    ArrayList<Mesh.Packet> toI=store[j].toSend(store[i].catalog(),now);
    for(Mesh.Packet p:toJ)if(store[j].offer(p,now)){
     exchanges++;
     if(bridge[j]&&originOf.containsKey(p.id)&&done.add(p.id))delivered++;
    }
    for(Mesh.Packet p:toI)if(store[i].offer(p,now)){
     exchanges++;
     if(bridge[i]&&originOf.containsKey(p.id)&&done.add(p.id))delivered++;
    }
   }
   if(delivered>=origins)break;
  }
  return new double[]{origins,delivered,exchanges};
 }

 // ---- Chirp physical layer under AWGN ----
 static double[] chirpSnr(double snrDb,int trials,long seed,boolean cfo){
  Random r=new Random(seed);
  double noiseVar=Math.pow(10,-snrDb/10); // signal power 1
  double sigma=Math.sqrt(noiseVar/2);
  int ok=0;double marginSum=0;
  for(int t=0;t<trials;t++){
   int m=r.nextInt(256);
   double[][] a=Chirp.encode(m);
   double[][] y=new double[Chirp.N][2];
   for(int n=0;n<Chirp.N;n++){
    double re=a[n][0],im=a[n][1];
    if(cfo){ // 0.31-bin oscillator offset, as in 1.8.67 test
     double ph=2*Math.PI*0.31*n/Chirp.N,c=Math.cos(ph),s=Math.sin(ph);
     double tr=re*c-im*s;im=re*s+im*c;re=tr;
    }
    y[n][0]=re+r.nextGaussian()*sigma;
    y[n][1]=im+r.nextGaussian()*sigma;
   }
   Chirp.Soft soft=cfo?Chirp.decodeCfo(y):Chirp.decodeSoft(y);
   if(soft.symbol==m)ok++;
   marginSum+=soft.marginDb;
  }
  return new double[]{100.0*ok/trials,marginSum/trials};
 }

 public static void main(String[] args)throws Exception{
  StringBuilder out=new StringBuilder();
  StringBuilder json=new StringBuilder("{\n");
  // ---- city plan arithmetic (actual City.plan) ----
  out.append("== PLAN (City.plan) ==\n");
  for(double dia:new double[]{5,15,30}){
   City.Plan p=City.plan(dia,2.0,"LONG_FAST",48);
   out.append(String.format(Locale.US,
    "diameter=%.0fkm hop=2km LONG_FAST sos48B: %s%n",dia,p.line()));
  }
  City.Plan plan15=City.plan(15,2.0,"LONG_FAST",48);
  int planRelays=plan15.relays;
  json.append(" \"plan15\":{\"hops\":").append(plan15.hops)
    .append(",\"relays\":").append(planRelays)
    .append(",\"latencySec\":").append(f(plan15.latencySec,1))
    .append(",\"msgsPerHour\":").append(f(plan15.msgsPerHour,0))
    .append("},\n");

  // ---- backbone scenarios ----
  // name, relayFactor, deadFrac, interferenceDb
  Object[][] scen={
   {"normal plan relays",1.0,0.0,12.0},
   {"disaster 30% relays dead",1.0,0.30,15.0},
   {"disaster 60% relays dead",1.0,0.60,15.0},
   {"sparse half relays",0.5,0.0,12.0},
   {"dense 2x relays",2.0,0.0,12.0},
   {"disaster30 dense2x",2.0,0.30,15.0},
   {"normal interference 0dB",1.0,0.0,0.0},
   {"normal interference 6dB",1.0,0.0,6.0},
  };
  out.append("\n== BACKBONE 15km, 20 seeds x 200 msgs ==\n");
  out.append("(mix: SOS 48B 50%, family 300B 30%, report 900B 20%; dest=rescue centre 70%, random point 30%)\n");
  json.append(" \"backbone\":[\n");
  String mapDump=null;
  for(int si=0;si<scen.length;si++){
   String name=(String)scen[si][0];
   double factor=(Double)scen[si][1],dead=(Double)scen[si][2],
     interf=(Double)scen[si][3];
   Agg all=new Agg(),sos=new Agg(),fam=new Agg(),rep=new Agg();
   int relayAlive=0,relayTotal=0;
   for(int seed=0;seed<20;seed++){
    CitySim sim=new CitySim(15,(int)(planRelays*factor),dead,interf,
      1000+seed*77+si*100000);
    relayTotal+=sim.relays.size();
    for(Node n:sim.relays)if(n.alive)relayAlive++;
    Random r=new Random(5000+seed*131+si*99991);
    for(int m=0;m<200;m++){
     double a=r.nextDouble()*2*Math.PI,d=7.5*Math.sqrt(r.nextDouble());
     double ox=d*Math.cos(a),oy=d*Math.sin(a);
     double dx,dy;
     if(r.nextDouble()<0.7){dx=0;dy=0;}
     else{double a2=r.nextDouble()*2*Math.PI,
       d2=7.5*Math.sqrt(r.nextDouble());
       dx=d2*Math.cos(a2);dy=d2*Math.sin(a2);}
     double kind=r.nextDouble();
     int size,prio;Agg bucket;
     if(kind<0.5){size=48;prio=City.PRIO_SOS;bucket=sos;}
     else if(kind<0.8){size=300;prio=City.PRIO_FAMILY;bucket=fam;}
     else{size=900;prio=City.PRIO_BULK;bucket=rep;}
     byte[] data=new byte[size];
     // text-like payload (no NUL tail, parity trim assumption)
     for(int i=0;i<size;i++)data[i]=(byte)('a'+(i*7+m)%26);
     boolean record=(si==1&&seed==0&&m<14);
     MsgResult res=send(sim,ox,oy,dx,dy,data,prio,r,record);
     all.add(res);bucket.add(res);
     if(record&&res.delivered&&!res.route.isEmpty()){
      if(mapDump==null){
       StringBuilder mb=new StringBuilder();
       for(Node n:sim.relays)mb.append("R ").append(f(n.x,3)).append(" ")
         .append(f(n.y,3)).append(" ").append(n.alive?1:0).append("\n");
       for(double[] z:sim.zones)mb.append("Z ").append(f(z[0],3)).append(" ")
         .append(f(z[1],3)).append(" ").append(f(z[2],3)).append("\n");
       mapDump=mb.toString();
      }
      mapDump+="P "+res.route+"\n";
     }
    }
   }
   out.append(String.format(Locale.US,"-- %s (relays alive %d/%d avg %.0f)%n",
     name,relayAlive,relayTotal,relayAlive/20.0));
   out.append("   ").append(all.line("all")).append("\n");
   out.append("   ").append(sos.line("SOS 48B")).append("\n");
   out.append("   ").append(fam.line("family 300B")).append("\n");
   out.append("   ").append(rep.line("report 900B")).append("\n");
   out.append(String.format(Locale.US,"   frame fail: entry=%d hop=%d final=%d deadEnd=%d of %d frames%n",all.fE,all.fH,all.fF,all.fD,all.frames));
   json.append(String.format(Locale.US,
     "  {\"name\":\"%s\",\"relaysAliveAvg\":%.0f,\"deliver\":%.1f,\"ack\":%.1f,\"sosDeliver\":%.1f,\"famDeliver\":%.1f,\"repDeliver\":%.1f,\"hops\":%.2f,\"tx\":%.2f,\"latMean\":%.1f,\"latP95\":%.1f,\"paritySaved\":%d,\"frameLoss\":%.1f}%s\n",
     name,relayAlive/20.0,all.pct(all.delivered),all.pct(all.ack),
     sos.pct(sos.delivered),fam.pct(fam.delivered),rep.pct(rep.delivered),
     all.delivered==0?0:(double)all.hops/all.delivered,
     all.delivered==0?0:(double)all.tx/all.delivered,
     all.meanLat(),all.p95Lat(),all.parity,
     all.frames==0?0:100.0*all.framesLost/all.frames,
     si<scen.length-1?",":""));
  }
  json.append(" ],\n");
  // ---- SOS session: resend every 30s (Sos.intervalMs tier) ----
  out.append("\n== SOS SESSION RESEND (up to 5 sends, stop on ack) ==\n");
  json.append(" \"sosSession\":[\n");
  Object[][] sess={{"normal",0.0,12.0},{"disaster30",0.30,15.0},{"disaster60",0.60,15.0}};
  for(int si2=0;si2<sess.length;si2++){
   int n=0,del=0,ackd=0;double sends=0;
   for(int seed=0;seed<20;seed++){
    CitySim sim=new CitySim(15,planRelays,(Double)sess[si2][1],
      (Double)sess[si2][2],1000+seed*77+(si2==0?0:si2*100000));
    Random r=new Random(31337+seed*17+si2*777);
    for(int m=0;m<100;m++){
     double a=r.nextDouble()*2*Math.PI,d=7.5*Math.sqrt(r.nextDouble());
     double ox=d*Math.cos(a),oy=d*Math.sin(a);
     byte[] data=Sos.body(m+1,1700000000L,50,true,lat(oy),lng(ox),20,0)
       .getBytes(StandardCharsets.UTF_8);
     n++;boolean got=false,gotAck=false;int used=0;
     for(int attempt=0;attempt<5&&!gotAck;attempt++){
      used++;
      MsgResult res=send(sim,ox,oy,0,0,data,City.PRIO_SOS,r,false);
      if(res.delivered)got=true;
      if(res.ackDelivered)gotAck=true;
     }
     if(got)del++;if(gotAck)ackd++;sends+=used;
    }
   }
   out.append(String.format(Locale.US,
    "%s: SOS delivered=%.1f%% acked=%.1f%% avgSends=%.2f (n=%d)%n",
    sess[si2][0],100.0*del/n,100.0*ackd/n,sends/n,n));
   json.append(String.format(Locale.US,
     "  {\"name\":\"%s\",\"deliveredPct\":%.1f,\"ackedPct\":%.1f,\"avgSends\":%.2f}%s\n",
     sess[si2][0],100.0*del/n,100.0*ackd/n,sends/n,si2<sess.length-1?",":""));
  }
  json.append(" ],\n");
  // flood comparison
  out.append(String.format(Locale.US,
   "flood tx/msg=%d vs gradient tx/msg~%d (plan, 1 frame)%n",
   City.floodTx(plan15),City.gradientTx(plan15,1)));

  // ---- priority budget under overload ----
  out.append("\n== PRIORITY BUDGET (City.Budget, duty 10%) ==\n");
  {
   City.Budget b=new City.Budget(0.10,0);
   int sosOk=0,famOk=0,bulkOk=0;
   double air=City.airtimeSec(200,"LONG_FAST");
   for(int i=0;i<100;i++){ // burst at t=0: 100 bulk then SOS/family
    if(b.admit(City.PRIO_BULK,air,0))bulkOk++;
   }
   for(int i=0;i<20;i++)if(b.admit(City.PRIO_SOS,air,0))sosOk++;
   for(int i=0;i<20;i++)if(b.admit(City.PRIO_FAMILY,air,0))famOk++;
   out.append(String.format(Locale.US,
    "burst 100 bulk admitted=%d, then SOS admitted=%d/20, family admitted=%d/20 (airtime %.2fs/frame)%n",
    bulkOk,sosOk,famOk,air));
   json.append(String.format(Locale.US,
     " \"budget\":{\"bulkAdmitted\":%d,\"sosAdmitted\":%d,\"familyAdmitted\":%d},\n",
     bulkOk,sosOk,famOk));
  }

  // ---- BLE-only store-forward ----
  out.append("\n== BLE-ONLY STORE-FORWARD (Mesh, no LoRa backbone) ==\n");
  json.append(" \"ble\":[\n");
  Object[][] bleScen={
   {300,0.0,7,30},{300,0.0,15,30},{300,0.2,7,30},
   {300,0.2,7,120},{1000,0.2,7,30},{1000,0.0,15,120},
  };
  for(int i=0;i<bleScen.length;i++){
   int cit=(Integer)bleScen[i][0];double lf=(Double)bleScen[i][1];
   int ttl=(Integer)bleScen[i][2],mins=(Integer)bleScen[i][3];
   double dSum=0,eSum=0;int seeds=5;
   for(int s=0;s<seeds;s++){
    double[] r=bleSim(cit,lf,ttl,mins,777+s*1000+i*55555);
    dSum+=r[1]/r[0]*100;eSum+=r[2];
   }
   out.append(String.format(Locale.US,
    "citizens=%d bridge=%.0f%% ttl=%d %dmin: SOS reached bridge=%.1f%% exchanges=%.0f%n",
    cit,lf*100,ttl,mins,dSum/seeds,eSum/seeds));
   json.append(String.format(Locale.US,
     "  {\"citizens\":%d,\"bridgeFrac\":%.1f,\"ttl\":%d,\"minutes\":%d,\"reachedPct\":%.1f,\"exchanges\":%.0f}%s\n",
     cit,lf,ttl,mins,dSum/seeds,eSum/seeds,i<bleScen.length-1?",":""));
  }
  json.append(" ],\n");

  // ---- Chirp physical layer ----
  out.append("\n== CHIRP CODEC AWGN (actual Chirp.decodeSoft/decodeCfo) ==\n");
  json.append(" \"chirp\":[\n");
  double[] snrs={-25,-20,-15,-12,-10,-8,-5,0};
  for(int i=0;i<snrs.length;i++){
   double[] r=chirpSnr(snrs[i],300,4242+i,false);
   out.append(String.format(Locale.US,
    "SNR %+.0fdB symbol success=%.1f%% margin=%.1fdB%n",
    snrs[i],r[0],r[1]));
   json.append(String.format(Locale.US,
     "  {\"snr\":%.0f,\"successPct\":%.1f,\"marginDb\":%.1f}%s\n",
     snrs[i],r[0],r[1],i<snrs.length-1?",":""));
  }
  json.append(" ],\n");
  double[] cfoOff=chirpSnr(-10,200,999,true);
  out.append(String.format(Locale.US,
   "CFO 0.31bin @SNR-10dB decodeCfo success=%.1f%% margin=%.1fdB%n",
   cfoOff[0],cfoOff[1]));
  json.append(String.format(Locale.US,
    " \"chirpCfo\":{\"successPct\":%.1f,\"marginDb\":%.1f},\n",
    cfoOff[0],cfoOff[1]));
  byte[] all256=new byte[256];
  for(int i=0;i<256;i++)all256[i]=(byte)i;
  out.append("Chirp.use(all256)="+Chirp.use(all256)+"/256\n");

  // ---- SatLink ladder in disaster states ----
  out.append("\n== SATLINK LADDER ==\n");
  String[] states={"normal net","net down gateway up",
    "only BLE peers","only LoRa relay","only phone-sat","nothing"};
  boolean[][] pres={
   {true,true,true,true,true},{false,true,true,true,true},
   {false,false,true,false,false},{false,false,false,true,false},
   {false,false,false,false,true},{false,false,false,false,false}};
  for(int i=0;i<states.length;i++)
   out.append(states[i]+" -> "+SatLink.report(pres[i],60000,15)+"\n");

  json.append(" \"note\":\"simulation under stated assumptions; not real-radio measurement\"\n}\n");
  System.out.print(out);
  Files.write(Paths.get("city-sim/results.txt"),
    out.toString().getBytes(StandardCharsets.UTF_8));
  Files.write(Paths.get("city-sim/results.json"),
    json.toString().getBytes(StandardCharsets.UTF_8));
  if(mapDump!=null)Files.write(Paths.get("city-sim/map.txt"),
    mapDump.getBytes(StandardCharsets.UTF_8));
 }
 static final class Files{
  static void write(java.nio.file.Path p,byte[] b)throws Exception{
   java.nio.file.Files.write(p,b);}
 }
 static final class Paths{
  static java.nio.file.Path get(String s){
   return java.nio.file.Paths.get(s);}
 }
}
