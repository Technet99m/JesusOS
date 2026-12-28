package main

import (
	"fmt"
	"strings"
	"testing"

	"golang.zx2c4.com/wireguard/wgctrl/wgtypes"
)

func TestConfigIsRestrictedToTheFixture(t *testing.T) {
	private, err := wgtypes.GeneratePrivateKey()
	if err != nil {
		t.Fatal("fixture key generation failed")
	}
	peer, err := wgtypes.GeneratePrivateKey()
	if err != nil {
		t.Fatal("fixture key generation failed")
	}
	config := fmt.Sprintf(`[Interface]
PrivateKey = %s
Address = 10.73.1.2/32, fd73:1::2/128
MTU = 1280
[Peer]
PublicKey = %s
AllowedIPs = 10.73.1.0/24, fd73:1::/64
Endpoint = 10.0.2.2:33445
PersistentKeepalive = 5
`, private, peer.PublicKey())
	cfg, err := tunnels[0].config([]byte(config))
	if err != nil || len(cfg.Peers) != 1 || len(cfg.Peers[0].AllowedIPs) != 2 || !cfg.ReplacePeers {
		t.Fatal("fixture rejected")
	}
	if _, err = tunnels[1].config([]byte(config)); err == nil {
		t.Fatal("other interface accepted")
	}
	for _, bad := range []string{
		config + "PostUp = false", config + "Address = 0.0.0.0",
		strings.Replace(config, "10.0.2.2:33445", "192.0.2.1:33445", 1),
		strings.Replace(config, "10.73.1.0/24", "0.0.0.0/0", 1),
		strings.Replace(config, "33445", "53", 1),
		strings.Replace(config, private.String(), "bad", 1),
		strings.Repeat("x", 2049),
	} {
		_, err := tunnels[0].config([]byte(bad))
		if err == nil || err.Error() != "unexpected fixture" {
			t.Fatal("bad fixture accepted or echoed")
		}
	}
}
