// Disposable test harness for a static binary with no procfs, devices, network config or credentials.
package main

import (
	"fmt"
	"os"
	"os/exec"
	"syscall"
)

func main() {
	info, err := os.Lstat("root")
	if os.Getuid() != 0 || err != nil || !info.IsDir() || info.Mode().Perm()&0022 != 0 || info.Sys().(*syscall.Stat_t).Uid != 0 {
		os.Exit(1)
	}
	if _, err := os.Stat("/system/bin/getprop"); err != nil {
		os.Exit(1)
	}
	if len(os.Args) != 2 || (os.Args[1] != "parcel" && os.Args[1] != "practice" && os.Args[1] != "secure" && os.Args[1] != "dialog") {
		os.Exit(1)
	}
	c := exec.Command("/usr/local/bin/phone-probe", os.Args[1])
	c.Env = []string{"HOME=/nonexistent", "PATH=/usr/local/bin"}
	c.Dir = "/"
	c.Stdout = os.Stdout
	c.Stderr = os.Stderr
	c.SysProcAttr = &syscall.SysProcAttr{Chroot: "root", Credential: &syscall.Credential{Uid: 5901, Gid: 5901, Groups: []uint32{}}}
	if err := c.Run(); err != nil {
		fmt.Println("stage=phone-probe failed")
		os.Exit(1)
	}
	fmt.Println("identity uid=5901")
}
