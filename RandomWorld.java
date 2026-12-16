package realms;
import java.util.*;
/** Editable procedural coastlines and vegetation for the original desktop engine. */
final class RandomWorld {
 static void load(GeoDb db,long uid,long seed,String type,EarthImporter.Progress progress) throws Exception {
  Random r=new Random(seed);
  String[] parts=type.split("_");
  if(parts[1].equals("COUNTRY")){
   if(progress!=null) progress.step(5,"Modelling terrain and drainage");
   CountryTerrain terrain=new CountryTerrain(seed,Double.parseDouble(parts[2]),
       parts.length>3?Double.parseDouble(parts[3]):0,parts.length>4?Integer.parseInt(parts[4]):0);
   if(progress!=null) progress.step(50,"Writing coastline, vegetation and waterways");
   db.bulkLoad(uid,"Procedural country",terrain::write);
   if(progress!=null) progress.step(100,"Country complete");
   return;
  }
  int count=Integer.parseInt(parts[2]);

  db.bulkLoad(uid,"Procedural world",b->{
   for(int i=0;i<count;i++){
    double lon=-180+(i+.5)*360/count;
    double lat=r.nextDouble()*48-24;
    double radius=Math.min(22,105.0/count)*(0.55+r.nextDouble()*.65)*(parts.length>3?Integer.parseInt(parts[3])/100.0:1);
    double aspect=.8+r.nextDouble()*2.8, angle=r.nextDouble()*Math.PI;
    double[] phase=new double[16];for(int j=0;j<8;j++){phase[j]=r.nextDouble()*Math.PI*2;phase[j+8]=r.nextDouble();}
    ring(b,lon,lat,radius,aspect,angle,phase,Map.of("natural","coastline"));
    for(int j=0;j<3;j++) {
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
  int n=1200;long[] ids=new long[n+1];int[] ll=new int[(n+1)*2];
  for(int i=0;i<n;i++){
   double a=i*2*Math.PI/n;
   double f=1; int[] freq={2,3,5,9,17,31,57,103}; double[] amp={.40,.32,.24,.14,.08,.04,.022,.012}; for(int k=0;k<8;k++)f+=amp[k]*(.25+phase[k+8])*Math.sin(freq[k]*a+phase[k]); f=Math.max(.18,f);
   double x=radius*Math.sqrt(aspect)*Math.cos(a)*f,y=radius/Math.sqrt(aspect)*Math.sin(a)*f;
   double xx=lon+(x*Math.cos(angle)-y*Math.sin(angle))/Math.cos(Math.toRadians(lat)), yy=lat+x*Math.sin(angle)+y*Math.cos(angle);
   ll[2*i]=(int)Math.round(Math.max(-85,Math.min(85,yy))*1e7);ll[2*i+1]=(int)Math.round(Math.max(-179.999,Math.min(179.999,xx))*1e7);
   ids[i]=b.node(ll[2*i],ll[2*i+1],Map.of());
  }
  ids[n]=ids[0];ll[2*n]=ll[0];ll[2*n+1]=ll[1];b.way(ids,ll,tags);
 }
}
