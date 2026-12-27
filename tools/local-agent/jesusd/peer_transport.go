package main

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// An origin and its private CA belong to a single link, never to the
// provider, other links, the system trust store or subprocess environments.
func peerOrigin(raw string) (*url.URL, error) {
	u, err := url.Parse(raw)
	if err != nil || u.Scheme != "https" || u.Host == "" || u.User != nil || u.Opaque != "" || u.RawQuery != "" || u.ForceQuery || u.Fragment != "" || u.Path != "" && u.Path != "/" {
		return nil, refused
	}
	host := u.Hostname()
	if len(host) > 253 || !peerHost.MatchString(host) || strings.EqualFold(host, "localhost") || strings.HasSuffix(strings.ToLower(host), ".localhost") || strings.HasSuffix(u.Host, ":") {
		return nil, refused
	}
	if ip, err := netip.ParseAddr(host); err == nil && !ip.IsGlobalUnicast() {
		return nil, refused
	}
	if u.Port() != "" {
		if port, err := strconv.ParseUint(u.Port(), 10, 16); err != nil || port == 0 {
			return nil, refused
		}
	}
	u.Path = ""
	return u, nil
}

var peerHost = regexp.MustCompile(`^[a-zA-Z0-9][-a-zA-Z0-9.]*[a-zA-Z0-9]$`)

func (d *daemon) transportForPeer(origin *url.URL, ca string) (*http.Transport, error) {
	var bundle []byte
	if ca != "" {
		bundle = []byte(ca)
	} else {
		var err error
		bundle, err = os.ReadFile(filepath.Join(d.home, ".codex", "jesusd-ca.pem"))
		if err != nil || len(bundle) > maxBundle {
			return nil, refused
		}
	}
	roots := x509.NewCertPool()
	if !roots.AppendCertsFromPEM(bundle) {
		return nil, refused
	}
	dial := d.channels.dial
	return &http.Transport{DialContext: dial, DisableCompression: true, IdleConnTimeout: time.Minute, ResponseHeaderTimeout: 30 * time.Second, TLSHandshakeTimeout: 10 * time.Second, TLSClientConfig: &tls.Config{RootCAs: roots, ServerName: origin.Hostname(), MinVersion: tls.VersionTLS12}}, nil
}

type peerRoute struct {
	addr     string
	api      *replyAPI
	server   *http.Server
	lifetime context.Context
	cancel   context.CancelFunc
}

func (r *peerRoute) close() {
	if r == nil {
		return
	}
	r.cancel()
	r.server.Close()
	r.api.client.CloseIdleConnections()
}

// T3 is given a stable loopback address only. Bind before starting T3 and
// hold until after it exits. Never retarget an existing link or add an
// Authorization header on a caller's behalf. No arbitrary destination,
// redirects, cookies or public listener.
func (d *daemon) peerHTTPS(origin *url.URL, ca string) (*replyAPI, error) {
	tr, err := d.transportForPeer(origin, ca)
	if err != nil {
		return nil, err
	}
	return &replyAPI{client: &http.Client{Transport: tr, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}, origin: origin.String()}, nil
}

type remoteIdentity struct{ EnvironmentID, Label, ServerVersion string }

func (a *replyAPI) identity(ctx context.Context, expected string) (remoteIdentity, error) {
	var remote remoteIdentity
	if err := a.get(ctx, "/.well-known/t3/environment", &remote); err != nil {
		return remote, err
	}
	if !routeID.MatchString(remote.EnvironmentID) || remote.EnvironmentID == "local" || expected != "" && expected != remote.EnvironmentID || remote.ServerVersion != "0.1.18" || len(remote.Label) > 256 {
		return remote, refused
	}
	return remote, nil
}

func servePeer(origin *url.URL, api *replyAPI, env, addr string) (*peerRoute, error) {
	if !routeID.MatchString(env) || env == "local" {
		return nil, refused
	}
	if addr == "" {
		addr = "127.0.0.1:0"
	} else {
		ap, err := netip.ParseAddrPort(addr)
		if err != nil || ap.Addr() != netip.MustParseAddr("127.0.0.1") || ap.Port() < 1024 {
			return nil, refused
		}
	}
	l, err := net.Listen("tcp4", addr)
	if err != nil {
		return nil, disconnected
	}
	addr = l.Addr().String()
	quiet := log.New(io.Discard, "", 0)
	proxy := &httputil.ReverseProxy{Transport: api.client.Transport, FlushInterval: -1, ErrorLog: quiet, Rewrite: func(p *httputil.ProxyRequest) {
		p.SetURL(origin)
		p.Out.Host = origin.Host
		p.Out.Header.Del("Cookie")
		p.Out.Header.Del("Accept-Encoding")
		p.Out.Header.Del("Referer")
	}, ModifyResponse: func(r *http.Response) error {
		if r.StatusCode >= 300 && r.StatusCode < 400 {
			return errors.New("unexpected redirect")
		}
		if r.Request.URL.Path == "/.well-known/t3/environment" {
			defer r.Body.Close()
			body, err := io.ReadAll(io.LimitReader(r.Body, (64<<10)+1))
			var remote remoteIdentity
			if err != nil || len(body) > 64<<10 || r.StatusCode != 200 || json.Unmarshal(body, &remote) != nil || remote.EnvironmentID != env || remote.ServerVersion != "0.1.18" {
				return refused
			}
			r.Body = io.NopCloser(bytes.NewReader(body))
		}
		r.Header.Del("Set-Cookie")
		return nil
	}}
	life, cancel := context.WithCancel(context.Background())
	server := &http.Server{ErrorLog: quiet, ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 45 * time.Second, MaxHeaderBytes: 64 << 10, Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if life.Err() != nil && r.URL.Path != "/oauth/mcp/revoke" && r.URL.Path != "/.well-known/t3/environment" {
			w.WriteHeader(403)
			return
		}
		if r.Host != addr || r.Header.Get("Origin") != "" || r.URL.IsAbs() {
			w.WriteHeader(403)
			return
		}
		switch r.URL.EscapedPath() {
		case "/.well-known/t3/environment", "/oauth/mcp/register", "/oauth/mcp/decision", "/oauth/mcp/token", "/oauth/mcp/revoke", "/mcp", "/api/links/thread/stream":
		default:
			w.WriteHeader(403)
			return
		}
		if r.URL.Path == "/oauth/mcp/decision" || r.URL.Path == "/oauth/mcp/token" {
			if !translateResource(r, origin.String()+"/mcp") {
				w.WriteHeader(400)
				return
			}
		}
		proxy.ServeHTTP(w, r)
	})}
	go server.Serve(&limitedListener{l, make(chan struct{}, 16)})
	return &peerRoute{addr, api, server, life, cancel}, nil
}

// OAuth resource is the public T3 endpoint. Only the relay address
// changes here, never a callback, requested scope or bearer.
func translateResource(r *http.Request, target string) bool {
	const limit = 32 << 10
	data, err := io.ReadAll(io.LimitReader(r.Body, limit+1))
	r.Body.Close()
	if err != nil || len(data) > limit {
		return false
	}
	local := "http://" + r.Host + "/mcp"
	if r.URL.Path == "/oauth/mcp/decision" {
		var body map[string]any
		if json.Unmarshal(data, &body) != nil {
			return false
		}
		auth, ok := body["authorization"].(map[string]any)
		if !ok || auth["resource"] != local {
			return false
		}
		auth["resource"] = target
		data, err = json.Marshal(body)
		if err != nil {
			return false
		}
	} else {
		params, err := url.ParseQuery(string(data))
		if err != nil || params.Get("resource") != local {
			return false
		}
		params.Set("resource", target)
		data = []byte(params.Encode())
	}
	r.Body = io.NopCloser(bytes.NewReader(data))
	r.ContentLength = int64(len(data))
	return true
}
