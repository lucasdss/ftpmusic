package main

import (
	"context"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/config"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/httpserver"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/party"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/sse"
)

func main() {
	log := slog.New(slog.NewJSONHandler(os.Stdout, &slog.HandlerOptions{Level: slog.LevelInfo}))
	cfg := config.Load()

	store, err := kv.Open(cfg.KVPath)
	if err != nil {
		log.Error("open kv", "err", err)
		os.Exit(1)
	}
	defer store.Close()

	gw, err := proxy.New(cfg.NDBaseURL)
	if err != nil {
		log.Error("proxy", "err", err)
		os.Exit(1)
	}

	hub := sse.NewHub()
	validator := auth.NewValidator(gw, cfg.AuthCacheTTL)
	svc := party.NewService(store, hub, gw, validator, cfg.IdleTTL, cfg.NodeLeaseTTL, cfg.PublicBaseURL, cfg.SearchRatePerM)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go svc.RunGC(ctx, time.Minute)

	srv := httpserver.New(cfg, gw, svc, hub, log)
	httpServer := &http.Server{
		Addr:              cfg.ListenAddr,
		Handler:           withCORS(srv.Handler()),
		ReadHeaderTimeout: 10 * time.Second,
	}

	go func() {
		log.Info("ftpmusic-session listening",
			"addr", cfg.ListenAddr,
			"nd", cfg.NDBaseURL,
			"static", cfg.StaticDir,
		)
		if err := httpServer.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Error("listen", "err", err)
			os.Exit(1)
		}
	}()

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGINT, syscall.SIGTERM)
	<-sig
	log.Info("shutting down")
	cancel()
	shutdownCtx, shutdownCancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer shutdownCancel()
	_ = httpServer.Shutdown(shutdownCtx)
}

func withCORS(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Access-Control-Allow-Origin", r.Header.Get("Origin"))
		if w.Header().Get("Access-Control-Allow-Origin") == "" {
			w.Header().Set("Access-Control-Allow-Origin", "*")
		}
		w.Header().Set("Access-Control-Allow-Credentials", "true")
		w.Header().Set("Access-Control-Allow-Headers", "Authorization, Content-Type, X-Member-Token, Last-Event-ID")
		w.Header().Set("Access-Control-Allow-Methods", "GET, POST, PATCH, DELETE, OPTIONS")
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}
