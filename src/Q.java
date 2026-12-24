package dev.doit.orbit;
import java.io.*;
import java.math.BigInteger;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import static java.lang.Math.*;
// Qwen2.5 inference on VHRX virtual RAM.
// Address layout inside one 2^256 logical space (sparse, unallocated = 0B):
//   weights  2^128  read-only region, mmap backing (L3), OS paging = hot set
//   KV       2^160  direct-buffer RAM region, active K/V pages
//   prefix   2^192  sparse pages: shared system-prefix KV snapshots,
//                   dedup/zlib reduced, restored instead of recomputed
//   context  2^224  sparse pages + journal: intent/data text of the session
// The output head reads token_embd rows: Qwen2.5 ties embeddings, so the
// separate output.weight copy is deduplicated away at pack time.
// Dims come from model.tsv, so 0.5B and 1.5B run the same code.
public class Q{
 static final boolean NATIVE;
 static{boolean ok;try{System.loadLibrary("orbit");ok=true;}catch(Throwable t){ok=false;}NATIVE=ok;}
 static native void matrix(ByteBuffer w,int off,ByteBuffer x,ByteBuffer y,int n,int d,int stride);
 public static final BigInteger W_BASE=BigInteger.ONE.shiftLeft(128);
 public static final BigInteger KV_BASE=BigInteger.ONE.shiftLeft(160);
 public static final BigInteger PREFIX_BASE=BigInteger.ONE.shiftLeft(192);
 public static final BigInteger CTX_BASE=BigInteger.ONE.shiftLeft(224);
 static final int CTX=640;
 final Vhrx vhrx;
 final ByteBuffer buf;
 final int hidden,layers,heads,kvHeads,ffn,vocab,headDim,kvDim,group;
 final Map<String,Integer> idx=new HashMap<>();
 final Map<String,Integer> stride=new HashMap<>();
 byte[][] tok=new byte[151643][];
 int[] hash=new int[524288];
 ByteBuffer kvBuf;FloatBuffer kv;
 int pos;
 public volatile boolean stop;
 public volatile int threads=2;
 final float[] xBuf,aBuf,qBuf,yBuf,rBuf,gBuf,uBuf,outBuf,attBuf=new float[CTX];
 final float[] kScratch,vScratch,kNew,vNew;
 final ByteBuffer src,dst,src2,dst2;
 final float[][] rcos,rsin;
 ExecutorService pool;
 final Map<String,Integer> prefixSlot=new LinkedHashMap<>(4,.75f,true);
 final Map<String,String> prefixHash=new HashMap<>();
 static final long PREFIX_STRIDE=64L*1024*1024;
 final Map<String,List<Integer>> prefixTokens=new HashMap<>();
 static ByteBuffer direct(int n){return ByteBuffer.allocateDirect(4*n).order(ByteOrder.LITTLE_ENDIAN);}
 int slot(byte[] b){int h=Arrays.hashCode(b)&524287;while(hash[h]!=0&&!Arrays.equals(tok[hash[h]-1],b))h=(h+1)&524287;return h;}
 // Strict pair validation: tsv dims/tensors must exactly describe the bin.
 // A truncated, mismatched or corrupt external pair must fail here, before
 // any weight access: on device the native matrix kernel reads raw mmap
 // pointers, so an out-of-range offset is a crash, not a catchable error.
 // Real pairs satisfy maxExtent == bin length exactly (0.5B and 1.5B).
 public static class ModelIndex{public int[] dims;
  public final Map<String,Integer> idx=new HashMap<>(),stride=new HashMap<>();}
 public static ModelIndex validateModel(InputStream index,long binLength)throws IOException{
  ModelIndex mi=new ModelIndex();Map<String,String> types=new HashMap<>();
  try(BufferedReader in=new BufferedReader(new InputStreamReader(index,"UTF-8"))){
   String s;while((s=in.readLine())!=null){
    if(s.isEmpty())continue;String[] a=s.split("\t");
    try{
     if(a[0].equals("#dims")){
      if(mi.dims!=null||a.length!=7)throw new IOException("E_Q");
      mi.dims=new int[6];
      for(int i=0;i<6;i++)mi.dims[i]=Integer.parseInt(a[i+1]);
      continue;}
     if(a.length!=3)throw new IOException("E_Q"+a[0]);
     int off=Integer.parseInt(a[1]);
     if(off<0)throw new IOException("E_Q"+a[0]);
     if(!(a[2].equals("Q4_0")||a[2].equals("Q8_0")||a[2].equals("F32")))
      throw new IOException("E_Q"+a[0]+" "+a[2]);
     if(mi.idx.put(a[0],off)!=null)throw new IOException("E_Q"+a[0]);
     types.put(a[0],a[2]);mi.stride.put(a[0],a[2].equals("Q4_0")?18:34);
    }catch(NumberFormatException e){throw new IOException("E_Q"+s);}
   }
  }
  if(mi.dims==null)throw new IOException("E_Q");
  int hidden=mi.dims[0],layers=mi.dims[1],heads=mi.dims[2],kvHeads=mi.dims[3],
   ffn=mi.dims[4],vocab=mi.dims[5];
  if(hidden<32||hidden>8192||hidden%32!=0||layers<1||layers>128
   ||heads<1||heads>128||hidden%heads!=0||(hidden/heads)%2!=0
   ||kvHeads<1||kvHeads>heads||heads%kvHeads!=0
   ||ffn<32||ffn>65536||ffn%32!=0||vocab<151646||vocab>262144)
   throw new IOException("E_Q"+Arrays.toString(mi.dims));
  int kvDim=kvHeads*(hidden/heads);
  Map<String,int[]> need=new HashMap<>();
  need.put("token_embd.weight",new int[]{vocab,hidden});
  need.put("output_norm.weight",new int[]{hidden,0});
  for(int l=0;l<layers;l++){String p="blk."+l+".";
   need.put(p+"attn_norm.weight",new int[]{hidden,0});
   need.put(p+"attn_q.weight",new int[]{hidden,hidden});
   need.put(p+"attn_q.bias",new int[]{hidden,0});
   need.put(p+"attn_k.weight",new int[]{kvDim,hidden});
   need.put(p+"attn_k.bias",new int[]{kvDim,0});
   need.put(p+"attn_v.weight",new int[]{kvDim,hidden});
   need.put(p+"attn_v.bias",new int[]{kvDim,0});
   need.put(p+"attn_output.weight",new int[]{hidden,hidden});
   need.put(p+"ffn_norm.weight",new int[]{hidden,0});
   need.put(p+"ffn_gate.weight",new int[]{ffn,hidden});
   need.put(p+"ffn_up.weight",new int[]{ffn,hidden});
   need.put(p+"ffn_down.weight",new int[]{hidden,ffn});
  }
  if(!mi.idx.keySet().equals(need.keySet()))
   throw new IOException("E_Q"+mi.idx.size()+" vs "+need.size());
  if(!"Q4_0".equals(types.get("token_embd.weight")))
   throw new IOException("E_Q");
  long[][] spans=new long[need.size()][2];int i=0;long extent=0;
  for(Map.Entry<String,int[]> e:need.entrySet()){
   String type=types.get(e.getKey());int rows=e.getValue()[0],dim=e.getValue()[1];
   long size;
   if(dim==0){if(!type.equals("F32"))throw new IOException("E_Q"+e.getKey());
    size=(long)rows*4;}
   else{if(type.equals("F32"))throw new IOException("E_Q"+e.getKey());
    size=(long)rows*(dim/32)*(type.equals("Q4_0")?18:34);}
   long off=mi.idx.get(e.getKey());
   if(off+size>binLength)
    throw new IOException("E_Q"+e.getKey()+"E_Q"+(off+size)+" > "+binLength);
   spans[i][0]=off;spans[i][1]=off+size;i++;
   if(off+size>extent)extent=off+size;
  }
  Arrays.sort(spans,(x,y)->Long.compare(x[0],y[0]));
  for(int j=1;j<spans.length;j++)
   if(spans[j][0]<spans[j-1][1])throw new IOException("E_Q");
  if(extent!=binLength)
   throw new IOException("E_Q"+extent+" != bin "+binLength);
  return mi;
 }
 public Q(Vhrx vhrx,ByteBuffer weights,InputStream index,InputStream vocabIn)throws Exception{
  this.vhrx=vhrx;buf=weights.order(ByteOrder.LITTLE_ENDIAN);
  ModelIndex mi=validateModel(index,weights.capacity());
  idx.putAll(mi.idx);stride.putAll(mi.stride);
  int[] dims=mi.dims;
  hidden=dims[0];layers=dims[1];heads=dims[2];kvHeads=dims[3];ffn=dims[4];vocab=dims[5];
  headDim=hidden/heads;kvDim=kvHeads*headDim;group=heads/kvHeads;
  xBuf=new float[hidden];aBuf=new float[hidden];qBuf=new float[hidden];
  yBuf=new float[hidden];rBuf=new float[hidden];
  gBuf=new float[ffn];uBuf=new float[ffn];outBuf=new float[vocab];
  kScratch=new float[CTX*kvDim];vScratch=new float[CTX*kvDim];
  kNew=new float[kvDim];vNew=new float[kvDim];
  src=direct(ffn);dst=direct(vocab);src2=direct(ffn);dst2=direct(vocab);
  rcos=new float[CTX][headDim/2];rsin=new float[CTX][headDim/2];
  for(int p=0;p<CTX;p++)for(int j=0;j<headDim/2;j++){
   double a=p*pow(1000000.,-2.0*j/headDim);rcos[p][j]=(float)cos(a);rsin[p][j]=(float)sin(a);}
  try(DataInputStream d=new DataInputStream(new BufferedInputStream(vocabIn))){
   for(int i=0;i<tok.length;i++){byte[] t=new byte[d.readUnsignedByte()];d.readFully(t);
    int h=slot(t);if(hash[h]!=0)throw new IOException("E_Q");
    tok[i]=t;hash[h]=i+1;}
  }catch(EOFException e){throw new IOException("E_Q");}
  allocKv();
 }
 void allocKv(){
  if(kvBuf!=null)return;
  kvBuf=vhrx.allocRam("kv",KV_BASE,layers*2*CTX*kvDim*4);
  kv=kvBuf.asFloatBuffer();
 }
 public void release(){
  kv=null;kvBuf=null;pos=0;vhrx.unmount("kv");vhrx.trim();
  if(pool!=null){pool.shutdownNow();pool=null;}
 }
 int slotConcat(byte[] u,byte[] v){
  int h=1;for(byte b:u)h=31*h+b;for(byte b:v)h=31*h+b;h&=524287;
  while(hash[h]!=0){
   byte[] t=tok[hash[h]-1];
   if(t.length==u.length+v.length){
    boolean eq=true;
    for(int i=0;i<u.length&&eq;i++)eq=t[i]==u[i];
    for(int i=0;i<v.length&&eq;i++)eq=t[u.length+i]==v[i];
    if(eq)break;
   }
   h=(h+1)&524287;
  }
  return h;
 }
 List<Integer> encode(String s)throws Exception{
  ArrayList<Integer> a=new ArrayList<>();
  for(byte b:s.getBytes("UTF-8")){int id=hash[slot(new byte[]{b})]-1;
   if(id<0)throw new IOException("E_Q");a.add(id);}
  while(true){
   int best=tok.length,k=-1;
   for(int i=0;i<a.size()-1;i++){
    int j=hash[slotConcat(tok[a.get(i)],tok[a.get(i+1)])]-1;
    if(j>=0&&j<best){best=j;k=i;}
   }
   if(k<0)return a;a.set(k,best);a.remove(k+1);
  }
 }
 float[] mulInto(String name,float[] x,float[] y,int n){
  String s=name+".weight";int off=idx.get(s),st=stride.get(s),dim=x.length;
  if(!NATIVE){matrixJava(off,x,y,n,dim,st);
   Integer bb=idx.get(name+".bias");if(bb!=null)for(int i=0;i<n;i++)y[i]+=buf.getFloat(bb+i*4);
   return y;}
  src.asFloatBuffer().put(x);
  if(threads>1&&n>=8192&&NATIVE){
   if(pool==null)pool=Executors.newFixedThreadPool(1);
   int half=n/2,rowBytes=dim/32*st;
   src2.asFloatBuffer().put(x);
   ByteBuffer dstSlice=dst.duplicate();dstSlice.position(half*4);
   Future<?> f=pool.submit(()->matrix(buf,off+half*rowBytes,src2,dstSlice.slice(),n-half,dim,st));
   matrix(buf,off,src,dst,half,dim,st);
   try{f.get();}catch(Exception e){throw new IllegalStateException(e);}
  }else matrix(buf,off,src,dst,n,dim,st);
  dst.asFloatBuffer().get(y,0,n);
  Integer b=idx.get(name+".bias");if(b!=null)for(int i=0;i<n;i++)y[i]+=buf.getFloat(b+i*4);
  return y;
 }
 // Desktop/no-native fallback, same Q4_0/Q8_0 math as matrix.c.
 void matrixJava(int off,float[] x,float[] y,int n,int dim,int st){
  int rowBytes=dim/32*st;
  for(int r=0;r<n;r++){
   double sum=0;int o=off+r*rowBytes;
   for(int i=0;i<dim;i+=32,o+=st){
    int h=buf.getShort(o)&65535,e=(h>>10)&31,m=h&1023;
    float d=(h>=32768?-1:1)*(e==0?m*0x1p-24f:Math.scalb(1+m/1024f,e-15));
    double t=0;
    if(st==18)for(int j=0;j<16;j++){int v=buf.get(o+2+j)&255;
     t+=x[i+j]*((v&15)-8)+x[i+j+16]*((v>>4)-8);}
    else for(int j=0;j<32;j++)t+=x[i+j]*buf.get(o+2+j);
    sum+=t*d;
   }
   y[r]=(float)sum;
  }
 }
 float[] normInto(String name,float[] x,float[] y){
  float ss=0;for(float v:x)ss+=v*v;
  int o=idx.get(name+".weight");
  double d=sqrt(ss/x.length+1e-6);
  for(int i=0;i<x.length;i++)y[i]=(float)(x[i]*buf.getFloat(o+4*i)/d);return y;
 }
 void rope(float[] x,int len){
  float[] rc=rcos[pos],rs=rsin[pos];int half=headDim/2;
  for(int block=0;block<len;block+=headDim)for(int j=0;j<half;j++){int i=block+j;
   float c=rc[j],s=rs[j],u=x[i],v=x[i+half];
   x[i]=u*c-v*s;x[i+half]=v*c+u*s;
  }
 }
 float[] embedInto(int token,float[] x){
  int rowBytes=hidden/32*18;
  int off=idx.get("token_embd.weight")+token*rowBytes;
  for(int i=0;i<hidden;i+=32,off+=18){
   int h=buf.getShort(off)&65535,e=(h>>10)&31,m=h&1023;
   float d=(h>=32768?-1:1)*(e==0?m*0x1p-24f:Math.scalb(1+m/1024f,e-15));
   for(int j=0;j<16;j++){int v=buf.get(off+2+j)&255;x[i+j]=d*((v&15)-8);x[i+j+16]=d*((v>>4)-8);}
  }return x;
 }
 int kvIndex(boolean isV,int layer,int p){return ((isV?layers:0)+layer)*CTX*kvDim+p*kvDim;}
 int step(int id,boolean logits){
  allocKv();
  float[] x=embedInto(id,xBuf);
  for(int l=0;l<layers;l++){
   if(stop)throw new CancellationException();
   String p="blk."+l+".";
   float[] a=normInto(p+"attn_norm",x,aBuf),q=mulInto(p+"attn_q",a,qBuf,hidden);
   mulInto(p+"attn_k",a,kNew,kvDim);
   mulInto(p+"attn_v",a,vNew,kvDim);
   rope(q,hidden);rope(kNew,kvDim);
   kv.position(kvIndex(false,l,pos));kv.put(kNew);
   kv.position(kvIndex(true,l,pos));kv.put(vNew);
   kv.position(kvIndex(false,l,0));kv.get(kScratch,0,(pos+1)*kvDim);
   kv.position(kvIndex(true,l,0));kv.get(vScratch,0,(pos+1)*kvDim);
   float[] r=rBuf,att=attBuf;Arrays.fill(r,0);
   double scale=1.0/sqrt(headDim);
   for(int h=0;h<heads;h++){
    int o=h*headDim,b=h/group*headDim;float peak=-Float.MAX_VALUE,sum=0;
    for(int t=0;t<=pos;t++){float z=0;int kb=t*kvDim+b;
     for(int i=0;i<headDim;i++)z+=q[o+i]*kScratch[kb+i];peak=max(peak,att[t]=(float)(z*scale));}
    for(int t=0;t<=pos;t++)sum+=att[t]=(float)exp(att[t]-peak);
    for(int t=0;t<=pos;t++){float z=att[t]/sum;int vb=t*kvDim+b;
     for(int i=0;i<headDim;i++)r[o+i]+=z*vScratch[vb+i];}
   }
   float[] y=mulInto(p+"attn_output",r,yBuf,hidden);for(int i=0;i<hidden;i++)x[i]+=y[i];
   a=normInto(p+"ffn_norm",x,aBuf);
   float[] g=mulInto(p+"ffn_gate",a,gBuf,ffn),u=mulInto(p+"ffn_up",a,uBuf,ffn);
   for(int i=0;i<g.length;i++)g[i]*=u[i]/(1+exp(-g[i]));
   y=mulInto(p+"ffn_down",g,yBuf,hidden);for(int i=0;i<hidden;i++)x[i]+=y[i];
  }
  pos++;if(!logits)return 0;
  float[] z=mulInto("token_embd",normInto("output_norm",x,aBuf),outBuf,vocab);
  int best=0;for(int i=1;i<z.length;i++)if(z[i]>z[best])best=i;
  if(!Float.isFinite(z[best]))
   throw new IllegalStateException("E_Q");
  return best;
 }
 static String shaHex(byte[] d){
  try{byte[] h=java.security.MessageDigest.getInstance("SHA-256").digest(d);
   StringBuilder b=new StringBuilder();
   for(byte v:h)b.append(String.format("%02x",v));
   return b.toString();}catch(Exception e){throw new IllegalStateException(e);}
 }
 void snapshotPrefix(String key,int prefixLen){
  int floats=layers*2*prefixLen*kvDim;
  byte[] bytes=new byte[floats*4];
  FloatBuffer fb=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
  float[] tmp=new float[prefixLen*kvDim];
  for(int isV=0;isV<2;isV++)for(int l=0;l<layers;l++){
   kv.position(kvIndex(isV==1,l,0));kv.get(tmp);fb.put(tmp);
  }
  if(bytes.length>PREFIX_STRIDE)return; // too large to slot safely: recompute
  int slot;
  if(prefixSlot.containsKey(key))slot=prefixSlot.get(key);
  else if(prefixSlot.size()<2)slot=prefixSlot.values().contains(0)?1:0;
  else{Map.Entry<String,Integer> eldest=prefixSlot.entrySet().iterator().next();
   slot=eldest.getValue();prefixSlot.remove(eldest.getKey());
   prefixHash.remove(eldest.getKey());}
  prefixSlot.put(key,slot);
  prefixHash.put(key,shaHex(bytes));
  vhrx.write(Q.PREFIX_BASE.add(BigInteger.valueOf(slot*PREFIX_STRIDE)),bytes);
  vhrx.snapshot("prefix-"+slot);
 }
 boolean restorePrefix(String key,int prefixLen){
  Integer slot=prefixSlot.get(key);if(slot==null)return false;
  int floats=layers*2*prefixLen*kvDim;
  if((long)floats*4>PREFIX_STRIDE)return false;
  byte[] bytes=vhrx.read(Q.PREFIX_BASE.add(BigInteger.valueOf(slot*PREFIX_STRIDE)),floats*4);
  // Verify: rollback/tamper/slot reuse must not silently restore wrong KV.
  if(!shaHex(bytes).equals(prefixHash.get(key))){
   prefixSlot.remove(key);prefixHash.remove(key);return false;}
  FloatBuffer fb=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
  float[] tmp=new float[prefixLen*kvDim];
  for(int isV=0;isV<2;isV++)for(int l=0;l<layers;l++){
   fb.get(tmp);kv.position(kvIndex(isV==1,l,0));kv.put(tmp);
  }
  pos=prefixLen;return true;
 }
 public int gen(String system,String user,int max,Consumer<String> show)throws Exception{
  allocKv();
  // hashCode collides ("Aa"/"BB"): key by content hash
  String key=shaHex(system.getBytes("UTF-8"));
  List<Integer> prefix=prefixTokens.get(key);
  if(prefix==null){
   prefix=new ArrayList<>();prefix.add(151644);
   prefix.addAll(encode("system\n"+system));prefix.add(151645);prefix.add(198);
   prefix.add(151644);prefix.addAll(encode("user\n"));
   prefixTokens.put(key,prefix);
  }
  List<Integer> tail=new ArrayList<>();
  tail.addAll(encode(user));tail.add(151645);tail.add(198);
  tail.add(151644);tail.addAll(encode("assistant\n"));
  if(prefix.size()+tail.size()+max>CTX-4)throw new IllegalArgumentException("E_Q");
  try{vhrx.journalWrite(CTX_BASE,(system+"\n"+user).getBytes("UTF-8"));}
  catch(IOException ignored){}
  int id=0;boolean restored=restorePrefix(key,prefix.size());
  if(!restored){
   pos=0;
   for(int i=0;i<prefix.size();i++){if(i%16==0)show.accept("");step(prefix.get(i),false);}
   snapshotPrefix(key,prefix.size());
  }
  for(int i=0;i<tail.size();i++){
   if(i%16==0||i==tail.size()-1)show.accept("");
   id=step(tail.get(i),i==tail.size()-1);
  }
  ByteArrayOutputStream out=new ByteArrayOutputStream();
  for(int i=0;i<max&&id<tok.length&&pos<CTX-2;i++){
   out.write(tok[id]);String z=out.toString("UTF-8");
   if(!z.endsWith("\uFFFD")&&(i%4==3||i==max-1))show.accept(z);
   if(i+1<max)id=step(id,true);
  }
  String z=out.toString("UTF-8").replace("\uFFFD","");
  show.accept(z);return pos;
 }
 public int ask(String s,int max,Consumer<String> show)throws Exception{
  return gen("Answer briefly in Korean.",s,max,show);
 }
 public String status(){
  return "hidden "+hidden+" layers "+layers+" · "+vhrx.status();
 }
}
