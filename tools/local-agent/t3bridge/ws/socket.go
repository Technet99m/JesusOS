// Package ws handles the text-only WebSocket used by T3's Effect RPC.
package ws

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"io"
	"net/http"
	"sync"
)

const wsGUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

type Socket struct {
	mu    sync.Mutex
	limit uint64
	stop  func() bool
	rw    io.ReadWriteCloser
	r     *bufio.Reader
}

// Open uses the caller's authenticated HTTP transport. The caller supplies an
// unshared request and keeps its context alive until the subscription ends.
func Open(c *http.Client, req *http.Request, limit uint64) (*Socket, int, error) {
	var nonce [16]byte
	rand.Read(nonce[:])
	key := base64.StdEncoding.EncodeToString(nonce[:])
	req.Header.Set("Connection", "Upgrade")
	req.Header.Set("Upgrade", "websocket")
	req.Header.Set("Sec-WebSocket-Version", "13")
	req.Header.Set("Sec-WebSocket-Key", key)

	resp, err := c.Do(req)
	if err != nil {
		return nil, 0, err
	}
	sum := sha1.Sum([]byte(key + wsGUID))
	rw, ok := resp.Body.(io.ReadWriteCloser)
	if resp.StatusCode != http.StatusSwitchingProtocols || !ok || resp.Header.Get("Sec-WebSocket-Accept") != base64.StdEncoding.EncodeToString(sum[:]) {
		resp.Body.Close()
		return nil, resp.StatusCode, io.ErrUnexpectedEOF
	}
	s := New(rw, limit)
	s.stop = context.AfterFunc(req.Context(), func() { rw.Close() })
	return s, resp.StatusCode, nil
}
func New(rw io.ReadWriteCloser, limit uint64) *Socket {
	return &Socket{rw: rw, r: bufio.NewReader(rw), limit: limit}
}
func (s *Socket) Close() {
	if s.stop != nil {
		s.stop()
	}
	s.rw.Close()
}
func (s *Socket) Send(p []byte) error { return s.write(1, p) }

func (s *Socket) write(op byte, p []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	h := []byte{0x80 | op}
	switch n := len(p); {
	case n < 126:
		h = append(h, 0x80|byte(n))
	case n < 1<<16:
		h = binary.BigEndian.AppendUint16(append(h, 0x80|126), uint16(n))
	default:
		h = binary.BigEndian.AppendUint64(append(h, 0x80|127), uint64(n))
	}
	var mask [4]byte
	rand.Read(mask[:])
	h = append(h, mask[:]...)
	for i, b := range p {
		h = append(h, b^mask[i&3])
	}
	_, err := s.rw.Write(h)
	return err
}

// read returns the next text message, joining fragments and answering pings.
func (s *Socket) Read() ([]byte, error) {
	limit := s.limit
	var msg []byte
	open := false
	for {
		var h [2]byte
		if _, err := io.ReadFull(s.r, h[:]); err != nil {
			return nil, err
		}
		op, fin, n := h[0]&15, h[0]&0x80 != 0, uint64(h[1]&0x7f)
		if h[0]&0x70 != 0 || h[1]&0x80 != 0 || (op >= 8 && (!fin || n > 125)) {
			return nil, io.ErrUnexpectedEOF // extensions or masking we did not agree to
		}
		if n >= 126 {
			ext := make([]byte, 2)
			if n == 127 {
				ext = make([]byte, 8)
			}
			if _, err := io.ReadFull(s.r, ext); err != nil {
				return nil, err
			}
			n = 0
			for _, b := range ext {
				n = n<<8 | uint64(b)
			}
		}
		if n > limit || uint64(len(msg))+n > limit {
			return nil, io.ErrShortBuffer
		}
		p := make([]byte, n)
		if _, err := io.ReadFull(s.r, p); err != nil {
			return nil, err
		}
		switch op {
		case 0, 1:
			if open != (op == 0) {
				return nil, io.ErrUnexpectedEOF
			}
			msg, open = append(msg, p...), true
			if fin {
				return msg, nil
			}
		case 8:
			return nil, io.EOF
		case 9:
			if err := s.write(10, p); err != nil {
				return nil, err
			}
		case 10:
		default:
			return nil, io.ErrUnexpectedEOF
		}
	}
}
