package dev.doit.orbit;
import java.util.*;
// 1.8.54: nothing-dropped checklist. Every catalog component, tool,
// voice op and body layer/focus that shipped must still be present
// in the contract the model receives, and every visual component
// type must pass the visual-workspace gate (no text-card escape).
public class Final1854Test{
 static int pass=0,fail=0;
 static void ck(String n,boolean b){if(b)pass++;else{fail++;System.out.println("FAIL "+n);}}
 static A2ui.Surface surf(String comps){
  String j="{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\",\"dataModel\":{},\"components\":["+comps+"]}}";
  A2ui.Surface s=new A2ui.Surface();
  for(Map<String,Object> m:A2ui.extract(j))s.apply(m);
  s.repair();return s;
 }
 public static void main(String[] a)throws Exception{
  String contract=Dyn.contract();
  // catalog: 22 types, all named in contract
  ck("catalog 23 (Scene added 1.8.56)",A2ui.CATALOG_TYPES.size()==23);
  for(String c:A2ui.CATALOG_TYPES)ck("contract comp "+c,contract.contains(c));
  // tools: 21, all named in contract
  ck("tools 22",Dyn.REGISTRY.length==22);
  for(String[] t:Dyn.REGISTRY)ck("contract tool "+t[0],contract.contains("!"+t[0]));
  // voice ops all named
  for(String v:Dyn.VOICE_OPS)ck("contract voice "+v,contract.contains(v));
  // contract sentence intact + body named as visual element
  ck("contract sentence",contract.contains("one live dynamic screen. The screen is a visual workspace"));
  ck("contract body visual",contract.contains("medical Body3D model"));
  ck("contract body on request",contract.contains("only when the user asks for the body"));
  // every visual component type passes the gate alone
  String[][] vis={
   {"Chart","\"kind\":\"line\",\"values\":\"1,3,2,5\""},
   {"Map","\"lat\":\"35.87\",\"lng\":\"128.62\",\"label\":\"x\""},
   {"Image","\"url\":\"https://example.com/a.jpg\""},
   {"Table","\"rows\":\"a|b\\n1|2\""},
   {"Progress","\"label\":\"x\",\"value\":0.5"},
   {"Steps","\"items\":\"done|a\\nnow|b\""},
   {"Bots","\"items\":\"a|done|teal|happy\""},
   {"Jelly","\"mood\":\"curious\""},
   {"Slider","\"label\":\"x\",\"value\":50,\"min\":0,\"max\":100"},
   {"CheckBox","\"label\":\"x\",\"value\":true"},
   {"Body3D","\"layer\":\"xray\""},
   {"Body","\"layer\":\"organs\""},
  };
  for(String[] v:vis)ck("visual "+v[0],surf(
   "{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"c\"]},"
   +"{\"id\":\"c\",\"component\":\""+v[0]+"\","+v[1]+"}").visual());
  // body: real OBJ asset, all layers + focuses draw geometry
  final int[] polys={0},dots={0};
  Body body=new Body(new Body.Pen(){
   public void poly(float[] xy,int n,int color){polys[0]++;}
   public void dot(float x,float y,float r,int color){dots[0]++;}
  });
  body.load(new java.io.FileInputStream("assets/body.bin"));
  ck("body asset tris",body.loaded()&&body.tris()>15000);
  for(int layer:new int[]{0,2,3,4}){
   polys[0]=0;body.layer=layer;body.focus="";body.zoom=1;body.dark=false;
   body.draw(0.6,.07,-1.4,0,0,true);
   ck("body layer "+layer,polys[0]>500);
  }
  for(String f:new String[]{"heart","brain","lungs","pelvis","shoulder","knee"}){
   polys[0]=0;body.layer=4;body.focus=f;body.zoom=2.3;
   body.draw(0,.07,-1.4,0,0,true);
   ck("body focus "+f,polys[0]>500&&body.anchor!=null);
  }
  // black theme same mesh, brighter glass
  polys[0]=0;body.dark=true;body.focus="heart";body.draw(0,.07,-1.4,0,0,true);
  ck("body black theme",polys[0]>500);
  // body-focus speech reaches the model, not a voice op
  ck("heart speech to model",Dyn.voiceOp("심장 확대해줘")==null);
  ck("home voice op","home".equals(Dyn.voiceOp("홈")));
  System.out.println("Final1854Test pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
