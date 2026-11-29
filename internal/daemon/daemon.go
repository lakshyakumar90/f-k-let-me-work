package daemon

import (
	"context"
	"crypto/tls"
	"log"
	"net"
	"net/http"
	"net/url"
	"os/exec"
	"runtime"
	"strings"
	"sync"
	"time"

	"github.com/lakshyakumar90/fuck-let-me-work/internal/apps"
	"github.com/lakshyakumar90/fuck-let-me-work/internal/certs"
	"github.com/lakshyakumar90/fuck-let-me-work/internal/focus"
	"github.com/lakshyakumar90/fuck-let-me-work/internal/hosts"
)

type Options struct {
	DataDir   string
	HostsPath string
	HTTPAddr  string
	HTTPSAddr string
}

type Daemon struct {
	opt           Options
	manager       *focus.Manager
	certPool      *certs.Store
	tickMu        sync.Mutex
	lastOn        bool
	stopping      bool
	lastAppNotice map[string]time.Time
}

func New(opt Options) (*Daemon, error) {
	if opt.HTTPAddr == "" {
		opt.HTTPAddr = "127.0.0.1:80"
	}
	if opt.HTTPSAddr == "" {
		opt.HTTPSAddr = "127.0.0.1:443"
	}
	mgr, err := focus.NewManager(opt.DataDir)
	if err != nil {
		return nil, err
	}
	cp, err := certs.LoadOrCreate(opt.DataDir)
	if err != nil {
		return nil, err
	}
	return &Daemon{
		opt:           opt,
		manager:       mgr,
		certPool:      cp,
		lastOn:        true,
		lastAppNotice: make(map[string]time.Time),
	}, nil
}

func (d *Daemon) Run(ctx context.Context) error {
	// Best-effort trust installation so HTTPS block pages render cleanly on Windows.
	if err := d.certPool.TryInstallTrust(); err != nil {
		log.Printf("install local CA (non-fatal): %v", err)
	}

	listener, err := net.Listen("tcp", d.opt.HTTPAddr)
	if err != nil {
		return err
	}
	defer listener.Close()

	handler := d.routes()
	tlsCfg := &tls.Config{
		GetCertificate: d.certPool.GetCertificate,
		MinVersion:     tls.VersionTLS12,
	}

	var servers []*http.Server

	httpSrv := &http.Server{Addr: d.opt.HTTPAddr, Handler: handler}
	servers = append(servers, httpSrv)
	go func() {
		if err := httpSrv.Serve(listener); err != nil && err != http.ErrServerClosed {
			log.Printf("http server error (%s): %v", d.opt.HTTPAddr, err)
		}
	}()

	// Bind standard HTTP/HTTPS loopback listeners (IPv4 + IPv6) so hosts-file redirects
	// always reach the 403 Not Allowed block page even when the dashboard runs on :8787.
	extraHTTP := []string{"127.0.0.1:80", "[::1]:80"}
	for _, addr := range extraHTTP {
		if addr == d.opt.HTTPAddr {
			continue
		}
		ln, err := net.Listen("tcp", addr)
		if err != nil {
			log.Printf("block-page http listener (%s) skipped: %v", addr, err)
			continue
		}
		srv := &http.Server{Addr: addr, Handler: handler}
		servers = append(servers, srv)
		go func(s *http.Server, l net.Listener, a string) {
			if err := s.Serve(l); err != nil && err != http.ErrServerClosed {
				log.Printf("block-page http server error (%s): %v", a, err)
			}
		}(srv, ln, addr)
	}

	httpsAddrs := []string{d.opt.HTTPSAddr}
	if d.opt.HTTPSAddr != "[::1]:443" {
		httpsAddrs = append(httpsAddrs, "[::1]:443")
	}
	for _, addr := range httpsAddrs {
		ln, err := net.Listen("tcp", addr)
		if err != nil {
			log.Printf("block-page https listener (%s) skipped: %v", addr, err)
			continue
		}
		tlsLn := tls.NewListener(ln, tlsCfg.Clone())
		srv := &http.Server{Addr: addr, Handler: handler}
		servers = append(servers, srv)
		go func(s *http.Server, l net.Listener, a string) {
			if err := s.Serve(l); err != nil && err != http.ErrServerClosed {
				log.Printf("block-page https server error (%s): %v", a, err)
			}
		}(srv, tlsLn, addr)
	}

	d.tick()
	ticker := time.NewTicker(2 * time.Second)
	defer ticker.Stop()

	for {
		select {
		case <-ctx.Done():
			d.tickMu.Lock()
			d.stopping = true
			err := hosts.Apply(d.opt.HostsPath, nil)
			d.tickMu.Unlock()

			shutCtx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
			defer cancel()
			for _, srv := range servers {
				_ = srv.Shutdown(shutCtx)
			}
			return err
		case <-ticker.C:
			d.tick()
		}
	}
}

func (d *Daemon) tick() {
	d.tickMu.Lock()
	defer d.tickMu.Unlock()

	if d.stopping {
		return
	}
	st := d.manager.Status()
	if st.Active {
		if err := hosts.Apply(d.opt.HostsPath, st.Sites); err != nil {
			log.Printf("apply website blocklist: %v", err)
		}
		if killed, err := apps.TerminateBlocked(st.Apps); err == nil && len(killed) > 0 {
			d.notifyBlockedApps(killed)
		}
		d.lastOn = true
	} else if d.lastOn {
		if err := hosts.Apply(d.opt.HostsPath, nil); err != nil {
			log.Printf("clear website blocklist: %v", err)
			return
		}
		d.lastOn = false
	}
}

func (d *Daemon) notifyBlockedApps(appNames []string) {
	now := time.Now()
	for _, name := range appNames {
		key := strings.ToLower(name)
		if last, ok := d.lastAppNotice[key]; ok && now.Sub(last) < 10*time.Second {
			continue
		}
		d.lastAppNotice[key] = now
		blockURL := strings.TrimRight(d.dashboardURL(), "/") + "/blocked?type=app&target=" + url.QueryEscape(name)
		go openBrowserURL(blockURL)
	}
}

func openBrowserURL(targetURL string) {
	var cmd *exec.Cmd
	switch runtime.GOOS {
	case "darwin":
		cmd = exec.Command("open", targetURL)
	case "windows":
		cmd = exec.Command("rundll32", "url.dll,FileProtocolHandler", targetURL)
	default:
		cmd = exec.Command("xdg-open", targetURL)
	}
	_ = cmd.Start()
}
