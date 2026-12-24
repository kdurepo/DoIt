package dev.doit.orbit;
// Test-only: autonomous assistant pure logic. Not packaged in APK.
class AutoTest{
 static void check(boolean ok,String name){
  if(!ok)throw new AssertionError(name);
  System.out.println("PASS "+name);
 }
 public static void main(String[] args){
  Dyn.Novelty n=new Dyn.Novelty();
  double z=0;
  for(int i=0;i<30;i++)z=n.observe("motion",0.10+(i%3)*0.01);
  check(z<4,"novelty steady stream stays quiet z="+z);
  double spike=n.observe("motion",6.0);
  check(spike>=4,"novelty deviation from own baseline z="+spike);
  Dyn.Novelty warm=new Dyn.Novelty();
  check(warm.observe("bpm",200)==0,"novelty warmup never triggers");
  check(!Dyn.shouldAsk(10,1000),"shouldAsk hard floor");
  check(Dyn.shouldAsk(8.0,20000),"shouldAsk strong bypasses cooldown");
  check(!Dyn.shouldAsk(5.0,20000),"shouldAsk moderate waits cooldown");
  check(Dyn.shouldAsk(4.0,120000),"shouldAsk deviation");
  check(!Dyn.shouldAsk(0.5,120000),"shouldAsk quiet no ask");
  check(!Dyn.shouldAsk(0,16L*60*1000),"shouldAsk no 15m heartbeat");
  check(Dyn.shouldAsk(0,31L*60*1000),"shouldAsk 30m heartbeat");
  check(Dyn.strongNovelty(6.0)&&!Dyn.strongNovelty(5.9),"strongNovelty gate");
  String[] s=Dyn.parseAutonomous("silent\n-\n-");
  check(s!=null&&s[0].equals("silent"),"parse silent");
  String[] say=Dyn.parseAutonomous("say\n문장\n요청");
  check(say!=null&&say[1].equals("문장")&&say[2].equals("요청"),"parse say");
  String[] act=Dyn.parseAutonomous("act\n-\n진동 울려줘");
  check(act!=null&&act[0].equals("act")&&act[1].isEmpty(),"parse act");
  check(Dyn.parseAutonomous("bogus\nx\ny")==null,"parse invalid mode");
  check(Dyn.parseAutonomous("act\n-\n-")==null,"parse act needs request");
  check(Dyn.parseAutonomous(null)==null,"parse null");
  String p=Dyn.autonomousPrompt()+Dyn.resolvePrompt();
  check(!p.contains("예를")&&!p.contains("example"),"prompts carry no example");
  System.out.println("AutoTest ALL PASS");
 }
}
