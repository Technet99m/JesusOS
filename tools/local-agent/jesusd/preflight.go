package main

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"syscall"
	"time"
)

const (
	preflightTime    = 25 * time.Second // for all checks, which run side by side
	maxVersionOutput = 256
)

// preflightPlace is what preflight checks. Tests use other places.
type preflightPlace struct {
	codex string
	certs []string // directories with Android's CA certificates; the first usable one counts
	dial  func(ctx context.Context, host string) (net.Conn, error)
	limit time.Duration
}

// preflight reports whether the phone could use Codex, without using an account:
//
//	auth     auth.openai.com proves its identity over TLS
//	model    chatgpt.com proves its identity over TLS
//	runtime  the bundled Codex runs and has the expected version
//
// It says nothing about being signed in or about access to a model. It sends no HTTP
// request, reads no credentials and writes no files. All three keys are always present.
func preflight(ctx context.Context) map[string]bool {
	return preflightPlace{codex: binDir + "/codex",
		certs: []string{"/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts"},
		dial:  dialAndroid, limit: preflightTime}.check(ctx)
}

func (p preflightPlace) check(ctx context.Context) map[string]bool {
	ctx, cancel := context.WithTimeout(ctx, p.limit)
	defer cancel()
	auth, model := make(chan bool, 1), make(chan bool, 1)
	roots := systemRoots(p.certs)
	go func() { auth <- p.reaches(ctx, "auth.openai.com", roots) }()
	go func() { model <- p.reaches(ctx, "chatgpt.com", roots) }()
	works := p.runs(ctx)
	return map[string]bool{"auth": <-auth, "model": <-model, "runtime": works}
}

// reaches completes a TLS handshake with host and hangs up.
func (p preflightPlace) reaches(ctx context.Context, host string, roots *x509.CertPool) bool {
	if roots == nil { // tls would look for the CA certificates of ordinary Linux
		return false
	}
	c, err := p.dial(ctx, host)
	if err != nil {
		return false
	}
	defer c.Close()
	return tls.Client(c, &tls.Config{ServerName: host, RootCAs: roots, MinVersion: tls.VersionTLS12}).HandshakeContext(ctx) == nil
}

// systemRoots reads the certificates that writeCertificates would give to Codex, but
// writes no file. It returns nil if there are none.
func systemRoots(dirs []string) *x509.CertPool {
	for _, dir := range dirs {
		entries, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		pool, found, left := x509.NewCertPool(), false, int64(maxBundle)
		for _, e := range entries {
			if !e.Type().IsRegular() || strings.HasPrefix(e.Name(), ".") {
				continue
			}
			f, err := os.Open(filepath.Join(dir, e.Name()))
			if err != nil {
				return nil
			}
			rest, err := io.ReadAll(io.LimitReader(f, left+1))
			f.Close()
			left -= int64(len(rest))
			if err != nil || left < 0 {
				return nil
			}
			for {
				var block *pem.Block
				if block, rest = pem.Decode(rest); block == nil {
					break
				}
				if block.Type != "CERTIFICATE" {
					continue
				}
				// One that Go cannot read is only not trusted.
				if c, err := x509.ParseCertificate(block.Bytes); err == nil {
					pool.AddCert(c)
					found = true
				}
			}
		}
		if found {
			return pool
		}
	}
	return nil
}

// runs reports whether Codex starts and is the version that jesusd was written for.
func (p preflightPlace) runs(ctx context.Context) bool {
	cmd := exec.CommandContext(ctx, p.codex, "--version")
	// Even for --version, Codex reads .env and makes directories in its home. Nothing can
	// exist below /dev/null, so it finds and leaves nothing.
	cmd.Env = []string{"HOME=/dev/null", "CODEX_HOME=/dev/null", "TMPDIR=/dev/null", "PATH=/system/bin",
		"LANG=C.UTF-8", "RUST_LOG=off", "DO_NOT_TRACK=1"}
	cmd.Dir = "/"
	var out bytes.Buffer
	cmd.Stdout = &limited{&out, maxVersionOutput}
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true, Pdeathsig: syscall.SIGKILL}
	cmd.Cancel = func() error { return syscall.Kill(-cmd.Process.Pid, syscall.SIGKILL) }
	cmd.WaitDelay = time.Second
	// Pdeathsig follows the thread that starts Codex.
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	return cmd.Run() == nil && out.String() == "codex-cli "+codexVersion+"\n"
}
