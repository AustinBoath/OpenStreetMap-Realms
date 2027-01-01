package realms;
import java.util.*;
import java.util.function.Consumer;

/** Topology first. Coordinates are block centres until export. */
final class RoadGraph {
    record P(int x,int z) implements Comparable<P>{
        public int compareTo(P p){return x==p.x?Integer.compare(z,p.z):Integer.compare(x,p.x);}
        P step(int i){return new P(x+DX[i&7],z+DZ[i&7]);}
        P next(P b){return new P(2*x-b.x,2*z-b.z);}
        double dist(P p){return Math.hypot(x-p.x,z-p.z);}
    }
    static final int[] DX={0,1,1,1,0,-1,-1,-1},DZ={-1,-1,0,1,1,1,0,-1};
    record Edge(P a,P b){
        static Edge of(P a,P b){return a.compareTo(b)<0?new Edge(a,b):new Edge(b,a);}
    }
    static List<P> adjacent(Set<P> cells,P p){
        List<P> a=new ArrayList<>();
        for(int i=0;i<8;i++){
            P q=p.step(i);
            if(cells.contains(q)&&((i&1)==0||(!cells.contains(p.step(i-1))&&!cells.contains(p.step(i+1)))))a.add(q);
        }
        return a;
    }
    // Zhang-Suen thinning on the whole connected mask, including neighbouring chunks.
    static void thin(Set<P> cells){
        boolean change;
        do{
            change=false;
            for(int pass=0;pass<2;pass++){
                List<P> drop=new ArrayList<>();
                for(P p:cells){
                    int mask=0;
                    for(int i=0;i<8;i++)if(cells.contains(p.step(i)))mask|=1<<i;
                    int n=Integer.bitCount(mask);
                    if(n<2||n>6||Integer.bitCount(mask&~((mask<<1)|(mask>>7)))!=1)continue;
                    int a=pass==0?21:69,b=pass==0?84:81;
                    if((mask&a)!=a&&(mask&b)!=b)drop.add(p);
                }
                // Keep a centreline for a two-by-two end cap.
                if(!drop.isEmpty()){cells.removeAll(drop);change=true;}
            }
        }while(change);
    }
    static List<P> simplify(List<P> line,double tolerance){
        int end=line.size()-1;if(end<2)return line;
        BitSet keep=new BitSet();keep.set(0);keep.set(end);
        Deque<int[]> work=new ArrayDeque<>();work.push(new int[]{0,end});
        while(!work.isEmpty()){
            int[] seg=work.pop();P a=line.get(seg[0]),b=line.get(seg[1]);
            int index=-1;double max=tolerance;
            for(int i=seg[0]+1;i<seg[1];i++){
                P p=line.get(i);
                double d=java.awt.geom.Line2D.ptSegDist(a.x,a.z,b.x,b.z,p.x,p.z);
                if(d>max){max=d;index=i;}
            }
            if(index>=0){keep.set(index);work.push(new int[]{seg[0],index});work.push(new int[]{index,seg[1]});}
        }
        var simple=keep.stream().mapToObj(line::get).toList();
        return aRing(line)&&simple.size()<4?line:simple;
    }
    static boolean aRing(List<P> line){return line.getFirst().equals(line.getLast());}
    static P root(Map<P,P> parent,P p){
        while(!parent.get(p).equals(p))p=parent.get(p);
        return p;
    }
    static void trace(Set<P> surface,Consumer<List<P>> emit){
        Set<P> cells=new HashSet<>(surface);
        thin(cells);
        // Restore the ends shortened by erosion, without growing into unmapped land.
        for(P p:new TreeSet<>(cells)){
            var near=adjacent(cells,p);if(near.size()!=1)continue;
            P prev=near.getFirst(),at=p;
            for(int j=0;j<6;j++){
                P q=at.next(prev);
                if(!surface.contains(q)||!cells.add(q))break;
                prev=at;at=q;
            }
        }
        Map<P,List<P>> graph=new TreeMap<>();
        for(P p:cells)graph.put(p,adjacent(cells,p));
        // Collapse compact junction blobs. Only contract already connected forks.
        var parent=new HashMap<P,P>();
        for(P p:graph.keySet())if(graph.get(p).size()>2)parent.put(p,p);
        for(P p:graph.keySet())if(parent.containsKey(p))for(P first:graph.get(p)){
            P prev=p,q=first;
            while(graph.get(q).size()==2&&p.dist(q)<=5){
                var links=graph.get(q);P next=links.getFirst().equals(prev)?links.getLast():links.getFirst();
                prev=q;q=next;
            }
            if(parent.containsKey(q)&&p.dist(q)<=5){
                P a=root(parent,p),b=root(parent,q);
                if(!a.equals(b)&&a.dist(b)<=6)parent.put(b,a);
            }
        }
        var groups=new HashMap<P,List<P>>();
        for(P p:parent.keySet())groups.computeIfAbsent(root(parent,p),k->new ArrayList<>()).add(p);
        var centres=new HashMap<P,P>();
        for(var group:groups.values()){
            P centre=new P((int)Math.round(group.stream().mapToInt(P::x).average().orElseThrow()),
                           (int)Math.round(group.stream().mapToInt(P::z).average().orElseThrow()));
            for(P p:group)centres.put(p,centre);
        }
        Set<Edge> used=new HashSet<>();
        for(boolean cycle:new boolean[]{false,true})for(var e:graph.entrySet()){
            P start=e.getKey();
            if((e.getValue().size()==2)!=cycle)continue;
            for(P q:e.getValue()){
                if(!used.add(Edge.of(start,q)))continue;
                List<P> line=new ArrayList<>();line.add(start);line.add(q);
                P prev=start;
                while(graph.get(q).size()==2){
                    var links=graph.get(q);
                    P to=links.getFirst().equals(prev)?links.getLast():links.getFirst();
                    if(!used.add(Edge.of(q,to)))break;
                    line.add(to);prev=q;q=to;
                }
                P a=centres.getOrDefault(start,start),b=centres.getOrDefault(q,q);
                if(a.equals(b)&&line.size()<18)continue;
                if(line.size()<4&&(centres.containsKey(start)||centres.containsKey(q))&&
                    (graph.get(start).size()==1||graph.get(q).size()==1))continue;
                if(line.size()<10&&!a.equals(b)&&(centres.containsKey(start)||centres.containsKey(q))){
                    line.clear();line.add(a);line.add(b);
                }else{
                    line.set(0,a);line.set(line.size()-1,b);
                    if(centres.containsKey(start))while(line.size()>2&&line.get(1).dist(a)<4)line.remove(1);
                    if(centres.containsKey(q))while(line.size()>2&&line.get(line.size()-2).dist(b)<4)line.remove(line.size()-2);
                }
                emit.accept(line);
            }
        }
    }
}
