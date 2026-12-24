package dev.doit.orbit;
import java.io.*;
import java.math.BigInteger;
import java.nio.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
// VHRX virtual RAM, ported from the Python original (vhrx-cloudpod/VHRX).
// BigInt address space A in N, P = A // 4096, O = A % 4096, in one sparse
// page table. Logical size is only a declaration (e.g. 2^256); unallocated
// pages cost 0 bytes and read as zeros. Physical memory is bounded by the
// L1 (raw pages) + L2 (zlib pages) caches; everything else lives in L3
// backing regions (mmap files / direct buffers) or L5 procedural rules.
// Page reduction on write: zero, SHA-256 dedup, BigInt bit-packing of
// bounded u32 pages, delta patches against the previous version, zlib/raw.
// Snapshots are copy-on-write page-table copies; the journal is an
// append-only CRC32 record log whose torn tail is discarded on replay.
// Honest limit: logical RAM is unbounded, physical RAM/storage is not.
// Arbitrary data does not compress without bound, and page-fault latency
// on cold pages is real.
public class Vhrx{
 public static final int PAGE=4096;
 static final byte[] ZERO=new byte[PAGE];
 public final BigInteger logicalSize;
 final int l1Cap,l2Cap;
 int l1Used,l2Used;
 public long l1Hits,l2Hits,faults,zeroReads,dedupHits,evictions,writes,ruleReads;
 final LinkedHashMap<BigInteger,byte[]> l1=new LinkedHashMap<>(64,.75f,true);
 final LinkedHashMap<BigInteger,byte[]> l2=new LinkedHashMap<>(64,.75f,true);
 static class Rec{int codec;byte[] data;String hash;int bits;int depth;Rec ref;Rec(int c,byte[] d){codec=c;data=d;}}
 final HashMap<BigInteger,Rec> table=new HashMap<>();
 // sha256 -> canonical encoded page (xref). Bounded index: evicting an
 // entry only loses a future dedup hit; table/xref/delta refs keep the
 // Rec itself alive. Unbounded, this retained every distinct page ever
 // written (measured: 3000 replaced pages -> 12.3MB retained, reported 4KB).
 final LinkedHashMap<String,Rec> dedup=new LinkedHashMap<>(64,.75f,true);
 static final int DEDUP_CAP=2048,DELTA_DEPTH_CAP=8;
 void dedupPut(String hash,Rec r){dedup.put(hash,r);
  while(dedup.size()>DEDUP_CAP){
   Iterator<String> it=dedup.keySet().iterator();it.next();it.remove();}}
 static class Region{String name;BigInteger base;long length;ByteBuffer backing;boolean writable;
  Region(String n,BigInteger b,ByteBuffer buf,boolean w){name=n;base=b;backing=buf;length=buf.capacity();writable=w;}}
 final ArrayList<Region> regions=new ArrayList<>();
 static class Rule{BigInteger startElem;long count,a,b;Rule(BigInteger s,long c,long a,long b){startElem=s;count=c;this.a=a;this.b=b;}}
 ArrayList<Rule> rules=new ArrayList<>();
 final HashMap<String,HashMap<BigInteger,Rec>> snaps=new HashMap<>();
 File journal;
 public Vhrx(BigInteger logicalSize,int l1Bytes,int l2Bytes){
  this.logicalSize=logicalSize;l1Cap=l1Bytes;l2Cap=l2Bytes;
 }
 public static BigInteger parseSize(String s){
  s=s.trim().replace("_","");
  int c=s.indexOf('^');
  if(c>0)return new BigInteger(s.substring(0,c)).pow(Integer.parseInt(s.substring(c+1)));
  String[] u={"ZB","EB","PB","TB","GB","MB","KB","B"};
  for(int i=0;i<u.length;i++)if(s.toUpperCase().endsWith(u[i]))
   return new BigInteger(s.substring(0,s.length()-u[i].length()))
    .shiftLeft(10*(u.length-1-i));
  return new BigInteger(s);
 }
 public static BigInteger pageOf(BigInteger a){return a.shiftRight(12);}
 public static int offsetOf(BigInteger a){return a.and(BigInteger.valueOf(PAGE-1)).intValue();}
 void check(BigInteger addr,long len){
  if(len<0||addr.signum()<0||addr.add(BigInteger.valueOf(len)).compareTo(logicalSize)>0)
   throw new IllegalArgumentException("E_VHRX");
 }
 // ---- regions: named mappings at BigInt bases (weights/KV/context) ----
 public synchronized Region mount(String name,BigInteger base,ByteBuffer backing,boolean writable){
  Region r=new Region(name,base,backing,writable);regions.add(r);return r;
 }
 public synchronized ByteBuffer allocRam(String name,BigInteger base,int bytes){
  for(Region r:regions)if(r.name.equals(name)){
   if(!r.base.equals(base)||r.length!=bytes)
    throw new IllegalStateException("E_VHRX"+name);
   return r.backing;}
  ByteBuffer b=ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN);
  mount(name,base,b,true);return b;
 }
 public synchronized void unmount(String name){regions.removeIf(r->r.name.equals(name));}
 Region regionAt(BigInteger addr){
  for(Region r:regions)
   if(addr.compareTo(r.base)>=0&&addr.subtract(r.base).compareTo(BigInteger.valueOf(r.length))<0)return r;
  return null;
 }
 // ---- tier caches ----
 void putL1(BigInteger p,byte[] page){
  if(l1Cap<PAGE)return; // a page can never fit: do not exceed the cap
  byte[] old=l1.remove(p);if(old!=null)l1Used-=old.length;
  while(!l1.isEmpty()&&l1Used+PAGE>l1Cap){
   Map.Entry<BigInteger,byte[]> e=l1.entrySet().iterator().next();
   l1.remove(e.getKey());l1Used-=e.getValue().length;evictions++;
   putL2(e.getKey(),deflate(e.getValue()));
  }
  l1.put(p,page);l1Used+=PAGE;
 }
 void putL2(BigInteger p,byte[] comp){
  if(l2Cap<=0||comp.length>l2Cap)return;
  byte[] old=l2.remove(p);if(old!=null)l2Used-=old.length;
  while(!l2.isEmpty()&&l2Used+comp.length>l2Cap){
   Map.Entry<BigInteger,byte[]> e=l2.entrySet().iterator().next();
   l2.remove(e.getKey());l2Used-=e.getValue().length;evictions++;
  }
  l2.put(p,comp);l2Used+=comp.length;
 }
 void invalidate(BigInteger p){
  byte[] a=l1.remove(p);if(a!=null)l1Used-=a.length;
  byte[] b=l2.remove(p);if(b!=null)l2Used-=b.length;
 }
 public synchronized void trim(){l1.clear();l2.clear();l1Used=l2Used=0;}
 static byte[] deflate(byte[] d){
  Deflater f=new Deflater(1);f.setInput(d);f.finish();
  byte[] out=new byte[d.length+64];int n=f.deflate(out);f.end();
  return Arrays.copyOf(out,n);
 }
 static byte[] inflate(byte[] d,int len){
  try{Inflater f=new Inflater();f.setInput(d);byte[] out=new byte[len];
   int n=f.inflate(out);f.end();if(n!=len)throw new IllegalStateException("VHRX zlib");
   return out;}catch(DataFormatException e){throw new IllegalStateException(e);}
 }
 // ---- page codecs ----
 static String sha(byte[] d){
  try{byte[] h=MessageDigest.getInstance("SHA-256").digest(d);
   StringBuilder s=new StringBuilder();for(byte b:h)s.append(String.format("%02x",b));
   return s.toString();}catch(Exception e){throw new IllegalStateException(e);}
 }
 // BigInt bit-packing B = sum(x_i * 2^(b*i)) for bounded u32 pages.
 static byte[] tryBitpack(byte[] page,int[] bitsOut){
  long mx=0;long[] v=new long[PAGE/4];
  for(int i=0;i<v.length;i++){v[i]=Integer.toUnsignedLong(
   (page[4*i]&255)|(page[4*i+1]&255)<<8|(page[4*i+2]&255)<<16|(page[4*i+3]&255)<<24);
   if(v[i]>mx)mx=v[i];}
  if(mx==0)return null;
  int bits=64-Long.numberOfLeadingZeros(mx);
  if(bits>=32)return null;
  int need=(bits*v.length+7)/8;if(need>=PAGE)return null;
  BigInteger total=BigInteger.ZERO;
  for(int i=v.length-1;i>=0;i--)total=total.shiftLeft(bits).or(BigInteger.valueOf(v[i]));
  byte[] le=total.toByteArray();byte[] out=new byte[need];
  for(int i=0;i<Math.min(need,le.length);i++)out[i]=le[le.length-1-i];
  bitsOut[0]=bits;return out;
 }
 static byte[] unpackBitpack(byte[] packed,int bits){
  byte[] be=new byte[packed.length+1];
  for(int i=0;i<packed.length;i++)be[be.length-1-i]=packed[i];
  BigInteger total=new BigInteger(be);
  BigInteger mask=BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE);
  byte[] out=new byte[PAGE];
  for(int i=0;i<PAGE/4;i++){
   long v=total.and(mask).longValue();total=total.shiftRight(bits);
   out[4*i]=(byte)v;out[4*i+1]=(byte)(v>>8);out[4*i+2]=(byte)(v>>16);out[4*i+3]=(byte)(v>>24);
  }
  return out;
 }
 static byte[] deltaEncode(byte[] base,byte[] page){
  ByteArrayOutputStream runs=new ByteArrayOutputStream();int count=0;
  for(int i=0;i<PAGE;){
   if(base[i]==page[i]){i++;continue;}
   int s=i;while(i<PAGE&&(base[i]!=page[i]||i+8<PAGE&&base[i+8]!=page[i+8]))i++;
   if(i>s+0xffff)return null;
   runs.write(s&255);runs.write(s>>8);runs.write((i-s)&255);runs.write((i-s)>>8);
   runs.write(page,s,i-s);count++;
  }
  if(count==0)return null;
  byte[] body=runs.toByteArray();byte[] raw=new byte[2+body.length];
  raw[0]=(byte)count;raw[1]=(byte)(count>>8);System.arraycopy(body,0,raw,2,body.length);
  return deflate(raw);
 }
 static byte[] deltaDecode(byte[] base,byte[] patch){
  // patch was deflated at level 1; inflate to a bounded buffer
  Inflater f=new Inflater();f.setInput(patch);byte[] raw=new byte[PAGE*2+64];int n;
  try{n=f.inflate(raw);f.end();}catch(DataFormatException e){throw new IllegalStateException(e);}
  byte[] out=base.clone();int count=(raw[0]&255)|(raw[1]&255)<<8;int o=2;
  for(int r=0;r<count;r++){
   if(o+4>n)throw new IllegalStateException("E_VHRX");
   int s=(raw[o]&255)|(raw[o+1]&255)<<8,len=(raw[o+2]&255)|(raw[o+3]&255)<<8;o+=4;
   if(s+len>PAGE||o+len>n)throw new IllegalStateException("E_VHRX");
   System.arraycopy(raw,o,out,s,len);o+=len;
  }
  if(o!=n)throw new IllegalStateException("VHRX delta");
  return out;
 }
 byte[] decode(Rec r){
  switch(r.codec){
   case 0:return r.data;
   case 1:return inflate(r.data,PAGE);
   case 2:return unpackBitpack(r.data,r.bits);
   case 3:if(r.ref==null)throw new IllegalStateException("E_VHRX");
    return deltaDecode(decode(r.ref),r.data);
   case 4:if(r.ref==null)throw new IllegalStateException("E_VHRX");
    return decode(r.ref);
   default:throw new IllegalStateException("VHRX codec "+r.codec);
  }
 }
 // ---- page access ----
 public synchronized byte[] readPage(BigInteger p){return readPageRaw(p).clone();}
 byte[] readPageRaw(BigInteger p){
  byte[] hit=l1.get(p);if(hit!=null){l1Hits++;return hit;}
  byte[] comp=l2.get(p);
  if(comp!=null){l2Hits++;byte[] page=inflate(comp,PAGE);putL1(p,page);return page;}
  faults++;
  BigInteger addr=p.shiftLeft(12);
  Region r=regionAt(addr);
  byte[] page;
  if(r!=null){
   page=new byte[PAGE];
   long off=addr.subtract(r.base).longValue();
   int n=(int)Math.min(PAGE,r.length-off);
   ByteBuffer view=r.backing.duplicate();view.position((int)off);view.get(page,0,n);
   return page; // backing is RAM/mmap; caching it in L1 goes stale on direct writes
  }else{
   Rec rec=table.get(p);
   if(rec!=null)page=decode(rec);
   else{
    page=rulePage(p);
    if(page!=null)ruleReads++;
    else{zeroReads++;return ZERO;}
   }
  }
  putL1(p,page);return page;
 }
 byte[] rulePage(BigInteger p){
  BigInteger firstElem=p.shiftLeft(10); // 1024 u32 per page
  for(Rule rule:rules){
   BigInteger rel=firstElem.subtract(rule.startElem);
   if(rel.signum()<-1024||rel.compareTo(BigInteger.valueOf(rule.count))>=0)continue;
   byte[] page=new byte[PAGE];boolean any=false;
   for(int i=0;i<1024;i++){
    long idx=rel.longValue()+i;
    if(idx<0||idx>=rule.count)continue;
    long v=(rule.a*idx+rule.b)&0xffffffffL;any=true;
    page[4*i]=(byte)v;page[4*i+1]=(byte)(v>>8);page[4*i+2]=(byte)(v>>16);page[4*i+3]=(byte)(v>>24);
   }
   if(any)return page;
  }
  return null;
 }
 public synchronized void registerRule(BigInteger startElem,long count,long a,long b){
  rules.add(new Rule(startElem,count,a,b));trim();
 }
 public synchronized void writePage(BigInteger p,byte[] page){
  if(page.length!=PAGE)throw new IllegalArgumentException("VHRX page");
  check(p.shiftLeft(12),PAGE);writes++;invalidate(p);
  BigInteger addr=p.shiftLeft(12);Region r=regionAt(addr);
  if(r!=null){
   if(!r.writable)throw new IllegalStateException("E_VHRX"+r.name);
   long off=addr.subtract(r.base).longValue();
   int n=(int)Math.min(PAGE,r.length-off);
   for(int i=n;i<PAGE;i++)if(page[i]!=0)
    throw new IllegalArgumentException("E_VHRX"+r.name);
   ByteBuffer view=r.backing.duplicate();
   view.position((int)off);view.put(page,0,n);
   return; // not L1-cached: direct backing writes must stay visible
  }
  if(Arrays.equals(page,ZERO)){table.remove(p);return;}
  String hash=sha(page);
  Rec canon=dedup.get(hash);
  if(canon!=null){dedupHits++;Rec rec=new Rec(4,null);rec.ref=canon;
   rec.depth=canon.depth;rec.hash=hash;table.put(p,rec);return;}
  Rec prev=table.get(p);
  Rec best=new Rec(0,page.clone());
  byte[] z=deflate(page);if(z.length<best.data.length)best=new Rec(1,z);
  int[] bits=new int[1];byte[] packed=tryBitpack(page,bits);
  if(packed!=null&&packed.length<best.data.length){best=new Rec(2,packed);best.bits=bits[0];}
  // Delta chains are capped: uncapped, every small rewrite of one page
  // (context journal per generation) added a level, making write decode
  // O(depth) and read recursion depth unbounded.
  if(prev!=null&&prev.depth<DELTA_DEPTH_CAP){
   byte[] base=decode(prev);String baseHash=sha(base);
   byte[] patch=deltaEncode(base,page);
   if(patch!=null&&patch.length<best.data.length){
    Rec baseRec=dedup.get(baseHash);
    if(baseRec==null){baseRec=prev;dedupPut(baseHash,prev);}
    best=new Rec(3,patch);best.ref=baseRec;best.depth=baseRec.depth+1;
   }
  }
  best.hash=hash;dedupPut(hash,best);table.put(p,best);
 }
 // ---- byte-granular API at BigInt addresses ----
 public synchronized byte[] read(BigInteger addr,int len){
  check(addr,len);byte[] out=new byte[len];int pos=0;
  while(pos<len){
   BigInteger cur=addr.add(BigInteger.valueOf(pos));
   int off=offsetOf(cur),take=Math.min(PAGE-off,len-pos);
   System.arraycopy(readPageRaw(pageOf(cur)),off,out,pos,take);pos+=take;
  }
  return out;
 }
 public synchronized void write(BigInteger addr,byte[] data){
  check(addr,data.length);int pos=0;
  while(pos<data.length){
   BigInteger cur=addr.add(BigInteger.valueOf(pos));
   int off=offsetOf(cur),take=Math.min(PAGE-off,data.length-pos);
   if(off==0&&take==PAGE)writePage(pageOf(cur),Arrays.copyOfRange(data,pos,pos+PAGE));
   else{
    byte[] page=readPageRaw(pageOf(cur)).clone();
    System.arraycopy(data,pos,page,off,take);writePage(pageOf(cur),page);
   }
   pos+=take;
  }
 }
 // ---- snapshot / journal ----
 public synchronized void snapshot(String name){snaps.put(name,new HashMap<>(table));}
 public synchronized void rollback(String name){
  HashMap<BigInteger,Rec> s=snaps.get(name);
  if(s==null)throw new IllegalArgumentException("E_VHRX");
  table.clear();table.putAll(s);trim();
 }
 public synchronized void setJournal(File f){journal=f;}
 // CRC covers address + length + data (v2). v1 journals (data-only CRC)
 // fail the first record check and are discarded on replay.
 static int journalCrc(byte[] ab,byte[] data){
  CRC32 crc=new CRC32();crc.update(ab);
  crc.update(data.length>>>24);crc.update(data.length>>>16);
  crc.update(data.length>>>8);crc.update(data.length);
  crc.update(data);return (int)crc.getValue();
 }
 public synchronized void journalWrite(BigInteger addr,byte[] data)throws IOException{
  write(addr,data);
  if(journal==null)return;
  if(journal.length()>256*1024){
   // Rotate instead of truncating: history survives one generation.
   File old=new File(journal.getPath()+".1");old.delete();
   journal.renameTo(old);
  }
  byte[] ab=addr.toByteArray();
  FileOutputStream fos=new FileOutputStream(journal,true);
  try(DataOutputStream o=new DataOutputStream(new BufferedOutputStream(fos))){
   o.writeBytes("VJRN");
   o.writeInt(ab.length);o.write(ab);o.writeInt(data.length);
   o.writeInt(journalCrc(ab,data));o.write(data);o.writeBytes("VEND");
   o.flush();fos.getFD().sync(); // survive power loss, not just process death
  }
 }
 public synchronized int replayJournal()throws IOException{
  if(journal==null)return 0;
  int applied=replayFile(new File(journal.getPath()+".1"));
  applied+=replayFile(journal);
  return applied;
 }
 int replayFile(File f)throws IOException{
  if(f==null||!f.isFile())return 0;
  int applied=0;
  try(DataInputStream in=new DataInputStream(new BufferedInputStream(
   new FileInputStream(f)))){
   while(true){
    byte[] magic=new byte[4];
    try{in.readFully(magic);}catch(EOFException e){break;}
    if(!Arrays.equals(magic,new byte[]{'V','J','R','N'}))break;
    try{
     int al=in.readInt();if(al<=0||al>64)break;
     byte[] ab=new byte[al];in.readFully(ab);
     int dl=in.readInt();if(dl<0||dl>1<<24)break;
     int crc=in.readInt();byte[] data=new byte[dl];in.readFully(data);
     byte[] end=new byte[4];in.readFully(end);
     if(!Arrays.equals(end,new byte[]{'V','E','N','D'}))break;
     if(journalCrc(ab,data)!=crc)break;
     BigInteger addr=new BigInteger(ab);
     if(addr.signum()<0||addr.add(BigInteger.valueOf(dl)).compareTo(logicalSize)>0)break;
     try{write(addr,data);}catch(RuntimeException e){break;}
     applied++;
    }catch(EOFException e){break;} // torn tail discarded
   }
  }
  return applied;
 }
 public synchronized long physicalBytes(){
  // Count every retained encoded page once: table + delta/xref refs +
  // dedup index + snapshots, plus cache arrays not aliasing a Rec.
  IdentityHashMap<Rec,Boolean> seen=new IdentityHashMap<>();
  IdentityHashMap<byte[],Boolean> arrays=new IdentityHashMap<>();
  long n=0;
  ArrayList<Rec> stack=new ArrayList<>();
  stack.addAll(table.values());stack.addAll(dedup.values());
  for(HashMap<BigInteger,Rec> snap:snaps.values())stack.addAll(snap.values());
  while(!stack.isEmpty()){
   Rec r=stack.remove(stack.size()-1);
   if(r==null||seen.put(r,Boolean.TRUE)!=null)continue;
   if(r.data!=null){n+=r.data.length;arrays.put(r.data,Boolean.TRUE);}
   if(r.ref!=null)stack.add(r.ref);
  }
  for(byte[] a:l1.values())if(arrays.put(a,Boolean.TRUE)==null)n+=a.length;
  for(byte[] a:l2.values())if(arrays.put(a,Boolean.TRUE)==null)n+=a.length;
  // Region backing (weights mmap / KV direct buffer) is owned and
  // counted by its owner, not here.
  return n;
 }
 public synchronized String status(){
  return "E_VHRX"+logicalSize+"E_VHRX"+table.size()
   +" L1 "+l1Used+"/"+l1Cap+" L2 "+l2Used+"/"+l2Cap
   +" hit "+l1Hits+"/"+l2Hits+" fault "+faults+" dedup "+dedupHits
   +" zero "+zeroReads+"E_VHRX"+regions.size();
 }
}
