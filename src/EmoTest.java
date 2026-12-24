package dev.doit.orbit;
// Emotion engine: mood vocabulary, parameter distinctness (faces
// actually differ), transition blending, blink/wink/saccade timing,
// hop physics phases.
public class EmoTest{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a){
  ok(Emo.moodOf("curious")==Emo.CURIOUS
   &&Emo.moodOf("excited")==Emo.EXCITED
   &&Emo.moodOf("focused")==Emo.THINK
   &&Emo.moodOf("whatever")==Emo.CALM
   &&Emo.moodOf(null)==Emo.CALM,"mood vocabulary + fallback");
  // faces differ where it matters
  ok(Emo.of(Emo.LISTEN).eyeH>Emo.of(Emo.CALM).eyeH,"listening eyes wider");
  ok(Emo.of(Emo.ALERT).eyeH<Emo.of(Emo.CALM).eyeH
   &&Emo.of(Emo.ALERT).brow>Emo.of(Emo.CALM).brow,"alert narrow+brow");
  ok(Emo.of(Emo.SLEEPY).eyeH<Emo.of(Emo.ALERT).eyeH,"sleepy droopiest");
  ok(Emo.of(Emo.EXCITED).hop>Emo.of(Emo.HAPPY).hop
   &&Emo.of(Emo.HAPPY).hop>Emo.of(Emo.CALM).hop,"hop energy ordering");
  boolean grok=true;
  for(int m=0;m<8;m++)if(Emo.of(m).mouth!=0||Emo.of(m).cheek!=0)grok=false;
  ok(grok,"Grok face: no mouth, no cheeks, capsule eyes only");
  ok(Emo.of(Emo.CURIOUS).lean!=0&&Emo.of(Emo.CURIOUS).gazeAmp
   >Emo.of(Emo.CALM).gazeAmp,"curious tilt+saccade range");
  // blending is continuous and endpoints exact
  Emo.P mid=Emo.blend(Emo.of(Emo.CALM),Emo.of(Emo.EXCITED),0.5f);
  ok(mid.eyeH>Emo.of(Emo.CALM).eyeH&&mid.eyeH<Emo.of(Emo.EXCITED).eyeH,
   "blend midpoint between faces");
  ok(Emo.blend(Emo.of(Emo.CALM),Emo.of(Emo.ALERT),0)==Emo.of(Emo.CALM)
   &&Emo.blend(Emo.of(Emo.CALM),Emo.of(Emo.ALERT),1)==Emo.of(Emo.ALERT),
   "blend endpoints exact");
  ok(Emo.smooth(0)==0&&Emo.smooth(1)==1&&Emo.smooth(.5f)==.5f,
   "smoothstep");
  // blink: closed somewhere in the cycle, open elsewhere
  boolean closed=false,open=false;
  for(long t=0;t<20000;t+=40){
   float b=Emo.blink(Emo.CALM,3,t);
   if(b>0.8)closed=true;if(b==0)open=true;
  }
  ok(closed&&open,"blink closes and opens");
  boolean winked=false;
  for(long t=0;t<60000;t+=60)if(Emo.wink(Emo.HAPPY,3,t)!=0)winked=true;
  ok(winked,"wink happens");
  ok(Emo.wink(Emo.ALERT,3,1000)==0,"no wink when alert");
  // saccade stays in range and moves
  float[] g1=Emo.saccade(3,100),g2=Emo.saccade(3,5000);
  ok(Math.abs(g1[0])<=1&&Math.abs(g1[1])<=1,"saccade in range");
  ok(g1[0]!=g2[0]||g1[1]!=g2[1],"saccade moves fixation");
  // hop physics: crouch -> airborne stretch -> landing squash
  ok(Emo.hopPhysics(0.09f)[1]<1,"anticipation crouch");
  ok(Emo.hopPhysics(0.45f)[0]>0.9&&Emo.hopPhysics(0.45f)[1]>1,
   "airborne lift+stretch");
  ok(Emo.hopPhysics(0.80f)[1]<1&&Emo.hopPhysics(0.80f)[0]==0,
   "landing squash");
  ok(Emo.hopPhysics(0.95f)[1]==1,"rest shape");
  System.out.println("EmoTest PASS "+n);
 }
}
