package dev.doit.orbit;
import java.math.BigInteger;
import java.util.*;
// Release gate (1.8.41): resource governor sheds background load
// under pressure while the foreground keeps its slice, and VHRX
// sparse space holds working data far beyond physical RAM size
// declarations. Physical capacity itself is not claimed to grow.
public class ReleaseTest{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  Governor.Plan calm=Governor.plan(90,300,0.3);
  ok(calm.pressure<0.1&&calm.maxParallel==4&&!calm.deferBackground,
   "calm: full lanes "+calm.report());
  Governor.Plan hot=Governor.plan(90,480,0.3);
  ok(hot.maxParallel==1&&hot.deferBackground&&hot.frameMs>calm.frameMs,
   "heat: lanes narrow, background defers "+hot.report());
  Governor.Plan low=Governor.plan(10,300,0.3);
  ok(low.maxParallel<=2&&low.spillBytes<calm.spillBytes,
   "low battery: spill earlier "+low.report());
  Governor.Plan heap=Governor.plan(90,300,0.95);
  ok(heap.pressure>0.66&&heap.maxParallel==1,
   "heap pressure: single lane "+heap.report());
  String big="x".repeat(20000);
  String view=Governor.spillView(big,2000,"page 1");
  ok(view.length()<2200&&view.contains("spilled 20000"),
   "spill view bounds prompt size");
  ok(Governor.spillView("small",2000,"p").equals("small"),
   "small data untouched");

  // VHRX: 2^256 logical space, sparse pages at astronomical
  // addresses, physical bytes stay bounded by what was written.
  Vhrx v=new Vhrx(Vhrx.parseSize("2^256"),64*1024,64*1024);
  byte[] payload="gateway context".getBytes("UTF-8");
  BigInteger far=BigInteger.ONE.shiftLeft(200);
  v.write(far,payload);
  ok(Arrays.equals(v.read(far,payload.length),payload),
   "write/read at 2^200");
  ok(v.physicalBytes()<1024*1024,
   "physical bounded: "+v.physicalBytes()+" bytes for 2^256 space");
  ok(v.read(BigInteger.ONE.shiftLeft(255),8)[0]==0,
   "unallocated far page reads zero at no cost");
  // journal spill round trip (the Main.spillReport path)
  java.io.File jf=java.io.File.createTempFile("spill",".journal");
  jf.delete();
  Vhrx v2=new Vhrx(Vhrx.parseSize("2^256"),64*1024,64*1024);
  v2.setJournal(jf);
  String report="y".repeat(50000);
  v2.journalWrite(BigInteger.ONE.shiftLeft(24),report.getBytes("UTF-8"));
  Vhrx v3=new Vhrx(Vhrx.parseSize("2^256"),64*1024,64*1024);
  v3.setJournal(jf);
  ok(v3.replayJournal()==1,"journal replay 1 record");
  ok(new String(v3.read(BigInteger.ONE.shiftLeft(24),50000),"UTF-8")
   .equals(report),"spilled report survives restart via journal");
  jf.delete();new java.io.File(jf.getPath()+".1").delete();
  System.out.println("ReleaseTest PASS "+n);
 }
}
