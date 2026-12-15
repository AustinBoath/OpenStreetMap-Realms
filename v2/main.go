package main

import (
 "fmt"
 "os"
 "os/exec"
 "path/filepath"
 "runtime"
)

func main() {
 if len(os.Args)!=2 { fmt.Fprintln(os.Stderr,"Usage: realms <planet website URL>"); os.Exit(2) }
 // Development entry point only; managed engine provisioning is not implemented.
 url:=os.Args[1]
 if url!="http://127.0.0.1:3000" { fmt.Fprintln(os.Stderr,"Only the local development endpoint is supported"); os.Exit(2) }
 var cmd *exec.Cmd
 switch runtime.GOOS {
 case "windows": cmd=exec.Command("rundll32","url.dll,FileProtocolHandler",url)
 case "darwin": cmd=exec.Command("open",url)
 default: cmd=exec.Command("xdg-open",url)
 }
 if err:=cmd.Run(); err!=nil { fmt.Fprintln(os.Stderr,err); os.Exit(1) }
 dir,err:=os.UserConfigDir(); if err==nil { fmt.Println("Future planet storage:",filepath.Join(dir,"OpenStreetMap Realms","planets")) }
}
