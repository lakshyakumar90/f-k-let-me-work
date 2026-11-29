package daemon

import (
	"encoding/json"
	"html"
	"net"
	"net/http"
	"strings"

	"github.com/lakshyakumar90/fuck-let-me-work/internal/api"
	"github.com/lakshyakumar90/fuck-let-me-work/internal/apps"
	"github.com/lakshyakumar90/fuck-let-me-work/web"
)

func (d *Daemon) routes() http.Handler {
	mux := http.NewServeMux()

	mux.HandleFunc("GET /api/status", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, http.StatusOK, d.manager.Status())
	})

	mux.HandleFunc("POST /api/focus", d.csrf(func(w http.ResponseWriter, r *http.Request) {
		var req api.FocusRequest
		_ = json.NewDecoder(r.Body).Decode(&req)
		if err := d.manager.Start(req.Duration); err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		go d.tick()
		writeJSON(w, http.StatusOK, d.manager.Status())
	}))

	mux.HandleFunc("DELETE /api/focus", d.csrf(func(w http.ResponseWriter, r *http.Request) {
		if err := d.manager.Stop(); err != nil {
			writeError(w, http.StatusInternalServerError, err.Error())
			return
		}
		go d.tick()
		writeJSON(w, http.StatusOK, d.manager.Status())
	}))

	mux.HandleFunc("POST /api/sites", d.csrf(func(w http.ResponseWriter, r *http.Request) {
		var req api.SiteRequest
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			writeError(w, http.StatusBadRequest, "invalid json")
			return
		}
		if err := d.manager.AddSite(req.Domain); err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		go d.tick()
		writeJSON(w, http.StatusOK, d.manager.Status())
	}))

	mux.HandleFunc("DELETE /api/sites/{name}", d.csrf(func(w http.ResponseWriter, r *http.Request) {
		_ = d.manager.RemoveSite(r.PathValue("name"))
		go d.tick()
		writeJSON(w, http.StatusOK, d.manager.Status())
	}))

	mux.HandleFunc("GET /api/app-choices", d.csrf(func(w http.ResponseWriter, r *http.Request) {
		items, err := apps.Choices()
		if err != nil {
			writeError(w, http.StatusServiceUnavailable, "Could not load app choices")
			return
		}
		writeJSON(w, http.StatusOK, items)
	}))

	mux.HandleFunc("POST /api/apps", d.csrf(func(w http.ResponseWriter, r *http.Request) {
		var req api.AppRequest
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			writeError(w, http.StatusBadRequest, "invalid json")
			return
		}
		if err := d.manager.AddApp(req.Name); err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		go d.tick()
		writeJSON(w, http.StatusOK, d.manager.Status())
	}))

	mux.HandleFunc("DELETE /api/apps/{name}", d.csrf(func(w http.ResponseWriter, r *http.Request) {
		_ = d.manager.RemoveApp(r.PathValue("name"))
		writeJSON(w, http.StatusOK, d.manager.Status())
	}))

	mux.HandleFunc("POST /api/schedules", d.csrf(func(w http.ResponseWriter, r *http.Request) {
		var req api.ScheduleRequest
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			writeError(w, http.StatusBadRequest, "invalid json")
			return
		}
		if _, err := d.manager.AddSchedule(req.Cron, req.Duration, req.Label); err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		go d.tick()
		writeJSON(w, http.StatusOK, d.manager.Status())
	}))

	mux.HandleFunc("DELETE /api/schedules/{id}", d.csrf(func(w http.ResponseWriter, r *http.Request) {
		_ = d.manager.RemoveSchedule(r.PathValue("id"))
		go d.tick()
		writeJSON(w, http.StatusOK, d.manager.Status())
	}))

	mux.HandleFunc("GET /blocked", func(w http.ResponseWriter, r *http.Request) {
		blockType := r.URL.Query().Get("type")
		if blockType != "app" {
			blockType = "site"
		}
		target := strings.TrimSpace(r.URL.Query().Get("target"))
		if target == "" {
			target = "Distraction"
		}
		d.serveBlockedPage(w, blockType, target)
	})

	fileServer := http.FileServer(http.FS(web.FS))
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/" || !strings.Contains(r.URL.Path, ".") {
			r.URL.Path = "/"
		}
		fileServer.ServeHTTP(w, r)
	})

	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !isLocalHost(r.Host) {
			// Allow the block page itself to poll status or request a friction unlock.
			if (r.Method == http.MethodGet && r.URL.Path == "/api/status") ||
				(r.Method == http.MethodDelete && r.URL.Path == "/api/focus") {
				mux.ServeHTTP(w, r)
				return
			}
			host := stripHostPort(r.Host)
			target := host
			if r.URL.Path != "" && r.URL.Path != "/" {
				target = host + r.URL.Path
			}
			d.serveBlockedPage(w, "site", target)
			return
		}
		mux.ServeHTTP(w, r)
	})
}

func (d *Daemon) serveBlockedPage(w http.ResponseWriter, blockType, target string) {
	st := d.manager.Status()
	kindLabel := "website"
	if blockType == "app" {
		kindLabel = "app"
	}
	activeStr := "false"
	statusCode := http.StatusOK
	if st.Active {
		activeStr = "true"
		statusCode = http.StatusForbidden
	}

	page := web.BlockedHTML
	page = strings.ReplaceAll(page, "{{ACTIVE}}", activeStr)
	page = strings.ReplaceAll(page, "{{TYPE}}", html.EscapeString(blockType))
	page = strings.ReplaceAll(page, "{{KIND_LABEL}}", kindLabel)
	page = strings.ReplaceAll(page, "{{TARGET}}", html.EscapeString(target))
	page = strings.ReplaceAll(page, "{{DASHBOARD_URL}}", html.EscapeString(d.dashboardURL()))

	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store, no-cache, must-revalidate")
	w.WriteHeader(statusCode)
	_, _ = w.Write([]byte(page))
}

func (d *Daemon) dashboardURL() string {
	addr := d.opt.HTTPAddr
	if addr == "" {
		addr = "127.0.0.1:80"
	}
	if strings.HasSuffix(addr, ":80") {
		return "http://" + strings.TrimSuffix(addr, ":80") + "/"
	}
	return "http://" + addr + "/"
}

func stripHostPort(hostHeader string) string {
	h := strings.TrimSpace(hostHeader)
	if h == "" {
		return ""
	}
	if parsedHost, _, err := net.SplitHostPort(h); err == nil {
		return strings.ToLower(strings.Trim(parsedHost, "[]"))
	}
	return strings.ToLower(strings.Trim(h, "[]"))
}

func isLocalHost(hostHeader string) bool {
	h := stripHostPort(hostHeader)
	return h == "" || h == "127.0.0.1" || h == "localhost" || h == "::1"
}

func (d *Daemon) csrf(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-FLMW") != "1" {
			writeError(w, http.StatusForbidden, "missing X-FLMW header")
			return
		}
		next(w, r)
	}
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func writeError(w http.ResponseWriter, code int, msg string) {
	writeJSON(w, code, map[string]string{"error": msg})
}
