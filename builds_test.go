package main
import("testing";"path/filepath";"os")
func TestActiveBuild(t *testing.T){
 root:=t.TempDir()
 write:=func(path,value string){
 if err:=os.MkdirAll(filepath.Dir(path),0755);err!=nil{t.Fatal(err)}
 if err:=os.WriteFile(path,[]byte(value),0644);err!=nil{t.Fatal(err)}
 }
 dir:=filepath.Join(root,"realms-updates","23")
 write(filepath.Join(root,"build-number.txt"),"22")
 write(filepath.Join(dir,"build-number.txt"),"23")
 if installedBuild(root)!=root{t.Fatal("partial build selected")}
 for _,p:=range []string{"runtime/bin/javaw.exe","lib/realms-1.3.0.jar","lib/h2.jar","web/id/iD.min.js"}{write(filepath.Join(dir,p),"data")}
 if installedBuild(root)!=dir{t.Fatal("new build ignored")}
 write(filepath.Join(root,"build-number.txt"),"24")
 if installedBuild(root)!=root{t.Fatal("downgrade")}
}
