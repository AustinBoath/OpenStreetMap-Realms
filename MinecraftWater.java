package realms;

import java.awt.Rectangle;
import java.awt.geom.*;
import java.sql.*;
import java.util.*;
import static realms.MinecraftWorld.*;

/** Integer block edges in X/Z. Split holes to keep islands dry without multipolygons. */
final class MinecraftWater {
    record Point(int x,int z){}
    private final GeoDb.Bulk b;
    private final Map<Point,Long> nodes=new HashMap<>();
    private MinecraftWater(GeoDb.Bulk b){this.b=b;}

    static void draw(GeoDb.Bulk b,Chunk chunk,PreparedStatement find)throws SQLException {
        var pen=new MinecraftWater(b);
        int x=chunk.x()*16,z=chunk.z()*16;
        byte[] cells=chunk.cells();
        for(int type=1;type<=3;type++){
            Area shape=new Area();
            for(int row=0;row<16;row++){
                for(int col=0;col<16;){
                    if(cells[row*16+col]!=type){col++;continue;}
                    int start=col++;
                    while(col<16 && cells[row*16+col]==type)col++;
                    shape.add(new Area(new Rectangle(x+start,z+row,col-start,1)));
                }
            }
            if(!shape.isEmpty())pen.fill(shape,switch(type){case 2->"river";case 3->"sea";default->"lake";});
        }
        // Compare both sides of each seam only when the second survey arrives.
        for(boolean vertical:new boolean[]{true,false}) {
            for(int line=0;line<=16;line++){
                byte[] a=cells,d=cells;
                if(line==0 || line==16){
                    int delta=line==0?-1:1;
                    find.setString(1,(chunk.x()+(vertical?delta:0))+","+(chunk.z()+(vertical?0:delta))+".bin");
                    try(var r=find.executeQuery()){
                        if(!r.next())continue;
                        if(line==0)a=r.getBytes(1);else d=r.getBytes(1);
                    }
                }
                int start=0,dir=0;
                for(int k=0;k<=16;k++){
                    int next=0;
                    if(k<16){
                        int i=(line+15)%16,j=line%16;
                        int before=a[vertical?k*16+i:i*16+k],after=d[vertical?k*16+j:j*16+k];
                        if(before==3 && (after==0 || after>3))next=vertical?1:-1;
                        if((before==0 || before>3) && after==3)next=vertical?-1:1;
                    }
                    if(next!=dir){
                        if(dir!=0){
                            Point p=vertical?new Point(x+line,z+start):new Point(x+start,z+line);
                            Point q=vertical?new Point(x+line,z+k):new Point(x+k,z+line);
                            pen.way(dir>0?List.of(p,q):List.of(q,p),Map.of("natural","coastline","source","Minecraft"));
                        }
                        dir=next;start=k;
                    }
                }
            }
        }
    }
    private void fill(Area shape,String type)throws SQLException {
        List<Point> ring=new ArrayList<>();
        double[] v=new double[6];
        for(var it=shape.getPathIterator(null);!it.isDone();it.next()){
            int op=it.currentSegment(v);
            if(op==PathIterator.SEG_MOVETO && !ring.isEmpty()){
                Rectangle r=shape.getBounds();
                Rectangle half=new Rectangle(r);
                if(r.width>=r.height)half.width/=2;else half.height/=2;
                Area part=new Area(half);
                part.intersect(shape);shape.subtract(part);
                fill(part,type);fill(shape,type);return;
            }
            if(op!=PathIterator.SEG_CLOSE)ring.add(new Point((int)v[0],(int)v[1]));
        }
        if(ring.isEmpty())return;
        if(!ring.getLast().equals(ring.getFirst()))ring.add(ring.getFirst());
        way(ring,Map.of("natural","water","water",type,"source","Minecraft"));
    }
    private void way(List<Point> points,Map<String,String> tags)throws SQLException {
        long[] ids=new long[points.size()];
        int[] coords=new int[2*ids.length];
        for(int i=0;i<ids.length;i++){
            var p=points.get(i);
            int la=coords[2*i]=(int)Math.round(lat(p.z)*1e7);
            int lo=coords[2*i+1]=(int)Math.round(lon(p.x)*1e7);
            Long id=nodes.get(p);
            if(id==null){id=b.node(la,lo,Map.of());nodes.put(p,id);}
            ids[i]=id;
        }
        b.way(ids,coords,tags);
    }
}
