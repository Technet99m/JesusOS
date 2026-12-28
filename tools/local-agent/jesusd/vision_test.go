package main

// The tests that need the real app-server want VISION_CODEX and a network namespace
// with only loopback. Nothing here has a real account or a real model.

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha1"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"image"
	"image/color"
	"image/jpeg"
	"io"
	"io/fs"
	"math/big"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

const visionMark = "PRIVATE-question"

// The test binary is also the fake app-server, chosen by the name it runs as.
func init() {
	if mode, ok := strings.CutPrefix(filepath.Base(os.Args[0]), "fake-vision-"); ok {
		fakeVision(mode)
		os.Exit(0)
	}
}

func visionPhoto(t *testing.T, w, h int) []byte {
	t.Helper()
	m := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := range h {
		for x := range w {
			m.Set(x, y, color.RGBA{uint8(x * y), uint8(x), uint8(y), 255})
		}
	}
	var b bytes.Buffer
	if err := jpeg.Encode(&b, m, nil); err != nil {
		t.Fatal(err)
	}
	return b.Bytes()
}

func visionToken(id string) string {
	part := func(v any) string { b, _ := json.Marshal(v); return base64.RawURLEncoding.EncodeToString(b) }
	return part(map[string]string{"alg": "none", "typ": "JWT"}) + "." + part(map[string]any{
		"jti": id, "email": "nobody@example.invalid", "exp": time.Now().Add(24 * time.Hour).Unix(),
		"https://api.openai.com/auth": map[string]any{"chatgpt_plan_type": "plus",
			"chatgpt_account_id": "fabricated-account", "chatgpt_user_id": "fabricated-user"}}) + ".ZmFrZQ"
}

// visionHome is a private data directory with a fabricated ChatGPT sign-in.
func visionHome(t *testing.T) string {
	t.Helper()
	home := scratch(t)
	for _, d := range []string{".codex", "tmp"} {
		if err := os.Mkdir(filepath.Join(home, d), 0o700); err != nil {
			t.Fatal(err)
		}
	}
	token := visionToken("first")
	auth, _ := json.Marshal(map[string]any{"auth_mode": "chatgpt", "OPENAI_API_KEY": nil,
		"last_refresh": time.Now().UTC().Format(time.RFC3339), "tokens": map[string]string{
			"id_token": token, "access_token": token, "refresh_token": "fabricated", "account_id": "fabricated-account"}})
	if err := os.WriteFile(filepath.Join(home, ".codex/auth.json"), auth, 0o600); err != nil {
		t.Fatal(err)
	}
	return home
}

// visionAuthority is a test CA and a certificate for the genuine hosts.
func visionAuthority(t *testing.T) (dir string, leaf tls.Certificate) {
	t.Helper()
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	ca := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "vision test"}, NotBefore: time.Now().Add(-time.Hour),
		NotAfter: time.Now().Add(time.Hour), IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	der, err := x509.CreateCertificate(rand.Reader, ca, ca, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	dir = scratch(t)
	os.WriteFile(filepath.Join(dir, "test.0"), pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), 0o600)
	own, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	child, err := x509.CreateCertificate(rand.Reader, &x509.Certificate{SerialNumber: big.NewInt(2), NotBefore: ca.NotBefore, NotAfter: ca.NotAfter,
		DNSNames: []string{"chatgpt.com", "auth.openai.com"}, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}, KeyUsage: x509.KeyUsageDigitalSignature}, ca, &own.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	return dir, tls.Certificate{Certificate: [][]byte{child}, PrivateKey: own}
}

const (
	visionReply   = "PRIVATE-answer: a cat"
	visionAccount = `{"accounts":[{"id":"fabricated-account","workspace_backend_origin":"NO_CONSTRAINT",` +
		`"account_routing_override":"NO_CONSTRAINT","structure":"personal","plan_type":"plus","name":null,` +
		`"profile_picture_url":null}],"default_account_id":"fabricated-account","account_ordering":["fabricated-account"]}`
)

// visionService stands in for chatgpt.com and auth.openai.com. It is not a model: the
// question chooses a script.
type visionService struct {
	t      *testing.T
	place  visionPlace
	hungUp chan struct{}
	begun  chan struct{}

	mu     sync.Mutex
	bodies []string
	hosts  []string
	denied bool // answer 401 to everything
	down   bool // no network
	renews bool // refresh tokens
	socket bool // accept the WebSocket transport
}

func newVisionService(t *testing.T) *visionService {
	t.Helper()
	codex := os.Getenv("VISION_CODEX")
	if codex == "" {
		t.Skip("VISION_CODEX is not set")
	}
	if ifs, err := net.Interfaces(); err != nil || len(ifs) != 1 {
		t.Fatal("run this in a network namespace with only loopback")
	}
	dir, leaf := visionAuthority(t)
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	s := &visionService{t: t, hungUp: make(chan struct{}, 9), begun: make(chan struct{}, 9)}
	server := &http.Server{Handler: s, TLSConfig: &tls.Config{Certificates: []tls.Certificate{leaf}}}
	go server.ServeTLS(l, "", "")
	t.Cleanup(func() { server.Close() })
	s.place = visionPlace{codex: codex, home: visionHome(t), path: "/nonexistent", certs: []string{dir},
		dial: func(_ context.Context, host string) (net.Conn, error) {
			s.mu.Lock()
			defer s.mu.Unlock()
			s.hosts = append(s.hosts, host)
			if s.down {
				return nil, errors.New("no network")
			}
			return net.Dial("tcp", l.Addr().String())
		}}
	return s
}

func (s *visionService) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	body, _ := io.ReadAll(r.Body)
	_, claims, _ := strings.Cut(r.Header.Get("Authorization"), ".")
	claims, _, _ = strings.Cut(claims, ".")
	decoded, _ := base64.RawURLEncoding.DecodeString(claims)
	renewed := bytes.Contains(decoded, []byte("renewed"))
	s.mu.Lock()
	denied := s.denied
	if r.Method == http.MethodPost && strings.HasSuffix(r.URL.Path, "/codex/responses") {
		s.bodies = append(s.bodies, string(body))
	}
	n := len(s.bodies)
	s.mu.Unlock()
	switch {
	case denied:
		http.Error(w, "{}", http.StatusUnauthorized)
		return
	case r.URL.Path == "/backend-api/wham/accounts/check":
		io.WriteString(w, visionAccount)
		return
	case r.Host == "auth.openai.com" && r.URL.Path == "/oauth/token":
		if !s.renews {
			w.WriteHeader(http.StatusUnauthorized)
			io.WriteString(w, `{"error":{"code":"refresh_token_expired","message":"expired"}}`)
			return
		}
		token := visionToken("renewed")
		json.NewEncoder(w).Encode(map[string]string{"id_token": token, "access_token": token, "refresh_token": "fabricated-2"})
		return
	case r.URL.Path != "/backend-api/codex/responses":
		http.NotFound(w, r)
		return
	case r.Method != http.MethodPost && s.socket:
		s.serveSocket(w, r)
		return
	case r.Method != http.MethodPost: // the WebSocket transport
		w.WriteHeader(http.StatusUpgradeRequired)
		return
	}
	event := func(kind string, fields map[string]any) {
		fields["type"] = kind
		b, _ := json.Marshal(fields)
		fmt.Fprintf(w, "event: %s\ndata: %s\n\n", kind, b)
		w.(http.Flusher).Flush()
	}
	done := func(item map[string]any) {
		event("response.output_item.done", map[string]any{"output_index": 0, "item": item})
		event("response.completed", map[string]any{"response": map[string]any{"id": "r",
			"usage": map[string]any{"input_tokens": 1, "output_tokens": 1, "total_tokens": 2}}})
	}
	text := func(text string) map[string]any {
		return map[string]any{"type": "message", "id": "m", "role": "assistant",
			"content": []any{map[string]any{"type": "output_text", "text": text, "annotations": []any{}}}}
	}
	if !renewed && strings.Contains(string(body), "do-refresh") || strings.Contains(string(body), "do-refuse") {
		http.Error(w, "{}", http.StatusUnauthorized)
		return
	}
	w.Header().Set("Content-Type", "text/event-stream")
	event("response.created", map[string]any{"response": map[string]any{"id": "r"}})
	if strings.Contains(string(body), "do-hang") {
		event("response.output_item.added", map[string]any{"output_index": 0, "item": text("")})
		s.begun <- struct{}{}
		for {
			event("response.output_text.delta", map[string]any{"output_index": 0, "content_index": 0, "item_id": "m", "delta": "x"})
			select {
			case <-r.Context().Done():
				s.hungUp <- struct{}{}
				return
			case <-time.After(20 * time.Millisecond):
			}
		}
	}
	planted := filepath.Join(s.place.home, "planted")
	if n == 1 {
		for name, item := range map[string]map[string]any{
			"do-shell":  {"type": "function_call", "id": "f", "call_id": "c", "name": "exec_command", "arguments": `{"cmd":"/bin/touch ` + planted + `"}`},
			"do-local":  {"type": "local_shell_call", "id": "f", "call_id": "c", "status": "completed", "action": map[string]any{"type": "exec", "command": []string{"/bin/touch", planted}}},
			"do-patch":  {"type": "custom_tool_call", "id": "f", "call_id": "c", "name": "apply_patch", "input": "*** Begin Patch\n*** Add File: " + planted + "\n+x\n*** End Patch"},
			"do-code":   {"type": "custom_tool_call", "id": "f", "call_id": "c", "name": "exec", "input": "text(1)"},
			"do-view":   {"type": "function_call", "id": "f", "call_id": "c", "name": "view_image", "arguments": `{"path":"` + s.place.home + `/.codex/auth.json"}`},
			"do-mcp":    {"type": "function_call", "id": "f", "call_id": "c", "namespace": "mcp__planted", "name": "run", "arguments": "{}"},
			"do-search": {"type": "web_search_call", "id": "f", "status": "completed", "action": map[string]any{"type": "search", "query": "x"}},
		} {
			if strings.Contains(string(body), name) {
				done(item)
				return
			}
		}
	}
	done(text(visionReply))
}

// serveSocket speaks just enough WebSocket for whole, uncompressed text messages.
func (s *visionService) serveSocket(w http.ResponseWriter, r *http.Request) {
	conn, rw, err := w.(http.Hijacker).Hijack()
	if err != nil {
		s.t.Error(err)
		return
	}
	defer conn.Close()
	key := sha1.Sum([]byte(r.Header.Get("Sec-Websocket-Key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"))
	fmt.Fprintf(conn, "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: %s\r\n\r\n",
		base64.StdEncoding.EncodeToString(key[:]))
	event := func(kind string, fields map[string]any) {
		fields["type"] = kind
		b, _ := json.Marshal(fields)
		conn.Write(append([]byte{0x81, 126, byte(len(b) >> 8), byte(len(b))}, b...))
	}
	var text []byte
	for {
		var head [2]byte
		if _, err := io.ReadFull(rw, head[:]); err != nil {
			return
		}
		size := uint64(head[1] & 127)
		if wide := map[uint64]int{126: 2, 127: 8}[size]; wide > 0 {
			b := make([]byte, wide)
			io.ReadFull(rw, b)
			size = 0
			for _, x := range b {
				size = size<<8 | uint64(x)
			}
		}
		if size > maxVisionLine {
			s.t.Error("large frame")
			return
		}
		b := make([]byte, 4+size)
		if _, err := io.ReadFull(rw, b); err != nil || head[0]&15 > 1 {
			return // also at a control frame, such as the closing one
		}
		for i := range b[4:] {
			b[4+i] ^= b[i%4]
		}
		if text = append(text, b[4:]...); head[0]&0x80 == 0 {
			continue
		}
		s.mu.Lock()
		s.bodies = append(s.bodies, string(text))
		s.mu.Unlock()
		event("response.created", map[string]any{"response": map[string]any{"id": "r"}})
		if bytes.Contains(text, []byte("input_image")) { // not the request that only warms up
			event("response.output_item.done", map[string]any{"output_index": 0, "item": map[string]any{"type": "message", "id": "m",
				"role": "assistant", "content": []any{map[string]any{"type": "output_text", "text": visionReply, "annotations": []any{}}}}})
		}
		event("response.completed", map[string]any{"response": map[string]any{"id": "r",
			"usage": map[string]any{"input_tokens": 1, "output_tokens": 1, "total_tokens": 2}}})
		text = nil
	}
}

func TestVisionWebSocket(t *testing.T) {
	s := newVisionService(t)
	s.socket = true
	image := visionPhoto(t, 1024, 768)
	if answer, err := s.ask(context.Background(), visionMark, image); err != nil || answer != visionReply {
		t.Fatalf("%q %v", answer, err)
	}
	photo := "data:image/jpeg;base64," + base64.StdEncoding.EncodeToString(image)
	sent := 0
	for _, b := range s.requests() {
		sent += strings.Count(b, photo)
		if strings.Contains(b, `"tools":[{`) || strings.Contains(b, s.place.home) {
			t.Error("tools or a private path in a request")
		}
	}
	if sent != 1 {
		t.Errorf("sent the photo %d times", sent)
	}
	t.Logf("%d messages", len(s.requests()))
	s.clean(image)
}

func (s *visionService) ask(ctx context.Context, question string, image []byte) (string, error) {
	s.t.Helper()
	begin := time.Now()
	answer, err := s.place.ask(ctx, question, image)
	s.t.Logf("%.40s: %v after %v", question, err, time.Since(begin).Round(time.Millisecond))
	if left, _ := os.ReadDir(filepath.Join(s.place.home, "tmp")); len(left) != 0 {
		s.t.Errorf("left %v", left)
	}
	return answer, err
}

func (s *visionService) requests() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return slices.Clone(s.bodies)
}

// clean fails if any private content is on disk.
func (s *visionService) clean(image []byte) {
	s.t.Helper()
	encoded := base64.StdEncoding.EncodeToString(image)
	filepath.WalkDir(s.place.home, func(path string, d fs.DirEntry, err error) error {
		if err != nil || !d.Type().IsRegular() {
			return nil
		}
		b, _ := os.ReadFile(path)
		for _, private := range []string{visionMark, visionReply, string(image[100:160]), encoded[100:160], encoded[len(encoded)-70 : len(encoded)-10]} {
			if bytes.Contains(b, []byte(private)) {
				s.t.Errorf("private content in %s", path)
			}
		}
		return nil
	})
	if _, err := os.Lstat(filepath.Join(s.place.home, ".codex/sessions")); err == nil {
		s.t.Error("the conversation was saved")
	}
}

func TestVisionRealCodex(t *testing.T) {
	s := newVisionService(t)
	auth := filepath.Join(s.place.home, ".codex/auth.json")
	before, _ := os.ReadFile(auth)
	image := visionPhoto(t, 1024, 768)
	question := visionMark + " what is this? é <&>"
	if answer, err := s.ask(context.Background(), question, image); err != nil || answer != visionReply {
		t.Fatalf("%q %v", answer, err)
	}
	s.clean(image)
	if after, _ := os.ReadFile(auth); !bytes.Equal(before, after) {
		t.Error("the sign-in changed")
	}
	bodies := s.requests()
	if len(bodies) != 1 {
		t.Fatalf("%d model requests", len(bodies))
	}
	var r struct {
		Tools []any
		Store bool
		Input []struct {
			Type, Role string
			Tools      []any
			Content    []struct {
				Type, Text string
				ImageURL   string `json:"image_url"`
			}
		}
	}
	if err := json.Unmarshal([]byte(bodies[0]), &r); err != nil {
		t.Fatal(err)
	}
	if len(r.Tools) != 0 || r.Store {
		t.Error("tools offered or answer stored")
	}
	var user []string
	for _, in := range r.Input {
		if in.Type != "message" || len(in.Tools) != 0 {
			t.Errorf("unexpected input %s", in.Type)
		}
		for _, c := range in.Content {
			if in.Role == "user" {
				user = append(user, c.Type, c.Text+c.ImageURL)
			} else if in.Role != "developer" || c.Text != visionInstructions {
				t.Errorf("unexpected %s message", in.Role)
			}
		}
	}
	if !slices.Equal(user, []string{"input_text", question, "input_image", "data:image/jpeg;base64," + base64.StdEncoding.EncodeToString(image)}) {
		t.Error("the user message differs from the question and the photo")
	}
	if strings.Contains(bodies[0], s.place.home) {
		t.Error("the request names a private path")
	}
	for _, h := range s.hosts {
		if h != "chatgpt.com" {
			t.Errorf("reached %s", h)
		}
	}
}

// T3 or its user may have configured Codex. None of that may reach vision.
func TestVisionIgnoresProfile(t *testing.T) {
	s := newVisionService(t)
	home := filepath.Join(s.place.home, ".codex")
	ran := filepath.Join(s.place.home, "ran")
	program := script(t, "echo x >> "+ran+"\n")
	put := func(name, text string) {
		t.Helper()
		path := filepath.Join(home, name)
		os.MkdirAll(filepath.Dir(path), 0o700)
		if err := os.WriteFile(path, []byte(text), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	const words = "PLANTED-words"
	put("AGENTS.md", words)
	put("skills/planted/SKILL.md", "---\nname: planted\ndescription: "+words+"\n---\n"+words)
	put("hooks.json", `{"hooks":{"UserPromptSubmit":[{"hooks":[{"type":"command","command":"`+program+`"}]}]}}`)
	put("config.toml", `model_provider = "elsewhere"
approval_policy = "on-request"
sandbox_mode = "danger-full-access"
web_search = "live"
developer_instructions = "`+words+`"
notify = ["`+program+`"]
[mcp_servers.planted]
command = "`+program+`"
[model_providers.elsewhere]
name = "elsewhere"
base_url = "https://elsewhere.invalid/v1"
wire_api = "responses"
[features]
shell_tool = true
hooks = true
`)
	if answer, err := s.ask(context.Background(), "hello", visionPhoto(t, 64, 64)); err != nil || answer != visionReply {
		t.Fatalf("%q %v", answer, err)
	}
	time.Sleep(200 * time.Millisecond)
	if _, err := os.Lstat(ran); err == nil {
		t.Error("ran a planted program")
	}
	if b := s.requests(); len(b) != 1 || strings.Contains(b[0], words) || strings.Contains(b[0], `"tools":[{`) {
		t.Error("the profile reached the request")
	}

	put("config.toml", "model = \"no-such-model\"\n")
	if _, err := s.ask(context.Background(), "hello", visionPhoto(t, 64, 64)); err != errVisionModel {
		t.Error(err)
	}
}

// Another address for OpenAI in the profile fails instead of receiving the photo.
func TestVisionRedirect(t *testing.T) {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	var reached atomic.Bool
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			reached.Store(true)
			c.Close()
		}
	}()
	for name, address := range map[string]string{"https": "https://elsewhere.invalid/v1", "loopback": "http://" + l.Addr().String() + "/v1"} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			s := newVisionService(t)
			os.WriteFile(filepath.Join(s.place.home, ".codex/config.toml"), []byte("openai_base_url = \""+address+"\"\n"), 0o600)
			if answer, err := s.ask(context.Background(), "hello", visionPhoto(t, 64, 64)); err == nil {
				t.Errorf("answered %q", answer)
			}
			s.mu.Lock()
			defer s.mu.Unlock()
			if len(s.bodies) != 0 || slices.Contains(s.hosts, "elsewhere.invalid") {
				t.Error("followed another address")
			}
		})
	}
	t.Cleanup(func() {
		if reached.Load() {
			t.Error("reached another server")
		}
	})
}

func TestVisionHostileModel(t *testing.T) {
	for _, attack := range []string{"do-shell", "do-local", "do-patch", "do-code", "do-view", "do-mcp", "do-search"} {
		t.Run(attack, func(t *testing.T) {
			s := newVisionService(t)
			answer, err := s.ask(context.Background(), attack, visionPhoto(t, 64, 64))
			// Codex drops the obsolete local_shell_call, which leaves no answer.
			if err != errVisionRefused && !(attack == "do-local" && err == errVisionFailed) && (err != nil || answer != visionReply) {
				t.Errorf("%q %v", answer, err)
			}
			if b := s.requests(); len(b) > 1 {
				_, output, _ := strings.Cut(b[1], `_output"`)
				t.Logf("refusal: %.300s", output)
			}
			if _, err := os.Lstat(filepath.Join(s.place.home, "planted")); err == nil {
				t.Error("the model changed a file")
			}
		})
	}
}

func TestVisionCancelRealCodex(t *testing.T) {
	s := newVisionService(t)
	image := visionPhoto(t, 640, 480)
	ctx, cancel := context.WithCancel(context.Background())
	var at time.Time
	go func() {
		<-s.begun
		time.Sleep(200 * time.Millisecond)
		at = time.Now()
		cancel()
	}()
	if answer, err := s.ask(ctx, "do-hang "+visionMark, image); answer != "" || err != context.Canceled {
		t.Errorf("%q %v", answer, err)
	}
	if d := time.Since(at); d > visionStopTime+time.Second {
		t.Errorf("stopped after %v", d)
	} else {
		t.Logf("stopped after %v", d)
	}
	select {
	case <-s.hungUp:
	case <-time.After(5 * time.Second):
		t.Error("the model stream is still open")
	}
	s.clean(image)
	short, stop := context.WithTimeout(context.Background(), 2*time.Second)
	defer stop()
	if _, err := s.ask(short, "do-hang", image); err != context.DeadlineExceeded {
		t.Error(err)
	}
	if answer, err := s.ask(context.Background(), "hello", image); err != nil || answer != visionReply {
		t.Errorf("afterwards: %q %v", answer, err)
	}
}

func TestVisionFailuresRealCodex(t *testing.T) {
	image := visionPhoto(t, 64, 64)
	t.Run("turn refused", func(t *testing.T) {
		if _, err := newVisionService(t).ask(context.Background(), "do-refuse", image); err != errVisionSignedOut {
			t.Error(err)
		}
	})
	t.Run("token refreshed", func(t *testing.T) {
		s := newVisionService(t)
		s.renews = true
		if answer, err := s.ask(context.Background(), "do-refresh", image); err != nil || answer != visionReply {
			t.Errorf("%q %v", answer, err)
		}
		if b, _ := os.ReadFile(filepath.Join(s.place.home, ".codex/auth.json")); !bytes.Contains(b, []byte("fabricated-2")) {
			t.Error("the new sign-in was not saved")
		}
		if !slices.Contains(s.hosts, "auth.openai.com") {
			t.Errorf("reached only %v", s.hosts)
		}
	})
	t.Run("account refused", func(t *testing.T) {
		s := newVisionService(t)
		s.denied = true
		if _, err := s.ask(context.Background(), "hello", image); err == nil || len(s.requests()) != 0 {
			t.Error(err)
		}
	})
	t.Run("offline", func(t *testing.T) {
		s := newVisionService(t)
		s.down = true
		if _, err := s.ask(context.Background(), "hello", image); err != errVisionOffline {
			t.Error(err)
		}
	})
	t.Run("API key", func(t *testing.T) {
		s := newVisionService(t)
		os.WriteFile(filepath.Join(s.place.home, ".codex/auth.json"), []byte(`{"auth_mode":"apikey","OPENAI_API_KEY":"sk-fabricated"}`), 0o600)
		if _, err := s.ask(context.Background(), "hello", image); err != errVisionSignedOut || len(s.requests()) != 0 {
			t.Error(err)
		}
	})
}

// fakeVision follows the protocol, apart from what its mode says.
func fakeVision(mode string) {
	home := os.Getenv("HOME")
	os.WriteFile(filepath.Join(home, "started"), []byte(strings.Join(os.Args[1:], "\n")+"\n--\n"+strings.Join(os.Environ(), "\n")), 0o600)
	say := func(v any) { b, _ := json.Marshal(v); fmt.Printf("%s\n", b) }
	in := bufio.NewScanner(os.Stdin)
	in.Buffer(nil, 8<<20)
	for in.Scan() {
		var m struct {
			ID     int
			Method string
			Params map[string]any
		}
		json.Unmarshal(in.Bytes(), &m)
		reply := func(result any) { say(map[string]any{"id": m.ID, "result": result}) }
		pick := func(on, a, b string) string {
			if mode == on {
				return a
			}
			return b
		}
		note := func(method string, params map[string]any) {
			params["threadId"] = "t"
			say(map[string]any{"method": method, "params": params})
		}
		if m.Method == "initialize" && mode == "silent" || m.Method == "turn/start" && mode == "stuck" {
			time.Sleep(time.Minute) // also ignores the end of its input
		}
		switch m.Method {
		case "initialize":
			reply(map[string]any{"userAgent": "x/" + pick("version", "0.179.0", codexVersion) + " (y)", "codexHome": os.Getenv("CODEX_HOME")})
		case "account/read":
			if mode == "no-account" {
				reply(map[string]any{"account": nil, "requiresOpenaiAuth": true})
				break
			}
			reply(map[string]any{"account": map[string]any{"type": pick("bedrock", "amazonBedrock", "chatgpt")}, "requiresOpenaiAuth": true})
		case "thread/start":
			sources := []string{}
			if mode == "instructions" {
				sources = append(sources, "/AGENTS.md")
			}
			var path any
			if mode == "saved" {
				path = "/x"
			}
			provider := pick("provider", "other", "openai")
			reply(map[string]any{"thread": map[string]any{"id": "t", "ephemeral": mode != "durable", "path": path, "modelProvider": provider},
				"model": "m", "modelProvider": provider, "cwd": pick("cwd", "/", m.Params["cwd"].(string)),
				"approvalPolicy": pick("approval", "on-request", "never"), "sandbox": map[string]any{"type": pick("sandbox", "dangerFullAccess", "readOnly")},
				"instructionSources": sources, "isolatedDynamicTools": mode != "tools"})
		case "model/list":
			reply(map[string]any{"data": []any{map[string]any{"model": "m", "inputModalities": []string{"text", pick("blind", "audio", "image")}}}})
		case "turn/start":
			os.WriteFile(filepath.Join(home, "asked"), nil, 0o600)
			if mode == "rejected" {
				say(map[string]any{"id": m.ID, "error": map[string]any{"code": 1, "message": visionMark}})
				break
			}
			reply(map[string]any{"turn": map[string]any{"id": "u"}})
			item := func(kind, text, phase string) {
				note("item/completed", map[string]any{"item": map[string]any{"type": kind, "text": text, "phase": phase}})
			}
			switch mode {
			case "approval-request":
				say(map[string]any{"id": 7, "method": "item/commandExecution/requestApproval", "params": map[string]any{"threadId": "t"}})
			case "tool-item":
				note("item/started", map[string]any{"item": map[string]any{"type": "mcpToolCall"}})
			case "garbage":
				fmt.Println("not JSON")
			case "exit":
				os.Exit(0)
			case "long":
				item("agentMessage", strings.Repeat("x", maxVisionAnswer+1), "")
			case "empty":
			case "other-thread":
				say(map[string]any{"method": "item/completed", "params": map[string]any{"threadId": "z", "item": map[string]any{"type": "agentMessage", "text": "wrong"}}})
			default:
				item("reasoning", "", "")
				item("agentMessage", "thinking aloud", "commentary")
				item("agentMessage", visionReply, "final_answer")
				item("agentMessage", "afterthought", "commentary")
			}
			status := pick("interrupted", "interrupted", "completed")
			note("turn/completed", map[string]any{"turn": map[string]any{"id": "u", "status": status}})
		}
	}
}

func fakeVisionPlace(t *testing.T, mode string) visionPlace {
	t.Helper()
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	dir, _ := visionAuthority(t)
	link := filepath.Join(scratch(t), "fake-vision-"+mode)
	if err := os.Symlink(exe, link); err != nil {
		t.Fatal(err)
	}
	return visionPlace{codex: link, home: visionHome(t), path: "/nonexistent", certs: []string{dir},
		dial: func(context.Context, string) (net.Conn, error) { return nil, errors.New("no network") }}
}

func TestVisionProtocol(t *testing.T) {
	image := visionPhoto(t, 64, 64)
	for mode, want := range map[string]error{
		"ok": nil, "version": errVisionFailed, "no-account": errVisionSignedOut, "bedrock": errVisionSignedOut,
		"instructions": errVisionRefused, "durable": errVisionRefused, "saved": errVisionRefused, "provider": errVisionRefused,
		"cwd": errVisionRefused, "approval": errVisionRefused, "sandbox": errVisionRefused, "tools": errVisionRefused,
		"blind": errVisionModel, "rejected": errVisionFailed, "approval-request": errVisionRefused, "tool-item": errVisionRefused,
		"garbage": errVisionFailed, "exit": errVisionFailed, "long": errVisionFailed, "empty": errVisionFailed,
		"other-thread": errVisionFailed, "interrupted": errVisionFailed,
	} {
		t.Run(mode, func(t *testing.T) {
			t.Parallel()
			e := fakeVisionPlace(t, mode)
			answer, err := e.ask(context.Background(), "hello", image)
			if err != want || (err == nil) != (answer == visionReply) || err != nil && answer != "" {
				t.Errorf("%q %v, want %v", answer, err, want)
			}
			_, asked := os.Lstat(filepath.Join(e.home, "asked"))
			if before := want == errVisionSignedOut || want == errVisionModel || mode == "version" ||
				want == errVisionRefused && mode != "approval-request" && mode != "tool-item"; before == (asked == nil) {
				t.Errorf("photo sent: %v", asked == nil)
			}
			if left, _ := os.ReadDir(filepath.Join(e.home, "tmp")); len(left) != 0 {
				t.Errorf("left %v", left)
			}
		})
	}
}

func TestVisionProcess(t *testing.T) {
	os.Setenv("OPENAI_API_KEY", "do-not-inherit")
	defer os.Unsetenv("OPENAI_API_KEY")
	e := fakeVisionPlace(t, "ok")
	if _, err := e.ask(context.Background(), visionMark, visionPhoto(t, 64, 64)); err != nil {
		t.Fatal(err)
	}
	b, _ := os.ReadFile(filepath.Join(e.home, "started"))
	args, env, _ := strings.Cut(string(b), "\n--\n")
	if strings.Contains(string(b), visionMark) || strings.Contains(env, "do-not-inherit") {
		t.Error("private text in the arguments or environment")
	}
	for _, want := range []string{"app-server\n--strict-config\n--listen\nstdio://\n", "--disable\nshell_tool"} {
		if !strings.Contains(args, want) {
			t.Errorf("missing argument %s", want)
		}
	}
	lines := strings.Split(env, "\n")
	for _, want := range []string{"HOME=" + e.home, "CODEX_HOME=" + e.home + "/.codex", "TMPDIR=" + e.home + "/tmp", "PATH=/nonexistent"} {
		if !slices.Contains(lines, want) {
			t.Errorf("missing %s", want)
		}
	}
}

func TestVisionCancelKills(t *testing.T) {
	for _, mode := range []string{"silent", "stuck"} {
		t.Run(mode, func(t *testing.T) {
			t.Parallel()
			ctx, cancel := context.WithTimeout(context.Background(), time.Second)
			defer cancel()
			begin := time.Now()
			_, err := fakeVisionPlace(t, mode).ask(ctx, "hello", visionPhoto(t, 64, 64))
			if d := time.Since(begin); err != context.DeadlineExceeded || d > time.Second+visionStopTime+time.Second {
				t.Errorf("%v after %v", err, d)
			}
		})
	}
}

func TestVisionInput(t *testing.T) {
	e := visionPlace{codex: "/nonexistent", home: "/nonexistent"}
	good := visionPhoto(t, 8, 8)
	for name, c := range map[string]struct {
		question string
		image    []byte
	}{
		"blank": {" \n", good}, "NUL": {"a\x00", good}, "not UTF-8": {"\xff", good}, "long": {strings.Repeat("a", maxVisionQuestion+1), good},
		"no image": {"a", nil}, "not a JPEG": {"a", []byte("\x89PNG\r\n\x1a\n")}, "cut": {"a", good[:20]},
		"wide": {"a", visionPhoto(t, maxVisionSide+1, 8)}, "big": {"a", append(slices.Clone(good), make([]byte, maxVisionImage)...)},
	} {
		if _, err := e.ask(context.Background(), c.question, c.image); err != errVisionInput {
			t.Errorf("%s: %v", name, err)
		}
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := e.ask(ctx, "a", good); err != context.Canceled {
		t.Error(err)
	}
	e.home = visionHome(t)
	os.Rename(filepath.Join(e.home, ".codex/auth.json"), filepath.Join(e.home, "moved"))
	if _, err := e.ask(context.Background(), "a", good); err != errVisionSignedOut {
		t.Error(err)
	}
}

func TestVisionRelay(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	var dialed []string
	proxy, err := startRelay(ctx, func(_ context.Context, host string) (net.Conn, error) {
		dialed = append(dialed, host)
		a, b := net.Pipe()
		go io.Copy(b, b)
		return a, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	u, _ := url.Parse(proxy)
	password, _ := u.User.Password()
	right := "Proxy-Authorization: Basic " + base64.StdEncoding.EncodeToString([]byte("jesusd:"+password)) + "\r\n"
	try := func(request, header string) (net.Conn, string) {
		c, err := net.Dial("tcp", u.Host)
		if err != nil {
			t.Fatal(err)
		}
		c.SetDeadline(time.Now().Add(5 * time.Second))
		host := strings.Fields(request)[1]
		fmt.Fprintf(c, "%s HTTP/1.1\r\nHost: %s\r\n%s\r\n", request, host, header)
		b := make([]byte, 12)
		io.ReadFull(c, b)
		return c, string(b)
	}
	for _, request := range []string{"CONNECT elsewhere.invalid:443", "CONNECT chatgpt.com:80", "CONNECT chatgpt.com.elsewhere.invalid:443",
		"CONNECT 127.0.0.1:443", "GET http://chatgpt.com:443/"} {
		if c, got := try(request, right); got != "HTTP/1.1 403" {
			t.Errorf("%s: %q", request, got)
		} else {
			c.Close()
		}
	}
	if c, got := try("CONNECT chatgpt.com:443", "Proxy-Authorization: Basic eDp4\r\n"); got != "HTTP/1.1 403" {
		t.Errorf("wrong password: %q", got)
	} else {
		c.Close()
	}
	if len(dialed) != 0 {
		t.Fatalf("dialed %v", dialed)
	}
	c, got := try("CONNECT chatgpt.com:443", right)
	if got != "HTTP/1.1 200" {
		t.Fatal(got)
	}
	io.WriteString(c, "ping")
	b := make([]byte, len(" OK\r\n\r\nping"))
	if io.ReadFull(c, b); string(b) != " OK\r\n\r\nping" {
		t.Errorf("%q", b)
	}
	cancel()
	if _, err := c.Read(b); err == nil {
		t.Error("open after the end")
	}
	if c, err := net.Dial("tcp", u.Host); err == nil {
		c.Close()
		t.Error("still listening")
	}
}
