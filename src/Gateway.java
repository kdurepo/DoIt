package dev.doit.orbit;
import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.net.ssl.*;
// OpenClaw Gateway compatibility (public protocol): WebSocket text
// frames, connect.challenge -> Ed25519 device signature (v3 payload)
// -> connect (operator, protocol 3..4) -> hello-ok, then req/res/event
// JSON-RPC. chat.send {sessionKey,message,idempotencyKey} is a closed
// object; progress arrives as chat events (delta/final/aborted/error).
// The gateway address/token are entered by the wearer in settings and
// kept app-private; never logged, never compiled in. This is a link to
// the wearer's own gateway agent, not a provider API-key path.
final class Gateway{
 static final int DEFAULT_PORT=18789;
 static final String CLIENT_ID="doit-watch",CLIENT_MODE="node";
 static final String[] SCOPES={"operator.read","operator.write"};

 // ---- address normalisation: host, host:port, ws/wss/http/https ----
 static final class Addr{
  String host,path="/";int port=DEFAULT_PORT;boolean tls;
  String wsUrl(){return (tls?"wss://":"ws://")+host+":"+port+path;}
 }
 static Addr parseAddr(String raw){
  if(raw==null)throw new IllegalArgumentException("E_GW_ADDR");
  String s=raw.trim();
  if(s.isEmpty())throw new IllegalArgumentException("E_GW_ADDR");
  Addr a=new Addr();
  int scheme=s.indexOf("://");
  if(scheme>=0){
   String sch=s.substring(0,scheme).toLowerCase(Locale.ROOT);
   if(sch.equals("wss")||sch.equals("https"))a.tls=true;
   else if(!sch.equals("ws")&&!sch.equals("http"))
    throw new IllegalArgumentException("E_GW_ADDR");
   s=s.substring(scheme+3);
  }
  int slash=s.indexOf('/');
  if(slash>=0){a.path=s.substring(slash);s=s.substring(0,slash);
   if(a.path.isEmpty())a.path="/";}
  if(s.startsWith("[")){ // IPv6 literal
   int end=s.indexOf(']');
   if(end<0)throw new IllegalArgumentException("E_GW_ADDR");
   a.host=s.substring(0,end+1);
   if(end+1<s.length()){
    if(s.charAt(end+1)!=':')throw new IllegalArgumentException("E_GW_ADDR");
    a.port=Integer.parseInt(s.substring(end+2));
   }
  }else{
   int colon=s.lastIndexOf(':');
   if(colon>0&&s.indexOf(':')==colon){
    a.host=s.substring(0,colon);
    a.port=Integer.parseInt(s.substring(colon+1));
   }else a.host=s;
  }
  if(a.host.isEmpty()||a.port<1||a.port>65535
   ||a.host.contains(" ")||a.host.contains("@"))
   throw new IllegalArgumentException("E_GW_ADDR");
  return a;
 }

 // ---- Ed25519 (RFC 8032), pure Java: minSdk 30 has no platform
 // Ed25519 (API 33+), and the gateway device identity needs it on
 // every watch. Seed stays app-private; only the public key leaves.
 static final BigInteger P=BigInteger.ONE.shiftLeft(255)
  .subtract(BigInteger.valueOf(19));
 static final BigInteger D=BigInteger.valueOf(-121665)
  .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
 static final BigInteger I=BigInteger.valueOf(2)
  .modPow(P.subtract(BigInteger.ONE).divide(BigInteger.valueOf(4)),P);
 static final BigInteger L=BigInteger.ONE.shiftLeft(252)
  .add(new BigInteger("27742317777372353535851937790883648493"));
 static BigInteger[] basePoint(){
  BigInteger y=BigInteger.valueOf(4)
   .multiply(BigInteger.valueOf(5).modInverse(P)).mod(P);
  return new BigInteger[]{recoverX(y,false),y};
 }
 static BigInteger recoverX(BigInteger y,boolean sign){
  BigInteger yy=y.multiply(y).mod(P);
  BigInteger xx=yy.subtract(BigInteger.ONE)
   .multiply(D.multiply(yy).add(BigInteger.ONE).modInverse(P)).mod(P);
  BigInteger x=xx.modPow(P.add(BigInteger.valueOf(3))
   .divide(BigInteger.valueOf(8)),P);
  if(!x.multiply(x).subtract(xx).mod(P).equals(BigInteger.ZERO))
   x=x.multiply(I).mod(P);
  if(x.testBit(0)!=sign)x=P.subtract(x);
  return x;
 }
 static BigInteger[] add(BigInteger[] p,BigInteger[] q){
  BigInteger x1x2=p[0].multiply(q[0]).mod(P),y1y2=p[1].multiply(q[1]).mod(P);
  BigInteger dxxyy=D.multiply(x1x2).multiply(y1y2).mod(P);
  BigInteger x=p[0].multiply(q[1]).add(q[0].multiply(p[1])).mod(P)
   .multiply(BigInteger.ONE.add(dxxyy).modInverse(P)).mod(P);
  BigInteger y=y1y2.add(x1x2).mod(P)
   .multiply(BigInteger.ONE.subtract(dxxyy).modInverse(P)).mod(P);
  return new BigInteger[]{x,y};
 }
 static BigInteger[] mul(BigInteger[] p,BigInteger e){
  BigInteger[] r={BigInteger.ZERO,BigInteger.ONE},q=p;
  while(e.signum()>0){
   if(e.testBit(0))r=add(r,q);
   q=add(q,q);e=e.shiftRight(1);
  }
  return r;
 }
 static byte[] sha512(byte[]... parts){
  try{MessageDigest md=MessageDigest.getInstance("SHA-512");
   for(byte[] b:parts)md.update(b);return md.digest();}
  catch(Exception e){throw new IllegalStateException(e);}
 }
 static byte[] le32(BigInteger v){
  byte[] b=new byte[32];byte[] raw=v.toByteArray();
  for(int i=0;i<32&&i<raw.length;i++)b[i]=raw[raw.length-1-i];
  return b;
 }
 static BigInteger fromLe(byte[] b,int off,int len){
  byte[] raw=new byte[len];
  for(int i=0;i<len;i++)raw[i]=b[off+len-1-i];
  return new BigInteger(1,raw);
 }
 static byte[] encodePoint(BigInteger[] p){
  byte[] b=le32(p[1]);
  if(p[0].testBit(0))b[31]|=(byte)0x80;
  return b;
 }
 static BigInteger clampHash(byte[] h){
  byte[] a=Arrays.copyOf(h,32);
  a[0]&=248;a[31]&=63;a[31]|=64;
  return fromLe(a,0,32);
 }
 static byte[] publicKey(byte[] seed){
  return encodePoint(mul(basePoint(),clampHash(sha512(seed))));
 }
 static byte[] sign(byte[] seed,byte[] msg){
  byte[] h=sha512(seed);
  BigInteger a=clampHash(h);
  byte[] pub=encodePoint(mul(basePoint(),a));
  BigInteger r=fromLe(sha512(Arrays.copyOfRange(h,32,64),msg),0,64).mod(L);
  byte[] rEnc=encodePoint(mul(basePoint(),r));
  BigInteger k=fromLe(sha512(rEnc,pub,msg),0,64).mod(L);
  BigInteger s=r.add(k.multiply(a)).mod(L);
  byte[] sig=new byte[64];
  System.arraycopy(rEnc,0,sig,0,32);
  System.arraycopy(le32(s),0,sig,32,32);
  return sig;
 }

 // RFC 8032 verification: S*B == R + H(R,A,M)*A, S in [0,L).
 static boolean verify(byte[] pub,byte[] sig,byte[] msg){
  try{
   if(pub==null||pub.length!=32||sig==null||sig.length!=64)return false;
   BigInteger sVal=fromLe(sig,32,32);
   if(sVal.compareTo(L)>=0)return false;
   BigInteger ay=fromLe(pub,0,32);boolean aSign=(pub[31]&0x80)!=0;
   ay=ay.clearBit(255);
   if(ay.compareTo(P)>=0)return false;
   BigInteger[] aPt={recoverX(ay,aSign),ay};
   BigInteger ry=fromLe(sig,0,32);boolean rSign=(sig[31]&0x80)!=0;
   ry=ry.clearBit(255);
   if(ry.compareTo(P)>=0)return false;
   BigInteger[] rPt={recoverX(ry,rSign),ry};
   BigInteger k=fromLe(sha512(Arrays.copyOf(sig,32),pub,msg),0,64).mod(L);
   BigInteger[] lhs=mul(basePoint(),sVal);
   BigInteger[] rhs=add(rPt,mul(aPt,k));
   return lhs[0].equals(rhs[0])&&lhs[1].equals(rhs[1]);
  }catch(Exception e){return false;}
 }
 static String b64url(byte[] b){
  return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
 }
 static String deviceId(byte[] pub){
  try{byte[] h=MessageDigest.getInstance("SHA-256").digest(pub);
   StringBuilder s=new StringBuilder();
   for(byte x:h)s.append(String.format(Locale.US,"%02x",x));
   return s.toString();}
  catch(Exception e){throw new IllegalStateException(e);}
 }
 // v3 signature payload (pipe-delimited, metadata lowercased).
 static String v3Payload(String devId,String role,String scopesCsv,
     long signedAt,String token,String nonce){
  return "v3|"+devId+"|"+CLIENT_ID+"|"+CLIENT_MODE+"|"+role+"|"
   +scopesCsv+"|"+signedAt+"|"+(token==null?"":token)+"|"+nonce
   +"|android|watch";
 }
 static Map<String,Object> connectParams(byte[] seed,String token,
     String deviceToken,String nonce,long signedAt){
  byte[] pub=publicKey(seed);
  String devId=deviceId(pub);
  String scopesCsv=String.join(",",SCOPES);
  String payload=v3Payload(devId,"operator",scopesCsv,signedAt,token,nonce);
  LinkedHashMap<String,Object> device=new LinkedHashMap<>();
  device.put("id",devId);
  device.put("publicKey",b64url(pub));
  device.put("signature",b64url(sign(seed,
   payload.getBytes(StandardCharsets.UTF_8))));
  device.put("signedAt",(double)signedAt);
  device.put("nonce",nonce);
  LinkedHashMap<String,Object> client=new LinkedHashMap<>();
  client.put("id",CLIENT_ID);client.put("version","1.8.59");
  client.put("platform","android");client.put("mode",CLIENT_MODE);
  client.put("deviceFamily","watch");
  LinkedHashMap<String,Object> auth=new LinkedHashMap<>();
  if(token!=null&&!token.isEmpty())auth.put("token",token);
  if(deviceToken!=null&&!deviceToken.isEmpty())
   auth.put("deviceToken",deviceToken);
  LinkedHashMap<String,Object> p=new LinkedHashMap<>();
  p.put("minProtocol",3.0);p.put("maxProtocol",4.0);
  p.put("client",client);p.put("role","operator");
  p.put("scopes",Arrays.asList(SCOPES));
  p.put("caps",new ArrayList<>());
  p.put("commands",new ArrayList<>());
  p.put("permissions",new LinkedHashMap<>());
  if(!auth.isEmpty())p.put("auth",auth);
  p.put("locale",Locale.getDefault().toLanguageTag());
  p.put("userAgent","DoItWatch/1.8.59");
  p.put("device",device);
  return p;
 }
 static Map<String,Object> req(String id,String method,Object params){
  LinkedHashMap<String,Object> m=new LinkedHashMap<>();
  m.put("type","req");m.put("id",id);m.put("method",method);
  m.put("params",params==null?new LinkedHashMap<>():params);
  return m;
 }
 static Map<String,Object> chatParams(String sessionKey,String message,
     String idempotencyKey){
  LinkedHashMap<String,Object> p=new LinkedHashMap<>();
  p.put("sessionKey",sessionKey);p.put("message",message);
  p.put("idempotencyKey",idempotencyKey);
  return p;
 }
 // Assistant text out of a chat event / res payload, whatever nesting
 // the gateway used: message.content[].text, message.text, text.
 static String extractText(Object v){
  if(v==null)return "";
  if(v instanceof String)return (String)v;
  if(v instanceof List){
   StringBuilder b=new StringBuilder();
   for(Object o:(List<?>)v){
    String t=extractText(o);
    if(!t.isEmpty()){if(b.length()>0)b.append('\n');b.append(t);}
   }
   return b.toString();
  }
  Map<String,Object> m=Json.obj(v);
  if(m==null)return "";
  if(m.containsKey("content")){
   String t=extractText(m.get("content"));
   if(!t.isEmpty())return t;
  }
  Object text=m.get("text");
  if(text instanceof String&&!((String)text).isEmpty())
   return (String)text;
  if(m.containsKey("message"))return extractText(m.get("message"));
  if(m.containsKey("payload"))return extractText(m.get("payload"));
  return "";
 }

 // ---- minimal WebSocket client (RFC 6455, client-masked text) ----
 static final class Ws implements Closeable{
  final Socket sock;final InputStream in;final OutputStream out;
  final SecureRandom rnd=new SecureRandom();
  // In-memory transport for tests (same framing, no socket).
  Ws(InputStream in,OutputStream out){
   sock=null;this.in=new BufferedInputStream(in);this.out=out;
  }
  Ws(Addr a,int timeoutMs)throws IOException{
   String host=a.host.startsWith("[")
    ?a.host.substring(1,a.host.length()-1):a.host;
   Socket s=a.tls
    ?SSLSocketFactory.getDefault().createSocket()
    :new Socket();
   s.connect(new InetSocketAddress(host,a.port),timeoutMs);
   s.setSoTimeout(timeoutMs);
   if(s instanceof SSLSocket){
    SSLSocket ssl=(SSLSocket)s;
    SSLParameters sp=ssl.getSSLParameters();
    sp.setEndpointIdentificationAlgorithm("HTTPS");
    ssl.setSSLParameters(sp);ssl.startHandshake();
   }
   sock=s;in=new BufferedInputStream(s.getInputStream());
   out=s.getOutputStream();
   byte[] key=new byte[16];rnd.nextBytes(key);
   String req="GET "+a.path+" HTTP/1.1\r\nHost: "+a.host+":"+a.port
    +"\r\nUpgrade: websocket\r\nConnection: Upgrade"
    +"\r\nSec-WebSocket-Key: "+Base64.getEncoder().encodeToString(key)
    +"\r\nSec-WebSocket-Version: 13\r\n\r\n";
   out.write(req.getBytes(StandardCharsets.UTF_8));out.flush();
   String status=readLine();
   if(status==null||!status.contains(" 101"))
    throw new IOException("E_GW_HANDSHAKE "+status);
   String line;
   while((line=readLine())!=null&&!line.isEmpty()){/* headers */}
  }
  String readLine()throws IOException{
   ByteArrayOutputStream b=new ByteArrayOutputStream();
   int c,prev=-1;
   while((c=in.read())>=0){
    if(prev=='\r'&&c=='\n'){
     byte[] raw=b.toByteArray();
     return new String(raw,0,Math.max(0,raw.length-1),
      StandardCharsets.UTF_8);
    }
    b.write(c);prev=c;
    if(b.size()>8192)throw new IOException("E_GW_HEADER");
   }
   return b.size()==0?null:b.toString("UTF-8");
  }
  void sendText(String text)throws IOException{
   byte[] data=text.getBytes(StandardCharsets.UTF_8);
   ByteArrayOutputStream f=new ByteArrayOutputStream();
   f.write(0x81);
   byte[] mask=new byte[4];rnd.nextBytes(mask);
   if(data.length<126)f.write(0x80|data.length);
   else if(data.length<65536){
    f.write(0x80|126);f.write(data.length>>8);f.write(data.length);
   }else{
    f.write(0x80|127);
    for(int i=7;i>=0;i--)f.write((int)((long)data.length>>(8*i)));
   }
   f.write(mask);
   for(int i=0;i<data.length;i++)f.write(data[i]^mask[i%4]);
   out.write(f.toByteArray());out.flush();
  }
  void sendPong(byte[] data)throws IOException{
   byte[] mask=new byte[4];rnd.nextBytes(mask);
   ByteArrayOutputStream f=new ByteArrayOutputStream();
   f.write(0x8a);f.write(0x80|Math.min(125,data.length));f.write(mask);
   for(int i=0;i<Math.min(125,data.length);i++)f.write(data[i]^mask[i%4]);
   out.write(f.toByteArray());out.flush();
  }
  // Next complete text message; ping answered, close -> null.
  String recvText()throws IOException{
   ByteArrayOutputStream msg=new ByteArrayOutputStream();
   while(true){
    int b0=in.read();if(b0<0)return null;
    int b1=in.read();if(b1<0)return null;
    boolean fin=(b0&0x80)!=0;int op=b0&0x0f;
    long len=b1&0x7f;
    if(len==126)len=(in.read()<<8)|in.read();
    else if(len==127){
     len=0;for(int i=0;i<8;i++)len=(len<<8)|in.read();
    }
    if(len<0||len>8*1024*1024)throw new IOException("E_GW_FRAME");
    byte[] mask=null;
    if((b1&0x80)!=0){mask=new byte[4];readFully(mask);}
    byte[] data=new byte[(int)len];readFully(data);
    if(mask!=null)for(int i=0;i<data.length;i++)data[i]^=mask[i%4];
    if(op==9){sendPong(data);continue;}
    if(op==8)return null;
    if(op==1||op==0){
     msg.write(data);
     if(fin)return msg.toString("UTF-8");
    }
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
  public void close(){
   try{if(sock!=null)sock.close();}catch(Exception ignored){}
  }
 }

 static final class Result{
  String text="",deviceToken="",error="",methods="";
 }
 // One gateway round trip: connect, handshake, then either a health
 // probe (message==null) or chat.send collecting the final chat text.
 static Result roundTrip(String address,String token,String deviceToken,
     byte[] seed,String sessionKey,String message,int timeoutMs){
  try{
   Addr a=parseAddr(address);
   Ws ws=new Ws(a,Math.min(timeoutMs,15000));
   ws.sock.setSoTimeout(timeoutMs);
   return roundTripWs(ws,token,deviceToken,seed,sessionKey,message,timeoutMs);
  }catch(Exception e){
   Result r=new Result();
   r.error=e.getMessage()==null?e.toString():e.getMessage();
   if(r.error.length()>160)r.error=r.error.substring(0,160);
   return r;
  }
 }
 static Result roundTripWs(Ws ws,String token,String deviceToken,
     byte[] seed,String sessionKey,String message,int timeoutMs){
  Result r=new Result();
  try{
   String nonce=null;long signedAt=System.currentTimeMillis();
   long deadline=System.currentTimeMillis()+15000;
   while(nonce==null&&System.currentTimeMillis()<deadline){
    String frame=ws.recvText();
    if(frame==null)throw new IOException("E_GW_CLOSED");
    Map<String,Object> m=Json.obj(Json.parse(frame));
    if(m!=null&&"connect.challenge".equals(Json.str(m.get("event")))){
     Map<String,Object> pl=Json.obj(m.get("payload"));
     if(pl!=null){
      nonce=Json.str(pl.get("nonce"));
      Object ts=pl.get("ts");
      if(ts instanceof Number)signedAt=((Number)ts).longValue();
     }
    }
   }
   if(nonce==null)throw new IOException("E_GW_NO_CHALLENGE");
   ws.sendText(Json.stringify(req("1","connect",
    connectParams(seed,token,deviceToken,nonce,signedAt))));
   Map<String,Object> hello=null;
   while(hello==null){
    String frame=ws.recvText();
    if(frame==null)throw new IOException("E_GW_CLOSED");
    Map<String,Object> m=Json.obj(Json.parse(frame));
    if(m==null||!"res".equals(Json.str(m.get("type"))))continue;
    if(!Boolean.TRUE.equals(m.get("ok")))
     throw new IOException("E_GW_CONNECT "+errorText(m));
    hello=Json.obj(m.get("payload"));
   }
   Map<String,Object> auth=Json.obj(hello.get("auth"));
   if(auth!=null)r.deviceToken=Json.str(auth.get("deviceToken"));
   Map<String,Object> feats=Json.obj(hello.get("features"));
   if(feats!=null)r.methods=Json.stringify(feats.get("methods"));
   if(message==null){
    ws.sendText(Json.stringify(req("2","health",null)));
    while(true){
     String frame=ws.recvText();
     if(frame==null)throw new IOException("E_GW_CLOSED");
     Map<String,Object> m=Json.obj(Json.parse(frame));
     if(m!=null&&"res".equals(Json.str(m.get("type")))
      &&"2".equals(Json.str(m.get("id")))){
      if(!Boolean.TRUE.equals(m.get("ok")))
       throw new IOException("E_GW_HEALTH "+errorText(m));
      r.text=Json.stringify(m.get("payload"));
      if(r.text.length()>600)r.text=r.text.substring(0,600);
      return r;
     }
    }
   }
   String idem=UUID.randomUUID().toString();
   ws.sendText(Json.stringify(req("2","chat.send",
    chatParams(sessionKey,message,idem))));
   StringBuilder delta=new StringBuilder();
   long end=System.currentTimeMillis()+timeoutMs;
   while(System.currentTimeMillis()<end){
    String frame=ws.recvText();
    if(frame==null)throw new IOException("E_GW_CLOSED");
    Map<String,Object> m=Json.obj(Json.parse(frame));
    if(m==null)continue;
    String type=Json.str(m.get("type"));
    if("res".equals(type)&&"2".equals(Json.str(m.get("id")))){
     if(!Boolean.TRUE.equals(m.get("ok")))
      throw new IOException("E_GW_CHAT "+errorText(m));
     String t=extractText(m.get("payload"));
     if(!t.isEmpty())r.text=t;
     // ack only: final text may still arrive as a chat event
     continue;
    }
    if("event".equals(type)&&"chat".equals(Json.str(m.get("event")))){
     Map<String,Object> pl=Json.obj(m.get("payload"));
     if(pl==null)continue;
     String state=Json.str(pl.get("state"));
     String t=extractText(pl);
     if("delta".equals(state)){
      if(t.length()>delta.length()){delta.setLength(0);delta.append(t);}
      else delta.append(t);
     }else if("final".equals(state)){
      r.text=!t.isEmpty()?t:delta.toString();
      return r;
     }else if("error".equals(state)||"aborted".equals(state)){
      throw new IOException("E_GW_CHAT_"+state+" "+t);
     }
    }
   }
   if(delta.length()>0){r.text=delta.toString();return r;}
   throw new IOException("E_GW_TIMEOUT");
  }catch(Exception e){
   r.error=e.getMessage()==null?e.toString():e.getMessage();
   if(r.error.length()>160)r.error=r.error.substring(0,160);
   return r;
  }finally{
   if(ws!=null)ws.close();
  }
 }
 static String errorText(Map<String,Object> res){
  Map<String,Object> err=Json.obj(res.get("error"));
  if(err==null)return "";
  String code=Json.str(err.get("code"));
  String msg=Json.str(err.get("message"));
  String s=(code+" "+msg).trim();
  return s.length()>120?s.substring(0,120):s;
 }
}
