// Command peers starts two isolated, loopback-only WireGuard test networks.
// It creates no host interfaces and does not change host routes or DNS.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"
)

type report struct {
	Updated time.Time `json:"updated_at"`
	Running bool      `json:"running"`
	Shared  bool      `json:"shared_address"`
	A       stats     `json:"a"`
	B       stats     `json:"b"`
}

func publish(dir string, s report) error {
	s.Updated = time.Now().UTC()
	data, err := json.MarshalIndent(s, "", "  ")
	if err != nil {
		return err
	}
	tmp := filepath.Join(dir, "status.next")
	if err := os.WriteFile(tmp, append(data, '\n'), 0600); err != nil {
		return err
	}
	return os.Rename(tmp, filepath.Join(dir, "status.json"))
}

func control(dir string, peers [2]*peer) (bool, error) {
	path := filepath.Join(dir, "control")
	stat, err := os.Lstat(path)
	if os.IsNotExist(err) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	if !stat.Mode().IsRegular() || stat.Size() > 32 {
		return false, errors.New("invalid control file")
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return false, err
	}
	if err := os.Remove(path); err != nil {
		return false, err
	}
	cmd := strings.TrimSpace(string(data))
	if cmd == "stop" {
		return true, nil
	}
	action, id, _ := strings.Cut(cmd, "-")
	switch id {
	case "a":
		return false, peers[0].change(action)
	case "b":
		return false, peers[1].change(action)
	default:
		return false, errors.New("unknown command")
	}
}

func createRunDir(dir string) error {
	if !filepath.IsAbs(dir) || dir != filepath.Clean(dir) {
		return errors.New("-dir must be a new absolute directory outside the checkout")
	}
	parent, err := filepath.EvalSymlinks(filepath.Dir(dir))
	if err != nil {
		return err
	}
	for {
		if _, err := os.Lstat(filepath.Join(parent, ".git")); err == nil {
			return errors.New("refusing to create profiles inside a Git checkout")
		} else if !os.IsNotExist(err) {
			return err
		}
		if parent == filepath.Dir(parent) {
			break
		}
		parent = filepath.Dir(parent)
	}
	return os.Mkdir(dir, 0700)
}

func run(ctx context.Context, dir string, shared bool) (err error) {
	if err := createRunDir(dir); err != nil {
		return err
	}
	var peers [2]*peer
	s := report{Running: true, Shared: shared}
	defer func() {
		for _, p := range peers {
			if p != nil {
				p.close()
			}
		}
		for _, name := range []string{"client-a.conf", "client-b.conf"} {
			if e := os.Remove(filepath.Join(dir, name)); e != nil && !os.IsNotExist(e) {
				err = errors.Join(err, e)
			}
		}
		s.Running = false
		s.A.State = "stopped"
		s.B.State = "stopped"
		err = errors.Join(err, publish(dir, s))
	}()
	for i, n := range plan(shared) {
		p, conf, e := startPeer(n)
		if e != nil {
			return e
		}
		peers[i] = p
		if e := os.WriteFile(filepath.Join(dir, "client-"+n.name+".conf"), conf, 0600); e != nil {
			return e
		}
	}
	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	for {
		stopping, e := control(dir, peers)
		if e != nil {
			return e
		}
		if s.A, err = peers[0].stats(); err != nil {
			return err
		}
		if s.B, err = peers[1].stats(); err != nil {
			return err
		}
		if stopping || ctx.Err() != nil {
			return nil
		}
		if err := publish(dir, s); err != nil {
			return err
		}
		select {
		case <-ctx.Done():
		case <-ticker.C:
		}
	}
}

func main() {
	dir := flag.String("dir", "", "new absolute path for private client configs and status.json")
	shared := flag.Bool("shared-address", false, "use the same Android client addresses on both independent peers")
	timeout := flag.Duration("timeout", 15*time.Minute, "maximum test duration, up to 1h")
	flag.Parse()
	if *timeout <= 0 || *timeout > time.Hour || flag.NArg() != 0 {
		flag.Usage()
		os.Exit(2)
	}
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	ctx, cancel := context.WithTimeout(ctx, *timeout)
	defer cancel()
	if err := run(ctx, *dir, *shared); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
