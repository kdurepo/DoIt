package dev.doit.orbit;
import static java.lang.Math.*;
import java.io.*;
import java.util.*;
// Medical 3D full body from real OBJ geometry: BodyParts3D 4.0
// (Database Center for Life Science, CC BY 4.0), vertex-cluster
// decimated into assets/body.bin by make_body_asset.py. Groups:
// skin, bone (153 parts incl. ribs/vertebrae), heart (atria walls +
// aorta/coronary), brain (hemispheres), organ. Reference anatomy;
// live pose drives orientation and joint markers. Light UI only.
public class Body {
 public interface Pen {
  void poly(float[] xy,int n,int color);
  default void dot(float x,float y,float r,int color){}
  default void seg(float x,float y,float u,float v,int color,float w){}
 }
 Pen pen; public double seat; public int layer=4; public double pulse;
 public boolean dark; // emergency black theme: same mesh, brighter glass
 public String focus=""; public double zoom=1;
 public float[] anchor;
 public double[] field; // normalized KCL node potentials per joint, null = no measured source
 // layer: 0 skin, 2 skeleton, 3 organs, 4 xray glass
 static final class Mesh{float[] v;int[] f;float[] n;double[] c;double[] lo,hi;}
 final HashMap<String,Mesh> meshes=new HashMap<>();
 public Body(Pen p){pen=p;}
 public boolean loaded(){return !meshes.isEmpty();}
 public int tris(){int n=0;for(Mesh m:meshes.values())n+=m.f.length/3;return n;}
 public void load(InputStream in)throws IOException{
  DataInputStream d=new DataInputStream(new BufferedInputStream(in));
  byte[] magic=new byte[5];d.readFully(magic);
  if(!"BP3D1".equals(new String(magic,"UTF-8")))throw new IOException("body asset");
  while(d.available()>0){
   int nl=d.readUnsignedByte();
   int vc=Integer.reverseBytes(d.readInt()),fc=Integer.reverseBytes(d.readInt());
   byte[] nb=new byte[nl];d.readFully(nb);
   Mesh m=new Mesh();m.v=new float[vc*3];m.f=new int[fc*3];
   for(int i=0;i<m.v.length;i++)m.v[i]=Float.intBitsToFloat(Integer.reverseBytes(d.readInt()));
   for(int i=0;i<m.f.length;i++)m.f[i]=Integer.reverseBytes(d.readInt());
   finish(m);
   meshes.put(new String(nb,"UTF-8"),m);
  }
 }
 // Area-weighted vertex normals (smooth anatomy shading, not flat
 // facets), oriented away from the group centroid because the
 // decimated OBJ winding is inconsistent; plus the real centroid
 // and bounds the focus points are derived from (1.8.58).
 static void finish(Mesh m){
  int nv=m.v.length/3;
  m.n=new float[m.v.length];m.c=new double[3];
  m.lo=new double[]{1e9,1e9,1e9};m.hi=new double[]{-1e9,-1e9,-1e9};
  for(int i=0;i<nv;i++)for(int a=0;a<3;a++){
   double x=m.v[i*3+a];m.c[a]+=x;
   m.lo[a]=min(m.lo[a],x);m.hi[a]=max(m.hi[a],x);}
  for(int a=0;a<3;a++)m.c[a]/=max(1,nv);
  for(int f=0;f<m.f.length;f+=3){
   int a=m.f[f],b=m.f[f+1],cc=m.f[f+2];
   double ux=m.v[b*3]-m.v[a*3],uy=m.v[b*3+1]-m.v[a*3+1],
    uz=m.v[b*3+2]-m.v[a*3+2];
   double wx=m.v[cc*3]-m.v[a*3],wy=m.v[cc*3+1]-m.v[a*3+1],
    wz=m.v[cc*3+2]-m.v[a*3+2];
   double nx=uy*wz-uz*wy,ny=uz*wx-ux*wz,nz=ux*wy-uy*wx;
   // orient the face away from the group centroid (outward)
   double gx=(m.v[a*3]+m.v[b*3]+m.v[cc*3])/3-m.c[0];
   double gy=(m.v[a*3+1]+m.v[b*3+1]+m.v[cc*3+1])/3-m.c[1];
   double gz=(m.v[a*3+2]+m.v[b*3+2]+m.v[cc*3+2])/3-m.c[2];
   if(nx*gx+ny*gy+nz*gz<0){nx=-nx;ny=-ny;nz=-nz;}
   for(int idx:new int[]{a,b,cc}){
    m.n[idx*3]+=nx;m.n[idx*3+1]+=ny;m.n[idx*3+2]+=nz;}
  }
  for(int i=0;i<nv;i++){
   double l=sqrt((double)m.n[i*3]*m.n[i*3]
    +(double)m.n[i*3+1]*m.n[i*3+1]+(double)m.n[i*3+2]*m.n[i*3+2]);
   if(l<1e-9){m.n[i*3+2]=1;continue;}
   m.n[i*3]/=l;m.n[i*3+1]/=l;m.n[i*3+2]/=l;}
 }
 // Centroid of the real vertices of one group inside a y band
 // (and optional x sign): focus points measured from the mesh
 // itself, never hand-placed coordinates.
 double[] band(String group,double y0,double y1,int xSign){
  Mesh m=meshes.get(group);if(m==null)return null;
  double[] c=new double[3];int n=0;
  for(int i=0;i<m.v.length/3;i++){
   double x=m.v[i*3],y=m.v[i*3+1],z=m.v[i*3+2];
   if(y<y0||y>y1)continue;
   if(xSign>0&&x<=0)continue;
   if(xSign<0&&x>=0)continue;
   c[0]+=x;c[1]+=y;c[2]+=z;n++;
  }
  if(n==0)return null;
  for(int a=0;a<3;a++)c[a]/=n;
  return c;
 }
 double[] centroid(String group){
  Mesh m=meshes.get(group);
  return m==null?null:m.c.clone();
 }
 double[][] joints(double lift,double swing,double stride,boolean left){
  double[][] J=new double[12][3];
  for(int i=0;i<2;i++){
   int s=i==0?-1:1;boolean active=(s==1)==left;
   double elev=active?lift:-1.43-.45*s*stride+seat*.65;
   double dir=active?swing:-s*.15;
   double cx=sin(dir),cz=cos(dir),h=cos(elev);
   double g=max(0,elev+.25)*.72;
   J[i*3]=new double[]{11*s,144,0};
   J[i*3+1]=new double[]{13*s+27*sin(g)*cx*.55,147-27*cos(g),27*sin(g)*cz*.8};
   J[i*3+2]=new double[]{J[i*3+1][0]+24*h*cx*.45,J[i*3+1][1]+24*sin(elev),
    J[i*3+1][2]+24*h*cz*.8};
   double hipY=93-seat*16;
   J[6+i*3]=new double[]{9.5*s,hipY,0};
   J[7+i*3]=new double[]{10.5*s,hipY-44*cos(seat*1.35+s*stride*.45),
    44*sin(seat*1.35+s*stride*.45)};
   J[8+i*3]=new double[]{11*s,max(7,J[7+i*3][1]-42+6*abs(stride)),
    J[7+i*3][2]+8*s*stride-5*abs(stride)-seat*30};
  }
  return J;
 }
 double[] focusPoint(double[][] J){
  // Measured from body.bin vertices (1.8.58): heart/brain are
  // their own groups; lungs/pelvis/shoulder/knee are centroids
  // of the real organ/bone vertices in that anatomical band.
  if("heart".equals(focus))return centroid("heart");
  if("brain".equals(focus))return centroid("brain");
  if("lungs".equals(focus)){
   double[] c=band("organ",118,140,0);
   return c!=null?c:centroid("organ");}
  if("pelvis".equals(focus)){
   double[] c=band("bone",84,102,0);
   return c!=null?c:J[6];}
  if("knee".equals(focus)){
   double[] c=band("bone",40,58,1);
   return c!=null?c:J[7];}
  if("shoulder".equals(focus)){
   double[] c=band("bone",138,150,1);
   return c!=null?c:J[0];}
  return null;
 }
 // {group, color, alpha, specular} drawn back-to-front by painter sort
 Object[][] layerGroups(){
  if(layer==0)return new Object[][]{{"skin",0xFFE6BFA6,255,.30}};
  if(layer==2)return new Object[][]{{"bone",0xFFE7DCC4,255,.18}};
  if(layer==3)return new Object[][]{
   {"brain",0xFFF0A8A8,255,.45},{"organ",0xFFE08C7C,255,.42},
   {"heart",0xFFC0272D,255,.55},{"skin",0xFFD8C9B8,36,.5}};
  // xray glass: pale skeleton + red heart inside a translucent
  // blue skin shell. On the emergency black theme the same glass
  // is brighter so anatomy stays readable at minimum brightness.
  if(dark)return new Object[][]{
   {"bone",0xFFB9D2E8,245,.30},{"heart",0xFFE5484D,255,.55},
   {"skin",0xFF5EA8E0,64,.85}};
  return new Object[][]{
   {"bone",0xFF6E97B8,238,.25},{"heart",0xFFC0272D,255,.55},
   {"skin",0xFF3E84BE,74,.85}};
 }
 public void draw(double yaw,double pitch,double lift,double swing,double stride,boolean left){
  if(meshes.isEmpty())return;
  double[][] J=joints(lift,swing,stride,left);
  double ca=cos(yaw),sa=sin(yaw),cb=cos(pitch),sb=sin(pitch);
  double zm=max(1,min(3.4,zoom));
  double[] fp=focusPoint(J);
  double fcx=0,fcy=0;
  if(fp!=null&&zm>1){
   double fx=fp[0],fy=fp[1]-82,fz=fp[2];
   double fx1=fx*ca+fz*sa,fz1=fz*ca-fx*sa;
   double k=520/(520-fz1);fcx=fx1*k;fcy=-(fy*cb-fz1*sb)*k;
  }
  double lx=-.45,ly=.75,lz=.85,ll=sqrt(lx*lx+ly*ly+lz*lz);lx/=ll;ly/=ll;lz/=ll;
  float[] xy=new float[6];
  // One global painter sort across every layer group (1.8.58):
  // organs, bone and the translucent skin shell interleave by
  // real depth instead of drawing group-by-group, and shading
  // uses the smooth vertex normals rotated with the model.
  final class Tri{Mesh m;int f,col,alpha;double spec,depth;
   double[] sx,sy,rx,ry,rz;}
  ArrayList<Tri> tris=new ArrayList<>();
  for(Object[] g:layerGroups()){
   Mesh m=meshes.get((String)g[0]);if(m==null)continue;
   int nv=m.v.length/3,nf=m.f.length/3;
   double[] sx=new double[nv],sy=new double[nv],sz=new double[nv];
   double[] rx=new double[nv],ry=new double[nv],rz=new double[nv];
   double beat="heart".equals(g[0])?1+.05*pulse:1;
   double[] hc=centroid("heart");
   for(int i=0;i<nv;i++){
    double x=m.v[i*3],y=m.v[i*3+1]-82,z=m.v[i*3+2];
    if(beat!=1&&hc!=null){
     x=hc[0]+(x-hc[0])*beat;
     y=(hc[1]-82)+(y-(hc[1]-82))*beat;
     z=hc[2]+(z-hc[2])*beat;}
    double x1=x*ca+z*sa,z1=z*ca-x*sa;
    double y1=y*cb-z1*sb,z2=y*sb+z1*cb;
    double k=520/(520-z2);
    sx[i]=(x1*k-fcx)*zm;sy[i]=(-y1*k-fcy)*zm;sz[i]=z2;
    // rotate the smooth normal the same way (no translation)
    double nx=m.n[i*3],ny=m.n[i*3+1],nz=m.n[i*3+2];
    double nx1=nx*ca+nz*sa,nz1=nz*ca-nx*sa;
    rx[i]=nx1;ry[i]=ny*cb-nz1*sb;rz[i]=ny*sb+nz1*cb;
   }
   for(int f=0;f<nf;f++){
    Tri t=new Tri();t.m=m;t.f=f*3;
    t.col=(Integer)g[1];t.alpha=(Integer)g[2];
    t.spec=(Double)g[3];
    t.sx=sx;t.sy=sy;t.rx=rx;t.ry=ry;t.rz=rz;
    t.depth=(sz[m.f[f*3]]+sz[m.f[f*3+1]]+sz[m.f[f*3+2]])/3;
    tris.add(t);
   }
  }
  tris.sort((a,b)->Double.compare(a.depth,b.depth));
  for(Tri t:tris){
   int a=t.m.f[t.f],b=t.m.f[t.f+1],cc=t.m.f[t.f+2];
   double nx=(t.rx[a]+t.rx[b]+t.rx[cc])/3;
   double ny=(t.ry[a]+t.ry[b]+t.ry[cc])/3;
   double nz=(t.rz[a]+t.rz[b]+t.rz[cc])/3;
   double nl=sqrt(nx*nx+ny*ny+nz*nz);if(nl<1e-9)continue;
   nx/=nl;ny/=nl;nz/=nl;
   double diff=max(0,nx*lx+ny*ly+nz*lz);
   double hx=lx,hy=ly,hz=lz+1,hl=sqrt(hx*hx+hy*hy+hz*hz);
   double sp=t.spec*pow(max(0,(nx*hx+ny*hy+nz*hz)/hl),26);
   double rim=.08*pow(1-abs(nz),2);
   double shade=.55+.5*diff;
   int col=t.col;
   int r=min(255,(int)(((col>>16)&255)*shade+sp*255+rim*255));
   int gg=min(255,(int)(((col>>8)&255)*shade+sp*255+rim*255));
   int bl=min(255,(int)((col&255)*shade+sp*255+rim*255));
   xy[0]=(float)t.sx[a];xy[1]=(float)t.sy[a];
   xy[2]=(float)t.sx[b];xy[3]=(float)t.sy[b];
   xy[4]=(float)t.sx[cc];xy[5]=(float)t.sy[cc];
   pen.poly(xy,3,(t.alpha<<24)|(r<<16)|(gg<<8)|bl);
  }
  anchor=null;
  if(layer==4){
   int ji=0;
   for(double[] j:J){
    double x=j[0],y=j[1]-82,z=j[2];
    double x1=x*ca+z*sa,z1=z*ca-x*sa;
    double y1=y*cb-z1*sb;
    double k=520/(520-(y*sb+z1*cb));
    float mx=(float)((x1*k-fcx)*zm),my=(float)((-y1*k-fcy)*zm);
    double fv=field!=null&&ji<field.length?Math.abs(field[ji]):0;ji++;
    // Joint glow = virtual-field magnitude at that KCL node.
    pen.dot(mx,my,(float)(3.0+3.2*fv),fv>0.02?0x4DC0272D:0x553E8FC4);
    pen.dot(mx,my,(float)(1.4+1.2*fv),fv>0.02?0xFFC0272D:0xFF2E7FB8);
   }
  }
  if(fp!=null){
   double x=fp[0],y=fp[1]-82,z=fp[2];
   double x1=x*ca+z*sa,z1=z*ca-x*sa;
   double y1=y*cb-z1*sb;
   double k=520/(520-(y*sb+z1*cb));
   anchor=new float[]{(float)((x1*k-fcx)*zm),(float)((-y1*k-fcy)*zm)};
  }
 }
}
