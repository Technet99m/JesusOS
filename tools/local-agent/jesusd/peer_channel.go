package main

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"strings"
	"time"
)

// Android attributes access to the LAN to the UID that opens a TCP
// connection. Only the foreground app can request that permission. It
// offers connected channels for the exact address the user approved.
// TLS, certificates and T3 credentials stay in this process.
type peerChannel struct {
	address string
	conn    *net.UnixConn
}

type peerChannels chan peerChannel

func (pool peerChannels) offer(conn *net.UnixConn, line []byte) {
	var offer struct{ Operation, Address string }
	if json.Unmarshal(line, &offer) != nil || offer.Operation != "peerChannel" || len(offer.Address) > 260 || pool == nil {
		conn.Close()
		return
	}
	conn.SetDeadline(time.Time{})
	select {
	case pool <- peerChannel{offer.Address, conn}: // dial now owns conn
	case <-time.After(20 * time.Second):
		conn.Close()
	}
}

func (pool peerChannels) dial(ctx context.Context, _, address string) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	for {
		select {
		case <-ctx.Done():
			return nil, disconnected
		case ch := <-pool:
			c := ch.conn
			// A closed lease may leave one offer behind. It must not be
			// redirected, or used after the app has withdrawn it.
			if !strings.EqualFold(ch.address, address) || len(address) == 0 {
				c.Close()
				continue
			}
			end, _ := ctx.Deadline()
			c.SetDeadline(end)
			stop := context.AfterFunc(ctx, func() { c.Close() })
			var b [1]byte
			_, err := c.Write([]byte{1})
			if err == nil {
				_, err = io.ReadFull(c, b[:])
			}
			if !stop() || err != nil {
				c.Close()
				continue
			}
			if b[0] != 1 {
				c.Close()
				return nil, disconnected
			}
			c.SetDeadline(time.Time{})
			return c, nil
		}
	}
}
