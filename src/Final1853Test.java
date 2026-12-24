package dev.doit.orbit;
import java.util.*;
// 1.8.53: visual workspace gate. Text-only screen is not visual;
// chart/map/image/table/progress/steps/button-grid/slider are.
public class Final1853Test{
 static int pass=0,fail=0;
 static void ck(String n,boolean b){if(b)pass++;else{fail++;System.out.println("FAIL "+n);}}
 static A2ui.Surface surf(String comps){
  String j="{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\",\"dataModel\":{},\"components\":["+comps+"]}}";
  A2ui.Surface s=new A2ui.Surface();
  for(Map<String,Object> m:A2ui.extract(j))s.apply(m);
  s.repair();return s;
 }
 public static void main(String[] a){
  ck("text only not visual",!surf(
   "{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t\",\"b\"]},"
   +"{\"id\":\"t\",\"component\":\"Text\",\"variant\":\"h2\",\"text\":\"제목\"},"
   +"{\"id\":\"b\",\"component\":\"Text\",\"text\":\"한 문장 설명\"}").visual());
  ck("chart visual",surf(
   "{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"c\"]},"
   +"{\"id\":\"c\",\"component\":\"Chart\",\"kind\":\"line\",\"values\":\"1,3,2,5\"}").visual());
  ck("map visual",surf(
   "{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"m\"]},"
   +"{\"id\":\"m\",\"component\":\"Map\",\"lat\":\"35.87\",\"lng\":\"128.62\",\"label\":\"x\"}").visual());
  ck("image visual",surf(
   "{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"i\"]},"
   +"{\"id\":\"i\",\"component\":\"Image\",\"url\":\"https://example.com/a.jpg\"}").visual());
  ck("body3d visual",surf(
   "{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"b\"]},"
   +"{\"id\":\"b\",\"component\":\"Body3D\",\"layer\":\"xray\"}").visual());
  ck("table visual",surf(
   "{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t\"]},"
   +"{\"id\":\"t\",\"component\":\"Table\",\"rows\":\"a|b\\n1|2\"}").visual());
  ck("progress visual",surf(
   "{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"p\"]},"
   +"{\"id\":\"p\",\"component\":\"Progress\",\"label\":\"x\",\"value\":0.5}").visual());
  // game grid: 9 buttons
  StringBuilder g=new StringBuilder("{\"id\":\"root\",\"component\":\"Column\",\"children\":[");
  for(int i=0;i<9;i++)g.append(i==0?"":",").append("\"b").append(i).append("\"");
  g.append("]}");
  for(int i=0;i<9;i++)g.append(",{\"id\":\"b").append(i)
   .append("\",\"component\":\"Button\",\"child\":\"l").append(i)
   .append("\",\"action\":{\"event\":{\"userMessage\":\"m").append(i).append("\"}}}")
   .append(",{\"id\":\"l").append(i).append("\",\"component\":\"Text\",\"text\":\"·\"}");
  ck("game grid visual",surf(g.toString()).visual());
  ck("two stats visual",surf(
   "{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"s1\",\"s2\"]},"
   +"{\"id\":\"s1\",\"component\":\"Stat\",\"label\":\"a\",\"value\":\"1\"},"
   +"{\"id\":\"s2\",\"component\":\"Stat\",\"label\":\"b\",\"value\":\"2\"}").visual());
  ck("one stat not visual",!surf(
   "{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t\",\"s\"]},"
   +"{\"id\":\"t\",\"component\":\"Text\",\"text\":\"제목\"},"
   +"{\"id\":\"s\",\"component\":\"Stat\",\"label\":\"a\",\"value\":\"1\"}").visual());
  ck("contract visual first",Dyn.contract().contains("visual workspace"));
  System.out.println("Final1853Test pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
