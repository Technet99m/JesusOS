// Sending an APK to Android. Everything else about apps goes through the ordinary device
// actions, but only this process can read the file of the chat.
package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"time"
)

const (
	stageTool = "device_stage_apk"
	stageWait = 100 * time.Second // Reading the file twice, the transfer and Android's check.
	maxAPK    = 512 << 20         // As in ApkStage.
)

var errFile = errors.New("unusable file")

func stageAPKTool() object {
	return object{
		"name":        stageTool,
		"title":       "Send an APK to Android",
		"description": "Send one APK file to Android, so that packages.install can offer it to the user. Installs nothing. path is an absolute path that this chat can read. Only send a file the user asked for, from the source they named. Returns the result of packages.stage with the stage id, package, version, SHA-256 and signer that Android read from the file. Compare them with what the user wants before you ask to install.",
		"inputSchema": schema(object{"path": text(4096, "The absolute path of a single complete APK, up to 512 MiB.")}, "path"),
		"annotations": object{"readOnlyHint": false, "destructiveHint": false, "openWorldHint": false},
	}
}

func validAPKPath(args map[string]json.RawMessage) bool {
	var path string
	return len(args) == 1 && json.Unmarshal(args["path"], &path) == nil &&
		filepath.IsAbs(path) && len(path) <= 4096 && !strings.ContainsRune(path, 0)
}

// performStage never leaves an app behind, whatever fails: a stage cannot install itself.
func (d *device) performStage(ctx context.Context, request json.RawMessage) object {
	var path string
	json.Unmarshal(request, &path)
	raw, err := d.stage(ctx, path)
	if err == errFile {
		return fail("This chat cannot read a file from 1 byte to 512 MiB at that path. Nothing was sent.")
	}
	if err != nil {
		return fail("The file did not fully reach Android. Nothing was installed. You can try again once.")
	}
	return actionResult(raw, false)
}

// openAPK returns the file and its digest. Android compares the digest with what it gets, so a
// file that changes in between is refused.
func openAPK(ctx context.Context, path string) (*os.File, int64, string, error) {
	// A named pipe must not block here.
	file, err := os.OpenFile(path, os.O_RDONLY|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil, 0, "", errFile
	}
	size, digest, err := measure(ctx, file)
	if err != nil {
		file.Close()
		return nil, 0, "", errFile
	}
	return file, size, digest, nil
}

func measure(ctx context.Context, file *os.File) (int64, string, error) {
	info, err := file.Stat()
	if err != nil || !info.Mode().IsRegular() || info.Size() < 1 || info.Size() > maxAPK {
		return 0, "", errFile
	}
	defer context.AfterFunc(ctx, func() { file.Close() })()
	hash := sha256.New()
	if _, err = io.CopyN(hash, file, info.Size()); err != nil {
		return 0, "", err
	}
	_, err = file.Seek(0, io.SeekStart)
	return info.Size(), hex.EncodeToString(hash.Sum(nil)), err
}

// stageAPK sends the header, waits until Android wants the file, and returns its last answer.
func stageAPK(ctx context.Context, address string, uid uint32, path string) (json.RawMessage, error) {
	file, size, digest, err := openAPK(ctx, path)
	if err != nil {
		return nil, err
	}
	defer file.Close()
	name := []rune(strings.ToValidUTF8(filepath.Base(path), "?"))
	request, err := encode(object{
		"op": "put", "action": "packages.stage", "size": size, "sha256": digest,
		"args": object{"file": string(name[:min(len(name), 120)])},
	})
	if err != nil {
		return nil, err
	}
	c, end, err := dial(ctx, address, uid, stageWait)
	if err != nil {
		return nil, err
	}
	defer end()
	if _, err = c.Write(append(request, '\n')); err != nil {
		return nil, err
	}
	reader := bufio.NewReaderSize(io.LimitReader(c, maxReply), 4<<10)
	line, err := reader.ReadBytes('\n')
	if err != nil {
		return nil, err
	}
	var first struct{ Ready bool }
	if json.Unmarshal(line, &first) == nil && first.Ready {
		if _, err = io.CopyN(c, file, size); err != nil {
			return nil, err
		}
		if line, err = reader.ReadBytes('\n'); err != nil {
			return nil, err
		}
	}
	line = bytes.TrimSpace(line)
	if !json.Valid(line) {
		return nil, errReply
	}
	return line, nil
}
