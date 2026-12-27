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
