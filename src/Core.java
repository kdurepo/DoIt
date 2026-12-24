package dev.doit.orbit;
import java.io.*;
public class Core {
 // VHRX motion-record ring only. Intent routing is the model's job
 // (tool contract in Main.dynScreen); no keyword classifier lives here.
 public static void store(File file,long n,float x,float y,float m)throws IOException{
  try(RandomAccessFile f=new RandomAccessFile(file,"rw")){
   f.seek(16+Math.floorMod(n,4096L)*24);f.writeLong(System.currentTimeMillis());f.writeFloat(x);f.writeFloat(y);f.writeFloat(m);f.writeInt((int)n);
   f.seek(0);f.writeLong(0x5648525800000001L);f.writeLong(n+1);
  }
 }
 // Same VHRX ring format as store(), one file open for a whole page of records.
 public static void storeBatch(File file,long[] idx,float[] xyz,int n)throws IOException{
  try(RandomAccessFile f=new RandomAccessFile(file,"rw")){
   for(int i=0;i<n;i++){
    f.seek(16+Math.floorMod(idx[i],4096L)*24);
    f.writeLong(System.currentTimeMillis());f.writeFloat(xyz[i*3]);f.writeFloat(xyz[i*3+1]);f.writeFloat(xyz[i*3+2]);f.writeInt((int)idx[i]);
   }
   f.seek(0);f.writeLong(0x5648525800000001L);f.writeLong(idx[n-1]+1);
  }
 }
 public static long count(File file){
  try(DataInputStream f=new DataInputStream(new FileInputStream(file))){return f.readLong()==0x5648525800000001L?Math.max(0,f.readLong()):0;}catch(IOException e){return 0;}
 }
}
