package realms;
import java.util.*;
/** Editable procedural coastlines and vegetation for the original desktop engine. */
final class RandomWorld {
 static void load(GeoDb db,long uid,long seed,String type,EarthImporter.Progress progress) throws Exception {
  Random r=new Random(seed);
  int count=type.startsWith("RANDOM_COUNTRY")?1:Integer.parseInt(type.substring("RANDOM_CONTINENTAL_".length()));
  double area=count==1?Double.parseDouble(type.substring("RANDOM_COUNTRY_".length())):0;
  db.bulkLoad(uid,"Procedural world",b->{
   for(int i=0;i<count;i++){
    double lon=count==1?0:-180+(i+.5)*360/count;
    double lat=count==1?0:r.nextDouble()*65-32.5;
    double radius=count==1?Math.sqrt(area/Math.PI)/111.195:Math.min(23,135.0/count);
    double aspect=1.3+r.nextDouble()*1.1, angle=r.nextDouble()*Math.PI;
    double[] phase=new double[8];for(int j=0;j<8;j++)phase[j]=r.nextDouble()*Math.PI*2;
    ring(b,lon,lat,radius,aspect,angle,phase,Map.of("natural","coastline"));
    if(count>1) for(int j=0;j<3;j++) {
     double a=j*2.094+angle;double d=radius*1.9;
     double x=lon+Math.cos(a)*d,y=lat+Math.sin(a)*d;
     if(Math.abs(x)<175&&Math.abs(y)<75)ring(b,x,y,radius*.09,1.4,angle,phase,Map.of("natural","coastline"));
    }
    // Interior vegetation patches; conservative distance from the coast.
    for(int j=0;j<5;j++){
     double a=r.nextDouble()*Math.PI*2,d=radius*.15*r.nextDouble();
     String biome=Math.abs(lat)<23?(j%3==0?"scrub":"wood"):(j%2==0?"grassland":"wood");
     ring(b,lon+Math.cos(a)*d,lat+Math.sin(a)*d,radius*.035,1.4,angle,phase,Map.of("natural",biome));
    }
    if(progress!=null)progress.step((i+1)*100/count,"Generating editable geography");
   }
  });
 }
 static void ring(GeoDb.Bulk b,double lon,double lat,double radius,double aspect,double angle,double[] phase,Map<String,String> tags)throws java.sql.SQLException{
  int n=360;long[] ids=new long[n+1];int[] ll=new int[(n+1)*2];
  for(int i=0;i<n;i++){
   double a=i*2*Math.PI/n;
   double f=1+.26*Math.sin(2*a+phase[0])+.23*Math.sin(3*a+phase[1])+.15*Math.sin(5*a+phase[2])+.09*Math.sin(9*a+phase[3])+.05*Math.sin(17*a+phase[4])+.025*Math.sin(31*a+phase[5]);
   double x=radius*Math.sqrt(aspect)*Math.cos(a)*f,y=radius/Math.sqrt(aspect)*Math.sin(a)*f;
   double xx=lon+(x*Math.cos(angle)-y*Math.sin(angle))/Math.cos(Math.toRadians(lat)), yy=lat+x*Math.sin(angle)+y*Math.cos(angle);
   ll[2*i]=(int)Math.round(Math.max(-85,Math.min(85,yy))*1e7);ll[2*i+1]=(int)Math.round(Math.max(-179.999,Math.min(179.999,xx))*1e7);
   ids[i]=b.node(ll[2*i],ll[2*i+1],Map.of());
  }
  ids[n]=ids[0];ll[2*n]=ll[0];ll[2*n+1]=ll[1];b.way(ids,ll,tags);
 }
}
