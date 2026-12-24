package dev.doit.orbit;
// Character emotion engine: Grok Bot style expression from capsule
// eyes, brows (per-eye tilt), breath, hop physics and gaze only --
// no mouth, no cheeks, flat vivid blob. Parameterised per mood and
// blended on transitions, so a
// mood change reads as a face changing, not a sprite swap. Pure
// logic: the renderer only draws what these parameters say. Mood
// names are the A2UI Jelly/Bots vocabulary; unknown names are calm.
final class Emo{
 static final int CALM=0,LISTEN=1,THINK=2,HAPPY=3,ALERT=4,SLEEPY=5,
  CURIOUS=6,EXCITED=7;
 static final String[] NAMES={"calm","listening","thinking","happy",
  "alert","sleepy","curious","excited"};
 static int moodOf(String name){
  if(name==null)return CALM;
  for(int i=0;i<NAMES.length;i++)if(NAMES[i].equals(name))return i;
  if(name.equals("focused"))return THINK;
  if(name.equals("concerned"))return ALERT;
  return CALM;
 }
 // Per-mood face/body parameters. eyeH/eyeW in blob units (s=1),
 // tilt = eye capsule rotation, brow = extra inward tilt per eye
 // (alert narrows, happy opens), gazeAmp = idle glance range,
 // blinkMs = blink period, breathHz/amp, hop = hop amplitude,
 // cheek/mouth stay 0 (Grok Bot face = capsule eyes only; fields
 // remain so the blend shape is stable), lean = body tilt degrees.
 static final class P{
  float eyeH,eyeW,tilt,brow,gazeAmp,breathHz,breathAmp,hop,cheek,lean;
  int blinkMs,mouth;
  P(float eyeH,float eyeW,float tilt,float brow,float gazeAmp,
    int blinkMs,float breathHz,float breathAmp,float hop,
    float cheek,int mouth,float lean){
   this.eyeH=eyeH;this.eyeW=eyeW;this.tilt=tilt;this.brow=brow;
   this.gazeAmp=gazeAmp;this.blinkMs=blinkMs;this.breathHz=breathHz;
   this.breathAmp=breathAmp;this.hop=hop;this.cheek=cheek;
   this.mouth=mouth;this.lean=lean;
  }
 }
 static final P[] TABLE={
  // calm: soft eyes, wandering gaze, slow breath
  new P(30,16,-11,0,7,3400,0.5f,0.032f,0.15f,0f,0,0),
  // listening: wide eyes, gaze locked, lean in
  new P(36,16,-7,2,2,4200,0.75f,0.022f,0f,0f,0,2),
  // thinking: eyes up and narrowed, slow blink, no hop
  new P(23,15,-5,3,3,4600,0.42f,0.025f,0f,0f,0,-2),
  // happy: tall eyes, bouncing
  new P(32,16,-13,-3,5,3000,0.85f,0.04f,0.8f,0f,0,0),
  // alert: narrow angled eyes, fast breath, tense lean
  new P(17,17,-26,12,1,5200,1.4f,0.02f,0f,0f,0,3),
  // sleepy: drooping eyes, long slow breath, head nod
  new P(11,16,-9,-2,3,2400,0.28f,0.045f,0f,0f,0,4),
  // curious: one-eye-wider handled in renderer, head tilt, saccades
  new P(33,16,-10,2,9,3200,0.65f,0.03f,0.25f,0f,0,6),
  // excited: biggest eyes, big hops
  new P(37,17,-15,-4,6,2600,1.1f,0.045f,1.3f,0f,0,0),
 };
 static P of(int mood){return TABLE[Math.max(0,Math.min(7,mood))];}
 // Blend two mood parameter sets (k 0..1, smoothstepped by caller).
 static P blend(P a,P b,float k){
  if(k<=0)return a;if(k>=1)return b;
  return new P(
   a.eyeH+(b.eyeH-a.eyeH)*k, a.eyeW+(b.eyeW-a.eyeW)*k,
   a.tilt+(b.tilt-a.tilt)*k, a.brow+(b.brow-a.brow)*k,
   a.gazeAmp+(b.gazeAmp-a.gazeAmp)*k,
   (int)(a.blinkMs+(b.blinkMs-a.blinkMs)*k),
   a.breathHz+(b.breathHz-a.breathHz)*k,
   a.breathAmp+(b.breathAmp-a.breathAmp)*k,
   a.hop+(b.hop-a.hop)*k, a.cheek+(b.cheek-a.cheek)*k,
   k<0.5?a.mouth:b.mouth, a.lean+(b.lean-a.lean)*k);
 }
 static float smooth(float k){
  k=Math.max(0,Math.min(1,k));return k*k*(3-2*k);
 }
 // Blink phase 0..1 (1 = fully closed). Double-blink every ~4th
 // cycle, longer closure when sleepy. Seeded per character.
 static float blink(int mood,int seed,long nowMs){
  P p=of(mood);
  long cycle=(nowMs+seed*370L)%p.blinkMs;
  long idx=(nowMs+seed*370L)/p.blinkMs;
  float close=mood==SLEEPY?420:130;
  float v=blinkPulse(cycle,close);
  if(idx%4==3)v=Math.max(v,blinkPulse(cycle-260,close));
  return v;
 }
 static float blinkPulse(long t,float width){
  if(t<0||t>width)return 0;
  float k=t/width;
  return (float)Math.sin(k*Math.PI);
 }
 // Wink: one eye closes on a slow seeded cycle, calm/happy/curious
 // only. Returns which side (-1 left, 1 right, 0 none) + strength
 // packed as side*strength.
 static float wink(int mood,int seed,long nowMs){
  if(mood!=CALM&&mood!=HAPPY&&mood!=CURIOUS)return 0;
  long period=9100L+seed*613L;
  long t=(nowMs+seed*1717L)%period;
  if(t>320)return 0;
  float side=((nowMs+seed*1717L)/period)%2==0?-1:1;
  return side*(float)Math.sin(t/320.0*Math.PI);
 }
 // Saccade gaze target: steps to a new seeded offset every ~1.7s
 // instead of drifting, like a real eye. Returns {x,y} in -1..1.
 static float[] saccade(int seed,long nowMs){
  long slot=nowMs/1700L;
  long h=(slot+1)*2654435761L^(seed*40503L);
  h^=h>>>13;h*=0x5bd1e995L;h^=h>>>15;
  float x=((h&1023)/511.5f)-1f;
  float y=(((h>>10)&1023)/511.5f)-1f;
  // ease into the new fixation over 140ms
  float k=smooth((nowMs%1700)/140f);
  long hp=(slot)*2654435761L^(seed*40503L);
  hp^=hp>>>13;hp*=0x5bd1e995L;hp^=hp>>>15;
  float px=((hp&1023)/511.5f)-1f,py=(((hp>>10)&1023)/511.5f)-1f;
  return new float[]{px+(x-px)*k,py+(y-py)*k};
 }
 // Hop physics: anticipation squash, airborne stretch, landing
 // squash. phase 0..1 over one hop cycle; returns {lift,squashY}
 // lift 0..1, squashY multiplies body height.
 static float[] hopPhysics(float phase){
  if(phase<0.18f){ // crouch
   float k=phase/0.18f;return new float[]{0,1-0.14f*(float)Math.sin(k*Math.PI/2)};
  }
  if(phase<0.72f){ // airborne parabola + stretch
   float k=(phase-0.18f)/0.54f;
   float lift=1-(2*k-1)*(2*k-1);
   return new float[]{lift,1+0.10f*(float)Math.sin(k*Math.PI)};
  }
  if(phase<0.88f){ // landing squash
   float k=(phase-0.72f)/0.16f;
   return new float[]{0,1-0.16f*(float)Math.sin(k*Math.PI)};
  }
  return new float[]{0,1};
 }
 // Grok Bot blob silhouette: strongly asymmetric flat blob (peak
 // top, left bulge, full bottom), never a circle. Radius factor
 // for angle a (0=right, pi/2=bottom, y down). Seed 3 is Jelly,
 // the praised reference shape; other seeds phase-shift it so
 // each bot keeps its own outline. Pure: renderer + tests share it.
 static double blobR(double a,int seed){
  double ph=(seed-3)*0.55;
  double c=Math.cos(a-1.1+ph*0.3);
  return 1+0.075*Math.sin(2*a+0.9+ph)+0.05*Math.sin(3*a-1.4+ph*1.3)
   +0.025*Math.sin(5*a+2.0+ph*0.7)-0.045*c*c*c*c;
 }
}
