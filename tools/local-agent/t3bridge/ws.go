package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"time"
)

const wsGUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

type socket struct {
	rw io.ReadWriteCloser
	r  *bufio.Reader
}

// call sends one Effect RPC request over T3's WebSocket and waits for its result.
func (a *api) call(ctx context.Context, method string, payload any) error {
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	var nonce [16]byte
	rand.Read(nonce[:])
	key := base64.StdEncoding.EncodeToString(nonce[:])
	req, err := a.request(ctx, http.MethodGet, "/ws?orchestrationProtocol=2", nil)
	if err != nil {
		return errInternal
	}
	req.Header.Set("Connection", "Upgrade")
	req.Header.Set("Upgrade", "websocket")
	req.Header.Set("Sec-WebSocket-Version", "13")
	req.Header.Set("Sec-WebSocket-Key", key)
	resp, err := a.http.Do(req)
	if err != nil {
		return wireError(err)
	}
	defer resp.Body.Close()
	sum := sha1.Sum([]byte(key + wsGUID))
	rw, ok := resp.Body.(io.ReadWriteCloser)
	if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden {
		return errAuth
	}
	if resp.StatusCode != http.StatusSwitchingProtocols || !ok ||
		resp.Header.Get("Sec-WebSocket-Accept") != base64.StdEncoding.EncodeToString(sum[:]) {
		return errThread
	}
	stop := context.AfterFunc(ctx, func() { rw.Close() })
	defer stop()
	s := &socket{rw, bufio.NewReader(rw)}

	b, err := json.Marshal(map[string]any{"_tag": "Request", "id": "1", "tag": method,
		"payload": payload, "headers": []any{}})
	if err != nil {
		return errInternal
	}
	if s.write(1, b) != nil {
		return errThread
	}
	for {
		b, err := s.read()
		if err != nil {
			return errThread
		}
		done, err := rpcResult(b)
		if done || err != nil {
			s.write(8, []byte{0x03, 0xe8})
			return err
		}
	}
}

type rpcMessage struct {
	Tag       string `json:"_tag"`
	RequestID string `json:"requestId"`
	Exit      struct {
		Tag string `json:"_tag"`
	} `json:"exit"`
}

// rpcResult reads one frame, which holds a message or a batch of them. Only an
// explicit success for our request counts.
func rpcResult(b []byte) (bool, error) {
	var batch []rpcMessage
	if strings.HasPrefix(strings.TrimSpace(string(b)), "[") {
		if json.Unmarshal(b, &batch) != nil {
			return false, errThread
		}
	} else {
		batch = make([]rpcMessage, 1)
		if json.Unmarshal(b, &batch[0]) != nil {
			return false, errThread
		}
	}
	for _, m := range batch {
		switch m.Tag {
		case "Exit":
			if m.RequestID != "1" {
				continue
			}
			if m.Exit.Tag != "Success" {
				return true, errThread
			}
			return true, nil
		case "Defect", "ClientProtocolError":
			return true, errThread
		}
	}
	return false, nil
}

func (s *socket) write(op byte, p []byte) error {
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
func (s *socket) read() ([]byte, error) {
	const limit = 1 << 20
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
