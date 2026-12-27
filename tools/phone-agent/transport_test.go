package main

import (
	"bufio"
	"encoding/json"
	"net"
	"os"
	"strconv"
	"testing"
	"time"
)

func TestUnixPeerAndFraming(t *testing.T) {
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
		reply, err := query(addr, uid, data)
		l.Close()
		line := <-received
		if pinned && (err != nil || string(reply) != `{"state":"idle"}` || line != string(data)+"\n") {
			t.Fatalf("valid exchange failed: %v", err)
		}
		if !pinned && (err == nil || line != "") {
			t.Fatal("sent data to a different uid")
		}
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
