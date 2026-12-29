//go:build android

package tsbridge

import "tailscale.com/net/netmon"

func updateDefaultRouteInterface(ifName string) {
	if ifName != "" {
		netmon.UpdateLastKnownDefaultRouteInterface(ifName)
	}
}
