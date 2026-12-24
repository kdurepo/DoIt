package dev.doit.orbit;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
// The watch IS the OpenClaw gateway (public protocol v4): WebSocket
// server on 18789, connect.challenge -> Ed25519 device signature ->
// pairing (setup-code bootstrap or on-watch approval) -> hello-ok
// with per-device token -> req/res/event JSON-RPC. The phone app
// connects as node+operator; chat.send runs the watch agent.
// Auth is always required: bootstrap token (single device, 10 min),
// shared gateway token + on-watch pairing approval, or a previously
// issued device token. Tokens are stored only as SHA-256 hashes.
final class GwServer{
 interface Store{String load();void save(String json);}
 interface Agent{String chat(String sessionKey,String message)throws Exception;
  void abort(String sessionKey);}
 interface Listener{void onPairing(String requestId,String label);
  void onClients(int n);
  // A paired client acknowledging the wearer's SOS session.
  default void onSosAck(int seq,String deviceId){}}
 static final String VERSION="1.8.59";
 static final int PORT=18789,PROTOCOL=4;
 static final long BOOT_TTL_MS=600000,SKEW_MS=120000;
 static final int MAX_PAYLOAD=1048576,MAX_CLIENTS=6;
 static final String[] BOOT_OPERATOR_SCOPES=
  {"operator.approvals","operator.read","operator.talk.secrets","operator.write"};
 static final String[] METHODS={"health","status","gateway.identity.get",
  "system-presence","system-event","last-heartbeat","set-heartbeats",
  "models.list","agents.list","agent.identity.get","sessions.list",
  "sessions.create","sessions.describe","sessions.resolve",
  "sessions.subscribe","sessions.unsubscribe","chat.send","chat.history",
  "chat.abort","chat.inject","chat.message.get","device.pair.list",
  "device.pair.approve","device.pair.reject","device.pair.remove",
  "device.token.rotate","device.token.revoke","node.list","node.describe",
  "node.rename","node.invoke","node.invoke.result","node.event",
  "node.pending.pull","node.pending.ack","node.pending.enqueue",
  "node.pending.drain","talk.config","talk.catalog","tts.status",
  "tts.providers","channels.status","commands.list","skills.status",
  "tools.catalog","tools.effective","cron.list","wake","logs.tail","emergency.status","emergency.ack"};
 static final String[] EVENTS={"connect.challenge","chat","tick","presence",
  "health","heartbeat","device.pair.requested","device.pair.resolved",
  "node.pair.requested","node.pair.resolved","node.invoke.request",
  "sessions.changed","shutdown","emergency"};

 final Store store;final Agent agent;final Listener listener;
 final SecureRandom rnd=new SecureRandom();
 final Object lock=new Object();
 // pairing records keyed deviceId|role; values are JSON-able maps
 final LinkedHashMap<String,Map<String,Object>> records=new LinkedHashMap<>();
 final LinkedHashMap<String,List<Map<String,Object>>> history=new LinkedHashMap<>();
 final LinkedHashMap<String,String> idem=new LinkedHashMap<>();
 final Set<Conn> conns=ConcurrentHashMap.newKeySet();
 final java.util.concurrent.atomic.AtomicInteger activeSockets=
  new java.util.concurrent.atomic.AtomicInteger();
 final Map<String,CompletableFuture<Object>> invokeWait=new ConcurrentHashMap<>();
 String sharedTokenHash="",bootHash="",bootDevice="";long bootExp;
 volatile boolean running;ServerSocket server;Thread acceptThread;
 long startedAt;int seq;
 volatile boolean emergency;volatile double emLat,emLng,emAcc;
 volatile long emAt;volatile int emBattery=-1;volatile int emSosSeq;
 void setEmergency(boolean on,double lat,double lng,double acc,int battery){
  emergency=on;
  if(lat!=0||lng!=0){emLat=lat;emLng=lng;emAcc=acc;emAt=System.currentTimeMillis();}
  if(battery>=0)emBattery=battery;
  broadcast("emergency",emergencyPayload());
 }
 Map<String,Object> emergencyPayload(){
  LinkedHashMap<String,Object> m=map("emergency",emergency,
   "ts",(double)System.currentTimeMillis());
  if(emAt>0){m.put("lat",emLat);m.put("lng",emLng);
   m.put("accuracyM",emAcc);m.put("locationAtMs",(double)emAt);}
  if(emBattery>=0)m.put("battery",(double)emBattery);
  if(emergency&&emSosSeq>0)m.put("sosSeq",(double)emSosSeq);
  m.put("clients",(double)conns.size());
  return m;
 }

 GwServer(Store store,Agent agent,Listener listener){
  this.store=store;this.agent=agent;this.listener=listener;load();
 }
 // ---------- persistence ----------
 void load(){
  try{
   String s=store==null?null:store.load();
   if(s==null||s.isEmpty())return;
   Map<String,Object> root=Json.obj(Json.parse(s));
   if(root==null)return;
   sharedTokenHash=str(root.get("sharedTokenHash"));
   Object recs=root.get("records");
   if(recs instanceof List)for(Object o:(List<?>)recs){
    Map<String,Object> r=Json.obj(o);
    if(r!=null)records.put(str(r.get("deviceId"))+"|"
     +str(r.get("role")),r);
   }
  }catch(Exception ignored){}
 }
 void persist(){
  if(store==null)return;
  synchronized(lock){
   LinkedHashMap<String,Object> root=new LinkedHashMap<>();
   root.put("sharedTokenHash",sharedTokenHash);
   root.put("records",new ArrayList<>(records.values()));
   try{store.save(Json.stringify(root));}catch(Exception ignored){}
  }
 }
 static String hash(String token){
  try{byte[] h=MessageDigest.getInstance("SHA-256")
    .digest(token.getBytes(StandardCharsets.UTF_8));
   StringBuilder b=new StringBuilder();
   for(byte x:h)b.append(String.format(Locale.US,"%02x",x));
   return b.toString();}
  catch(Exception e){throw new IllegalStateException(e);}
 }
 String newToken(){
  byte[] b=new byte[32];rnd.nextBytes(b);return Gateway.b64url(b);
 }
 static boolean constEq(String a,String b){
  if(a==null||b==null||a.length()!=b.length())return false;
  int d=0;for(int i=0;i<a.length();i++)d|=a.charAt(i)^b.charAt(i);
  return d==0;
 }
 // Shared gateway token for manual host+token setup on the phone.
 // Generated on-watch, shown only on-watch; hash at rest.
 String ensureSharedToken(String existingPlain){
  synchronized(lock){
   if(existingPlain!=null&&!existingPlain.isEmpty()
    &&constEq(hash(existingPlain),sharedTokenHash))return existingPlain;
   String t=newToken();sharedTokenHash=hash(t);persist();return t;
  }
 }
 // Setup code = base64url(JSON {url,urls,bootstrapToken}); the QR on
 // the watch carries exactly this string, the phone app scans/pastes it.
 String newSetupCode(List<String> urls){
  synchronized(lock){
   String boot=newToken();
   bootHash=hash(boot);bootDevice="";
   bootExp=System.currentTimeMillis()+BOOT_TTL_MS;
   // QR byte capacity (v10-M) is 213 bytes: drop trailing URLs
   // until the setup code fits, never emit an unscannable code.
   List<String> use=new ArrayList<>(urls);
   while(true){
    LinkedHashMap<String,Object> p=new LinkedHashMap<>();
    p.put("url",use.get(0));
    if(use.size()>1)p.put("urls",new ArrayList<>(use));
    p.put("bootstrapToken",boot);
    String code=Gateway.b64url(
     Json.stringify(p).getBytes(StandardCharsets.UTF_8));
    if(code.length()<=213||use.size()<=1)return code;
    use.remove(use.size()-1);
   }
  }
 }
 long bootRemainingMs(){
  synchronized(lock){return Math.max(0,bootExp-System.currentTimeMillis());}
 }
 // ---------- lifecycle ----------
 synchronized boolean start(int port){
  if(running)return true;
  try{
   server=new ServerSocket(port,16);
   running=true;startedAt=System.currentTimeMillis();
   acceptThread=new Thread(()->{
    while(running){
     try{
      Socket s=server.accept();
      // /health must answer even when WS slots are full (1.8.55):
      // cap is enforced after upgrade in handleSocket, total
      // sockets are capped here against thread exhaustion.
      if(activeSockets.incrementAndGet()>32){
       activeSockets.decrementAndGet();s.close();continue;}
      Thread t=new Thread(()->{
       try{handleSocket(s);}finally{activeSockets.decrementAndGet();}
      },"do-gw-conn");
      t.setDaemon(true);t.start();
     }catch(Exception e){if(running)sleep(200);}
    }
   },"do-gw-accept");
   acceptThread.setDaemon(true);acceptThread.start();
   return true;
  }catch(Exception e){running=false;return false;}
 }
 synchronized void stop(){
  running=false;
  broadcast("shutdown",map("reason","gateway stopping"));
  for(Conn c:new ArrayList<>(conns))c.close();
  try{if(server!=null)server.close();}catch(Exception ignored){}
 }
 boolean isRunning(){return running;}
 int clientCount(){return conns.size();}
 static void sleep(long ms){try{Thread.sleep(ms);}catch(Exception ignored){}}
 static String str(Object v){
  String s=Json.str(v);return s==null?"":s;
 }
 static LinkedHashMap<String,Object> map(Object... kv){
  LinkedHashMap<String,Object> m=new LinkedHashMap<>();
  for(int i=0;i+1<kv.length;i+=2)m.put(String.valueOf(kv[i]),kv[i+1]);
  return m;
 }
 // ---------- connection ----------
 final class Conn{
  final InputStream in;final OutputStream out;final String remote;
  Socket socket; // set on the socket path; closed in close()
  final BlockingQueue<byte[]> outbox=new LinkedBlockingQueue<>(256);
  Thread writer;
  String deviceId="",role="",clientId="";List<String> scopes=new ArrayList<>();
  List<String> caps=new ArrayList<>(),commands=new ArrayList<>();
  Map<String,Object> record;volatile boolean open=true;int cseq;
  Conn(InputStream in,OutputStream out,String remote){
   this.in=new BufferedInputStream(in);this.out=out;this.remote=remote;
  }
  void startWriter(){
   writer=new Thread(()->{
    try{
     while(open){
      byte[] frame=outbox.poll(1,TimeUnit.SECONDS);
      if(frame==null)continue;
      out.write(frame);out.flush();
     }
    }catch(Exception e){open=false;}
   },"do-gw-write");
   writer.setDaemon(true);writer.start();
  }
  void send(String text){
   if(!open)return;
   byte[] data=text.getBytes(StandardCharsets.UTF_8);
   ByteArrayOutputStream f=new ByteArrayOutputStream();
   f.write(0x81);
   if(data.length<126)f.write(data.length);
   else if(data.length<65536){
    f.write(126);f.write(data.length>>8);f.write(data.length);
   }else{
    f.write(127);
    for(int i=7;i>=0;i--)f.write((int)((long)data.length>>(8*i)));
   }
   try{f.write(data);}catch(Exception ignored){}
   if(!outbox.offer(f.toByteArray()))open=false; // slow consumer: drop
  }
  void sendPong(byte[] data){
   ByteArrayOutputStream f=new ByteArrayOutputStream();
   f.write(0x8a);f.write(Math.min(125,data.length));
   try{f.write(data,0,Math.min(125,data.length));}catch(Exception ignored){}
   outbox.offer(f.toByteArray());
  }
  String recv()throws IOException{
   ByteArrayOutputStream msg=new ByteArrayOutputStream();
   boolean fragmented=false;
   while(true){
    int b0=in.read();if(b0<0)return null;
    int b1=in.read();if(b1<0)return null;
    boolean fin=(b0&0x80)!=0;int op=b0&0x0f;
    // RFC6455 server rules (1.8.55): no RSV, client frames must
    // be masked, control frames are never fragmented and <=125B,
    // continuation only inside a fragmented message.
    if((b0&0x70)!=0)throw new IOException("E_GW_RSV");
    if((b1&0x80)==0)throw new IOException("E_GW_UNMASKED");
    if(op!=0&&op!=1&&op!=2&&op!=8&&op!=9&&op!=10)
     throw new IOException("E_GW_OPCODE");
    if(op>=8&&!fin)throw new IOException("E_GW_CTRL_FRAG");
    if(op==0&&!fragmented)throw new IOException("E_GW_CONT");
    if((op==1||op==2)&&fragmented)throw new IOException("E_GW_FRAG");
    long len=b1&0x7f;
    if(len==126){int hi=in.read(),lo=in.read();
     if(hi<0||lo<0)throw new EOFException("E_GW_EOF");
     len=(hi<<8)|lo;}
    else if(len==127){len=0;for(int i=0;i<8;i++){int x=in.read();
      if(x<0)throw new EOFException("E_GW_EOF");len=(len<<8)|x;}
     if(len<0)throw new IOException("E_GW_FRAME");}
    if(len>MAX_PAYLOAD||msg.size()+len>MAX_PAYLOAD)
     throw new IOException("E_GW_FRAME");
    if(op>=8&&len>125)throw new IOException("E_GW_CTRL_LEN");
    byte[] mask=new byte[4];readFully(mask);
    byte[] data=new byte[(int)len];readFully(data);
    for(int i=0;i<data.length;i++)data[i]^=mask[i%4];
    if(op==9){sendPong(data);continue;}
    if(op==10)continue;
    if(op==8)return null;
    if(op==2)throw new IOException("E_GW_BINARY");
    msg.write(data);
    if(fin)return msg.toString("UTF-8");
    fragmented=true;
   }
  }
  void readFully(byte[] b)throws IOException{
   int off=0;
   while(off<b.length){
    int n=in.read(b,off,b.length-off);
    if(n<0)throw new EOFException("E_GW_EOF");
    off+=n;
   }
  }
  void close(){
   // drain queued frames (e.g. PAIRING_REQUIRED) before closing
   long end=System.currentTimeMillis()+800;
   while(!outbox.isEmpty()&&System.currentTimeMillis()<end)sleep(10);
   sleep(30);
   open=false;if(writer!=null)writer.interrupt();
   // 1.8.55: actually close the TCP socket. Auth failure, garbage
   // and oversize frames used to leave it hanging open.
   try{if(socket!=null)socket.close();}catch(Exception ignored){}
   try{in.close();}catch(Exception ignored){}
   try{out.close();}catch(Exception ignored){}
  }
  boolean hasScope(String s){
   return scopes.contains(s)||scopes.contains("operator.admin");
  }
 }
 void handleSocket(Socket s){
  try{
   s.setSoTimeout(30000);
   InputStream in=new BufferedInputStream(s.getInputStream());
   OutputStream out=s.getOutputStream();
   String remote=s.getInetAddress()==null?"":s.getInetAddress().getHostAddress();
   if(!httpUpgrade(in,out))return; // health/status: finally closes
   if(conns.size()>=MAX_CLIENTS)return;
   s.setSoTimeout(0);
   Conn c=new Conn(in,out,remote);c.socket=s;
   handle(c);
  }catch(Exception e){
   System.err.println("gw socket: "+e);
  }finally{
   // Every path closes: health, auth failure, garbage, oversize.
   try{s.close();}catch(Exception ignored2){}
  }
 }
 // HTTP on the same port: WS upgrade, /health, and a plain status page
 // (no secrets) so a phone browser can confirm reachability.
 boolean httpUpgrade(InputStream in,OutputStream out)throws IOException{
  String line=readHttpLine(in);
  if(line==null)return false;
  String[] parts=line.split(" ");
  Map<String,String> h=new HashMap<>();
  String l;
  while((l=readHttpLine(in))!=null&&!l.isEmpty()){
   int c=l.indexOf(':');
   if(c>0)h.put(l.substring(0,c).trim().toLowerCase(Locale.ROOT),
    l.substring(c+1).trim());
  }
  String upgrade=h.getOrDefault("upgrade","");
  String key=h.get("sec-websocket-key");
  if("websocket".equalsIgnoreCase(upgrade)&&conns.size()>=MAX_CLIENTS){
   byte[] b="busy".getBytes(StandardCharsets.UTF_8);
   out.write(("HTTP/1.1 503 Service Unavailable\r\nContent-Length: "
    +b.length+"\r\nConnection: close\r\n\r\n")
    .getBytes(StandardCharsets.UTF_8));
   out.write(b);out.flush();return false;
  }
  if(!"websocket".equalsIgnoreCase(upgrade)||key==null){
   String path=parts.length>1?parts[1]:"/";
   String body;
   if(path.startsWith("/health"))
    body=Json.stringify(map("ok",true,"version",VERSION,
     "clients",(double)conns.size()));
   else body="DoIt gateway "+VERSION+" ws://<watch>:"+PORT+"/";
   byte[] b=body.getBytes(StandardCharsets.UTF_8);
   String resp="HTTP/1.1 200 OK\r\nContent-Type: "
    +(path.startsWith("/health")?"application/json":"text/plain")
    +"\r\nContent-Length: "+b.length+"\r\nConnection: close\r\n\r\n";
   out.write(resp.getBytes(StandardCharsets.UTF_8));out.write(b);out.flush();
   return false;
  }
  try{
   String accept=Base64.getEncoder().encodeToString(MessageDigest
    .getInstance("SHA-1").digest((key
     +"258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
     .getBytes(StandardCharsets.UTF_8)));
   String resp="HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket"
    +"\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "+accept+"\r\n\r\n";
   out.write(resp.getBytes(StandardCharsets.UTF_8));out.flush();
   return true;
  }catch(Exception e){return false;}
 }
 static String readHttpLine(InputStream in)throws IOException{
  ByteArrayOutputStream b=new ByteArrayOutputStream();
  int c,prev=-1;
  while((c=in.read())>=0){
   if(prev=='\r'&&c=='\n'){
    byte[] raw=b.toByteArray();
    return new String(raw,0,Math.max(0,raw.length-1),StandardCharsets.UTF_8);
   }
   b.write(c);prev=c;
   if(b.size()>8192)throw new IOException("E_GW_HEADER");
  }
  return b.size()==0?null:b.toString("UTF-8");
 }
 void event(Conn c,String name,Object payload){
  c.send(Json.stringify(map("type","event","event",name,
   "payload",payload,"seq",(double)(++c.cseq))));
 }
 void broadcast(String name,Object payload){
  for(Conn c:conns)event(c,name,payload);
 }
 void res(Conn c,String id,boolean ok,Object payloadOrError){
  LinkedHashMap<String,Object> m=map("type","res","id",id,"ok",ok);
  m.put(ok?"payload":"error",payloadOrError);
  c.send(Json.stringify(m));
 }
 void err(Conn c,String id,String code,String message,Object details){
  LinkedHashMap<String,Object> e=map("code",code,"message",message);
  if(details!=null)e.put("details",details);
  res(c,id,false,e);
 }
 // ---------- handshake + auth ----------
 void handle(Conn c){
  conns.add(c);c.startWriter();
  try{
   String nonce=Gateway.b64url(randomBytes(18));
   long ts=System.currentTimeMillis();
   event(c,"connect.challenge",map("nonce",nonce,"ts",(double)ts));
   String frame=c.recv();
   if(frame==null||frame.length()>65536)return;
   Map<String,Object> req=Json.obj(Json.parse(frame));
   if(req==null||!"req".equals(str(req.get("type")))
    ||!"connect".equals(str(req.get("method")))){
    err(c,"","INVALID_REQUEST","first frame must be connect",null);return;
   }
   String id=str(req.get("id"));
   Map<String,Object> p=Json.obj(req.get("params"));
   if(p==null){err(c,id,"INVALID_REQUEST","params required",null);return;}
   int minP=num(p.get("minProtocol"),0),maxP=num(p.get("maxProtocol"),0);
   if(minP>PROTOCOL||maxP<PROTOCOL){
    err(c,id,"PROTOCOL_MISMATCH","gateway protocol "+PROTOCOL,
     map("code","PROTOCOL_MISMATCH"));return;
   }
   String role=str(p.get("role"));
   if(!"operator".equals(role)&&!"node".equals(role)){
    err(c,id,"INVALID_REQUEST","role operator|node",null);return;
   }
   Map<String,Object> client=Json.obj(p.get("client"));
   Map<String,Object> device=Json.obj(p.get("device"));
   Map<String,Object> auth=Json.obj(p.get("auth"));
   if(device==null){
    err(c,id,"DEVICE_AUTH_REQUIRED","device identity required",
     map("code","DEVICE_AUTH_NONCE_REQUIRED",
      "reason","device-nonce-missing"));return;
   }
   String devId=str(device.get("id"));
   String pubB64=str(device.get("publicKey"));
   String sigB64=str(device.get("signature"));
   String devNonce=str(device.get("nonce"));
   long signedAt=device.get("signedAt") instanceof Number
    ?((Number)device.get("signedAt")).longValue():0;
   byte[] pub=unb64(pubB64),sig=unb64(sigB64);
   if(pub==null||pub.length!=32||sig==null||sig.length!=64){
    err(c,id,"DEVICE_AUTH_INVALID","device public key invalid",
     map("code","DEVICE_AUTH_PUBLIC_KEY_INVALID",
      "reason","device-public-key"));return;
   }
   if(!Gateway.deviceId(pub).equals(devId)){
    err(c,id,"DEVICE_AUTH_INVALID","device identity mismatch",
     map("code","DEVICE_AUTH_DEVICE_ID_MISMATCH",
      "reason","device-id-mismatch"));return;
   }
   if(!nonce.equals(devNonce)){
    err(c,id,"DEVICE_AUTH_INVALID","device nonce mismatch",
     map("code","DEVICE_AUTH_NONCE_MISMATCH",
      "reason","device-nonce-mismatch"));return;
   }
   if(Math.abs(System.currentTimeMillis()-signedAt)>SKEW_MS){
    err(c,id,"DEVICE_AUTH_INVALID","device signature expired",
     map("code","DEVICE_AUTH_SIGNATURE_EXPIRED",
      "reason","device-signature-stale"));return;
   }
   List<String> reqScopes=strList(p.get("scopes"));
   String clientId=client==null?"":str(client.get("id"));
   String clientMode=client==null?"":str(client.get("mode"));
   String platform=client==null?"":str(client.get("platform"));
   String family=client==null?"":str(client.get("deviceFamily"));
   String token=auth==null?"":str(auth.get("token"));
   String bootTok=auth==null?"":str(auth.get("bootstrapToken"));
   String devTok=auth==null?"":str(auth.get("deviceToken"));
   if(devTok.isEmpty()&&!token.isEmpty())devTok=token; // token may carry it
   if(!verifySignature(pub,sig,devId,clientId,clientMode,role,
     String.join(",",reqScopes),signedAt,nonce,platform,family,
     new String[]{token,bootTok,devTok,""})){
    err(c,id,"DEVICE_AUTH_INVALID","device signature invalid",
     map("code","DEVICE_AUTH_SIGNATURE_INVALID",
      "reason","device-signature"));return;
   }
   c.deviceId=devId;c.role=role;c.clientId=clientId;
   c.caps=strList(p.get("caps"));c.commands=strList(p.get("commands"));
   String label=client==null?"":str(client.get("displayName"));
   if(label.isEmpty())label=(platform+" "+family).trim();
   if(label.isEmpty())label=clientId;
   AuthResult ar=authorize(c,p,reqScopes,token,bootTok,devTok,label,pubB64);
   if(ar.errorCode!=null){
    err(c,id,ar.errorCode,ar.errorMsg,ar.details);return;
   }
   c.scopes=ar.scopes;c.record=ar.record;
   LinkedHashMap<String,Object> authOut=map("role",role,
    "scopes",new ArrayList<>(ar.scopes));
   if(ar.deviceToken!=null)authOut.put("deviceToken",ar.deviceToken);
   if(ar.extraTokens!=null)authOut.put("deviceTokens",ar.extraTokens);
   LinkedHashMap<String,Object> hello=map(
    "type","hello-ok","protocol",(double)PROTOCOL,
    "server",map("version",VERSION,"connId",UUID.randomUUID().toString(),
     "host","watch"),
    "features",map("methods",Arrays.asList(METHODS),
     "events",Arrays.asList(EVENTS)),
    "snapshot",map("presence",presence(),"health",healthPayload()),
    "auth",authOut,
    "policy",map("maxPayload",(double)MAX_PAYLOAD,
     "maxBufferedBytes",(double)(2*MAX_PAYLOAD),
     "tickIntervalMs",15000.0));
   res(c,id,true,hello);
   if(listener!=null)listener.onClients(conns.size());
   broadcast("presence",map("presence",presence()));
   tickLoop(c);
   String f;
   while(c.open&&(f=c.recv())!=null){
    Map<String,Object> m=Json.obj(Json.parse(f));
    if(m==null)continue;
    if("req".equals(str(m.get("type"))))
     dispatch(c,str(m.get("id")),str(m.get("method")),
      Json.obj(m.get("params")));
    else if("res".equals(str(m.get("type")))){
     CompletableFuture<Object> w=invokeWait.remove(str(m.get("id")));
     if(w!=null)w.complete(m.get("payload"));
    }
   }
  }catch(Exception e){
   System.err.println("gw conn: "+e);
  }finally{
   conns.remove(c);c.close();
   if(listener!=null)listener.onClients(conns.size());
   broadcast("presence",map("presence",presence()));
  }
 }
 byte[] randomBytes(int n){byte[] b=new byte[n];rnd.nextBytes(b);return b;}
 static int num(Object v,int dflt){
  return v instanceof Number?((Number)v).intValue():dflt;
 }
 static List<String> strList(Object v){
  ArrayList<String> out=new ArrayList<>();
  if(v instanceof List)for(Object o:(List<?>)v)
   if(o instanceof String)out.add((String)o);
  return out;
 }
 static byte[] unb64(String s){
  if(s==null||s.isEmpty())return null;
  try{return Base64.getUrlDecoder().decode(s);}
  catch(Exception e){
   try{return Base64.getDecoder().decode(s);}catch(Exception e2){return null;}
  }
 }
 boolean verifySignature(byte[] pub,byte[] sig,String devId,String clientId,
     String clientMode,String role,String scopesCsv,long signedAt,
     String nonce,String platform,String family,String[] tokenCands){
  LinkedHashSet<String> toks=new LinkedHashSet<>(Arrays.asList(tokenCands));
  for(String tok:toks){
   String v3="v3|"+devId+"|"+clientId+"|"+clientMode+"|"+role+"|"
    +scopesCsv+"|"+signedAt+"|"+tok+"|"+nonce+"|"
    +platform.toLowerCase(Locale.ROOT)+"|"
    +family.toLowerCase(Locale.ROOT);
   if(Gateway.verify(pub,sig,v3.getBytes(StandardCharsets.UTF_8)))
    return true;
   String v2="v2|"+devId+"|"+clientId+"|"+clientMode+"|"+role+"|"
    +scopesCsv+"|"+signedAt+"|"+tok+"|"+nonce;
   if(Gateway.verify(pub,sig,v2.getBytes(StandardCharsets.UTF_8)))
    return true;
  }
  return false;
 }
 static final class AuthResult{
  List<String> scopes;String deviceToken;List<Object> extraTokens;
  Map<String,Object> record;String errorCode,errorMsg;Object details;
 }
 Map<String,Object> recordFor(String devId,String role){
  synchronized(lock){return records.get(devId+"|"+role);}
 }
 Map<String,Object> upsertRecord(Conn c,String label,String pubB64,
     String status,List<String> scopes){
  synchronized(lock){
   String key=c.deviceId+"|"+c.role;
   Map<String,Object> r=records.get(key);
   if(r==null){
    r=map("deviceId",c.deviceId,"role",c.role,
     "requestId",UUID.randomUUID().toString(),
     "createdAtMs",(double)System.currentTimeMillis());
    records.put(key,r);
   }
   r.put("publicKey",pubB64);r.put("label",label);
   r.put("clientId",c.clientId);r.put("status",status);
   r.put("scopes",new ArrayList<>(scopes));
   r.put("caps",new ArrayList<>(c.caps));
   r.put("commands",new ArrayList<>(c.commands));
   r.put("remote",c.remote);
   r.put("lastSeenAtMs",(double)System.currentTimeMillis());
   persist();
   return r;
  }
 }
 String issueToken(Map<String,Object> r){
  String t=newToken();
  synchronized(lock){r.put("tokenHash",hash(t));persist();}
  return t;
 }
 AuthResult authorize(Conn c,Map<String,Object> p,List<String> reqScopes,
     String token,String bootTok,String devTok,String label,String pubB64){
  AuthResult ar=new AuthResult();
  long now=System.currentTimeMillis();
  // 1) setup-code bootstrap: fresh mobile handoff, bounded scopes
  synchronized(lock){
   if(!bootTok.isEmpty()&&!bootHash.isEmpty()&&now<bootExp
    &&constEq(hash(bootTok),bootHash)
    &&(bootDevice.isEmpty()||bootDevice.equals(c.deviceId))){
    bootDevice=c.deviceId;
    List<String> scopes="node".equals(c.role)
     ?new ArrayList<>():bounded(reqScopes);
    Map<String,Object> r=upsertRecord(c,label,pubB64,"approved",scopes);
    ar.record=r;ar.scopes=scopes;ar.deviceToken=issueToken(r);
    // bounded operator handoff alongside a node bootstrap
    if("node".equals(c.role)){
     String savedRole=c.role;c.role="operator";
     Map<String,Object> or=upsertRecord(c,label,pubB64,"approved",
      Arrays.asList(BOOT_OPERATOR_SCOPES));
     String ot=issueToken(or);c.role=savedRole;
     ar.extraTokens=new ArrayList<>();
     ar.extraTokens.add(map("deviceToken",ot,"role","operator",
      "scopes",Arrays.asList(BOOT_OPERATOR_SCOPES)));
    }
    bootHash="";bootExp=0; // single use
    return ar;
   }
  }
  // 2) previously issued device token
  Map<String,Object> r=recordFor(c.deviceId,c.role);
  if(r!=null&&"approved".equals(str(r.get("status")))
   &&!devTok.isEmpty()
   &&constEq(hash(devTok),str(r.get("tokenHash")))){
   List<String> approved=strList(r.get("scopes"));
   List<String> scopes=reqScopes.isEmpty()?approved:intersect(reqScopes,approved);
   if(!reqScopes.isEmpty()&&scopes.size()<reqScopes.size()
    &&!"node".equals(c.role)){
    ar.errorCode="AUTH_SCOPE_MISMATCH";
    ar.errorMsg="device token does not cover requested scopes";
    ar.details=map("code","AUTH_SCOPE_MISMATCH",
     "recommendedNextStep","review_auth_configuration");
    return ar;
   }
   upsertRecord(c,label,pubB64,"approved",approved);
   ar.record=r;ar.scopes=scopes;return ar;
  }
  // 3) shared gateway token: pairing approval on the watch required
  synchronized(lock){
   if(!token.isEmpty()&&!sharedTokenHash.isEmpty()
    &&constEq(hash(token),sharedTokenHash)){
    if(r!=null&&"approved".equals(str(r.get("status")))){
     List<String> approved=strList(r.get("scopes"));
     List<String> scopes="node".equals(c.role)
      ?new ArrayList<>():intersect(
       reqScopes.isEmpty()?approved:reqScopes,approved);
     upsertRecord(c,label,pubB64,"approved",approved);
     ar.record=r;ar.scopes=scopes;ar.deviceToken=issueToken(r);
     return ar;
    }
    List<String> want="node".equals(c.role)
     ?new ArrayList<>():bounded(reqScopes);
    Map<String,Object> pr=upsertRecord(c,label,pubB64,"pending",want);
    String requestId=str(pr.get("requestId"));
    broadcast("device.pair.requested",
     map("requestId",requestId,"deviceId",c.deviceId,"role",c.role));
    if(listener!=null)listener.onPairing(requestId,label);
    ar.errorCode="PAIRING_REQUIRED";
    ar.errorMsg="pairing approval required on the watch";
    ar.details=map("code","PAIRING_REQUIRED","requestId",requestId,
     "recommendedNextStep","wait_then_retry","retryable",true,
     "pauseReconnect",false);
    return ar;
   }
  }
  ar.errorCode="UNAUTHORIZED";
  ar.errorMsg="gateway auth required";
  ar.details=map("code","AUTH_TOKEN_MISMATCH",
   "canRetryWithDeviceToken",r!=null,
   "recommendedNextStep","update_auth_credentials");
  return ar;
 }
 static List<String> bounded(List<String> req){
  ArrayList<String> out=new ArrayList<>();
  // operator.pairing only when explicitly requested (watch-shown
  // setup code / on-watch approval is the human consent), so the
  // device.pair.*/token.* RPCs are reachable, not dead code.
  for(String s:req)if(Arrays.asList(BOOT_OPERATOR_SCOPES).contains(s)
   ||"operator.pairing".equals(s))out.add(s);
  if(out.isEmpty())out.addAll(Arrays.asList(BOOT_OPERATOR_SCOPES));
  return out;
 }
 static List<String> intersect(List<String> a,List<String> b){
  ArrayList<String> out=new ArrayList<>();
  for(String s:a)if(b.contains(s))out.add(s);
  return out;
 }
 // on-watch pairing management (local admin surface)
 List<Map<String,Object>> pairingList(){
  synchronized(lock){
   ArrayList<Map<String,Object>> out=new ArrayList<>();
   for(Map<String,Object> r:records.values())out.add(publicRecord(r));
   return out;
  }
 }
 static Map<String,Object> publicRecord(Map<String,Object> r){
  LinkedHashMap<String,Object> o=new LinkedHashMap<>(r);
  o.remove("tokenHash");o.remove("publicKey");
  return o;
 }
 boolean pairingResolve(String requestId,boolean approve){
  synchronized(lock){
   for(Map<String,Object> r:records.values()){
    if(requestId.equals(str(r.get("requestId")))){
     r.put("status",approve?"approved":"rejected");
     persist();
     broadcast("device.pair.resolved",map("requestId",requestId,
      "deviceId",str(r.get("deviceId")),"approved",approve));
     return true;
    }
   }
   return false;
  }
 }
 boolean pairingRemove(String deviceId,String role){
  synchronized(lock){
   boolean any=false;
   Iterator<String> it=records.keySet().iterator();
   while(it.hasNext()){
    String k=it.next();
    if(k.startsWith(deviceId+"|")
     &&(role==null||role.isEmpty()||k.equals(deviceId+"|"+role))){
     it.remove();any=true;
    }
   }
   if(any)persist();
   return any;
  }
 }
 void tickLoop(Conn c){
  Thread t=new Thread(()->{
   while(c.open&&running){
    sleep(15000);
    if(c.open)event(c,"tick",map("ts",(double)System.currentTimeMillis()));
   }
  },"do-gw-tick");
  t.setDaemon(true);t.start();
 }
 List<Object> presence(){
  ArrayList<Object> out=new ArrayList<>();
  for(Conn c:conns)if(!c.deviceId.isEmpty())
   out.add(map("deviceId",c.deviceId,"role",c.role,
    "scopes",new ArrayList<>(c.scopes),"clientId",c.clientId,
    "connected",true));
  return out;
 }
 Map<String,Object> healthPayload(){
  return map("ok",true,"version",VERSION,"protocol",(double)PROTOCOL,
   "emergency",emergencyPayload(),
   "clients",(double)conns.size(),
   "uptimeMs",(double)(startedAt==0?0:System.currentTimeMillis()-startedAt));
 }
 // ---------- RPC dispatch ----------
 void dispatch(Conn c,String id,String method,Map<String,Object> p){
  if(p==null)p=new LinkedHashMap<>();
  try{
   switch(method){
    case "health":res(c,id,true,healthPayload());return;
    case "emergency.ack":{
     if(!need(c,id,"operator.write"))return;
     int seq=num(p.get("seq"),-1);
     if(seq<0){err(c,id,"INVALID_REQUEST","seq required",null);return;}
     if(listener!=null)listener.onSosAck(seq,c.deviceId);
     res(c,id,true,map("ok",true,"seq",(double)seq));return;}
    case "emergency.status":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,emergencyPayload());return;
    case "status":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("ok",true,"version",VERSION,
      "clients",(double)conns.size(),"presence",presence()));return;
    case "gateway.identity.get":
     res(c,id,true,map("deviceId","watch","displayName","DoIt",
      "version",VERSION));return;
    case "system-presence":
     res(c,id,true,map("presence",presence()));return;
    case "system-event":
     broadcast("presence",map("presence",presence()));
     res(c,id,true,map("ok",true));return;
    case "last-heartbeat":
     res(c,id,true,map("ts",(double)System.currentTimeMillis()));return;
    case "set-heartbeats":res(c,id,true,map("ok",true));return;
    case "models.list":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("models",new ArrayList<>()));return;
    case "agents.list":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("agents",Arrays.asList(map("id","main",
      "name","DoIt"))));return;
    case "agent.identity.get":
     res(c,id,true,map("agentId","main","name","DoIt"));return;
    case "sessions.list":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("sessions",sessionRows()));return;
    case "sessions.create":case "sessions.describe":case "sessions.resolve":{
     if(!need(c,id,"operator.read"))return;
     String key=str(p.get("sessionKey"));
     if(key.isEmpty())key=str(p.get("key"));
     if(key.isEmpty())key="agent:main:main";
     res(c,id,true,map("sessionKey",key,"key",key));return;}
    case "sessions.subscribe":case "sessions.unsubscribe":
     res(c,id,true,map("ok",true));return;
    case "chat.history":{
     if(!need(c,id,"operator.read"))return;
     String key=sessionKey(p);
     List<Map<String,Object>> h;
     synchronized(lock){
      h=new ArrayList<>(history.getOrDefault(key,new ArrayList<>()));
     }
     res(c,id,true,map("sessionKey",key,"messages",h));return;}
    case "chat.message.get":{
     if(!need(c,id,"operator.read"))return;
     String mid=str(p.get("messageId"));
     synchronized(lock){
      for(List<Map<String,Object>> h:history.values())
       for(Map<String,Object> m:h)
        if(mid.equals(str(m.get("id")))){
         res(c,id,true,m);return;
        }
     }
     err(c,id,"NOT_FOUND","message not found",null);return;}
    case "chat.inject":{
     if(!need(c,id,"operator.write"))return;
     String key=sessionKey(p);
     addHistory(key,"assistant",str(p.get("message")));
     broadcastChat(key,"final",str(p.get("message")),
      UUID.randomUUID().toString());
     res(c,id,true,map("ok",true));return;}
    case "chat.abort":{
     if(!need(c,id,"operator.write"))return;
     if(agent!=null)agent.abort(sessionKey(p));
     res(c,id,true,map("ok",true));return;}
    case "chat.send":chatSend(c,id,p);return;
    case "device.pair.list":{
     if(!need(c,id,"operator.pairing"))return;
     ArrayList<Object> pending=new ArrayList<>(),paired=new ArrayList<>();
     for(Map<String,Object> r:pairingList())
      ("pending".equals(str(r.get("status")))?pending:paired).add(r);
     res(c,id,true,map("pending",pending,"paired",paired));return;}
    case "device.pair.approve":case "device.pair.reject":{
     if(!need(c,id,"operator.pairing"))return;
     boolean ok=pairingResolve(str(p.get("requestId")),
      method.endsWith("approve"));
     res(c,id,true,map("ok",ok));return;}
    case "device.pair.remove":{
     if(!need(c,id,"operator.pairing"))return;
     boolean ok=pairingRemove(str(p.get("deviceId")),
      str(p.get("role")));
     res(c,id,true,map("ok",ok));return;}
    case "device.token.revoke":case "device.token.rotate":{
     if(!need(c,id,"operator.pairing"))return;
     String dev=str(p.get("deviceId")),role=str(p.get("role"));
     Map<String,Object> r=recordFor(dev,role.isEmpty()?"operator":role);
     if(r==null){err(c,id,"NOT_FOUND","device not found",null);return;}
     synchronized(lock){
      if(method.endsWith("revoke")){r.remove("tokenHash");persist();
       res(c,id,true,map("ok",true));}
      else{
       String t=issueToken(r);
       LinkedHashMap<String,Object> o=map("ok",true,"rotated",true);
       if(dev.equals(c.deviceId))o.put("deviceToken",t);
       res(c,id,true,o);
      }
     }
     return;}
    case "node.list":{
     if(!need(c,id,"operator.read"))return;
     ArrayList<Object> nodes=new ArrayList<>();
     synchronized(lock){
      for(Map<String,Object> r:records.values())
       if("node".equals(str(r.get("role")))){
        Map<String,Object> o=publicRecord(r);
        o.put("connected",isConnected(str(r.get("deviceId"))));
        nodes.add(o);
       }
     }
     res(c,id,true,map("nodes",nodes));return;}
    case "node.describe":{
     if(!need(c,id,"operator.read"))return;
     String dev=str(p.get("deviceId"));
     if(dev.isEmpty())dev=str(p.get("nodeId"));
     Map<String,Object> r=recordFor(dev,"node");
     if(r==null){err(c,id,"NOT_FOUND","node not found",null);return;}
     Map<String,Object> o=publicRecord(r);
     o.put("connected",isConnected(dev));
     res(c,id,true,o);return;}
    case "node.rename":{
     if(!need(c,id,"operator.write"))return;
     Map<String,Object> r=recordFor(str(p.get("deviceId")),"node");
     if(r!=null)synchronized(lock){
      r.put("label",str(p.get("label")));persist();}
     res(c,id,true,map("ok",r!=null));return;}
    case "node.invoke":nodeInvoke(c,id,p);return;
    case "node.invoke.result":{
     CompletableFuture<Object> w=invokeWait.remove(str(p.get("id")));
     if(w!=null)w.complete(p);
     res(c,id,true,map("ok",true));return;}
    case "node.event":
     res(c,id,true,map("ok",true,"handled",true,
      "event",str(p.get("event"))));return;
    case "node.pending.pull":
     res(c,id,true,map("items",new ArrayList<>()));return;
    case "node.pending.ack":case "node.pending.enqueue":
    case "node.pending.drain":
     res(c,id,true,map("ok",true,"items",new ArrayList<>()));return;
    case "talk.config":{
     if(Boolean.TRUE.equals(p.get("includeSecrets"))
      &&!c.hasScope("operator.talk.secrets")){
      err(c,id,"FORBIDDEN","missing scope: operator.talk.secrets",null);
      return;
     }
     res(c,id,true,map("config",new LinkedHashMap<>()));return;}
    case "talk.catalog":
     res(c,id,true,map("providers",new ArrayList<>()));return;
    case "tts.status":res(c,id,true,map("enabled",false));return;
    case "tts.providers":
     res(c,id,true,map("providers",new ArrayList<>()));return;
    case "channels.status":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("channels",new ArrayList<>()));return;
    case "commands.list":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("commands",new ArrayList<>()));return;
    case "skills.status":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("skills",new ArrayList<>()));return;
    case "tools.catalog":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("tools",new ArrayList<>()));return;
    case "tools.effective":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("tools",new ArrayList<>()));return;
    case "cron.list":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("jobs",new ArrayList<>()));return;
    case "wake":
     if(!need(c,id,"operator.write"))return;
     res(c,id,true,map("ok",true));return;
    case "logs.tail":
     if(!need(c,id,"operator.read"))return;
     res(c,id,true,map("lines",new ArrayList<>()));return;
    default:
     err(c,id,"METHOD_NOT_FOUND","method not supported by watch gateway: "
      +method,null);return;
   }
  }catch(Exception e){
   err(c,id,"INTERNAL",e.getMessage()==null?"error":e.getMessage(),null);
  }
 }
 boolean need(Conn c,String id,String scope){
  if("node".equals(c.role)&&scope.startsWith("operator.")){
   // node sessions carry no operator scopes; read-only presence/health
   // stay open, everything operator-scoped is refused honestly
   err(c,id,"FORBIDDEN","missing scope: "+scope,null);return false;
  }
  if(c.hasScope(scope))return true;
  err(c,id,"FORBIDDEN","missing scope: "+scope,null);return false;
 }
 boolean isConnected(String devId){
  for(Conn c:conns)if(devId.equals(c.deviceId))return true;
  return false;
 }
 String sessionKey(Map<String,Object> p){
  String k=str(p.get("sessionKey"));
  return k.isEmpty()?"agent:main:main":k;
 }
 List<Object> sessionRows(){
  ArrayList<Object> out=new ArrayList<>();
  synchronized(lock){
   for(String k:history.keySet())
    out.add(map("sessionKey",k,"key",k,
     "messageCount",(double)history.get(k).size()));
  }
  if(out.isEmpty())out.add(map("sessionKey","agent:main:main",
   "key","agent:main:main"));
  return out;
 }
 Map<String,Object> addHistory(String key,String role,String text){
  Map<String,Object> m=map("id",UUID.randomUUID().toString(),
   "role",role,"timestamp",(double)System.currentTimeMillis(),
   "content",Arrays.asList(map("type","text","text",text)));
  synchronized(lock){
   List<Map<String,Object>> h=history.computeIfAbsent(key,
    k->new ArrayList<>());
   h.add(m);while(h.size()>50)h.remove(0);
  }
  return m;
 }
 void broadcastChat(String key,String state,String text,String runId){
  Map<String,Object> msg=map("role","assistant",
   "timestamp",(double)System.currentTimeMillis(),
   "content",Arrays.asList(map("type","text","text",text)));
  LinkedHashMap<String,Object> pl=map("runId",runId,"sessionKey",key,
   "state",state,"message",msg,"deltaText",text);
  for(Conn c:conns)
   if(c.hasScope("operator.read"))event(c,"chat",pl);
 }
 void chatSend(Conn c,String id,Map<String,Object> p){
  if(!need(c,id,"operator.write"))return;
  String key=sessionKey(p);
  String message=str(p.get("message"));
  String idemKey=str(p.get("idempotencyKey"));
  if(message.isEmpty()){
   err(c,id,"INVALID_REQUEST","message required",null);return;
  }
  synchronized(lock){
   if(!idemKey.isEmpty()&&idem.containsKey(idemKey)){
    res(c,id,true,map("runId",idem.get(idemKey),"status","accepted"));
    return;
   }
  }
  String runId=UUID.randomUUID().toString();
  synchronized(lock){
   if(!idemKey.isEmpty()){
    idem.put(idemKey,runId);
    while(idem.size()>64)idem.remove(idem.keySet().iterator().next());
   }
  }
  addHistory(key,"user",message);
  res(c,id,true,map("runId",runId,"status","accepted"));
  Thread t=new Thread(()->{
   try{
    if(agent==null)throw new Exception("agent unavailable");
    String reply=agent.chat(key,message);
    if(reply==null||reply.trim().isEmpty())
     throw new Exception("agent returned no reply");
    addHistory(key,"assistant",reply);
    broadcastChat(key,"final",reply,runId);
   }catch(Exception e){
    String msg=e.getMessage()==null?"agent error":e.getMessage();
    addHistory(key,"assistant",msg); // errors stay in history too
    Map<String,Object> pl=map("runId",runId,"sessionKey",key,
     "state","error","errorMessage",msg,
     "message",map("role","assistant","content",
      Arrays.asList(map("type","text","text",msg))));
    for(Conn cc:conns)if(cc.hasScope("operator.read"))event(cc,"chat",pl);
   }
  },"do-gw-chat");
  t.setDaemon(true);t.start();
 }
 // Shared invoke core: one node.invoke.request event to the
 // paired node connection, result matched by id (the node may
 // answer with a res frame or a node.invoke.result req).
 // Returns null + fills err[0] when it cannot even be sent:
 // unknown/disconnected node, or a command the node never
 // declared in its connect caps/commands.
 CompletableFuture<Object> startInvoke(String dev,String command,
     Object params,String[] err){
  Conn target=null;
  for(Conn cc:conns)
   if(dev.equals(cc.deviceId)&&"node".equals(cc.role))target=cc;
  if(target==null){err[0]="NOT_CONNECTED node not connected";return null;}
  if(!target.commands.isEmpty()&&!target.commands.contains(command)){
   err[0]="FORBIDDEN command not declared by node";return null;}
  String invId=UUID.randomUUID().toString();
  CompletableFuture<Object> w=new CompletableFuture<>();
  invokeWait.put(invId,w);
  event(target,"node.invoke.request",map("id",invId,"command",command,
   "params",params==null?new LinkedHashMap<>():params));
  return w;
 }
 void nodeInvoke(Conn c,String id,Map<String,Object> p){
  if(!need(c,id,"operator.write"))return;
  String dev=str(p.get("deviceId"));
  if(dev.isEmpty())dev=str(p.get("nodeId"));
  String command=str(p.get("command"));
  if(command.startsWith("system.")&&!c.hasScope("operator.admin")){
   err(c,id,"FORBIDDEN","missing scope: operator.admin",null);return;
  }
  long timeoutMs=p.get("timeoutMs") instanceof Number
   ?((Number)p.get("timeoutMs")).longValue():30000;
  timeoutMs=Math.max(1000,Math.min(120000,timeoutMs));
  String[] err={null};
  CompletableFuture<Object> w=startInvoke(dev,command,p.get("params"),err);
  if(w==null){
   String code=err[0].split(" ")[0];
   err(c,id,code,err[0].substring(code.length()+1),null);return;
  }
  final long waitMs=timeoutMs;
  Thread t=new Thread(()->{
   try{
    Object r=w.get(waitMs,TimeUnit.MILLISECONDS);
    res(c,id,true,map("ok",true,"result",r));
   }catch(Exception e){
    invokeWait.values().remove(w);
    err(c,id,"TIMEOUT","node invoke timed out",null);
   }
  },"do-gw-invoke");
  t.setDaemon(true);t.start();
 }
 // ---- wearer voice surface (1.8.59) ----
 // The watch is the gateway, so the wearer speaking to Jelly is
 // the local operator: list paired nodes with their declared
 // caps/commands and live connection state, and invoke a
 // declared command on a connected node by deviceId or label.
 // Same gates as the RPC path: paired + connected + declared
 // command only; nothing is simulated when a node is absent.
 String nodesReport(){
  StringBuilder b=new StringBuilder();
  synchronized(lock){
   for(Map<String,Object> r:records.values()){
    if(!"node".equals(str(r.get("role"))))continue;
    if(b.length()>0)b.append("\n");
    b.append("node ").append(str(r.get("deviceId")))
     .append(" label=").append(str(r.get("label")))
     .append(" status=").append(str(r.get("status")))
     .append(" connected=").append(isConnected(str(r.get("deviceId"))))
     .append(" caps=").append(String.join(",",strList(r.get("caps"))))
     .append(" commands=")
     .append(String.join(",",strList(r.get("commands"))));
   }
  }
  return b.length()==0?"nodes=none paired":b.toString();
 }
 int nodeCount(){
  int n=0;
  synchronized(lock){
   for(Map<String,Object> r:records.values())
    if("node".equals(str(r.get("role"))))n++;
  }
  return n;
 }
 // Resolve a spoken/model reference: exact deviceId, unique
 // deviceId prefix, or exact label. Ambiguous -> null.
 String resolveNode(String ref){
  if(ref==null||ref.trim().isEmpty())return null;
  String q=ref.trim(),hit=null;
  synchronized(lock){
   for(Map<String,Object> r:records.values()){
    if(!"node".equals(str(r.get("role"))))continue;
    String dev=str(r.get("deviceId"));
    if(dev.equals(q)||q.equals(str(r.get("label"))))return dev;
    if(dev.startsWith(q)){
     if(hit!=null&&!hit.equals(dev))return null;
     hit=dev;
    }
   }
  }
  return hit;
 }
 // Blocking local invoke for the agent tool round. Returns the
 // node result JSON, or an honest error line; never a fake ok.
 String invokeLocal(String ref,String command,Object params,
     long timeoutMs){
  String dev=resolveNode(ref);
  if(dev==null)return "error unknown or ambiguous node: "+ref
   +"\n"+nodesReport();
  String[] err={null};
  CompletableFuture<Object> w=startInvoke(dev,command,params,err);
  if(w==null)return "error "+err[0]+"\n"+nodesReport();
  try{
   Object r=w.get(Math.max(1000,Math.min(60000,timeoutMs)),
    TimeUnit.MILLISECONDS);
   return "node "+dev+" "+command+" -> "
    +(r==null?"null":Json.stringify(r));
  }catch(Exception e){
   invokeWait.values().remove(w);
   return "error TIMEOUT node invoke timed out";
  }
 }
}
