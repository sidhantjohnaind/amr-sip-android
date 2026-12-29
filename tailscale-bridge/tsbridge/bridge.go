package tsbridge

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"tailscale.com/net/netmon"
	"tailscale.com/tsnet"
)

// BridgeListener receives Tailscale state, login URL, and log updates in Kotlin/Java.
type BridgeListener interface {
	OnStateChanged(state string, tailscaleIP string, peersJSON string)
	OnAuthURL(url string)
	OnLog(message string)
}

type PeerInfo struct {
	Hostname string `json:"hostname"`
	IP       string `json:"ip"`
	Online   bool   `json:"online"`
}

type androidIfaceJSON struct {
	Name     string   `json:"name"`
	Index    int      `json:"index"`
	MTU      int      `json:"mtu"`
	Up       bool     `json:"up"`
	Loopback bool     `json:"loopback"`
	Addrs    []string `json:"addrs"`
}

var (
	ifaceMu      sync.Mutex
	cachedIfaces []netmon.Interface
	localIPv4s   []string
	dnsMu        sync.Mutex
	resolvedHost = map[string]string{}
)

func init() {
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		ifaceMu.Lock()
		defer ifaceMu.Unlock()
		if len(cachedIfaces) > 0 {
			out := make([]netmon.Interface, len(cachedIfaces))
			copy(out, cachedIfaces)
			return out, nil
		}
		_, loNet, _ := net.ParseCIDR("127.0.0.1/8")
		return []netmon.Interface{
			{
				Interface: &net.Interface{
					Index: 1,
					MTU:   65536,
					Name:  "lo",
					Flags: net.FlagUp | net.FlagLoopback,
				},
				AltAddrs: []net.Addr{loNet},
			},
		}, nil
	})
}

// SetResolvedHost caches an OS-resolved IP address for a hostname (Android DNS fallback).
func SetResolvedHost(host string, ip string) {
	h := strings.TrimSpace(strings.ToLower(host))
	addr := strings.TrimSpace(ip)
	if h == "" || addr == "" {
		return
	}
	if _, err := netip.ParseAddr(addr); err != nil {
		return
	}
	dnsMu.Lock()
	resolvedHost[h] = addr
	dnsMu.Unlock()
}

// SetInterfacesJSON updates the network interface list from Android ConnectivityManager
// to avoid Go netlinkrib calls blocked by Android 11+ SELinux.
func SetInterfacesJSON(raw string) {
	var parsed []androidIfaceJSON
	if err := json.Unmarshal([]byte(raw), &parsed); err != nil {
		return
	}
	var out []netmon.Interface
	var v4s []string
	seenV4 := map[string]bool{}
	for i, item := range parsed {
		flags := net.FlagMulticast
		if item.Up {
			flags |= net.FlagUp | net.FlagRunning
		}
		if item.Loopback {
			flags |= net.FlagLoopback
		} else {
			flags |= net.FlagBroadcast
		}
		var addrs []net.Addr
		for _, a := range item.Addrs {
			clean := a
			if idx := strings.IndexByte(clean, '%'); idx >= 0 {
				if slash := strings.IndexByte(clean[idx:], '/'); slash >= 0 {
					clean = clean[:idx] + clean[idx+slash:]
				} else {
					clean = clean[:idx]
				}
			}
			if ip, ipNet, err := net.ParseCIDR(clean); err == nil {
				ipNet.IP = ip
				addrs = append(addrs, ipNet)
				if !item.Loopback {
					if v4 := ip.To4(); v4 != nil {
						s := v4.String()
						if !seenV4[s] {
							seenV4[s] = true
							v4s = append(v4s, s)
						}
					}
				}
			}
		}
		idx := item.Index
		if idx <= 0 {
			idx = i + 1
		}
		mtu := item.MTU
		if mtu <= 0 {
			mtu = 1500
		}
		out = append(out, netmon.Interface{
			Interface: &net.Interface{
				Index: idx,
				MTU:   mtu,
				Name:  item.Name,
				Flags: flags,
			},
			AltAddrs: addrs,
		})
	}
	if len(out) > 0 {
		defaultIf := ""
		for _, iface := range out {
			if iface.Flags&net.FlagLoopback == 0 && iface.Flags&net.FlagUp != 0 {
				defaultIf = iface.Name
				break
			}
		}
		ifaceMu.Lock()
		cachedIfaces = out
		localIPv4s = v4s
		ifaceMu.Unlock()
		updateDefaultRouteInterface(defaultIf)
	}
}

type sipRelayEntry struct {
	localPort      int
	localPjsipPort int
	tsPort         int
	remoteTsIP     string // Tailscale IPv4 of remote peer (100.64.0.0/10) when applicable
	localConn      *net.UDPConn
	tsConn         net.PacketConn
	cancel         context.CancelFunc
	lastRtpPort    int
	pendingRelays  []*rtpPeerRelay
}

// symRtpSocket holds a single bidirectional tsnet UDP socket bound for symmetric RTP/RTCP.
// Inbound packets from tsnet are forwarded to 127.0.0.1:localPjsipPort via replyConn (the
// exact loopback socket advertised in inbound SDP) so PJSIP never latches onto a dead port.
type symRtpSocket struct {
	localPjsipPort int
	tsPort         int
	tsConn         net.PacketConn
	localInOut     *net.UDPConn
	replyConn      *net.UDPConn
	lastRemoteAddr net.Addr // observed remote source for symmetric RTP TX latching
}

type rtpPeerRelay struct {
	localRelayPort int
	localConn      *net.UDPConn
	remoteAddr     *net.UDPAddr
	tsSock         *symRtpSocket
}

var (
	startMu     sync.Mutex
	mu          sync.Mutex
	server      *tsnet.Server
	cancelWatch context.CancelFunc
	listener    BridgeListener
	myIP        string
	peerDNS     = map[string]string{} // lowercase hostname/dnsname -> IPv4
	sipRelays   = map[string]*sipRelayEntry{}
	rtpSockets  = map[int]*symRtpSocket{}    // localPjsipRtpPort -> symmetric tsnet socket
	rtpRelays   = map[string]*rtpPeerRelay{} // "remoteIP:remotePort:localRtpPort" -> relay
)

var (
	reSdpConn   = regexp.MustCompile(`(?m)^c=IN IP4 ([0-9.]+)\r?$`)
	reSdpOrigin = regexp.MustCompile(`(?m)^(o=\S+ \S+ \S+ IN IP4 )([0-9.]+)(\r?)$`)
	reSdpAudio  = regexp.MustCompile(`(?m)^m=audio ([0-9]+) `)
	reSdpRtcp   = regexp.MustCompile(`(?m)^a=rtcp:([0-9]+)(.*)$`)
	reSdpRtcpIP = regexp.MustCompile(`(?m)^(a=rtcp:[0-9]+\s+IN\s+IP4\s+)([0-9.]+)(.*)$`)
	reContentLn = regexp.MustCompile(`(?im)^(Content-Length|l)\s*:\s*[0-9]+`)
	reViaHost   = regexp.MustCompile(`(?im)(^(?:Via|v)\s*:\s*SIP/2\.0/UDP\s+)([0-9.]+)(?::([0-9]+))?`)
	reContactHp = regexp.MustCompile(`(?im)(^(?:Contact|m)\s*:.*?(?:sips?:)(?:[^@>;\s]*@)?)([0-9.]+)(?::([0-9]+))?`)
	reFromToHp  = regexp.MustCompile(`(?im)(^(?:From|f|To|t)\s*:.*?(?:sips?:)(?:[^@>;\s]*@)?)([0-9.]+)(?::([0-9]+))?`)
	reRouteHp   = regexp.MustCompile(`(?im)(^(?:Route|Record-Route)\s*:.*?(?:sips?:)(?:[^@>;\s]*@)?)([0-9.]+)(?::([0-9]+))?`)
)

func logMsg(msg string) {
	mu.Lock()
	l := listener
	mu.Unlock()
	if l != nil {
		l.OnLog("[tsnet] " + msg)
	}
}

// replaceExactIP replaces exact IPv4 occurrences (not substrings of longer IPs like .1 inside .10).
func replaceExactIP(s, oldIP, newIP string) string {
	if oldIP == "" || oldIP == newIP {
		return s
	}
	isIPChar := func(b byte) bool {
		return (b >= '0' && b <= '9') || b == '.'
	}
	var b strings.Builder
	search := 0
	for {
		idx := strings.Index(s[search:], oldIP)
		if idx < 0 {
			b.WriteString(s[search:])
			break
		}
		abs := search + idx
		end := abs + len(oldIP)
		leftOk := abs == 0 || !isIPChar(s[abs-1])
		rightOk := end == len(s) || !isIPChar(s[end])
		if leftOk && rightOk {
			b.WriteString(s[search:abs])
			b.WriteString(newIP)
		} else {
			b.WriteString(s[search:end])
		}
		search = end
	}
	return b.String()
}

func isLocalPhoneIP(ip string) bool {
	if ip == "127.0.0.1" {
		return true
	}
	ifaceMu.Lock()
	defer ifaceMu.Unlock()
	for _, candidate := range localIPv4s {
		if candidate == ip {
			return true
		}
	}
	return false
}

func isPrivateOrLoopbackIP(ipStr string) bool {
	addr, err := netip.ParseAddr(strings.TrimSpace(ipStr))
	if err != nil || !addr.Is4() {
		return false
	}
	return addr.IsPrivate() || addr.IsLoopback() || addr.IsLinkLocalUnicast()
}

// Start initializes and connects the embedded userspace Tailscale node.
func Start(stateDir string, hostname string, authKey string, l BridgeListener) (retErr error) {
	startMu.Lock()
	defer startMu.Unlock()

	stopLocked()

	defer func() {
		if r := recover(); r != nil {
			msg := fmt.Sprintf("PANIC in tsnet Start: %v", r)
			logMsg(msg)
			retErr = fmt.Errorf("%s", msg)
		}
	}()

	// Android app processes do not have HOME / XDG_* / TMPDIR set, which causes
	// tailscale.com/logpolicy to panic ("no safe place found to store log state").
	if stateDir != "" {
		for _, env := range []struct {
			key string
			sub string
		}{
			{"HOME", ""},
			{"XDG_CONFIG_HOME", "config"},
			{"XDG_CACHE_HOME", "cache"},
			{"XDG_STATE_HOME", "state"},
			{"TMPDIR", "tmp"},
		} {
			dir := stateDir
			if env.sub != "" {
				dir = filepath.Join(stateDir, env.sub)
			}
			_ = os.MkdirAll(dir, 0700)
			_ = os.Setenv(env.key, dir)
		}
	}

	mu.Lock()
	listener = l
	if hostname == "" {
		hostname = "amr-sip-android"
	}
	s := &tsnet.Server{
		Dir:      stateDir,
		Hostname: hostname,
		AuthKey:  authKey,
		Logf: func(format string, args ...any) {
			msg := fmt.Sprintf(format, args...)
			low := strings.ToLower(msg)
			if strings.Contains(low, "error") ||
				strings.Contains(low, "fail") ||
				strings.Contains(low, "panic") ||
				strings.Contains(low, "authurl") ||
				strings.Contains(low, "needslogin") {
				logMsg(msg)
			}
		},
		UserLogf: func(format string, args ...any) {
			logMsg(fmt.Sprintf(format, args...))
		},
	}
	server = s
	ctx, cancel := context.WithCancel(context.Background())
	cancelWatch = cancel
	mu.Unlock()

	if err := s.Start(); err != nil {
		mu.Lock()
		if server == s {
			cancel()
			_ = s.Close()
			server = nil
			cancelWatch = nil
			myIP = ""
		}
		mu.Unlock()
		return fmt.Errorf("tsnet start failed: %w", err)
	}

	go watchStatus(ctx, s, authKey != "")
	return nil
}

func watchStatus(ctx context.Context, s *tsnet.Server, hasAuthKey bool) {
	defer func() {
		if r := recover(); r != nil {
			logMsg(fmt.Sprintf("PANIC in watchStatus: %v", r))
		}
	}()
	lc, err := s.LocalClient()
	if err != nil {
		logMsg("LocalClient error: " + err.Error())
		return
	}

	lastAuthURL := ""
	lastState := ""
	lastIP := ""
	lastPeers := ""
	loginTriggered := false

	ticker := time.NewTicker(1200 * time.Millisecond)
	defer ticker.Stop()

	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			st, err := lc.Status(ctx)
			if err != nil {
				continue
			}

			if st.BackendState == "NeedsLogin" && st.AuthURL == "" && !hasAuthKey && !loginTriggered {
				loginTriggered = true
				logMsg("Requesting interactive Tailscale login URL...")
				if err := lc.StartLoginInteractive(ctx); err != nil {
					logMsg("StartLoginInteractive error: " + err.Error())
					loginTriggered = false
				}
			} else if st.BackendState == "Running" {
				loginTriggered = false
				lastAuthURL = ""
			}

			if st.AuthURL != "" && st.AuthURL != lastAuthURL {
				lastAuthURL = st.AuthURL
				mu.Lock()
				l := listener
				mu.Unlock()
				if l != nil {
					l.OnAuthURL(st.AuthURL)
				}
			}

			ip := ""
			for _, addr := range st.TailscaleIPs {
				if addr.Is4() {
					ip = addr.String()
					break
				}
			}

			var peers []PeerInfo
			dnsMap := map[string]string{}
			for _, p := range st.Peer {
				pIP := ""
				for _, addr := range p.TailscaleIPs {
					if addr.Is4() {
						pIP = addr.String()
						break
					}
				}
				if pIP != "" {
					peers = append(peers, PeerInfo{
						Hostname: p.HostName,
						IP:       pIP,
						Online:   p.Online,
					})
					if p.HostName != "" {
						dnsMap[strings.ToLower(p.HostName)] = pIP
					}
					if p.DNSName != "" {
						full := strings.TrimSuffix(strings.ToLower(p.DNSName), ".")
						dnsMap[full] = pIP
						if short, _, ok := strings.Cut(full, "."); ok && short != "" {
							dnsMap[short] = pIP
						}
					}
				}
			}
			peersBytes, _ := json.Marshal(peers)
			peersJSON := string(peersBytes)

			mu.Lock()
			myIP = ip
			peerDNS = dnsMap
			l := listener
			mu.Unlock()

			if st.BackendState != lastState || ip != lastIP || peersJSON != lastPeers {
				if st.BackendState != lastState || ip != lastIP {
					logMsg(fmt.Sprintf("State=%s IP=%s", st.BackendState, ip))
				}
				lastState = st.BackendState
				lastIP = ip
				lastPeers = peersJSON
				if l != nil {
					l.OnStateChanged(st.BackendState, ip, peersJSON)
				}
			}
		}
	}
}

// Stop shuts down all SIP/RTP relays and the embedded Tailscale node.
func Stop() {
	startMu.Lock()
	defer startMu.Unlock()
	stopLocked()
}

func stopLocked() {
	StopSipRelay()

	mu.Lock()
	if cancelWatch != nil {
		cancelWatch()
		cancelWatch = nil
	}
	if server != nil {
		_ = server.Close()
		server = nil
	}
	myIP = ""
	peerDNS = map[string]string{}
	listener = nil
	mu.Unlock()
}

// GetTailscaleIP returns the embedded node's Tailscale IPv4 address (100.x.y.z).
func GetTailscaleIP() string {
	mu.Lock()
	defer mu.Unlock()
	return myIP
}

// StartSipRelay starts (or reuses) a local UDP <-> tsnet relay for a remote SIP server.
// Supports multiple parallel SIP servers simultaneously.
func StartSipRelay(remoteHost string, remotePort int, localPjsipPort int) (int, error) {
	if remotePort < 1 || remotePort > 65535 {
		return 0, fmt.Errorf("invalid remote port %d", remotePort)
	}
	if localPjsipPort < 1 || localPjsipPort > 65535 {
		return 0, fmt.Errorf("invalid local PJSIP port %d", localPjsipPort)
	}
	normHost := strings.ToLower(strings.TrimSpace(remoteHost))
	key := fmt.Sprintf("%s:%d", normHost, remotePort)

	mu.Lock()
	s := server
	ip := myIP
	if existing, ok := sipRelays[key]; ok {
		if existing.localPjsipPort == localPjsipPort {
			port := existing.localPort
			mu.Unlock()
			return port, nil
		}
		if existing.cancel != nil {
			existing.cancel()
		}
		if existing.localConn != nil {
			_ = existing.localConn.Close()
		}
		if existing.tsConn != nil {
			_ = existing.tsConn.Close()
		}
		delete(sipRelays, key)
	}
	mu.Unlock()

	if s == nil || ip == "" {
		return 0, fmt.Errorf("tailscale not connected yet")
	}

	remoteAddrPort, err := parseRemoteAddr(remoteHost, remotePort)
	if err != nil {
		return 0, err
	}
	remoteUDPAddr := &net.UDPAddr{
		IP:   net.ParseIP(remoteAddrPort.Addr().String()).To4(),
		Port: int(remoteAddrPort.Port()),
	}
	if remoteUDPAddr.IP == nil {
		remoteUDPAddr.IP = net.ParseIP(remoteAddrPort.Addr().String())
	}
	if remoteUDPAddr.IP == nil {
		return 0, fmt.Errorf("invalid resolved IP for %q", remoteHost)
	}

	tsPort := 5061
	// tsnet.ListenPacket requires an explicit IP literal (":5061" / ":0" always fails).
	tsConn, err := s.ListenPacket("udp4", fmt.Sprintf("%s:%d", ip, tsPort))
	if err != nil {
		tsConn, err = s.ListenPacket("udp4", fmt.Sprintf("%s:0", ip))
		if err != nil {
			return 0, fmt.Errorf("tsnet ListenPacket SIP failed: %w", err)
		}
		if ua, ok := tsConn.LocalAddr().(*net.UDPAddr); ok {
			tsPort = ua.Port
		}
	}

	localAddr, _ := net.ResolveUDPAddr("udp4", "127.0.0.1:0")
	lConn, err := net.ListenUDP("udp4", localAddr)
	if err != nil {
		_ = tsConn.Close()
		return 0, fmt.Errorf("local ListenUDP failed: %w", err)
	}
	localRelayPort := lConn.LocalAddr().(*net.UDPAddr).Port
	pjsipAddr, _ := net.ResolveUDPAddr("udp4", fmt.Sprintf("127.0.0.1:%d", localPjsipPort))

	tsCGNAT := netip.MustParsePrefix("100.64.0.0/10")
	remoteTsIP := ""
	if tsCGNAT.Contains(remoteAddrPort.Addr()) {
		remoteTsIP = remoteAddrPort.Addr().String()
	}

	ctx, cancel := context.WithCancel(context.Background())
	entry := &sipRelayEntry{
		localPort:      localRelayPort,
		localPjsipPort: localPjsipPort,
		tsPort:         tsPort,
		remoteTsIP:     remoteTsIP,
		localConn:      lConn,
		tsConn:         tsConn,
		cancel:         cancel,
	}

	mu.Lock()
	sipRelays[key] = entry
	mu.Unlock()

	// Outbound: PJSIP -> localRelayPort -> tsnet -> remoteHost:remotePort
	go func() {
		buf := make([]byte, 8192)
		for {
			n, _, err := lConn.ReadFromUDP(buf)
			if err != nil {
				return
			}
			curIP := GetTailscaleIP()
			if curIP == "" {
				curIP = ip
			}
			pkt := rewriteOutboundSip(entry, string(buf[:n]), curIP, tsPort, localPjsipPort, s, ctx)
			if _, werr := tsConn.WriteTo([]byte(pkt), remoteUDPAddr); werr != nil {
				logMsg(fmt.Sprintf("SIP TX error -> %s: %v", remoteUDPAddr.String(), werr))
			}
		}
	}()

	// Inbound: tsnet -> localRelayPort -> PJSIP
	go func() {
		buf := make([]byte, 8192)
		for {
			n, _, err := tsConn.ReadFrom(buf)
			if err != nil {
				return
			}
			curIP := GetTailscaleIP()
			if curIP == "" {
				curIP = ip
			}
			pkt := rewriteInboundSip(entry, string(buf[:n]), curIP, tsPort, localPjsipPort, s, ctx)
			if _, werr := lConn.WriteToUDP([]byte(pkt), pjsipAddr); werr != nil {
				logMsg(fmt.Sprintf("SIP RX error -> 127.0.0.1:%d: %v", localPjsipPort, werr))
			}
		}
	}()

	logMsg(fmt.Sprintf("SIP relay active: 127.0.0.1:%d <-> ts:%s:%d -> %s:%d",
		localRelayPort, ip, tsPort, remoteUDPAddr.IP.String(), remotePort))
	return localRelayPort, nil
}

// ResetCallRelays closes per-call RTP/RTCP relay sockets without tearing down SIP signaling relays.
func ResetCallRelays() {
	mu.Lock()
	for p, rs := range rtpSockets {
		if rs.tsConn != nil {
			_ = rs.tsConn.Close()
		}
		if rs.localInOut != nil {
			_ = rs.localInOut.Close()
		}
		delete(rtpSockets, p)
	}
	for k, rr := range rtpRelays {
		if rr.localConn != nil {
			_ = rr.localConn.Close()
		}
		delete(rtpRelays, k)
	}
	for _, e := range sipRelays {
		e.lastRtpPort = 0
		e.pendingRelays = nil
	}
	mu.Unlock()
}

// StopSipRelay stops all active SIP and RTP relays.
func StopSipRelay() {
	mu.Lock()
	for k, e := range sipRelays {
		if e.cancel != nil {
			e.cancel()
		}
		if e.localConn != nil {
			_ = e.localConn.Close()
		}
		if e.tsConn != nil {
			_ = e.tsConn.Close()
		}
		e.lastRtpPort = 0
		e.pendingRelays = nil
		delete(sipRelays, k)
	}
	for p, rs := range rtpSockets {
		if rs.tsConn != nil {
			_ = rs.tsConn.Close()
		}
		if rs.localInOut != nil {
			_ = rs.localInOut.Close()
		}
		delete(rtpSockets, p)
	}
	for k, rr := range rtpRelays {
		if rr.localConn != nil {
			_ = rr.localConn.Close()
		}
		delete(rtpRelays, k)
	}
	mu.Unlock()
}

func parseRemoteAddr(host string, port int) (netip.AddrPort, error) {
	if port < 1 || port > 65535 {
		return netip.AddrPort{}, fmt.Errorf("invalid port %d", port)
	}
	h := strings.TrimSpace(strings.Trim(host, "[]"))
	if addr, err := netip.ParseAddr(h); err == nil {
		return netip.AddrPortFrom(addr, uint16(port)), nil
	}

	low := strings.ToLower(h)

	// 1. Check MagicDNS peer map from Tailscale status.
	mu.Lock()
	peerIP := peerDNS[low]
	mu.Unlock()
	if peerIP != "" {
		if addr, err := netip.ParseAddr(peerIP); err == nil {
			return netip.AddrPortFrom(addr, uint16(port)), nil
		}
	}

	// 2. Check Android OS DNS cache populated via SetResolvedHost.
	dnsMu.Lock()
	cached := resolvedHost[low]
	dnsMu.Unlock()
	if cached != "" {
		if addr, err := netip.ParseAddr(cached); err == nil {
			return netip.AddrPortFrom(addr, uint16(port)), nil
		}
	}

	// 3. Fallback to Go resolver.
	ips, lookupErr := net.LookupIP(h)
	if lookupErr != nil || len(ips) == 0 {
		return netip.AddrPort{}, fmt.Errorf("cannot resolve remote host %q: %v", host, lookupErr)
	}
	var chosen netip.Addr
	for _, ip := range ips {
		if v4 := ip.To4(); v4 != nil {
			if addr, err := netip.ParseAddr(v4.String()); err == nil {
				chosen = addr
				break
			}
		}
	}
	if !chosen.IsValid() {
		return netip.AddrPort{}, fmt.Errorf("no IPv4 address found for remote host %q", host)
	}
	return netip.AddrPortFrom(chosen, uint16(port)), nil
}

func splitSipHeaderBody(pkt string) (string, string, string) {
	if idx := strings.Index(pkt, "\r\n\r\n"); idx >= 0 {
		return pkt[:idx], "\r\n\r\n", pkt[idx+4:]
	}
	if idx := strings.Index(pkt, "\n\n"); idx >= 0 {
		return pkt[:idx], "\n\n", pkt[idx+2:]
	}
	return pkt, "", ""
}

func updateContentLength(hdr, sep, body string) string {
	if sep == "" {
		return hdr
	}
	newHdr := reContentLn.ReplaceAllString(hdr, fmt.Sprintf("Content-Length: %d", len(body)))
	return newHdr + sep + body
}

func extractMediaConnIP(body string) string {
	// Prefer the c=IN IP4 inside the m=audio section (handles session-level 0.0.0.0).
	search := body
	if loc := reSdpAudio.FindStringIndex(body); loc != nil {
		audioTail := body[loc[0]:]
		if nextM := strings.Index(audioTail[1:], "\nm="); nextM >= 0 {
			audioTail = audioTail[:nextM+1]
		}
		for _, m := range reSdpConn.FindAllStringSubmatch(audioTail, -1) {
			if len(m) == 2 && m[1] != "0.0.0.0" && m[1] != "127.0.0.1" {
				return m[1]
			}
		}
	}
	for _, m := range reSdpConn.FindAllStringSubmatch(search, -1) {
		if len(m) == 2 && m[1] != "0.0.0.0" && m[1] != "127.0.0.1" {
			return m[1]
		}
	}
	return ""
}

func rewriteOutboundSip(entry *sipRelayEntry, pkt, tsIP string, tsPort, localPjsipPort int, s *tsnet.Server, ctx context.Context) string {
	hdr, sep, body := splitSipHeaderBody(pkt)

	// Rewrite Via/Contact/From/To host:port when it references loopback or any local phone IPv4.
	rewriteHp := func(re *regexp.Regexp, in string) string {
		return re.ReplaceAllStringFunc(in, func(m string) string {
			sub := re.FindStringSubmatch(m)
			if len(sub) < 4 {
				return m
			}
			prefix, host, portStr := sub[1], sub[2], sub[3]
			if !isLocalPhoneIP(host) {
				return m
			}
			if portStr != "" {
				if p, err := strconv.Atoi(portStr); err == nil && p == localPjsipPort {
					return fmt.Sprintf("%s%s:%d", prefix, tsIP, tsPort)
				}
				return fmt.Sprintf("%s%s:%s", prefix, tsIP, portStr)
			}
			return prefix + tsIP
		})
	}
	hdr = rewriteHp(reViaHost, hdr)
	hdr = rewriteHp(reContactHp, hdr)
	hdr = rewriteHp(reFromToHp, hdr)
	hdr = rewriteHp(reRouteHp, hdr)

	if body != "" {
		origConn := extractMediaConnIP(body)
		origAudio := reSdpAudio.FindStringSubmatch(body)
		if m := reSdpAudio.FindStringSubmatch(body); len(m) == 2 {
			if rtpPort, err := strconv.Atoi(m[1]); err == nil && rtpPort > 0 && rtpPort < 65535 {
				rtpSock := ensureSymmetricRtpSocket(ctx, s, rtpPort)
				rtcpSock := ensureSymmetricRtpSocket(ctx, s, rtpPort+1)
				if rtpSock != nil {
					mu.Lock()
					entry.lastRtpPort = rtpPort
					for _, rr := range entry.pendingRelays {
						if rr.tsSock == nil {
							rr.tsSock = rtpSock
							rtpSock.replyConn = rr.localConn
							logMsg(fmt.Sprintf("RTP TX attached pending relay 127.0.0.1:%d -> ts:%s:%d -> %s",
								rr.localRelayPort, tsIP, rtpSock.tsPort, rr.remoteAddr.String()))
						}
					}
					entry.pendingRelays = nil
					mu.Unlock()
					if rtpSock.tsPort != rtpPort {
						body = reSdpAudio.ReplaceAllString(body, fmt.Sprintf("m=audio %d ", rtpSock.tsPort))
					}
					logMsg(fmt.Sprintf("SDP OUT: orig=%s:%s -> ts=%s:%d",
						origConn, origAudio[1], tsIP, rtpSock.tsPort))
				}
				if rtcpSock != nil && reSdpRtcp.MatchString(body) {
					body = reSdpRtcp.ReplaceAllString(body, fmt.Sprintf("a=rtcp:%d$2", rtcpSock.tsPort))
				}
			}
		}
		body = reSdpRtcpIP.ReplaceAllStringFunc(body, func(m string) string {
			sub := reSdpRtcpIP.FindStringSubmatch(m)
			if len(sub) == 4 && isLocalPhoneIP(sub[2]) {
				return sub[1] + tsIP + sub[3]
			}
			return m
		})
		body = reSdpConn.ReplaceAllStringFunc(body, func(m string) string {
			sub := reSdpConn.FindStringSubmatch(m)
			if len(sub) == 2 && isLocalPhoneIP(sub[1]) {
				cr := ""
				if strings.HasSuffix(m, "\r") {
					cr = "\r"
				}
				return "c=IN IP4 " + tsIP + cr
			}
			return m
		})
		body = reSdpOrigin.ReplaceAllStringFunc(body, func(m string) string {
			sub := reSdpOrigin.FindStringSubmatch(m)
			if len(sub) == 4 && isLocalPhoneIP(sub[2]) {
				return sub[1] + tsIP + sub[3]
			}
			return m
		})
	}
	return updateContentLength(hdr, sep, body)
}

func rewriteInboundSip(entry *sipRelayEntry, pkt, tsIP string, tsPort, localPjsipPort int, s *tsnet.Server, ctx context.Context) string {
	hdr, sep, body := splitSipHeaderBody(pkt)

	// Rewrite only start-line Request-URI and address-bearing headers (never Call-ID/CSeq/User-Agent/Subject).
	rewriteInLine := func(idx int, line string) string {
		if idx > 0 {
			name, _, hasColon := strings.Cut(line, ":")
			if !hasColon {
				return line
			}
			switch strings.ToLower(strings.TrimSpace(name)) {
			case "via", "v", "contact", "m", "from", "f", "to", "t", "route", "record-route":
			default:
				return line
			}
		}
		out := strings.ReplaceAll(line, fmt.Sprintf("%s:%d", tsIP, tsPort), fmt.Sprintf("127.0.0.1:%d", localPjsipPort))
		return replaceExactIP(out, tsIP, "127.0.0.1")
	}
	lines := strings.Split(hdr, "\n")
	for i, ln := range lines {
		lines[i] = rewriteInLine(i, ln)
	}
	hdr = strings.Join(lines, "\n")

	if body != "" {
		origRemoteIP := extractMediaConnIP(body)
		remoteIP := origRemoteIP
		if remoteIP != "" && entry.remoteTsIP != "" && isPrivateOrLoopbackIP(remoteIP) {
			remoteIP = entry.remoteTsIP
		}
		audioMatch := reSdpAudio.FindStringSubmatch(body)
		if remoteIP != "" && len(audioMatch) == 2 {
			remotePort, err := strconv.Atoi(audioMatch[1])
			if err == nil && remotePort > 0 && remotePort < 65535 {
				mu.Lock()
				activeLocalRtp := entry.lastRtpPort
				mu.Unlock()
				localRtpPort := ensureOutboundRtpRelay(entry, ctx, s, remoteIP, remotePort, activeLocalRtp)
				if localRtpPort > 0 {
					if origRemoteIP != remoteIP {
						logMsg(fmt.Sprintf("SDP IN: orig=%s:%d -> ts=%s:%d -> local=127.0.0.1:%d (localRtp=%d)",
							origRemoteIP, remotePort, remoteIP, remotePort, localRtpPort, activeLocalRtp))
					} else {
						logMsg(fmt.Sprintf("SDP IN: remote=%s:%d -> local=127.0.0.1:%d (localRtp=%d)",
							remoteIP, remotePort, localRtpPort, activeLocalRtp))
					}
					body = reSdpConn.ReplaceAllStringFunc(body, func(m string) string {
						sub := reSdpConn.FindStringSubmatch(m)
						if len(sub) == 2 && sub[1] != "0.0.0.0" {
							cr := ""
							if strings.HasSuffix(m, "\r") {
								cr = "\r"
							}
							return "c=IN IP4 127.0.0.1" + cr
						}
						return m
					})
					body = reSdpOrigin.ReplaceAllString(body, "${1}127.0.0.1${3}")
					body = reSdpRtcpIP.ReplaceAllString(body, "${1}127.0.0.1${3}")
					body = reSdpAudio.ReplaceAllString(body, fmt.Sprintf("m=audio %d ", localRtpPort))
				}
			}
		}
	}
	return updateContentLength(hdr, sep, body)
}

// ensureSymmetricRtpSocket binds a single tsnet UDP socket for localPjsipPort.
// Inbound packets on tsConn forward to 127.0.0.1:localPjsipPort; outbound packets
// are written directly to tsConn from ensureOutboundRtpRelay so both directions share one port.
func ensureSymmetricRtpSocket(ctx context.Context, s *tsnet.Server, localPjsipPort int) *symRtpSocket {
	mu.Lock()
	if existing, ok := rtpSockets[localPjsipPort]; ok {
		mu.Unlock()
		return existing
	}
	tsIP := myIP
	mu.Unlock()
	if tsIP == "" {
		return nil
	}

	tsPort := localPjsipPort
	tsConn, err := s.ListenPacket("udp4", fmt.Sprintf("%s:%d", tsIP, tsPort))
	if err != nil {
		tsConn, err = s.ListenPacket("udp4", fmt.Sprintf("%s:0", tsIP))
		if err != nil {
			logMsg(fmt.Sprintf("RTP ListenPacket %s:%d failed: %v", tsIP, localPjsipPort, err))
			return nil
		}
		if ua, ok := tsConn.LocalAddr().(*net.UDPAddr); ok {
			tsPort = ua.Port
		}
	}
	target, _ := net.ResolveUDPAddr("udp4", fmt.Sprintf("127.0.0.1:%d", localPjsipPort))
	localOut, err := net.ListenUDP("udp4", nil)
	if err != nil {
		_ = tsConn.Close()
		return nil
	}

	rs := &symRtpSocket{
		localPjsipPort: localPjsipPort,
		tsPort:         tsPort,
		tsConn:         tsConn,
		localInOut:     localOut,
	}

	mu.Lock()
	if existing, ok := rtpSockets[localPjsipPort]; ok {
		mu.Unlock()
		_ = tsConn.Close()
		_ = localOut.Close()
		return existing
	}
	rtpSockets[localPjsipPort] = rs
	mu.Unlock()

	go func() {
		<-ctx.Done()
		_ = tsConn.Close()
		_ = localOut.Close()
		mu.Lock()
		if rtpSockets[localPjsipPort] == rs {
			delete(rtpSockets, localPjsipPort)
		}
		mu.Unlock()
	}()

	go func() {
		buf := make([]byte, 4096)
		rxCount := 0
		for {
			n, srcAddr, err := tsConn.ReadFrom(buf)
			if err != nil {
				return
			}
			rxCount++
			// Track observed remote source so outbound RTP latches symmetrically even if
			// the remote SIP peer advertised a LAN/NAT IP in SDP.
			// Prefer replyConn (the exact loopback relay socket advertised in inbound SDP)
			// so PJSIP symmetric RTP auto-latching never black-holes outbound audio.
			mu.Lock()
			if srcAddr != nil {
				rs.lastRemoteAddr = srcAddr
			}
			rc := rs.replyConn
			mu.Unlock()
			var werr error
			via := "replyConn"
			if rc != nil {
				_, werr = rc.WriteToUDP(buf[:n], target)
			} else {
				via = "localOut"
				_, werr = localOut.WriteToUDP(buf[:n], target)
			}
			if rxCount == 1 || rxCount == 50 || rxCount%250 == 0 || werr != nil {
				logMsg(fmt.Sprintf("RTP RX #%d: %v -> 127.0.0.1:%d (%dB, via=%s, err=%v)",
					rxCount, srcAddr, localPjsipPort, n, via, werr))
			}
		}
	}()

	return rs
}

func ensureOutboundRtpRelay(entry *sipRelayEntry, ctx context.Context, s *tsnet.Server, remoteIP string, remotePort int, localPjsipRtpPort int) int {
	key := fmt.Sprintf("%s:%d:%d", remoteIP, remotePort, localPjsipRtpPort)
	mu.Lock()
	if existing, ok := rtpRelays[key]; ok {
		port := existing.localRelayPort
		var tsSock *symRtpSocket
		if localPjsipRtpPort > 0 {
			tsSock = rtpSockets[localPjsipRtpPort]
		}
		if tsSock != nil {
			existing.tsSock = tsSock
			tsSock.replyConn = existing.localConn
		} else if existing.tsSock != nil {
			existing.tsSock.replyConn = existing.localConn
		}
		mu.Unlock()
		return port
	}
	mu.Unlock()

	lAddr, _ := net.ResolveUDPAddr("udp4", "127.0.0.1:0")
	lConn, err := net.ListenUDP("udp4", lAddr)
	if err != nil {
		return 0
	}
	localPort := lConn.LocalAddr().(*net.UDPAddr).Port

	var tsSock *symRtpSocket
	if localPjsipRtpPort > 0 {
		tsSock = ensureSymmetricRtpSocket(ctx, s, localPjsipRtpPort)
	}
	var fallbackTsConn net.PacketConn
	if tsSock == nil {
		mu.Lock()
		tsIP := myIP
		mu.Unlock()
		if tsIP == "" {
			_ = lConn.Close()
			return 0
		}
		fallbackTsConn, err = s.ListenPacket("udp4", fmt.Sprintf("%s:0", tsIP))
		if err != nil {
			logMsg(fmt.Sprintf("RTP fallback ListenPacket %s:0 failed: %v", tsIP, err))
			_ = lConn.Close()
			return 0
		}
	}

	parsedIP := net.ParseIP(remoteIP)
	if parsedIP != nil {
		if v4 := parsedIP.To4(); v4 != nil {
			parsedIP = v4
		}
	}
	remoteAddr := &net.UDPAddr{IP: parsedIP, Port: remotePort}
	if remoteAddr.IP == nil {
		_ = lConn.Close()
		if fallbackTsConn != nil {
			_ = fallbackTsConn.Close()
		}
		return 0
	}

	rr := &rtpPeerRelay{
		localRelayPort: localPort,
		localConn:      lConn,
		remoteAddr:     remoteAddr,
		tsSock:         tsSock,
	}

	mu.Lock()
	rtpRelays[key] = rr
	if tsSock != nil {
		tsSock.replyConn = lConn
	} else {
		entry.pendingRelays = append(entry.pendingRelays, rr)
	}
	mu.Unlock()

	go func() {
		<-ctx.Done()
		_ = lConn.Close()
		if fallbackTsConn != nil {
			_ = fallbackTsConn.Close()
		}
		mu.Lock()
		if rtpRelays[key] == rr {
			delete(rtpRelays, key)
		}
		mu.Unlock()
	}()

	go func() {
		if fallbackTsConn != nil {
			defer func() { _ = fallbackTsConn.Close() }()
		}
		buf := make([]byte, 4096)
		txCount := 0
		for {
			n, srcAddr, err := lConn.ReadFromUDP(buf)
			if err != nil {
				return
			}
			txCount++
			mu.Lock()
			sock := rr.tsSock
			var latched net.Addr
			if sock != nil {
				latched = sock.lastRemoteAddr
			}
			mu.Unlock()
			dest := net.Addr(remoteAddr)
			if latched != nil {
				dest = latched
			}
			var werr error
			via := "symTsSock"
			if sock != nil {
				if latched != nil {
					via = "symLatched"
				}
				_, werr = sock.tsConn.WriteTo(buf[:n], dest)
			} else if fallbackTsConn != nil {
				via = "fallbackTs"
				_, werr = fallbackTsConn.WriteTo(buf[:n], dest)
			}
			if txCount == 1 || txCount == 50 || txCount%250 == 0 || werr != nil {
				logMsg(fmt.Sprintf("RTP TX #%d: %v -> 127.0.0.1:%d -> %v (%dB, via=%s, err=%v)",
					txCount, srcAddr, localPort, dest, n, via, werr))
			}
		}
	}()

	return localPort
}
