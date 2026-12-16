package realms;

import java.util.*;
import java.sql.SQLException;
import java.awt.image.BufferedImage;

/** Local equal-area grid. Positive y is north. Shared by World Designer and the OSM importer. */
final class CountryTerrain {
    static final int N=241, M=N*N, C=M/2;
    static final int[] DIR={1,N,-1,-N};
    final double[] z=new double[M], moisture=new double[M];
    final int[] drain=new int[M], flow=new int[M];
    final Random random;
    final double[] lattice=new double[256*256];
    final int relief;
    final double latitude, area, km, summit;
    final List<P> coast;
    record P(double x,double y) {}
    static P point(int i){return new P(i%N-N/2,i/N-N/2);}

    CountryTerrain(long seed,double area,double latitude,int relief){
        this.area=area;
        this.latitude=latitude;
        this.relief=relief;
        random=new Random(seed);
        for(int i=0;i<lattice.length;i++) lattice[i]=random.nextDouble()*2-1;
        double angle=random.nextDouble()*Math.PI, stretch=1+random.nextDouble()*.85;
        double bend=random.nextDouble()*.8-.4, offset=random.nextDouble()*.8-.4;
        double rough=new double[]{.34,.21,.39,.55}[relief];
        for(int i=0;i<M;i++){
            P p=point(i);
            double x=p.x/68,y=p.y/68;
            double u=(x*Math.cos(angle)+y*Math.sin(angle))/stretch;
            double v=(y*Math.cos(angle)-x*Math.sin(angle))*stretch;
            double a=u+.27*noise(x*2,y*2);
            double b=v+bend*Math.sin(3*u)+.26*noise(x*2+12,y*2);
            double h=.88-Math.hypot(a,b);
            for(double f=2,w=rough;f<100;f*=2,w*=.58) h+=w*noise(a*f+32,b*f+23);
            // A curved uplift belt, tapering into low coastal plains.
            double ridge=Math.abs(b-offset+.18*noise(5*a,5*b)+.07*noise(16*a,16*b));
            double uplift=Math.exp(-ridge*5)*(.8+.3*noise(11*x,11*y));
            h=Math.min(h,1.71-Math.hypot(x,y));
            h=Math.max(h,.21-Math.hypot(x,y));
            z[i]=h>0?h*(.28+uplift+.13*noise(8*x,8*y)):h;
            moisture[i]=.52+.37*noise(3*x+70,3*y)+.13*noise(12*x,12*y)-.19*(b-offset);
        }
        // Keep the connected mainland and fill enclosed depressions before routing.
        boolean[] land=flood(C,null);
        boolean[] ocean=flood(0,land);
        double max=0;
        for(int i=0;i<M;i++){
            if(!land[i]) z[i]=ocean[i]?Math.min(-.001,z[i]):.003;
            max=Math.max(max,z[i]);
        }
        for(int i=0;i<M;i++) z[i]/=max;
        coast=rings(z).stream().max(Comparator.comparingDouble(CountryTerrain::signedArea)).orElseThrow();
        km=Math.sqrt(area/signedArea(coast));
        summit=Math.min(5200,Math.pow(area,.32)*new double[]{65,19,100,135}[relief]);
        route();
    }

    double sample(int x,int y){return lattice[(x&255)+256*(y&255)];}
    double noise(double x,double y){
        int i=(int)Math.floor(x),j=(int)Math.floor(y);
        double a=x-i,b=y-j;
        a*=a*(3-2*a); b*=b*(3-2*b);
        return (1-b)*((1-a)*sample(i,j)+a*sample(i+1,j))
                +b*((1-a)*sample(i,j+1)+a*sample(i+1,j+1));
    }

    boolean[] flood(int start,boolean[] blocked){
        boolean[] seen=new boolean[M];
        int[] q=new int[M];
        q[0]=start; seen[start]=true;
        for(int k=0,end=1;k<end;k++){
            int i=q[k];
            for(int d:DIR){
                int j=i+d;
                if(j<0||j>=M||Math.abs(j%N-i%N)>1||seen[j]) continue;
                if(blocked==null?z[j]>0:!blocked[j]){
                    seen[j]=true;
                    q[end++]=j;
                }
            }
        }
        return seen;
    }

    // Priority flood builds an acyclic outlet tree even across flat basins.
    void route(){
        double[] level=z.clone();
        PriorityQueue<Integer> q=new PriorityQueue<>(Comparator.comparingDouble(i->level[i]));
        int[] order=new int[M];
        int n=0;
        for(int i=0;i<M;i++) if(z[i]>0){
            flow[i]=1;
            for(int d:DIR) if(z[i+d]<=0){
                drain[i]=i+d;
                q.add(i);
                break;
            }
        }
        while(!q.isEmpty()){
            int i=q.remove();
            order[n++]=i;
            for(int d:DIR){
                int j=i+d;
                if(z[j]<=0||drain[j]!=0) continue;
                drain[j]=i;
                level[j]=Math.max(level[j],level[i]+.00001);
                q.add(j);
            }
        }
        while(n>0){
            int i=order[--n];
            flow[drain[i]]+=flow[i];
            z[i]=level[i];
        }
    }

    static double signedArea(List<P> ring){
        double sum=0;
        P prev=ring.getLast();
        for(P p:ring){
            sum+=prev.x*p.y-prev.y*p.x;
            prev=p;
        }
        return sum/2;
    }

    static P edge(int i,int j,double[] field){
        if(i>j) return edge(j,i,field);
        P a=point(i),b=point(j);
        double t=Math.clamp(field[i]/(field[i]-field[j]),.005,.995);
        return new P(a.x+t*(b.x-a.x),a.y+t*(b.y-a.y));
    }

    // Marching squares. At a saddle, isolate diagonal positive corners.
    static List<List<P>> rings(double[] field){
        Map<P,P> next=new LinkedHashMap<>();
        for(int i=0;i<M-N;i++){
            if(i%N==N-1) continue;
            int[] v={i,i+1,i+N+1,i+N};
            for(int k=0;k<4;k++){
                if(field[v[k]]<=0||field[v[(k+1)%4]]>0) continue;
                int j=(k+3)%4;
                while(field[v[j]]>0) j=(j+3)%4;
                next.put(edge(v[k],v[(k+1)%4],field),edge(v[j],v[(j+1)%4],field));
            }
        }
        List<List<P>> result=new ArrayList<>();
        for(P start:new ArrayList<>(next.keySet())){
            if(!next.containsKey(start)) continue;
            List<P> loop=new ArrayList<>();
            P p=start;
            do {loop.add(p);p=next.remove(p);} while(!start.equals(p));
            result.add(loop);
        }
        return result;
    }

    int threshold(){return area<100?500:220;}
    int incoming(int i){
        int count=0;
        for(int d:DIR) if(channel(i+d)&&drain[i+d]==i) count++;
        return count;
    }
    boolean channel(int i){return z[i]>0&&flow[i]>=threshold();}
    double cover(int i){
        if(z[i]<=0) return -1;
        return Math.min(z[i]-.025,moisture[i]-.47-Math.max(0,z[i]-.42));
    }
    String vegetation(){
        return Math.abs(latitude)>58?"heath":Math.abs(Math.abs(latitude)-26)<8?"scrub":"wood";
    }
    BufferedImage preview(){
        BufferedImage im=new BufferedImage(N,N,BufferedImage.TYPE_INT_RGB);
        for(int i=0;i<M;i++){
            int rgb=z[i]<=0?0x99cce2:channel(i)?0x3285ae:z[i]>.65?0xc3b5a4:
                    cover(i)>0?(vegetation().equals("wood")?0x86b37b:0xb2c58a):0xe7dfbb;
            double shade=z[i]<=0?1:Math.clamp(1+2*(z[i+1]-z[i+N]),.65,1.18);
            int color=0;
            for(int s=0;s<=16;s+=8) color|=Math.min(255,(int)(((rgb>>s)&255)*shade))<<s;
            im.setRGB(i%N,N-1-i/N,color);
        }
        return im;
    }

    final Map<P,Long> ids=new HashMap<>();
    int lat(P p){
        double sine=Math.sin(Math.toRadians(latitude))+p.y*km*Math.cos(Math.toRadians(latitude))/6371;
        return (int)Math.round(Math.toDegrees(Math.asin(sine))*1e7);
    }
    int lon(P p){
        return (int)Math.round(Math.toDegrees(p.x*km/(6371*Math.cos(Math.toRadians(latitude))))*1e7);
    }

    void way(GeoDb.Bulk db,List<P> path,boolean closed,Map<String,String> tags)throws SQLException{
        int n=path.size()+(closed?1:0);
        long[] nodes=new long[n];
        int[] coords=new int[2*n];
        for(int k=0;k<n;k++){
            P p=path.get(k%path.size());
            int y=coords[2*k]=lat(p),x=coords[2*k+1]=lon(p);
            if(!ids.containsKey(p)) ids.put(p,db.node(y,x,Map.of()));
            nodes[k]=ids.get(p);
        }
        for(int k=0;k<n-1;k+=GeoDb.MAX_WAY_NODES-1){
            int end=Math.min(n,k+GeoDb.MAX_WAY_NODES);
            db.way(Arrays.copyOfRange(nodes,k,end),Arrays.copyOfRange(coords,k*2,end*2),tags);
        }
    }

    void write(GeoDb.Bulk db)throws SQLException{
        way(db,coast,true,Map.of("natural","coastline"));
        double[] field=new double[M];
        for(int i=0;i<M;i++) field[i]=cover(i);
        String vegetation=vegetation();
        for(List<P> ring:rings(field)){
            if(signedArea(ring)>14&&ring.size()<GeoDb.MAX_WAY_NODES)
                way(db,ring,true,Map.of("natural",vegetation));
        }
        List<Integer> peaks=new ArrayList<>();
        for(int i=0;i<M;i++){
            if(z[i]>.45&&z[i]>z[i-1]&&z[i]>z[i+1]&&z[i]>z[i-N]&&z[i]>z[i+N]) peaks.add(i);
            if(!channel(i)) continue;
            if(incoming(i)==1) continue;
            List<P> path=new ArrayList<>();
            int j=i;
            path.add(point(j));
            while(true){
                int k=drain[j];
                if(z[k]<=0){path.add(edge(j,k,z));break;}
                path.add(point(k));
                if(incoming(k)>1) break;
                j=k;
            }
            // Round bends inside the two adjacent grid cells, preserving junctions.
            List<P> raw=List.copyOf(path);
            for(int k=1;k+1<raw.size();k++){
                P a=raw.get(k-1),b=raw.get(k),c=raw.get(k+1);
                path.set(k,new P((a.x+2*b.x+c.x)/4,(a.y+2*b.y+c.y)/4));
            }
            way(db,path,false,Map.of("waterway",area>1000?"river":"stream"));
        }
        peaks.sort(Comparator.comparingDouble(i->-z[i]));
        List<P> selected=new ArrayList<>();
        for(int i:peaks){
            P p=point(i);
            if(selected.stream().anyMatch(q->Math.hypot(q.x-p.x,q.y-p.y)<16)) continue;
            selected.add(p);
            db.node(lat(p),lon(p),Map.of("natural","peak","ele",Long.toString(Math.round(z[i]*summit))));
            if(selected.size()>=Math.min(18,1+Math.sqrt(area)/5)) break;
        }
    }
}
