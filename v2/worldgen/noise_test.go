package worldgen
import "testing"
func TestCountry(t *testing.T) {
 c:=Config{Seed:42,Mode:"country",IslandKM2:735,Latitude:-35}
 a,e:=New(c);if e!=nil{t.Fatal(e)}
 b,e:=New(c);if e!=nil{t.Fatal(e)}
 if !a.Land(0,-35)||a.Land(20,-35){t.Fatal("country center or distant ocean incorrect")}
 for x:=-20;x<=20;x++ {for y:=-20;y<=20;y++ {lon,lat:=float64(x)/100,-35+float64(y)/100;if a.Land(lon,lat)!=b.Land(lon,lat){t.Fatal("non-deterministic seed")}}}
}
func TestContinental(t *testing.T){
 g,e:=New(Config{Seed:42,Mode:"continental",Continents:6});if e!=nil{t.Fatal(e)}
 for _,c:=range g.centers {if !g.Land(c[0],c[1]){t.Fatal("missing continental center")}}
 if g.Land(0,85){t.Fatal("unexpected polar land")}
}
func TestInvalid(t *testing.T){if _,e:=New(Config{Mode:"continental",Continents:3});e==nil{t.Fatal("accepted invalid continent count")}}
