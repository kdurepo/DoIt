package dev.doit.orbit;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
// Desktop smoke test: java dev.doit.orbit.Test model.bin model.tsv [prompt...]
// Native matrix lib is ARM; on desktop Q loads but step() needs the .so.
// Intent routing is the model's job (no Core.predict any more).
class Test {
 public static void main(String[] args)throws Exception{
  if(args.length<2){System.out.println("usage: Test model.bin model.tsv [prompt...]");return;}
  File bin=new File(args[0]);
  ByteBuffer b=new FileInputStream(bin).getChannel().map(FileChannel.MapMode.READ_ONLY,0,bin.length());
  Vhrx vhrx=new Vhrx(Vhrx.parseSize("2^256"),16*1024*1024,16*1024*1024);
  vhrx.mount("weights",Q.W_BASE,b,false);
  Q q=new Q(vhrx,b,new FileInputStream(args[1]),new FileInputStream("assets/bpe.bin"));
  System.out.println(q.status());
  for(int i=2;i<args.length;i++)q.ask(args[i],16,System.out::println);
 }
}
