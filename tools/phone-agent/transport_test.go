package main

import (
	"bufio"
	"context"
	"encoding/json"
	"net"
	"os"
	"strconv"
	"strings"
	"testing"
	"time"
)

func TestUnixPeerAndFraming(t *testing.T) {
	for _, grant := range []string{"", firstID} {
		for _, pinned := range []bool{false, true} {
			addr := "@jesusos-" + strconv.Itoa(os.Getpid())
			l, err := net.Listen("unix", addr)
			if err != nil {
				t.Fatal(err)
			}
			received := make(chan string, 1)
			go func() {
				conn, err := l.Accept()
				if err != nil {
					received <- ""
					return
				}
				defer conn.Close()
				conn.SetDeadline(time.Now().Add(2 * time.Second))
				line, _ := bufio.NewReader(conn).ReadString('\n')
				received <- line
				conn.Write([]byte("{\"state\":\"idle\"}\n"))
			}()
			uid := uint32(os.Getuid())
			if !pinned {
				uid++
			}
			data := json.RawMessage(`{"op":"status"}`)
			reply, err := query(context.Background(), addr, uid, data, grant)
			l.Close()
			line := <-received
			want := string(data)
			if grant != "" {
				want = `{"op":"status","taskId":"` + grant + `"}`
			}
			if pinned && (err != nil || string(reply) != `{"state":"idle"}` || line != want+"\n") {
				t.Fatalf("valid exchange failed: %v", err)
			}
			if !pinned && (err == nil || line != "") {
				t.Fatal("sent data to a different uid")
			}
		}
	}
}

// Typed text must fit even if every character is escaped, but nothing larger.
func TestLongestTextFits(t *testing.T) {
	addr := "@jesusos-long-" + strconv.Itoa(os.Getpid())
	l, err := net.Listen("unix", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	received := make(chan string, 1)
	go func() {
		for {
			conn, err := l.Accept()
			if err != nil {
				return
			}
			line, _ := bufio.NewReader(conn).ReadString('\n')
			received <- line
			conn.Write([]byte(`{"state":"working"}`))
			conn.Close()
		}
	}()
	typed := strings.Repeat("\u2028", 2000) // Go escapes this one as six bytes.
	task := strings.Repeat("\n<&>😀\u200d€", 250)
	for tool, args := range map[string]object{
		"phone_act":   {"id": firstID, "action": "insert", "node": 0, "text": typed},
		"phone_start": {"task": "x" + task[1:]},
	} {
		raw, _ := json.Marshal(args)
		request, complaint := general.requestFrom(tool, raw)
		if complaint != "" {
			t.Fatal(complaint)
		}
		if _, err := query(context.Background(), addr, uint32(os.Getuid()), request, nextID); err != nil {
			t.Fatal(err)
		}
		var got struct {
			Task     string
			Decision struct{ Text string }
		}
		if json.Unmarshal([]byte(<-received), &got) != nil ||
			tool == "phone_act" && got.Decision.Text != typed || tool == "phone_start" && got.Task != args["task"] {
			t.Errorf("%s: the text changed on the way", tool)
		}
	}
	oversize, _ := encode(object{"op": strings.Repeat("x", maxRequest)})
	if _, err := query(context.Background(), addr, uint32(os.Getuid()), oversize, nextID); err == nil {
		t.Error("sent an oversize request")
	}
}

func TestNativePin(t *testing.T) {
	for _, arg := range []string{"5901", "0", "9999", "20000", "1010012", " 10011", "10000\n", "abc", ""} {
		if _, err := controllerUID([]string{"--controller-uid", arg}); err == nil {
			t.Fatal("untrusted UID accepted")
		}
	}
	if _, err := controllerUID([]string{"--app", "10004"}); err == nil {
		t.Fatal("unknown flag accepted")
	}
	uid, err := controllerUID([]string{"--controller-uid", "10004"})
	if err != nil || uid != 10004 {
		t.Fatal("app pin rejected")
	}
}

func TestAndroidController(t *testing.T) {
	const label = "u:r:jesus_phone:s0"
	mode, err := controllerUID([]string{"--android"})
	if err != nil || mode != androidPeer || !matchesController(10268, label) || !matchesController(10268, label+"\x00") {
		t.Fatal("owner controller was rejected")
	}
	for _, uid := range []uint32{0, 5901, 9999, 20000, 110268} {
		if matchesController(uid, label) {
			t.Fatal("wrong app or user accepted")
		}
	}
	for _, bad := range []string{"", "u:r:untrusted_app:s0:c12,c257,c512,c768", label + "0", label + "\x00\x00", "u:r:jesus_phone:s0:c12,c257,c512,c768", "u:r:jesus_runtime:s0"} {
		if matchesController(10268, bad) {
			t.Fatal("wrong domain or level accepted")
		}
	}
	if _, err := controllerUID([]string{"--android", "--controller-uid", "10268"}); err == nil {
		t.Fatal("mixed credentials accepted")
	}
}
