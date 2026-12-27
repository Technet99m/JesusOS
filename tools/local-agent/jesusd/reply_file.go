package main

import (
	"bytes"
	"image"
	_ "image/jpeg"
	_ "image/png"
	"strings"
	"unicode"
	"unicode/utf8"
)

// A shared file is data, never a path or a URI to open as the runtime UID.
type replyFile struct {
	Name, MimeType string
	Data           []byte
}

func (f *replyFile) valid() bool {
	if len(f.Data) == 0 || len(f.Data) > 256<<10 || len(f.Name) > 160 || strings.TrimSpace(f.Name) == "" || f.Name == "." || f.Name == ".." || strings.ContainsAny(f.Name, "/\\") || strings.IndexFunc(f.Name, func(r rune) bool { return unicode.IsControl(r) || unicode.Is(unicode.Cf, r) }) >= 0 {
		return false
	}
	switch f.MimeType {
	case "image/jpeg", "image/png":
		cfg, format, err := image.DecodeConfig(bytes.NewReader(f.Data))
		return err == nil && "image/"+format == f.MimeType && cfg.Width > 0 && cfg.Height > 0 && cfg.Width <= 8192 && cfg.Height <= 8192 && cfg.Width*cfg.Height <= 16<<20
	case "text/plain":
		return utf8.Valid(f.Data) && !bytes.ContainsRune(f.Data, 0)
	case "application/pdf":
		return bytes.HasPrefix(f.Data, []byte("%PDF-"))
	}
	return false
}
