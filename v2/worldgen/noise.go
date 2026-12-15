// Package worldgen provides deterministic procedural land masks.
package worldgen

import ("math"; "math/rand"; "fmt")

type Config struct {
 Seed int64
 Mode string
 Continents int
 IslandKM2 float64
 Latitude float64
}
type Generator struct { p [512]int; c Config; centers [][2]float64 }
func New(c Config) (*Generator,error) {
 if c.Mode!="continental" && c.Mode!="country" {return nil,fmt.Errorf("unknown mode")}
 if c.Mode=="continental" && (c.Continents<4 || c.Continents>8) {return nil,fmt.Errorf("choose 4–8 continents")}
 if c.Mode=="country" && (!(c.IslandKM2>=1 && c.IslandKM2<=270000) || math.Abs(c.Latitude)>60 || math.IsNaN(c.Latitude)) {return nil,fmt.Errorf("invalid island area or latitude")}
 r:=rand.New(rand.NewSource(c.Seed)); g:=&Generator{c:c}
 p:=r.Perm(256); for i:=range g.p {g.p[i]=p[i%256]}
 for i:=0;i<c.Continents;i++ {g.centers=append(g.centers,[2]float64{-180+(float64(i)+0.5)*360/float64(c.Continents),-40+r.Float64()*80})}
 return g,nil
}
func fade(t float64) float64{return t*t*t*(t*(t*6-15)+10)}
func lerp(a,b,t float64) float64{return a+t*(b-a)}
func grad(h int,x,y float64) float64 {switch h&3 {case 0:return x+y;case 1:return -x+y;case 2:return x-y;default:return -x-y}}
func (g *Generator) noise(x,y float64) float64 {
 fx,fy:=math.Floor(x),math.Floor(y); X,Y:=int(fx)&255,int(fy)&255
 x-=fx;y-=fy;u,v:=fade(x),fade(y)
 a,b:=g.p[X]+Y,g.p[X+1]+Y
 return lerp(lerp(grad(g.p[a],x,y),grad(g.p[b],x-1,y),u),lerp(grad(g.p[a+1],x,y-1),grad(g.p[b+1],x-1,y-1),u),v)
}
func (g *Generator) detail(x,y float64) float64 {
 return .55*g.noise(x+13.7,y+9.2)+.28*g.noise(x*2+31.1,y*2+7.4)+.12*g.noise(x*4+5.2,y*4+19.1)+.05*g.noise(x*8+7.8,y*8+2.3)
}
func wrap(x float64) float64{return x-360*math.Floor((x+180)/360)}
// Land reports a preliminary land mask, not an area-calibrated polygon.
// Country mode is centered on longitude zero; area is nominal.
func (g *Generator) Land(lon,lat float64) bool {
 if math.IsNaN(lon)||math.IsNaN(lat)||math.IsInf(lon,0)||math.Abs(lat)>85{return false}
 if g.c.Mode=="country" {
  r:=math.Sqrt(g.c.IslandKM2/math.Pi)
  x:=wrap(lon)*111.195*math.Cos(g.c.Latitude*math.Pi/180)/r
  y:=(lat-g.c.Latitude)*111.195/r
  return math.Hypot(x,y)<1+.30*g.detail(x*3,y*3)
 }
 for _,c:=range g.centers {
  x:=wrap(lon-c[0])/(130/float64(g.c.Continents)); y:=(lat-c[1])/24
  d:=math.Hypot(x,y)
  if d<1+.55*g.detail(x*3+c[0],y*3+c[1]) {return true}
  if d>1.1 && d<1.7 && g.detail(x*5+c[0],y*5+c[1])>.32 {return true}
 }
 return false
}
