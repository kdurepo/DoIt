package dev.doit.orbit;
import java.io.*;
import java.math.BigInteger;
import java.nio.*;
import java.util.*;
public class VhrxTest{
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  Vhrx v=new Vhrx(Vhrx.parseSize("2^256"),64*1024,64*1024);
  ok(v.logicalSize.equals(BigInteger.ONE.shiftLeft(256)),"logical 2^256");
  ok(Vhrx.parseSize("1PB").equals(BigInteger.ONE.shiftLeft(50)),"parse 1PB");
  BigInteger top=BigInteger.ONE.shiftLeft(256).subtract(BigInteger.valueOf(4096));
  v.write(top,"data at 2^256".getBytes("UTF-8"));
  ok(new String(v.read(top,13),"UTF-8").equals("data at 2^256"),"write/read near 2^256");
  ok(v.read(BigInteger.valueOf(123456789),16)[0]==0,"unallocated reads zero, 0 bytes");
  // dedup: same page at two far addresses stored once
  byte[] page=new byte[4096];new Random(7).nextBytes(page);
  BigInteger b1=BigInteger.ONE.shiftLeft(128),b2=BigInteger.ONE.shiftLeft(160);
  v.write(b1,page);long phys1=v.physicalBytes();
  v.write(b2,page);
  ok(v.dedupHits>=1&&Arrays.equals(v.read(b2,4096),page),"sha256 dedup xref");
  System.out.println("physical after dup page: "+phys1+" -> "+v.physicalBytes());
  // bitpack bounded u32 page
  byte[] small=new byte[4096];
  for(int i=0;i<1024;i++)small[4*i]=(byte)(i%16);
  v.write(BigInteger.ONE.shiftLeft(192),small);
  ok(Arrays.equals(v.read(BigInteger.ONE.shiftLeft(192),4096),small),"bigint bitpack roundtrip");
  // delta: small change to a page
  byte[] p2=page.clone();p2[100]^=1;
  v.write(b1,p2);
  ok(Arrays.equals(v.read(b1,4096),p2),"delta/raw rewrite roundtrip");
  // procedural rule L5: X_i = 3i+7, huge range, no storage
  v.registerRule(BigInteger.valueOf(1000000),10000000000L,3,7);
  byte[] rp=v.read(BigInteger.valueOf(1000000L*4),16);
  int v0=(rp[0]&255)|(rp[1]&255)<<8|(rp[2]&255)<<16|(rp[3]&255)<<24;
  ok(v0==7&&v.ruleReads>0,"procedural rule page");
  // region mount: weights-like backing at 2^128+offset, fault through tiers
  ByteBuffer backing=ByteBuffer.allocateDirect(8192).order(ByteOrder.LITTLE_ENDIAN);
  backing.put(0,(byte)42);backing.put(5000,(byte)43);
  Vhrx v2=new Vhrx(Vhrx.parseSize("2^256"),8192,8192);
  v2.mount("weights",BigInteger.ONE.shiftLeft(128),backing,false);
  ok(v2.read(BigInteger.ONE.shiftLeft(128),1)[0]==42,"region fault read");
  ok(v2.read(BigInteger.ONE.shiftLeft(128).add(BigInteger.valueOf(5000)),1)[0]==43,"region second page");
  boolean threw=false;
  try{v2.write(BigInteger.ONE.shiftLeft(128),new byte[4]);}catch(IllegalStateException e){threw=true;}
  ok(threw,"read-only region rejects write");
  ByteBuffer kv=v2.allocRam("kv",BigInteger.ONE.shiftLeft(160),16384);
  kv.putFloat(0,1.5f);
  ok(v2.read(BigInteger.ONE.shiftLeft(160),4)[0]==0,"kv ram region mapped");
  // snapshot / rollback COW
  v.snapshot("s1");
  v.write(b1,new byte[4096]);
  ok(v.read(b1,4096)[100]==0,"zero write deallocates");
  v.rollback("s1");
  ok(Arrays.equals(v.read(b1,4096),p2),"rollback restores page");
  // journal replay + torn tail
  File jf=File.createTempFile("vhrx",".journal");jf.delete();
  Vhrx v3=new Vhrx(Vhrx.parseSize("2^256"),16384,16384);v3.setJournal(jf);
  BigInteger ctx=BigInteger.ONE.shiftLeft(192);
  v3.journalWrite(ctx,"hello context".getBytes("UTF-8"));
  try(FileOutputStream o=new FileOutputStream(jf,true)){o.write(new byte[]{'V','J','R'});}
  Vhrx v4=new Vhrx(Vhrx.parseSize("2^256"),16384,16384);v4.setJournal(jf);
  ok(v4.replayJournal()==1,"journal replay, torn tail discarded");
  ok(new String(v4.read(ctx,13),"UTF-8").equals("hello context"),"journal content");
  jf.delete();
  // tier eviction bound
  Vhrx v5=new Vhrx(Vhrx.parseSize("2^256"),8192,8192);
  for(int i=0;i<40;i++){byte[] pg=new byte[4096];new Random(i).nextBytes(pg);
   v5.write(BigInteger.valueOf((long)i*4096),pg);}
  for(int i=0;i<40;i++)v5.read(BigInteger.valueOf((long)i*4096),4096);
  ok(v5.l1Used<=8192&&v5.l2Used<=8192,"L1/L2 bounded physical RAM");
  System.out.println(v.status());
  System.out.println(v5.status());
  System.out.println("VhrxTest PASS");
 }
}
