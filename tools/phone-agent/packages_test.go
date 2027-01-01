package main

import (
	"bufio"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
)

// stageServer plays Android for one file. It returns what it got after the header.
func stageServer(t *testing.T, first, last string) (address string, header chan string, body chan []byte) {
	t.Helper()
	address = "@jesusos-stage-" + strconv.Itoa(os.Getpid()) + t.Name()
	l, err := net.Listen("unix", address)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	header, body = make(chan string, 1), make(chan []byte, 1)
	go func() {
		conn, err := l.Accept()
		if err != nil {
			return
		}
		defer conn.Close()
		conn.SetDeadline(time.Now().Add(5 * time.Second))
		reader := bufio.NewReader(conn)
		line, _ := reader.ReadString('\n')
		header <- line
		conn.Write([]byte(first + "\n"))
		var request struct{ Size int64 }
		json.Unmarshal([]byte(line), &request)
		got := []byte{}
		if strings.Contains(first, "ready") {
			got, _ = io.ReadAll(io.LimitReader(reader, request.Size))
			conn.Write([]byte(last + "\n"))
		}
		rest, _ := io.ReadAll(reader)
		body <- append(got, rest...)
	}()
	return address, header, body
}

func apkFile(t *testing.T, name, content string) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), name)
	if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

func TestStageSendsTheExactFile(t *testing.T) {
	content := strings.Repeat("apk\n", 200_000)
	address, header, body := stageServer(t, `{"ready":true}`, `{"ok":true,"result":{"stage":"x"}}`)
	path := apkFile(t, "my \"notes\"\n.apk", content)
	reply, err := stageAPK(context.Background(), address, uint32(os.Getuid()), path)
	if err != nil || string(reply) != `{"ok":true,"result":{"stage":"x"}}` {
		t.Fatalf("got %s, %v", reply, err)
	}
	var sent struct {
		Op, Action, SHA256 string
		Size               int
		Args               map[string]string
	}
	if err := json.Unmarshal([]byte(<-header), &sent); err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256([]byte(content))
	if sent.Op != "put" || sent.Action != "packages.stage" || sent.Size != len(content) ||
		sent.SHA256 != hex.EncodeToString(sum[:]) || len(sent.Args) != 1 || sent.Args["file"] != "my \"notes\"\n.apk" {
		t.Fatalf("unexpected header %+v", sent)
	}
	if string(<-body) != content {
		t.Fatal("the file arrived differently")
	}
}

func TestStageStopsAtARefusal(t *testing.T) {
	address, _, body := stageServer(t, `{"ok":false,"error":"needs_consent"}`, "")
	reply, err := stageAPK(context.Background(), address, uint32(os.Getuid()), apkFile(t, "a.apk", "apk"))
	if err != nil || string(reply) != `{"ok":false,"error":"needs_consent"}` {
		t.Fatalf("got %s, %v", reply, err)
	}
	if sent := <-body; len(sent) != 0 {
		t.Fatal("sent the file after a refusal")
	}
}

func TestStageSendsNothingToAnotherPeer(t *testing.T) {
	address, header, _ := stageServer(t, `{"ready":true}`, `{"ok":true}`)
	if _, err := stageAPK(context.Background(), address, uint32(os.Getuid())+1, apkFile(t, "a.apk", "apk")); err == nil {
		t.Fatal("accepted another peer")
	}
	if <-header != "" {
		t.Fatal("sent data to another peer")
	}
}

func TestStageLosesTheAnswer(t *testing.T) {
	for _, last := range []string{"", "not json"} {
		t.Run("answer "+last, func(t *testing.T) {
			address, _, _ := stageServer(t, `{"ready":true}`, last)
			if reply, err := stageAPK(context.Background(), address, uint32(os.Getuid()), apkFile(t, "a.apk", "apk")); err == nil {
				t.Fatalf("accepted %q", reply)
			}
		})
	}
}

func TestStageOnlyTakesRegularFiles(t *testing.T) {
	dir := t.TempDir()
	pipe := filepath.Join(dir, "pipe")
	if err := syscall.Mkfifo(pipe, 0o600); err != nil {
		t.Fatal(err)
	}
	large := filepath.Join(dir, "large")
	if err := os.WriteFile(large, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.Truncate(large, maxAPK+1); err != nil {
		t.Fatal(err)
	}
	for _, path := range []string{dir, pipe, large, "/dev/zero", filepath.Join(dir, "missing"), apkFile(t, "empty", "")} {
		if _, err := stageAPK(context.Background(), "@jesusos-nobody", 0, path); err != errFile {
			t.Errorf("%s: %v", path, err)
		}
	}
	gone, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := stageAPK(gone, "@jesusos-nobody", 0, apkFile(t, "a.apk", "apk")); err == nil {
		t.Error("went on after a cancellation")
	}
}

func TestStageTool(t *testing.T) {
	for raw, want := range map[string]bool{
		`{"path":"/home/a.apk"}`: true, `{"path":"a.apk"}`: false, `{"path":"/a\u0000"}`: false,
		`{"path":"/a","sha256":"x"}`: false, `{"path":1}`: false, `{}`: false, `[]`: false, ``: false,
	} {
		if _, complaint := actionRequest(stageTool, json.RawMessage(raw), ""); (complaint == "") != want {
			t.Errorf("%s: %q", raw, complaint)
		}
	}
	for _, test := range []struct {
		reply string
		err   error
		want  string
	}{
		{`{"ok":true,"result":{"stage":"x"}}`, nil, `{"stage":"x"}`},
		{`{"ok":false,"error":"damaged"}`, nil, "refused with damaged"},
		{`{"ok":false,"error":"needs_consent","consents":[{"consent":"install_apps","how":"Allow it"}]}`, nil, "install_apps: Allow it"},
		{"", errFile, "Nothing was sent"},
		{"", errReply, "Nothing was installed"},
	} {
		d := &device{stage: func(_ context.Context, path string) (json.RawMessage, error) {
			if path != "/home/a.apk" {
				t.Errorf("staged %q", path)
			}
			return json.RawMessage(test.reply), test.err
		}}
		result, _ := encode(d.perform(context.Background(), turn{}, stageTool, json.RawMessage(`"/home/a.apk"`)))
		if !strings.Contains(strings.ReplaceAll(string(result), `\"`, `"`), test.want) {
			t.Errorf("%s, %v: %s", test.reply, test.err, result)
		}
	}
}
