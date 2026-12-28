// Test only: frame encrypted datagrams over a private TCP forward. Both
// ends accept only loopback connections and four fixed peer destinations.
package main

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"sync/atomic"
	"time"
)

type peer struct {
	Port uint16 `json:"listen_port"`
}

func bridge(stream net.Conn, port uint16, server bool) error {
	defer stream.Close()
	addr := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(port)}
	var socket *net.UDPConn
	var err error
	if server {
		socket, err = net.DialUDP("udp4", nil, addr)
	} else {
		socket, err = net.ListenUDP("udp4", addr)
	}
	if err != nil {
		return err
	}
	defer socket.Close()
	var last atomic.Pointer[netip.AddrPort]
	go func() {
		defer stream.Close()
		frame := make([]byte, 65537)
		for {
			n, from, err := socket.ReadFromUDPAddrPort(frame[2:])
			if err != nil {
				return
			}
			if !server {
				last.Store(&from)
			}
			binary.BigEndian.PutUint16(frame, uint16(n))
			if _, err := stream.Write(frame[:2+n]); err != nil {
				return
			}
		}
	}()
	data := make([]byte, 65535)
	for {
		if _, err := io.ReadFull(stream, data[:2]); err != nil {
			return err
		}
		n := binary.BigEndian.Uint16(data)
		if _, err := io.ReadFull(stream, data[:n]); err != nil {
			return err
		}
		if server {
			_, err = socket.Write(data[:n])
		} else if to := last.Load(); to != nil {
			_, err = socket.WriteToUDPAddrPort(data[:n], *to)
		}
		if err != nil {
			return err
		}
	}
}

func run(status string, port int, server bool) error {
	var s struct{ A, B, C, D peer }
	body, err := os.ReadFile(status)
	if err != nil {
		return err
	}
	if json.Unmarshal(body, &s) != nil {
		return errors.New("invalid status")
	}
	peers := []peer{s.A, s.B, s.C, s.D}
	for _, p := range peers {
		if p.Port < 1024 {
			return errors.New("expected four ephemeral ports")
		}
	}
	address := fmt.Sprintf("127.0.0.1:%d", port)
	done := make(chan error, 4)
	if server {
		listener, err := net.Listen("tcp4", address)
		if err != nil {
			return err
		}
		defer listener.Close()
		for range peers {
			stream, err := listener.Accept()
			if err != nil {
				return err
			}
			stream.SetReadDeadline(time.Now().Add(10 * time.Second))
			var id [1]byte
			if _, err = io.ReadFull(stream, id[:]); err != nil || id[0] >= 4 {
				stream.Close()
				return errors.New("invalid peer")
			}
			stream.SetReadDeadline(time.Time{})
			go func() { done <- bridge(stream, peers[id[0]].Port, true) }()
		}
		listener.Close()
	} else {
		for i, p := range peers {
			stream, err := net.DialTimeout("tcp4", address, 5*time.Second)
			if err != nil {
				return err
			}
			if _, err = stream.Write([]byte{byte(i)}); err != nil {
				stream.Close()
				return err
			}
			go func() { done <- bridge(stream, p.Port, false) }()
		}
	}
	return <-done
}

func main() {
	status := flag.String("status", "", "private four-peer status.json")
	server := flag.Bool("server", false, "run beside peers")
	port := flag.Int("port", 38121, "loopback TCP forward port")
	flag.Parse()
	if err := run(*status, *port, *server); err != nil && !errors.Is(err, io.EOF) {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
