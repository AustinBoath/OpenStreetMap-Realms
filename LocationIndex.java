package realms;

import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Shared by the desktop exporter and the Fabric client. Coordinates are Minecraft X/Z. */
public final class LocationIndex {
    public static final String FILE="places-v1.bin";
    private static final int MAGIC=0x524c4d31;
    private record Area(int tier,String name,Path2D.Double shape,Rectangle2D bounds,double size){}
    private record Marker(String name,double x,double z,int radius){}
    private final List<Area> areas=new ArrayList<>();
    private final List<Marker> markers=new ArrayList<>();

    public static LocationIndex read(Path path)throws IOException{
        var index=new LocationIndex();
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))return index;
        try(var in=new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))){
            if(in.readInt()!=MAGIC)throw new IOException("Unknown location format");
            int budget=2_000_000;
            for(int count=0;count<=100_000;count++){
                int tier=in.readUnsignedByte();
                if(tier==255)return index;
                String name=in.readUTF();
                if(name.length()>128 || tier>3)throw new IOException("Invalid place");
                if(tier==3){
                    index.markers.add(new Marker(name,in.readDouble(),in.readDouble(),in.readUnsignedShort()));
                    continue;
                }
                var shape=new Path2D.Double(Path2D.WIND_EVEN_ODD);
                for(int n;(n=in.readInt())!=0;){
                    if(n<4 || n>budget)throw new IOException("Invalid boundary");
                    budget-=n;
                    shape.moveTo(in.readDouble(),in.readDouble());
                    for(int i=1;i<n;i++)shape.lineTo(in.readDouble(),in.readDouble());
                    shape.closePath();
                }
                var bounds=shape.getBounds2D();
                index.areas.add(new Area(tier,name,shape,bounds,bounds.getWidth()*bounds.getHeight()));
            }
            throw new IOException("Too many places");
        }
    }

    static void header(DataOutputStream out)throws IOException{out.writeInt(MAGIC);}

    public String label(double x,double z){
        String[] names=new String[3];
        double[] sizes={Double.MAX_VALUE,Double.MAX_VALUE,Double.MAX_VALUE};
        for(var a:areas){
            if(a.size<sizes[a.tier] && a.bounds.contains(x,z) && a.shape.contains(x,z)){
                names[a.tier]=a.name;sizes[a.tier]=a.size;
            }
        }
        if(names[0]==null){
            double nearest=Double.MAX_VALUE;
            for(var p:markers){
                double dx=p.x-x,dz=p.z-z,d=dx*dx+dz*dz;
                if(d<=p.radius*p.radius && d<nearest){nearest=d;names[0]=p.name;}
            }
        }
        var parts=new LinkedHashSet<>(Arrays.asList(names));
        parts.remove(null);
        return String.join(", ",parts);
    }
}
