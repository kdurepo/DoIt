package dev.doit.orbit;
import java.util.*;
// Generic interactive scene engine: the model declares bodies, fields,
// segments and a gesture; the app integrates the physics. This is the
// watch-catalog answer to a code widget (ChatGPT Apps SDK widgets run
// HTML/JS in an iframe; A2UI is declarative data with no code on the
// wire, so simulation power lives in a registered component instead).
// No named simulation, rule set or domain branch lives here: the same
// engine is a gravity toy, an orbit, a spring, a bouncing game board
// or a particle field depending only on what the model declares.
// Coordinates are normalised: x,y in [-1,1], y down, r in the same
// units, velocity units/second, acceleration units/second^2.
final class Scene{
 static final int MAXB=48,MAXF=16,MAXS=32;
 static final class Body{
  double x,y,vx,vy,r,m;boolean fixed;String color="",color2="",label="";
  double glow=0,ring=0;int bands=0;
  final ArrayDeque<double[]> trail=new ArrayDeque<>();
 }
 static final class Link{int a,b;double k,rest;String color="";}
 static final class Field{String kind="";double x,y,ax,ay,k,strength,soft;}
 static final class Seg{double x1,y1,x2,y2,rest;}
 final ArrayList<Body> bodies=new ArrayList<>();
 final ArrayList<Field> fields=new ArrayList<>();
 final ArrayList<Seg> segs=new ArrayList<>();
 final ArrayList<Link> links=new ArrayList<>();
 String bg="",bg2="";int stars=0;boolean grid=false,vectors=false;
 double mutual=0,timeScale=1;int trailLen=64;
 double rest=0.82,drag=0;boolean collide=true,trails=false,bounds=true;
 String gesture="impulse"; // impulse|attract|repel|spawn|drag|none
 double spawnR=0.07;String spawnColor="";
 long lastMs;double touchX,touchY;boolean touching;int dragIdx=-1;
 String key="";

 static double num(Object v,double fb){
  if(v instanceof Number){double d=((Number)v).doubleValue();
   return Double.isFinite(d)?d:fb;}
  if(v instanceof String)try{double d=Double.parseDouble((String)v);
   return Double.isFinite(d)?d:fb;}catch(Exception ignored){}
  return fb;
 }
 static boolean bool(Object v,boolean fb){
  if(v instanceof Boolean)return (Boolean)v;
  if(v instanceof String)return v.equals("true")||v.equals("1");
  if(v instanceof Number)return ((Number)v).doubleValue()!=0;
  return fb;
 }
 static double clamp(double v,double lo,double hi){
  return Math.max(lo,Math.min(hi,v));}

 // Parse a model declaration. Returns null when there is nothing to
 // simulate (no bodies and no spawn gesture): an empty shell is
 // pruned by the surface instead of drawn.
 static Scene parse(Map<String,Object> c,A2ui.Surface sf){
  Scene s=new Scene();
  s.rest=clamp(num(sf.resolve(c.get("restitution")),0.82),0,1);
  s.drag=clamp(num(sf.resolve(c.get("drag")),0),0,4);
  s.collide=bool(sf.resolve(c.get("collide")),true);
  s.trails=bool(sf.resolve(c.get("trails")),false);
  s.bounds=bool(sf.resolve(c.get("bounds")),true);
  String g=sf.resolveString(c.get("gesture")).trim().toLowerCase(Locale.ROOT);
  if(Arrays.asList("impulse","attract","repel","spawn","drag","none").contains(g))
   s.gesture=g;
  s.spawnR=clamp(num(sf.resolve(c.get("spawnR")),0.07),0.02,0.3);
  s.spawnColor=sf.resolveString(c.get("spawnColor")).trim();
  s.bg=sf.resolveString(c.get("bg")).trim();
  s.bg2=sf.resolveString(c.get("bg2")).trim();
  s.stars=(int)clamp(num(sf.resolve(c.get("stars")),0),0,240);
  s.grid=bool(sf.resolve(c.get("grid")),false);
  s.vectors=bool(sf.resolve(c.get("vectors")),false);
  s.mutual=clamp(num(sf.resolve(c.get("mutual")),0),0,4);
  s.timeScale=clamp(num(sf.resolve(c.get("timeScale")),1),0.05,6);
  s.trailLen=(int)clamp(num(sf.resolve(c.get("trailLen")),64),4,240);
  List<Object> bs=Json.arr(sf.resolve(c.get("bodies")));
  if(bs!=null)for(Object o:bs){
   if(s.bodies.size()>=MAXB)break;
   Map<String,Object> b=Json.obj(o);if(b==null)continue;
   Body bd=new Body();
   bd.x=clamp(num(b.get("x"),0),-1.2,1.2);bd.y=clamp(num(b.get("y"),0),-1.2,1.2);
   bd.vx=clamp(num(b.get("vx"),0),-4,4);bd.vy=clamp(num(b.get("vy"),0),-4,4);
   bd.r=clamp(num(b.get("r"),0.07),0.015,0.45);
   bd.m=clamp(num(b.get("m"),bd.r*bd.r*100),0.01,1000);
   bd.fixed=bool(b.get("fixed"),false);
   bd.color=Json.str(b.get("color"))==null?"":Json.str(b.get("color")).trim();
   bd.label=Json.str(b.get("label"))==null?"":Json.str(b.get("label")).trim();
   bd.color2=Json.str(b.get("color2"))==null?"":Json.str(b.get("color2")).trim();
   bd.glow=clamp(num(b.get("glow"),0),0,3);
   bd.ring=clamp(num(b.get("ring"),0),0,3);
   bd.bands=(int)clamp(num(b.get("bands"),0),0,12);
   s.bodies.add(bd);
  }
  List<Object> fs=Json.arr(sf.resolve(c.get("fields")));
  if(fs!=null)for(Object o:fs){
   if(s.fields.size()>=MAXF)break;
   Map<String,Object> f=Json.obj(o);if(f==null)continue;
   Field fd=new Field();
   fd.kind=Json.str(f.get("kind"))==null?"":Json.str(f.get("kind")).trim()
    .toLowerCase(Locale.ROOT);
   if(!Arrays.asList("uniform","point","spring","drag").contains(fd.kind))continue;
   fd.x=clamp(num(f.get("x"),0),-1.5,1.5);fd.y=clamp(num(f.get("y"),0),-1.5,1.5);
   fd.ax=clamp(num(f.get("ax"),0),-8,8);fd.ay=clamp(num(f.get("ay"),0),-8,8);
   fd.k=clamp(num(f.get("k"),0),-20,20);
   fd.strength=clamp(num(f.get("strength"),0),-8,8);
   fd.soft=clamp(num(f.get("soft"),0.08),0.01,0.6);
   s.fields.add(fd);
  }
  List<Object> ss=Json.arr(sf.resolve(c.get("segments")));
  if(ss!=null)for(Object o:ss){
   if(s.segs.size()>=MAXS)break;
   Map<String,Object> g2=Json.obj(o);if(g2==null)continue;
   Seg sg=new Seg();
   sg.x1=clamp(num(g2.get("x1"),0),-1.2,1.2);sg.y1=clamp(num(g2.get("y1"),0),-1.2,1.2);
   sg.x2=clamp(num(g2.get("x2"),0),-1.2,1.2);sg.y2=clamp(num(g2.get("y2"),0),-1.2,1.2);
   sg.rest=clamp(num(g2.get("restitution"),s.rest),0,1);
   s.segs.add(sg);
  }
  List<Object> ls=Json.arr(sf.resolve(c.get("links")));
  if(ls!=null)for(Object o:ls){
   if(s.links.size()>=96)break;
   Map<String,Object> l=Json.obj(o);if(l==null)continue;
   Link lk=new Link();
   lk.a=(int)num(l.get("a"),-1);lk.b=(int)num(l.get("b"),-1);
   if(lk.a<0||lk.b<0||lk.a>=s.bodies.size()||lk.b>=s.bodies.size()||lk.a==lk.b)continue;
   Body ba=s.bodies.get(lk.a),bb=s.bodies.get(lk.b);
   lk.k=clamp(num(l.get("k"),2),0,40);
   lk.rest=clamp(num(l.get("rest"),Math.hypot(bb.x-ba.x,bb.y-ba.y)),0,3);
   lk.color=Json.str(l.get("color"))==null?"":Json.str(l.get("color")).trim();
   s.links.add(lk);
  }
  if(s.bodies.isEmpty()&&!"spawn".equals(s.gesture))return null;
  s.key=Json.stringify(c);
  return s;
 }

 // Semi-implicit Euler with substeps; dt is real elapsed time capped
 // so a stalled frame cannot tunnel bodies through the walls.
 void step(long nowMs){
  if(lastMs==0){lastMs=nowMs;return;}
  double dt=Math.min(0.05,(nowMs-lastMs)/1000.0)*timeScale;lastMs=nowMs;
  if(dt<=0)return;
  int sub=Math.max(1,(int)Math.ceil(dt/0.004));
  double h=dt/sub;
  for(int i=0;i<sub;i++)integrate(h);
  if(trails)for(Body b:bodies){
   b.trail.addLast(new double[]{b.x,b.y});
   while(b.trail.size()>trailLen)b.trail.removeFirst();
  }
 }
 void integrate(double h){
  for(int bi2=0;bi2<bodies.size();bi2++){Body b=bodies.get(bi2);
   if(b.fixed)continue;
   double ax=0,ay=0;
   for(Field f:fields){
    switch(f.kind){
     case "uniform":ax+=f.ax;ay+=f.ay;break;
     case "point":{ // inverse-square well (strength<0 repels)
      double dx=f.x-b.x,dy=f.y-b.y;
      double d2=dx*dx+dy*dy+f.soft*f.soft;
      double s=f.strength/(d2*Math.sqrt(d2));
      ax+=dx*s;ay+=dy*s;break;}
     case "spring":ax+=f.k*(f.x-b.x);ay+=f.k*(f.y-b.y);break;
     case "drag":ax-=f.k*b.vx;ay-=f.k*b.vy;break;
    }
   }
   if(touching&&("attract".equals(gesture)||"repel".equals(gesture))){
    double dx=touchX-b.x,dy=touchY-b.y;
    double d=Math.max(0.05,Math.hypot(dx,dy));
    double s=("attract".equals(gesture)?2.2:-2.2)/d;
    ax+=dx/d*s;ay+=dy/d*s;
   }
   if(mutual>0)for(Body o:bodies){if(o==b)continue;
    double dx=o.x-b.x,dy=o.y-b.y,d2=dx*dx+dy*dy+0.0025;
    double f=mutual*o.m/(d2*Math.sqrt(d2));ax+=dx*f;ay+=dy*f;}
   for(Link lk:links){
    Body o=lk.a==bi2?bodies.get(lk.b):lk.b==bi2?bodies.get(lk.a):null;
    if(o==null)continue;
    double dx=o.x-b.x,dy=o.y-b.y,d=Math.max(1e-6,Math.hypot(dx,dy));
    double f=lk.k*(d-lk.rest)/Math.max(0.05,b.m);
    ax+=dx/d*f;ay+=dy/d*f;}
   ax-=drag*b.vx;ay-=drag*b.vy;
   b.vx=clamp(b.vx+ax*h,-5,5);b.vy=clamp(b.vy+ay*h,-5,5);
   if(b==dragBody()){b.x=touchX;b.y=touchY;continue;}
   b.x+=b.vx*h;b.y+=b.vy*h;
   if(bounds){
    if(b.x<-1+b.r){b.x=-1+b.r;b.vx=Math.abs(b.vx)*rest;}
    if(b.x>1-b.r){b.x=1-b.r;b.vx=-Math.abs(b.vx)*rest;}
    if(b.y<-1+b.r){b.y=-1+b.r;b.vy=Math.abs(b.vy)*rest;}
    if(b.y>1-b.r){b.y=1-b.r;b.vy=-Math.abs(b.vy)*rest;}
   }
   for(Seg sg:segs)hitSeg(b,sg);
  }
  if(collide)for(int i=0;i<bodies.size();i++)
   for(int j=i+1;j<bodies.size();j++)hitPair(bodies.get(i),bodies.get(j));
 }
 Body dragBody(){
  return dragIdx>=0&&dragIdx<bodies.size()?bodies.get(dragIdx):null;
 }
 void hitSeg(Body b,Seg sg){
  double dx=sg.x2-sg.x1,dy=sg.y2-sg.y1,len2=dx*dx+dy*dy;
  double t=len2<1e-9?0:clamp(((b.x-sg.x1)*dx+(b.y-sg.y1)*dy)/len2,0,1);
  double px=sg.x1+t*dx,py=sg.y1+t*dy;
  double nx=b.x-px,ny=b.y-py,d=Math.hypot(nx,ny);
  if(d>=b.r||d<1e-9)return;
  nx/=d;ny/=d;b.x=px+nx*b.r;b.y=py+ny*b.r;
  double vn=b.vx*nx+b.vy*ny;
  if(vn<0){b.vx-=(1+sg.rest)*vn*nx;b.vy-=(1+sg.rest)*vn*ny;}
 }
 void hitPair(Body a,Body b){
  double dx=b.x-a.x,dy=b.y-a.y,rr=a.r+b.r,d2=dx*dx+dy*dy;
  if(d2>=rr*rr||d2<1e-12)return;
  double d=Math.sqrt(d2),nx=dx/d,ny=dy/d,overlap=rr-d;
  double ima=a.fixed?0:1/a.m,imb=b.fixed?0:1/b.m,im=ima+imb;
  if(im<=0)return;
  a.x-=nx*overlap*ima/im;a.y-=ny*overlap*ima/im;
  b.x+=nx*overlap*imb/im;b.y+=ny*overlap*imb/im;
  double vn=(b.vx-a.vx)*nx+(b.vy-a.vy)*ny;
  if(vn>=0)return;
  double j=-(1+rest)*vn/im;
  a.vx-=j*nx*ima;a.vy-=j*ny*ima;
  b.vx+=j*nx*imb;b.vy+=j*ny*imb;
 }
 // Gesture entry points, normalised coords. Swipe = throw the
 // nearest body (or every body when the swipe starts far from all).
 void swipe(double x0,double y0,double x1,double y1,double seconds){
  if(!"impulse".equals(gesture))return;
  double vx=clamp((x1-x0)/Math.max(0.05,seconds)*0.55,-4,4);
  double vy=clamp((y1-y0)/Math.max(0.05,seconds)*0.55,-4,4);
  Body near=null;double best=1e9;
  for(Body b:bodies){if(b.fixed)continue;
   double d=Math.hypot(b.x-x0,b.y-y0);if(d<best){best=d;near=b;}}
  if(near!=null&&best<0.55){near.vx=vx;near.vy=vy;}
  else for(Body b:bodies)if(!b.fixed){b.vx+=vx*0.6;b.vy+=vy*0.6;}
 }
 void tap(double x,double y){
  if("spawn".equals(gesture)&&bodies.size()<MAXB){
   Body b=new Body();b.x=clamp(x,-1,1);b.y=clamp(y,-1,1);
   b.r=spawnR;b.m=spawnR*spawnR*100;b.color=spawnColor;
   bodies.add(b);
  }
 }
 void touch(double x,double y,boolean down){
  touchX=x;touchY=y;touching=down;
  if(down&&"drag".equals(gesture)){
   dragIdx=-1;double best=1e9;
   for(int i=0;i<bodies.size();i++){Body b=bodies.get(i);if(b.fixed)continue;
    double d=Math.hypot(b.x-x,b.y-y);
    if(d<best&&d<b.r+0.18){best=d;dragIdx=i;}}
  }
  if(!down&&dragIdx>=0){
   Body b=dragBody();
   if(b!=null){ /* release keeps the velocity set by move() */ }
   dragIdx=-1;
  }
 }
 void move(double x,double y,double vx,double vy){
  touchX=x;touchY=y;
  Body b=dragBody();
  if(b!=null){b.vx=clamp(vx,-4,4);b.vy=clamp(vy,-4,4);}
 }
 double energy(){
  double e=0;for(Body b:bodies)e+=0.5*b.m*(b.vx*b.vx+b.vy*b.vy);
  return e;
 }
}
