package main

/*
#include <stdint.h>
*/
import "C"

import "runtime/cgo"

// The Java backend serializes every handle operation including close.

//export wgOpen
func wgOpen(fd, port C.int) C.int64_t {
	v, err := openDevice(int(fd), int(port))
	if err != nil {
		return 0
	}
	return C.int64_t(cgo.NewHandle(v))
}

//export wgSocket
func wgSocket(id C.int64_t, ipv6 C.int) C.int {
	b := cgo.Handle(id).Value().(*instance).bind
	var fd int
	var err error
	if ipv6 != 0 {
		fd, err = b.PeekLookAtSocketFd6()
	} else {
		fd, err = b.PeekLookAtSocketFd4()
	}
	if err != nil {
		return -1
	}
	return C.int(fd)
}

//export wgConfigure
func wgConfigure(id C.int64_t, config *C.char) C.int {
	if cgo.Handle(id).Value().(*instance).dev.IpcSet(C.GoString(config)) != nil {
		return 0
	}
	return 1
}

//export wgStats
func wgStats(id C.int64_t, last, tx, rx *C.int64_t) {
	raw, err := cgo.Handle(id).Value().(*instance).dev.IpcGet()
	if err != nil {
		return
	}
	h, t, r := counters(raw)
	*last, *tx, *rx = C.int64_t(h), C.int64_t(t), C.int64_t(r)
}

//export wgClose
func wgClose(id C.int64_t) {
	handle := cgo.Handle(id)
	handle.Value().(*instance).dev.Close()
	handle.Delete()
}
