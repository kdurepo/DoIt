package dev.doit.orbit;
import java.util.*;
// Emergency mesh core (1.8.44): store-forward packets with TTL,
// hop count, expiry and ID dedup, plus a compact SOS beacon that
// fits one BLE advertisement. Transport-agnostic on purpose: the
// same packet rides BLE beacons, the watch gateway LAN, or a
// future Wi-Fi Direct / LoRa bridge without changing identity.
// Anti-entropy is catalog exchange (packet IDs), so two nodes
// that meet again only transfer what the other is missing.
// Honest scope: this is the packet layer. Radio range, peer
// density and Android background limits decide real reach; no
// packet here invents a peer, a position or a delivery receipt.
final class Mesh{
 static final int MAX_PACKETS=128;
 static final long MAX_AGE_MS=6L*3600000; // carry for 6h, then drop
 static final int DEFAULT_TTL=7;          // bitchat/meshtastic-class hop budget
 static final class Packet{
  String id;      // content hash hex, identity across transports
  int ttl,hops;   // remaining hops, hops already travelled
  long created;   // epoch ms at origin
  String kind;    // generic: caller-chosen, no domain table here
  String body;    // text payload (SOS line, family message, ...)
  Packet(){}
  Packet(String kind,String body,int ttl,long created){
   this.kind=kind==null?"":kind;this.body=body==null?"":body;
   this.ttl=Math.max(0,Math.min(15,ttl));this.created=created;
   this.id=idOf(this.kind,this.body,created);
  }
  Packet forward(){ // copy for the next hop; identity unchanged
   Packet p=new Packet();p.id=id;p.kind=kind;p.body=body;
   p.created=created;p.ttl=Math.max(0,ttl-1);p.hops=hops+1;return p;
  }
 }
 // Packet carried from a heard BLE beacon. Identity is the origin
 // packet head in the beacon (stable across re-hearings), never the
 // hearing time: 1.8.55 fix, the same peer heard 5x used to store
 // 5 duplicates because created=now fed the ID hash.
 static Packet fromBeacon(Beacon bc,long now){
  if(bc==null)return null;
  String body="SOS peer bat="+(bc.battery<0?"?":bc.battery+"%")
   +(bc.hasFix?" "+String.format(Locale.US,"%.5f, %.5f",bc.lat,bc.lng)
     :" gps=unmeasured");
  Packet p=new Packet("sos",body,Math.max(0,bc.ttl-1),now);
  boolean head=!bc.idHead.isEmpty()&&!"00000000".equals(bc.idHead);
  p.id=head?"ble"+bc.idHead:idOf("sos",body,0);
  return p;
 }
 static String idOf(String kind,String body,long created){
  long h=0xcbf29ce484222325L; // FNV-1a 64 over kind|body|created
  String s=kind+"|"+body+"|"+created;
  for(int i=0;i<s.length();i++){h^=s.charAt(i);h*=0x100000001b3L;}
  return String.format(Locale.US,"%016x",h);
 }
 final LinkedHashMap<String,Packet> store=new LinkedHashMap<>();
 // Offer a packet heard from any transport. Returns true when it
 // is new here (and so worth relaying onward / showing), false
 // for duplicates, expired packets and TTL-exhausted packets.
 synchronized boolean offer(Packet p,long now){
  if(p==null||p.id==null||p.id.isEmpty())return false;
  if(now-p.created>MAX_AGE_MS||p.created-now>MAX_AGE_MS)return false;
  if(store.containsKey(p.id))return false;
  store.put(p.id,p);
  while(store.size()>MAX_PACKETS){
   // Evict lowest value first: TTL-exhausted, then most hops,
   // then oldest. A fresh SOS is never evicted for bulk age alone.
   String victim=null;double worst=-1;
   for(Packet q:store.values()){
    if(q.id.equals(p.id))continue;
    double score=(q.ttl<=0?1000:0)+q.hops*10
     +Math.max(0,now-q.created)/3600000.0;
    if(score>worst){worst=score;victim=q.id;}
   }
   if(victim==null)break;store.remove(victim);
  }
  return true;
 }
 synchronized int prune(long now){
  int before=store.size();
  store.values().removeIf(p->now-p.created>MAX_AGE_MS);
  return before-store.size();
 }
 synchronized int size(){return store.size();}
 // Anti-entropy digest: peers compare one hash + count first and
 // only exchange catalogs when they actually differ.
 synchronized String catalogDigest(){
  long h=0xcbf29ce484222325L;
  for(String id:new TreeSet<>(store.keySet()))
   for(int i=0;i<id.length();i++){h^=id.charAt(i);h*=0x100000001b3L;}
  return store.size()+":"+String.format(Locale.US,"%016x",h);
 }
 // Packets this node can still relay (TTL left), oldest first.
 synchronized ArrayList<Packet> relayable(long now){
  prune(now);ArrayList<Packet> out=new ArrayList<>();
  for(Packet p:store.values())if(p.ttl>0)out.add(p.forward());
  return out;
 }
 // Anti-entropy catalog: the IDs held here.
 synchronized ArrayList<String> catalog(){
  return new ArrayList<>(store.keySet());
 }
 // Of the peer's catalog, the IDs missing here (ask for these).
 synchronized ArrayList<String> missingFrom(List<String> peerCatalog){
  ArrayList<String> out=new ArrayList<>();
  if(peerCatalog!=null)for(String id:peerCatalog)
   if(id!=null&&!store.containsKey(id))out.add(id);
  return out;
 }
 // Of our store, the packets the peer is missing (send these).
 synchronized ArrayList<Packet> toSend(List<String> peerCatalog,long now){
  prune(now);HashSet<String> peer=new HashSet<>();
  if(peerCatalog!=null)peer.addAll(peerCatalog);
  ArrayList<Packet> out=new ArrayList<>();
  for(Packet p:store.values())
   if(!peer.contains(p.id)&&p.ttl>0)out.add(p.forward());
  return out;
 }
 // ---- compact SOS beacon: one BLE advertisement payload ----
 // Layout (20 bytes): magic "DJ" | ver | ttl | lat i32 (deg*1e5)
 // | lng i32 | acc u8 (m, 255=unknown) | battery u8 (255=unknown)
 // | seq u16 | packet-id head u32. No position -> hasFix=false
 // and lat/lng zeroed; a receiver must not plot a fake fix.
 static final class Beacon{
  boolean hasFix;double lat,lng;int accM,battery,ttl,seq;String idHead="";
 }
 static byte[] beacon(boolean hasFix,double lat,double lng,int accM,
   int battery,int ttl,int seq,String packetId){
  byte[] b=new byte[20];
  b[0]='D';b[1]='J';b[2]=1;b[3]=(byte)((hasFix?0x80:0)|(ttl&0x0f));
  put32(b,4,hasFix?(int)Math.round(lat*1e5):0);
  put32(b,8,hasFix?(int)Math.round(lng*1e5):0);
  b[12]=(byte)(hasFix&&accM>=0?Math.min(254,accM):255);
  b[13]=(byte)(battery>=0?Math.min(100,battery):255);
  b[14]=(byte)(seq>>8);b[15]=(byte)seq;
  long head=0;
  if(packetId!=null&&packetId.length()>=8)
   try{head=Long.parseLong(packetId.substring(0,8),16);}catch(Exception ignored){}
  put32(b,14+2,(int)head);
  return b;
 }
 static Beacon parseBeacon(byte[] b){
  if(b==null||b.length<20||b[0]!='D'||b[1]!='J'||b[2]!=1)return null;
  Beacon out=new Beacon();
  out.hasFix=(b[3]&0x80)!=0;out.ttl=b[3]&0x0f;
  out.lat=get32(b,4)/1e5;out.lng=get32(b,8)/1e5;
  if(!out.hasFix){out.lat=0;out.lng=0;}
  int acc=b[12]&0xff;out.accM=acc==255?-1:acc;
  int bat=b[13]&0xff;out.battery=bat==255?-1:bat;
  out.seq=((b[14]&0xff)<<8)|(b[15]&0xff);
  out.idHead=String.format(Locale.US,"%08x",get32(b,16));
  return out;
 }
 static void put32(byte[] b,int off,int v){
  b[off]=(byte)(v>>24);b[off+1]=(byte)(v>>16);
  b[off+2]=(byte)(v>>8);b[off+3]=(byte)v;
 }
 static int get32(byte[] b,int off){
  return ((b[off]&0xff)<<24)|((b[off+1]&0xff)<<16)
   |((b[off+2]&0xff)<<8)|(b[off+3]&0xff);
 }
 // ---- persistence: one line per packet, hex body ----
 synchronized String serialize(){
  StringBuilder sb=new StringBuilder();
  for(Packet p:store.values()){
   sb.append(p.id).append(' ').append(p.ttl).append(' ')
    .append(p.hops).append(' ').append(p.created).append(' ')
    .append(hex(p.kind)).append(' ').append(hex(p.body)).append('\n');
  }
  return sb.toString();
 }
 synchronized void restore(String s,long now){
  store.clear();if(s==null)return;
  for(String line:s.split("\n")){
   String[] f=line.trim().split(" ");
   if(f.length<6)continue;
   try{
    Packet p=new Packet();p.id=f[0];
    p.ttl=Integer.parseInt(f[1]);p.hops=Integer.parseInt(f[2]);
    p.created=Long.parseLong(f[3]);
    p.kind=unhex(f[4]);p.body=unhex(f[5]);
    offer(p,now);
   }catch(Exception ignored){}
  }
 }
 static String hex(String s){
  StringBuilder sb=new StringBuilder();
  for(byte by:s.getBytes(java.nio.charset.StandardCharsets.UTF_8))
   sb.append(String.format(Locale.US,"%02x",by));
  return sb.length()==0?"-":sb.toString();
 }
 static String unhex(String s){
  if(s.equals("-"))return "";
  byte[] b=new byte[s.length()/2];
  for(int i=0;i<b.length;i++)
   b[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);
  return new String(b,java.nio.charset.StandardCharsets.UTF_8);
 }
 String report(int peers){
  return "mesh packets="+size()+" peers="+peers;
 }
}
