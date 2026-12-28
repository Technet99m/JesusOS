// Command peers starts two or four isolated, loopback-only WireGuard test networks.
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
	C       *stats    `json:"c,omitempty"`
	D       *stats    `json:"d,omitempty"`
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

func control(dir string, peers []*peer) (bool, error) {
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
	if len(id) != 1 || id[0] < 'a' || int(id[0]-'a') >= len(peers) {
		return false, errors.New("unknown command")
	}
	return false, peers[id[0]-'a'].change(action)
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
	return runPeers(ctx, dir, shared, 2)
}

func runPeers(ctx context.Context, dir string, shared bool, count int) (err error) {
	if err := createRunDir(dir); err != nil {
		return err
	}
	peers := make([]*peer, count)
	layout := networks(shared, count)
	s := report{Running: true, Shared: shared}
	records := []*stats{&s.A, &s.B}
	if count == 4 {
		s.C, s.D = &stats{}, &stats{}
		records = append(records, s.C, s.D)
	}
	defer func() {
		for _, p := range peers {
			if p != nil {
				p.close()
			}
		}
		for _, n := range layout {
			name := "client-" + n.name + ".conf"
			if e := os.Remove(filepath.Join(dir, name)); e != nil && !os.IsNotExist(e) {
				err = errors.Join(err, e)
			}
		}
		s.Running = false
		for _, r := range records {
			r.State = "stopped"
		}
		err = errors.Join(err, publish(dir, s))
	}()
	for i, n := range layout {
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
		for i, p := range peers {
			if *records[i], err = p.stats(); err != nil {
				return err
			}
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
	count := flag.Int("count", 2, "independent peers (2 or 4)")
	flag.Parse()
	if (*count != 2 && *count != 4) || *timeout <= 0 || *timeout > time.Hour || flag.NArg() != 0 {
		flag.Usage()
		os.Exit(2)
	}
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	ctx, cancel := context.WithTimeout(ctx, *timeout)
	defer cancel()
	if err := runPeers(ctx, *dir, *shared, *count); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
