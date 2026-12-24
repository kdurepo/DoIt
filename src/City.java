package dev.doit.orbit;
import java.util.*;
// City-scale emergency mesh core (1.8.45). The watch has no LoRa
// radio, so city range is a relay network the watch speaks to
// through a paired external LoRa node (Meshtastic-class, KR
// 920-923MHz) over BLE, plus BLE/Wi-Fi hops where they exist.
// This file is the transport-agnostic layer above that radio:
// fragmentation into LoRa-sized frames with one XOR parity frame,
// gradient routing toward a destination position, priority +
// airtime budgeting so SOS traffic is never queued behind bulk,
// and the arithmetic that sizes a city deployment honestly.
// Physical limits, stated plainly: one LoRa channel is ~0.34 to
// 10.9 kbit/s depending on preset, every relay hop re-spends that
// airtime, and buildings cut range to roughly 0.8-3.8km per hop.
// A city is reachable only where relay nodes actually stand;
// no code here invents a relay, a peer or a delivery receipt.
final class City{
 // Meshtastic-class text payload ceiling; frames stay under it.
 static final int FRAME_MAX=200,HEADER=16,PAYLOAD=FRAME_MAX-HEADER;
 static final int PRIO_SOS=0,PRIO_FAMILY=1,PRIO_BULK=2;
 // LoRa presets (Meshtastic published): name, SF, BW kHz, bit/s.
 static final Object[][] PRESETS={
  {"SHORT_FAST",7,250,10940},{"MEDIUM_FAST",9,250,3520},
  {"LONG_FAST",11,250,1070},{"LONG_MODERATE",11,125,340}};
 static int presetBps(String name){
  for(Object[] p:PRESETS)if(p[0].equals(name))return (Integer)p[3];
  return 1070;
 }
 // Airtime of one frame at a preset, seconds. Preamble + payload
 // at the preset bit rate; coding overhead is inside the rate.
 static double airtimeSec(int frameBytes,String preset){
  return (frameBytes*8.0+64)/presetBps(preset);
 }
 // ---- frame codec ----
 // Header 16B: "DC" ver prio|ttl msgId u32 frag u8 count u8
 // destHash u32 crc16 u16. Payload follows. frag==count is the
 // XOR parity frame over all data payloads (zero-padded).
 static int crc16(byte[] b,int off,int len){
  int crc=0xffff;
  for(int i=off;i<off+len;i++){crc^=(b[i]&0xff)<<8;
   for(int k=0;k<8;k++)crc=(crc&0x8000)!=0?((crc<<1)^0x1021)&0xffff:(crc<<1)&0xffff;}
  return crc;
 }
 static long msgId(String kind,String body,long created){
  long h=0xcbf29ce484222325L;String s=kind+"|"+body+"|"+created;
  for(int i=0;i<s.length();i++){h^=s.charAt(i);h*=0x100000001b3L;}
  return h;
 }
 static ArrayList<byte[]> fragment(long id,int prio,int ttl,long destHash,
     byte[] data,boolean parity){
  int count=Math.max(1,(data.length+PAYLOAD-1)/PAYLOAD);
  if(count>64)throw new IllegalArgumentException("city payload too large");
  ArrayList<byte[]> out=new ArrayList<>();
  byte[] par=new byte[PAYLOAD];
  for(int f=0;f<count;f++){
   int n=Math.min(PAYLOAD,data.length-f*PAYLOAD);
   byte[] fr=new byte[HEADER+Math.max(0,n)];
   head(fr,prio,ttl,id,f,count,destHash);
   if(n>0)System.arraycopy(data,f*PAYLOAD,fr,HEADER,n);
   for(int i=0;i<n;i++)par[i]^=data[f*PAYLOAD+i];
   seal(fr);out.add(fr);
  }
  if(parity&&count>1){
   byte[] fr=new byte[HEADER+PAYLOAD];
   head(fr,prio,ttl,id,count,count,destHash);
   System.arraycopy(par,0,fr,HEADER,PAYLOAD);seal(fr);out.add(fr);
  }
  return out;
 }
 static void head(byte[] fr,int prio,int ttl,long id,int frag,int count,long dest){
  fr[0]='D';fr[1]='C';fr[2]=1;
  fr[3]=(byte)(((prio&3)<<6)|(ttl&0x3f));
  put32(fr,4,(int)id);fr[8]=(byte)frag;fr[9]=(byte)count;
  put32(fr,10,(int)dest);
 }
 static void seal(byte[] fr){
  fr[14]=0;fr[15]=0;int c=crc16(fr,0,fr.length);
  fr[14]=(byte)(c>>8);fr[15]=(byte)c;
 }
 static void put32(byte[] b,int off,int v){
  b[off]=(byte)(v>>24);b[off+1]=(byte)(v>>16);
  b[off+2]=(byte)(v>>8);b[off+3]=(byte)v;
 }
 static int get32(byte[] b,int off){
  return ((b[off]&0xff)<<24)|((b[off+1]&0xff)<<16)
   |((b[off+2]&0xff)<<8)|(b[off+3]&0xff);
 }
 static final class Frame{
  long id,dest;int prio,ttl,frag,count;byte[] payload;
 }
 static Frame parse(byte[] fr){
  if(fr==null||fr.length<HEADER||fr.length>FRAME_MAX)return null;
  if(fr[0]!='D'||fr[1]!='C'||fr[2]!=1)return null;
  int want=((fr[14]&0xff)<<8)|(fr[15]&0xff);
  byte[] copy=fr.clone();copy[14]=0;copy[15]=0;
  if(crc16(copy,0,copy.length)!=want)return null;
  Frame f=new Frame();
  f.prio=(fr[3]>>6)&3;f.ttl=fr[3]&0x3f;
  f.id=get32(fr,4)&0xffffffffL;f.frag=fr[8]&0xff;f.count=fr[9]&0xff;
  f.dest=get32(fr,10)&0xffffffffL;
  if(f.count<1||f.count>64||f.frag>f.count)return null;
  f.payload=Arrays.copyOfRange(fr,HEADER,fr.length);
  return f;
 }
 // Reassembly: complete when every data fragment is present, or
 // exactly one is missing and the parity frame can rebuild it.
 // totalLen is known from the last fragment when present; when the
 // last fragment is the missing one the caller trims by its own
 // length field inside the payload.
 static final class Reasm{
  final HashMap<Long,HashMap<Integer,byte[]>> byId=new HashMap<>();
  final HashMap<Long,Integer> counts=new HashMap<>();
  final HashMap<Long,Long> touched=new HashMap<>();
  final LinkedHashSet<Long> done=new LinkedHashSet<>();
  static final long PARTIAL_TTL_MS=30L*60*1000;
  synchronized int prune(long now){
   int before=byId.size();
   touched.entrySet().removeIf(e->{
    if(now-e.getValue()<=PARTIAL_TTL_MS)return false;
    byId.remove(e.getKey());counts.remove(e.getKey());return true;});
   return before-byId.size();
  }
  synchronized byte[] offer(Frame f){return offer(f,System.currentTimeMillis());}
  synchronized byte[] offer(Frame f,long now){
   if(f==null)return null;
   prune(now);
   if(done.contains(f.id))return null; // completed once, never twice
   touched.put(f.id,now);
   HashMap<Integer,byte[]> parts=byId.computeIfAbsent(f.id,k->new HashMap<>());
   counts.put(f.id,f.count);
   parts.putIfAbsent(f.frag,f.payload);
   int count=f.count,missing=-1,missN=0;
   for(int i=0;i<count;i++)if(!parts.containsKey(i)){missing=i;missN++;}
   if(missN==0){byte[] out=join(parts,count,-1);finish(f.id);return out;}
   if(missN==1&&parts.containsKey(count)){
    byte[] par=parts.get(count).clone();
    for(int i=0;i<count;i++)if(i!=missing){
     byte[] p=parts.get(i);
     for(int j=0;j<p.length&&j<par.length;j++)par[j]^=p[j];
    }
    parts.put(missing,par);
    byte[] out=join(parts,count,missing);finish(f.id);return out;
   }
   while(byId.size()>64){ // bounded: evict least-recently touched
    Long victim=null;long oldest=Long.MAX_VALUE;
    for(Map.Entry<Long,Long> e:touched.entrySet())
     if(e.getKey()!=f.id&&e.getValue()<oldest){
      oldest=e.getValue();victim=e.getKey();}
    if(victim==null)break;
    byId.remove(victim);counts.remove(victim);touched.remove(victim);
   }
   return null;
  }
  void finish(long id){
   byId.remove(id);counts.remove(id);touched.remove(id);
   done.add(id);while(done.size()>256){
    Iterator<Long> it=done.iterator();it.next();it.remove();}
  }
  byte[] join(HashMap<Integer,byte[]> parts,int count,int rebuilt){
   int total=0;
   for(int i=0;i<count;i++){
    byte[] p=parts.get(i);
    // A rebuilt last fragment is zero-padded to PAYLOAD; trim the
    // padding zeros (payloads here are text/JSON, never NUL-ended).
    if(i==rebuilt&&i==count-1){
     int n=p.length;while(n>0&&p[n-1]==0)n--;total+=n;
    }else total+=p.length;
   }
   byte[] out=new byte[total];int o=0;
   for(int i=0;i<count;i++){
    byte[] p=parts.get(i);int n=p.length;
    if(i==rebuilt&&i==count-1){while(n>0&&p[n-1]==0)n--;}
    System.arraycopy(p,0,out,o,n);o+=n;
   }
   return out;
  }
 }
 // ---- gradient routing ----
 static final class Neighbor{
  String id;double lat,lng;int rssi,battery;long seenAt;
  double delivery=-1; // measured delivery ratio 0..1, -1 unknown
  Neighbor(String id,double lat,double lng,int rssi,int battery,long seenAt){
   this.id=id;this.lat=lat;this.lng=lng;this.rssi=rssi;
   this.battery=battery;this.seenAt=seenAt;}
  Neighbor delivery(double d){delivery=d;return this;}
 }
 static double distKm(double la1,double lo1,double la2,double lo2){
  double r=6371,dp=Math.toRadians(la2-la1),dl=Math.toRadians(lo2-lo1);
  double a=Math.sin(dp/2)*Math.sin(dp/2)+Math.cos(Math.toRadians(la1))
   *Math.cos(Math.toRadians(la2))*Math.sin(dl/2)*Math.sin(dl/2);
  return 2*r*Math.asin(Math.sqrt(a));
 }
 // Next hop: the fresh neighbor that most reduces distance to the
 // destination, penalised for weak signal and low battery. Null
 // when nobody is closer than us: hold the packet (store-forward)
 // instead of flooding it backwards.
 static Neighbor nextHop(double myLat,double myLng,double dstLat,double dstLng,
     List<Neighbor> ns,long now){
  double mine=distKm(myLat,myLng,dstLat,dstLng);
  Neighbor best=null;double bestScore=Double.MAX_VALUE;
  for(Neighbor n:ns){
   if(now-n.seenAt>900000)continue; // stale: 15min
   double d=distKm(n.lat,n.lng,dstLat,dstLng);
   if(d>=mine-0.05)continue; // must make real progress
   // ETX-style cost: expected transmissions from the measured
   // delivery ratio when known; RSSI is only a weak prior when
   // no delivery measurement exists. Progress still required.
   double etx=n.delivery>0?1.0/Math.max(0.05,n.delivery)
    :1.0+Math.max(0,(-90-n.rssi))*0.05;
   double score=d*etx+(n.battery>=0&&n.battery<20?1.0:0);
   if(score<bestScore){bestScore=score;best=n;}
  }
  return best;
 }
 // ---- priority + airtime budget ----
 // One shared channel: a token bucket of airtime seconds refilled
 // at the duty fraction. SOS may overdraw; bulk is shed first.
 static final class Budget{
  double tokens;final double cap,refillPerSec;long lastMs;
  Budget(double dutyFraction,long now){
   cap=30;tokens=cap;refillPerSec=dutyFraction;lastMs=now;}
  synchronized boolean admit(int prio,double airtime,long now){
   tokens=Math.min(cap,tokens+refillPerSec*(now-lastMs)/1000.0);
   lastMs=now;
   if(prio==PRIO_SOS){tokens=Math.max(-cap,tokens-airtime);return true;}
   if(prio==PRIO_FAMILY&&tokens>=airtime*0.5){tokens-=airtime;return true;}
   if(tokens>=airtime){tokens-=airtime;return true;}
   return false;
  }
 }
 // Adaptive preset from a measured RSSI: fastest preset whose
 // published-class sensitivity still leaves margin. Sensitivities
 // are planning figures (SF/BW), labelled estimate by callers;
 // unknown RSSI keeps the long-range default.
 static String presetForRssi(int rssi){
  if(rssi>=-95)return "SHORT_FAST";
  if(rssi>=-110)return "MEDIUM_FAST";
  if(rssi>=-125)return "LONG_FAST";
  return "LONG_MODERATE";
 }
 // ---- city sizing arithmetic ----
 static final class Plan{
  int hops,relays;double latencySec,msgsPerHour,coverageKm;
  String line(){return String.format(Locale.US,
   "city hops=%d relays~%d latency~%.0fs capacity~%.0fmsg/h",
   hops,relays,latencySec,msgsPerHour);}
 }
 // diameterKm: city extent to cross. hopKm: realistic per-hop
 // range in built-up area. Relays estimate covers the disc with
 // 0.7*hopKm spacing (overlap for redundancy); it is a planning
 // estimate, not a promise that those relays exist.
 static Plan plan(double diameterKm,double hopKm,String preset,int msgBytes){
  Plan p=new Plan();
  p.hops=Math.max(1,(int)Math.ceil(diameterKm/Math.max(0.1,hopKm*0.8)));
  double spacing=hopKm*0.7;
  p.relays=Math.max(1,(int)Math.ceil(
   Math.PI*Math.pow(diameterKm/2,2)/(spacing*spacing)));
  int frames=Math.max(1,(msgBytes+PAYLOAD-1)/PAYLOAD);
  double air=airtimeSec(Math.min(FRAME_MAX,HEADER+msgBytes),preset)*frames;
  // Per hop: airtime + mean contention backoff (~1 airtime at
  // moderate load). End-to-end is hops times that.
  p.latencySec=p.hops*air*2;
  // Shared channel: one message occupies air*hops of channel time
  // across the mesh; spatial reuse (~4 disjoint areas) helps.
  p.msgsPerHour=3600.0/(air*p.hops)*4;
  p.coverageKm=diameterKm;
  return p;
 }
 // Flood vs gradient transmission count on a grid, for the report:
 // flooding costs one transmission per relay; gradient routing
 // costs about one per hop. Same delivery, far less airtime.
 static int floodTx(Plan p){return p.relays;}
 static int gradientTx(Plan p,int frames){return p.hops*frames;}
}
