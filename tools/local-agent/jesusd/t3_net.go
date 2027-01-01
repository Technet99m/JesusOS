package main

import (
	"context"
	"errors"
	"net"
	"os"
	"path/filepath"
	"strings"
	"syscall"
)

// The Codex that T3 starts needs the same relay and CA certificates as a login. T3 does not
// need them: it only serves loopback, and it hands its environment to every terminal and
// provider. So the relay's URL goes to .codex/.env, which Codex itself loads and which lies
// beside the far more valuable auth.json. T3's environment gets only codexArgs.
//
// This hides the password from T3's process, screens and logs, and from other apps. Code
// that runs under this UID can still read the file. All it gains is TLS to relayHosts.
//
// Codex lets .env win over its environment, so logins and vision use this relay as well.

const (
	envMark    = " # jesusd" // ends each line that jesusd owns in .env
	maxEnvFile = 64 << 10
)

// proxyNames would show the password in the output of an agent's `env`.
var proxyNames = []string{"HTTPS_PROXY", "HTTP_PROXY", "ALL_PROXY"}

// codexArgs is a variable for T3, which adds these arguments to every app-server. They turn
// Codex's telemetry off and blank the proxy in the shells of agents. Setting single keys
// keeps the rest of the user's shell_environment_policy. A snapshot would copy the proxy
// to a file and restore it.
func codexArgs() string {
	args := "T3CODE_CODEX_LAUNCH_ARGS=-c analytics.enabled=false -c 'otel.metrics_exporter=\"none\"'" +
		" -c check_for_update_on_startup=false --disable shell_snapshot"
	// Android checks Phone Use access for app discovery and grants a task
	// to the current chat turn. Prompting in T3 for each tap would require
	// leaving the app under control. This setting applies only to the
	// built-in phone, system and device servers, never to shell commands.
	args += ` -c 'mcp_servers.phone={command="/product/bin/jos/phone-mcp",args=["--android","--interactive"],env_vars=["CODEX_HOME"],default_tools_approval_mode="approve",tool_timeout_sec=55}'`
	// Ordinary controls such as volume and brightness, in the background and without
	// Phone Use. Android checks this runtime, limits values to the range and reads them
	// back. These never ask. What needs the user's OK must not be among them.
	args += ` -c 'mcp_servers.system={command="/product/bin/jos/phone-mcp",args=["--android","--system"],default_tools_approval_mode="approve",tool_timeout_sec=15}'`
	// Typed device actions. Android decides which ones wait for the user, asks on the phone
	// for up to two minutes and runs the action itself. Approving the tool call here does
	// not approve the action.
	args += ` -c 'mcp_servers.device={command="/product/bin/jos/phone-mcp",args=["--android","--actions"],env_vars=["CODEX_HOME"],default_tools_approval_mode="approve",tool_timeout_sec=150}'`
	for _, name := range proxyNames {
		args += " -c 'shell_environment_policy.set." + name + "=\"\"'"
	}
	return args
}

// openNetwork gives T3's Codex its network until ctx ends. Call it before start. T3 works
// without it, so a failure must not stop the daemon.
func (d *daemon) openNetwork(ctx context.Context, certs []string, dial func(context.Context, string) (net.Conn, error)) error {
	codex := filepath.Join(d.home, ".codex")
	if err := os.Mkdir(codex, 0o700); err != nil && !errors.Is(err, os.ErrExist) || !private(codex) {
		return errLogin
	}
	env, ca := filepath.Join(codex, ".env"), filepath.Join(codex, "jesusd-ca.pem")
	ctx, cancel := context.WithCancel(ctx)
	err := writeCertificates(ca, certs)
	var proxy string
	if err == nil {
		proxy, err = startRelay(ctx, dial)
	}
	if err == nil {
		lines := []string{"SSL_CERT_FILE='" + ca + "'", "NO_PROXY='127.0.0.1,localhost,::1'"}
		for _, name := range proxyNames {
			lines = append(lines, name+"='"+proxy+"'")
		}
		err = writeEnv(env, lines)
	}
	if err != nil {
		cancel()
		// Another app may own the port of an earlier start by now.
		writeEnv(env, nil)
		return errLogin
	}
	context.AfterFunc(ctx, cancel)
	return nil
}

// writeEnv replaces jesusd's lines in Codex's .env and keeps all others. The new ones come
// last, because the last one counts.
func writeEnv(path string, lines []string) error {
	var old []byte
	st, err := os.Lstat(path)
	switch {
	case errors.Is(err, os.ErrNotExist):
	case err != nil || !st.Mode().IsRegular() || st.Size() > maxEnvFile ||
		int(st.Sys().(*syscall.Stat_t).Uid) != os.Getuid():
		return errLogin
	default:
		if old, err = os.ReadFile(path); err != nil {
			return errLogin
		}
	}
	var out strings.Builder
	for line := range strings.Lines(string(old)) {
		if !strings.HasSuffix(strings.TrimRight(line, "\r\n"), envMark) {
			out.WriteString(line)
		}
	}
	if s := out.String(); len(lines) != 0 && s != "" && !strings.HasSuffix(s, "\n") {
		out.WriteByte('\n')
	}
	for _, line := range lines {
		out.WriteString(line + envMark + "\n")
	}
	if out.String() == string(old) {
		return nil
	}
	fresh := path + ".jesusd"
	if os.WriteFile(fresh, []byte(out.String()), 0o600) != nil || os.Rename(fresh, path) != nil {
		return errLogin
	}
	return nil
}
