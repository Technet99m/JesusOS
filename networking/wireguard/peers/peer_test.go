package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"golang.zx2c4.com/wireguard/wgctrl/wgtypes"
)

func waitReport(t *testing.T, dir string, ready func(report) bool) report {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		data, e := os.ReadFile(filepath.Join(dir, "status.json"))
		if e == nil {
			var s report
			if json.Unmarshal(data, &s) != nil || strings.Contains(string(data), "key") {
				t.Fatal("invalid status")
			}
			if ready(s) {
				return s
			}
		}
		time.Sleep(100 * time.Millisecond)
	}
	t.Fatal("timed out waiting for status")
	return report{}
}

func command(t *testing.T, dir, cmd string) {
	t.Helper()
	tmp := filepath.Join(dir, "test.pending")
	if err := os.WriteFile(tmp, []byte(cmd+"\n"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(tmp, filepath.Join(dir, "control")); err != nil {
		t.Fatal(err)
	}
}

// Load the same profile an emulator would receive. Replace its 10.0.2.2
// destination with literal host loopback when building the in-process client.
func client(t *testing.T, dir string, n network, port uint16) *tunnel {
	t.Helper()
	path := filepath.Join(dir, "client-"+n.name+".conf")
	info, err := os.Stat(path)
	if err != nil || info.Mode().Perm() != 0600 {
		t.Fatal("insecure or missing client profile")
	}
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	fields := map[string]string{}
	for _, line := range strings.Split(string(data), "\n") {
		if k, v, ok := strings.Cut(line, " = "); ok {
			fields[k] = v
		}
	}
	private, e1 := wgtypes.ParseKey(fields["PrivateKey"])
	remote, e2 := wgtypes.ParseKey(fields["PublicKey"])
	addresses := n.clientRoutes()
	if e1 != nil || e2 != nil || fields["Endpoint"] != fmt.Sprintf("10.0.2.2:%d", port) ||
		fields["Address"] != fmt.Sprintf("%s, %s", addresses[0], addresses[1]) ||
		fields["AllowedIPs"] != fmt.Sprintf("%s, %s", n.routes[0], n.routes[1]) || fields["DNS"] != "" {
		t.Fatal("profile mismatch")
	}
	c, err := newTunnel(n.client, private, remote, n.routes, port)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(c.dev.Close)
	return c
}

func probe(c *tunnel, n network, family int, timeout time.Duration) error {
	transport := &http.Transport{DialContext: c.stack.DialContext, DisableKeepAlives: true}
	client := &http.Client{Transport: transport, Timeout: timeout}
	resp, err := client.Get("http://" + netip.AddrPortFrom(n.server[family], 8080).String() + "/health")
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 64))
	if err != nil || resp.StatusCode != 200 || string(body) != "peer-"+n.name+"\n" {
		return errors.New("incorrect health response")
	}
	addr := n.server[family]
	dns, err := c.stack.DialUDPAddrPort(netip.AddrPort{}, netip.AddrPortFrom(addr, 53))
	if err != nil {
		return err
	}
	defer dns.Close()
	if err = dns.SetDeadline(time.Now().Add(timeout)); err != nil {
		return err
	}
	q := append([]byte{0xab, 0xcd}, question(addr)...)
	if _, err = dns.Write(q); err != nil {
		return err
	}
	buf := make([]byte, 512)
	size, err := dns.Read(buf)
	if err != nil {
		return err
	}
	q[2] = 0x85
	q[7] = 1
	if size != len(q)+12+addr.BitLen()/8 || !bytes.Equal(buf[:len(q)], q) || !bytes.Equal(buf[len(q)+12:size], addr.AsSlice()) {
		return errors.New("incorrect DNS answer")
	}
	return nil
}

func verifyBoth(t *testing.T, clients [2]*tunnel, networks [2]network) {
	t.Helper()
	results := make(chan error, 4)
	for i, c := range clients {
		for family := range 2 {
			go func() { results <- probe(c, networks[i], family, 3*time.Second) }()
		}
	}
	for range 4 {
		if err := <-results; err != nil {
			t.Error(err)
		}
	}
	if t.Failed() {
		t.FailNow()
	}
}

func (s report) peer(i int) stats {
	return [2]stats{s.A, s.B}[i]
}

func TestPeers(t *testing.T) {
	for _, shared := range []bool{false, true} {
		t.Run(fmt.Sprintf("shared=%v", shared), func(t *testing.T) {
			dir := filepath.Join(t.TempDir(), "private")
			ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
			end := make(chan error, 1)
			go func() { end <- run(ctx, dir, shared); close(end) }()
			t.Cleanup(func() {
				cancel()
				if err := <-end; err != nil {
					t.Error(err)
				}
			})
			started := waitReport(t, dir, func(s report) bool { return s.Running })
			info, err := os.Stat(dir)
			if err != nil || info.Mode().Perm() != 0700 || started.Shared != shared || started.A.Port == started.B.Port {
				t.Fatal("invalid test directory or listeners")
			}
			networks := plan(shared)
			clients := [2]*tunnel{client(t, dir, networks[0], started.A.Port), client(t, dir, networks[1], started.B.Port)}
			verifyBoth(t, clients, networks)
			initial := waitReport(t, dir, func(s report) bool {
				return s.A.V4 > 0 && s.A.V6 > 0 && s.B.V4 > 0 && s.B.V6 > 0 && s.A.DNS4 > 0 && s.A.DNS6 > 0 && s.B.DNS4 > 0 && s.B.DNS6 > 0
			})
			for _, p := range []stats{initial.A, initial.B} {
				if p.Handshake == 0 || p.RX == 0 || p.TX == 0 {
					t.Fatal("missing WireGuard counters")
				}
			}
			t.Logf("initial A=%+v B=%+v", initial.A, initial.B)
			if shared {
				for _, outage := range []struct {
					target        int
					action, state string
				}{
					{0, "drop", "dropped"},
					{1, "drop", "dropped"},
					{0, "down", "down"},
				} {
					target, other := outage.target, 1-outage.target
					name := networks[target].name
					command(t, dir, outage.action+"-"+name)
					before := waitReport(t, dir, func(s report) bool { return s.peer(target).State == outage.state })
					if err := probe(clients[target], networks[target], 0, 500*time.Millisecond); !errors.Is(err, context.DeadlineExceeded) {
						t.Fatalf("expected peer %s timeout, got %v", name, err)
					}
					for family := range 2 {
						if err := probe(clients[other], networks[other], family, 3*time.Second); err != nil {
							t.Fatal(err)
						}
					}
					prev := before.peer(other)
					after := waitReport(t, dir, func(s report) bool {
						now := s.peer(other)
						return now.V4 > prev.V4 && now.V6 > prev.V6 && now.DNS4 > prev.DNS4 && now.DNS6 > prev.DNS6
					})
					silent, active := after.peer(target), after.peer(other)
					if silent.V4 != before.peer(target).V4 || silent.V6 != before.peer(target).V6 ||
						active.State != "up" || active.Handshake != initial.peer(other).Handshake ||
						active.RX <= prev.RX || active.TX <= prev.TX {
						t.Fatalf("traffic was not isolated: A %+v -> %+v B %+v -> %+v", before.A, after.A, before.B, after.B)
					}
					t.Logf("%s timed out A=%+v B=%+v", name, after.A, after.B)
					command(t, dir, "up-"+name)
					restored := waitReport(t, dir, func(s report) bool { return s.peer(target).State == "up" })
					if restored.A.Port != initial.A.Port || restored.B.Port != initial.B.Port {
						t.Fatal("port changed on recovery")
					}
					if outage.state == "down" {
						// Recreate only the stopped peer's client to initiate a fresh handshake immediately.
						clients[target].dev.Close()
						clients[target] = client(t, dir, networks[target], initial.peer(target).Port)
					}
					verifyBoth(t, clients, networks)
				}
			}
			command(t, dir, "stop")
			if err := <-end; err != nil {
				t.Fatal(err)
			}
			final := waitReport(t, dir, func(s report) bool { return !s.Running })
			if shared && (final.A.Handshake <= initial.A.Handshake || final.B.Handshake != initial.B.Handshake) {
				t.Fatal("only A should have rekeyed")
			}
			t.Logf("final A=%+v B=%+v", final.A, final.B)
			for _, name := range []string{"client-a.conf", "client-b.conf", "control"} {
				if _, err := os.Stat(filepath.Join(dir, name)); !os.IsNotExist(err) {
					t.Fatal("cleanup incomplete")
				}
			}
		})
	}
}

func TestLoopbackOnly(t *testing.T) {
	b := new(loopbackBind)
	for _, s := range []string{"0.0.0.0:12345", "[::]:80", "10.0.2.2:80", "example.com:80"} {
		if _, err := b.ParseEndpoint(s); err == nil {
			t.Fatal("accepted a non-loopback endpoint")
		}
	}
	_, port, err := b.Open(0)
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	if port == 0 || b.socket.Load().LocalAddr().(*net.UDPAddr).AddrPort().Addr() != localhost {
		t.Fatal("incorrect UDP binding")
	}
}

func TestExistingDirectory(t *testing.T) {
	dir := t.TempDir()
	if err := run(context.Background(), dir, false); !os.IsExist(err) {
		t.Fatal("must refuse an existing directory")
	}
}

func TestGitCheckoutRefused(t *testing.T) {
	root := t.TempDir()
	if err := os.Mkdir(filepath.Join(root, ".git"), 0700); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(t.TempDir(), "link")
	if err := os.Symlink(root, link); err != nil {
		t.Fatal(err)
	}
	if err := createRunDir(filepath.Join(link, "private")); err == nil {
		t.Fatal("accepted a checkout via symlink")
	}
}

func TestCancelledRunRemovesKeys(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	dir := filepath.Join(t.TempDir(), "run")
	end := make(chan error, 1)
	go func() { end <- run(ctx, dir, false) }()
	waitReport(t, dir, func(s report) bool { return s.Running })
	cancel()
	if err := <-end; err != nil {
		t.Fatal(err)
	}
	entries, err := os.ReadDir(dir)
	if err != nil || len(entries) != 1 || entries[0].Name() != "status.json" {
		t.Fatal("failed to clean up on cancellation")
	}
}
