// Command sessiond connects the JesusOS assistant to a Codex app-server that runs
// on the same device, inside the Android guest. It listens only on an abstract
// Unix socket and serves only the UID pinned for the assistant app.
//
// It never signs in, never creates credentials and never prints content. See
// README.md for the socket contract.
package main

import (
	"context"
	"fmt"
	"os"
	"os/signal"
	"syscall"
)

const (
	endpoint = "@org.jesusos.assistant.session.v1"
	guestUID = 5901
)

func main() {
	if len(os.Args) != 1 || os.Getuid() != guestUID || os.Geteuid() != guestUID {
		fmt.Fprintln(os.Stderr, "sessiond: refused")
		os.Exit(2)
	}
	syscall.Umask(0o077)
	d := newDaemon(options{
		codex: "/usr/local/bin/codex",
		mcp:   "/usr/local/bin/phone-mcp",
		home:  "/home/agent",
		base:  "/home/agent/assistant",
		work:  "/work/assistant",
		pin:   "/etc/jesusos-assistant-uid",
	})
	ctx, cancel := signal.NotifyContext(context.Background(), syscall.SIGTERM, syscall.SIGINT)
	defer cancel()
	if err := d.serve(ctx, endpoint, func() { fmt.Println("sessiond: ready") }); err != nil {
		fmt.Fprintln(os.Stderr, "sessiond: unavailable")
		os.Exit(1)
	}
}
