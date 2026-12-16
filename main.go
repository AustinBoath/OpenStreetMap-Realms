//go:build windows

// OpenStreetMap Realms launcher: starts the bundled Java runtime with the application. No console window.
package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"syscall"
	"time"
	"unsafe"
)

const version = "1.3.0"

func box(title, msg string) {
	t, _ := syscall.UTF16PtrFromString(title)
	m, _ := syscall.UTF16PtrFromString(msg)
	syscall.NewLazyDLL("user32.dll").NewProc("MessageBoxW").Call(0, uintptr(unsafe.Pointer(m)), uintptr(unsafe.Pointer(t)), 0x10)
}

func main() {
	exe, _ := os.Executable()
	root := filepath.Dir(exe)
	dir := installedBuild(root)
	java := filepath.Join(dir, "runtime", "bin", "javaw.exe")
	jar := filepath.Join(dir, "lib", "realms-"+version+".jar")
	for _, p := range []string{java, jar} {
		if _, err := os.Stat(p); err != nil {
			box("OpenStreetMap Realms", "A required file is missing:\n"+p+"\n\nPlease extract the whole folder again (don't move the exe out of it).")
			return
		}
	}
	logDir := filepath.Join(os.Getenv("APPDATA"), "OpenStreetMap Realms")
	os.MkdirAll(logDir, 0o755)
	logPath := filepath.Join(logDir, "launcher.log")
	lf, _ := os.Create(logPath)
	args := []string{"-Xmx1g", "-Dfile.encoding=UTF-8", "-Drealms.install=" + root, "-Drealms.web=" + filepath.Join(dir, "web"),
		"-cp", jar + ";" + filepath.Join(dir, "lib", "h2.jar"), "realms.Main"}
	args = append(args, os.Args[1:]...)
	cmd := exec.Command(java, args...)
	cmd.Dir = dir
	cmd.Stdout, cmd.Stderr = lf, lf
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	if err := cmd.Start(); err != nil {
		box("OpenStreetMap Realms", fmt.Sprintf("Could not start the bundled Java runtime:\n%v", err))
		return
	}
	done := make(chan error, 1)
	go func() { done <- cmd.Wait() }()
	select {
	case err := <-done: // exited within a few seconds = something is wrong
		box("OpenStreetMap Realms", fmt.Sprintf("The application stopped right after starting (%v).\n\nDetails were saved to:\n%s", err, logPath))
	case <-time.After(6 * time.Second):
		// running fine; this launcher can exit, the app keeps going
	}
}
