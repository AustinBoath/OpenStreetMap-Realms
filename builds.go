package main

import (
 "os"
 "path/filepath"
 "strconv"
 "strings"
)

func buildNumber(dir string) int64 {
 data,err:=os.ReadFile(filepath.Join(dir,"build-number.txt"))
 if err!=nil{return 0}
 n,_:=strconv.ParseInt(strings.TrimSpace(string(data)),10,64)
 return n
}

// Only complete, atomically published builds have numeric directory names.
func installedBuild(root string) string {
 best,number:=root,buildNumber(root)
 updates:=filepath.Join(root,"realms-updates")
 entries,_:=os.ReadDir(updates)
 for _,entry:=range entries{
   if !entry.IsDir(){continue}
   n,err:=strconv.ParseInt(entry.Name(),10,64)
   if err!=nil || n<=number {continue}
   dir:=filepath.Join(updates,entry.Name())
   if buildNumber(dir)!=n{continue}
   ok:=true
   for _,p:=range []string{"runtime/bin/javaw.exe","lib/realms-1.3.0.jar","lib/h2.jar","web/id/iD.min.js"} {
     info,err:=os.Stat(filepath.Join(dir,p))
     if err!=nil||info.IsDir()||info.Size()==0{ok=false;break}
   }
   if ok{best,number=dir,n}
 }
 return best
}
