package dev.doit.orbit;
import java.nio.charset.StandardCharsets;
import java.util.*;
// Minimal QR encoder (byte mode, ECC level M, versions 1..10) so the
// watch can show the gateway setup code as a scannable QR. Mask 0 is
// used unconditionally: decoders accept any mask whose format info
// matches, penalty optimisation only affects print aesthetics.
final class Qr{
 // {total codewords, ecc per block, blocks(group1 count,dc each),
 //  blocks(group2 count,dc each)} for ECC M, versions 1..10
 static final int[][] T={
  {26,10,1,16,0,0},{44,16,1,28,0,0},{70,26,1,44,0,0},
  {100,18,2,32,0,0},{134,24,2,43,0,0},{172,16,4,27,0,0},
  {196,18,4,31,0,0},{242,22,2,38,2,39},{292,22,3,36,2,37},
  {346,26,4,43,1,44}};
 static final int[] ALIGN={0,6,18,22,26,30,34,22,24,26,28};
 static final int[] REM={0,7,7,7,7,7,0,0,0,0,0};
 static boolean[][] encode(String text){
  byte[] data=text.getBytes(StandardCharsets.UTF_8);
  int version=0;
  for(int v=1;v<=10;v++){
   int dc=T[v-1][2]*T[v-1][3]+T[v-1][4]*T[v-1][5];
   int header=v<10?2:3; // mode+length bytes (approx, bits below)
   if(4+(v<10?8:16)+data.length*8<=dc*8){version=v;break;}
  }
  if(version==0)throw new IllegalArgumentException("E_QR_SIZE");
  int[] t=T[version-1];
  int dcTotal=t[2]*t[3]+t[4]*t[5];
  // bit stream
  ArrayList<Integer> bits=new ArrayList<>();
  put(bits,0b0100,4);
  put(bits,data.length,version<10?8:16);
  for(byte b:data)put(bits,b&0xff,8);
  int cap=dcTotal*8;
  put(bits,0,Math.min(4,cap-bits.size()));
  while(bits.size()%8!=0)bits.add(0);
  int[] dc=new int[dcTotal];
  for(int i=0;i<bits.size()/8;i++){
   int v=0;for(int j=0;j<8;j++)v=(v<<1)|bits.get(i*8+j);dc[i]=v;
  }
  for(int i=bits.size()/8,pad=0xec;i<dcTotal;i++,pad^=0xec^0x11)dc[i]=pad;
  // blocks + reed-solomon
  ArrayList<int[]> blocks=new ArrayList<>(),eccs=new ArrayList<>();
  int off=0;
  for(int g=0;g<2;g++){
   int count=g==0?t[2]:t[4],len=g==0?t[3]:t[5];
   for(int i=0;i<count;i++){
    int[] blk=Arrays.copyOfRange(dc,off,off+len);off+=len;
    blocks.add(blk);eccs.add(rs(blk,t[1]));
   }
  }
  ArrayList<Integer> cw=new ArrayList<>();
  int maxLen=0;for(int[] b:blocks)maxLen=Math.max(maxLen,b.length);
  for(int i=0;i<maxLen;i++)for(int[] b:blocks)if(i<b.length)cw.add(b[i]);
  for(int i=0;i<t[1];i++)for(int[] e:eccs)cw.add(e[i]);
  ArrayList<Integer> stream=new ArrayList<>();
  for(int v:cw)put(stream,v,8);
  for(int i=0;i<REM[version];i++)stream.add(0);
  return draw(version,stream);
 }
 static void put(ArrayList<Integer> bits,int val,int n){
  for(int i=n-1;i>=0;i--)bits.add((val>>i)&1);
 }
 // GF(256) with primitive 0x11d
 static final int[] EXP=new int[512],LOG=new int[256];
 static{
  int x=1;
  for(int i=0;i<255;i++){EXP[i]=x;LOG[x]=i;x<<=1;if(x>=256)x^=0x11d;}
  for(int i=255;i<512;i++)EXP[i]=EXP[i-255];
 }
 static int mul(int a,int b){
  return a==0||b==0?0:EXP[LOG[a]+LOG[b]];
 }
 static int[] rs(int[] data,int eccLen){
  // Generator prod_{i=0}^{eccLen-1} (x + alpha^i), coefficients
  // highest-degree first; remainder of data*x^eccLen divided by it.
  // (1.8.55: previous orientation produced invalid ECC syndromes.)
  int[] gen={1};
  for(int i=0;i<eccLen;i++){
   int[] ng=new int[gen.length+1];
   for(int j=0;j<gen.length;j++){
    ng[j]^=gen[j];
    ng[j+1]^=mul(gen[j],EXP[i]);
   }
   gen=ng;
  }
  int[] rem=new int[data.length+eccLen];
  System.arraycopy(data,0,rem,0,data.length);
  for(int i=0;i<data.length;i++){
   int factor=rem[i];
   if(factor==0)continue;
   for(int j=0;j<gen.length;j++)rem[i+j]^=mul(gen[j],factor);
  }
  return Arrays.copyOfRange(rem,data.length,rem.length);
 }
 static boolean[][] draw(int version,ArrayList<Integer> stream){
  int size=version*4+17;
  boolean[][] m=new boolean[size][size];
  boolean[][] fn=new boolean[size][size];
  finder(m,fn,0,0);finder(m,fn,size-7,0);finder(m,fn,0,size-7);
  for(int i=8;i<size-8;i++){
   set(m,fn,i,6,i%2==0);set(m,fn,6,i,i%2==0);
  }
  if(version>=2){
   int a=ALIGN[version];
   int[][] centers={{6,a},{a,6},{a,a},{6,size-7},{size-7,6},{a,size-7},
    {size-7,a}};
   // version 2..6: single alignment pattern; 7..10: grid minus corners
   if(version<=6)align(m,fn,a,a);
   else{
    int[] cs={6,ALIGN[version],size-7};
    for(int cy:cs)for(int cx:cs){
     if((cx==6&&cy==6)||(cx==6&&cy==size-7)||(cx==size-7&&cy==6))continue;
     align(m,fn,cx,cy);
    }
   }
  }
  // reserve format areas
  for(int i=0;i<9;i++){fn[8][i]=true;fn[i][8]=true;}
  for(int i=0;i<8;i++){fn[8][size-1-i]=true;fn[size-1-i][8]=true;}
  set(m,fn,8,size-8,true); // dark module
  if(version>=7){
   for(int i=0;i<6;i++)for(int j=0;j<3;j++){
    fn[size-11+j][i]=true;fn[i][size-11+j]=true;
   }
  }
  // data placement, mask 0: (r+c) even flips
  int idx=0;
  for(int col=size-1;col>=1;col-=2){
   if(col==6)col=5;
   for(int vert=0;vert<size;vert++){
    for(int j=0;j<2;j++){
     int x=col-j;
     boolean upward=((col+1)/2)%2==0;
     int y=upward?size-1-vert:vert;
     if(fn[y][x])continue;
     boolean bit=idx<stream.size()&&stream.get(idx)==1;
     idx++;
     if((x+y)%2==0)bit=!bit;
     m[y][x]=bit;
    }
   }
  }
  // format info: ECC M = 00, mask 0 -> data 00000, BCH(15,5)
  int fmt=formatBits(0);
  int[][] pos1={{8,0},{8,1},{8,2},{8,3},{8,4},{8,5},{8,7},{8,8},
   {7,8},{5,8},{4,8},{3,8},{2,8},{1,8},{0,8}};
  for(int i=0;i<15;i++){
   boolean bit=((fmt>>i)&1)==1;
   m[pos1[i][1]][pos1[i][0]]=bit;
  }
  for(int i=0;i<8;i++)m[8][size-1-i]=((fmt>>i)&1)==1;
  for(int i=8;i<15;i++)m[size-15+i][8]=((fmt>>i)&1)==1;
  m[size-8][8]=true;
  if(version>=7){
   int vbits=versionInfo(version);
   for(int i=0;i<18;i++){
    boolean bit=((vbits>>i)&1)==1;
    m[i/3][size-11+i%3]=bit;
    m[size-11+i%3][i/3]=bit;
   }
  }
  return m;
 }
 static int formatBits(int data5){
  int d=data5<<10,rem=d;
  for(int i=14;i>=10;i--)if(((rem>>i)&1)==1)rem^=0x537<<(i-10);
  return ((data5<<10)|rem)^0x5412;
 }
 static int versionInfo(int version){
  int rem=version;
  for(int i=0;i<12;i++)rem=(rem<<1)^(((rem>>11)&1)==1?0x1f25:0);
  return (version<<12)|(rem&0xfff);
 }
 static void set(boolean[][] m,boolean[][] fn,int x,int y,boolean v){
  if(x<0||y<0||x>=m.length||y>=m.length)return;
  m[y][x]=v;fn[y][x]=true;
 }
 static void finder(boolean[][] m,boolean[][] fn,int x0,int y0){
  for(int dy=-1;dy<8;dy++)for(int dx=-1;dx<8;dx++){
   int x=x0+dx,y=y0+dy;
   if(x<0||y<0||x>=m.length||y>=m.length)continue;
   boolean dark=(dx>=0&&dx<7&&(dy==0||dy==6))
    ||(dy>=0&&dy<7&&(dx==0||dx==6))
    ||(dx>=2&&dx<5&&dy>=2&&dy<5);
   set(m,fn,x,y,dark);
  }
 }
 static void align(boolean[][] m,boolean[][] fn,int cx,int cy){
  for(int dy=-2;dy<3;dy++)for(int dx=-2;dx<3;dx++)
   set(m,fn,cx+dx,cy+dy,Math.max(Math.abs(dx),Math.abs(dy))!=1);
 }
}
