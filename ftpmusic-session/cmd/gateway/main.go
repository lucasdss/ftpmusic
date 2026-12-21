package main

import (
	"context"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"path/filepath"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/buildinfo"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/cloud"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/config"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/httpserver"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/library"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/party"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/sse"
)

func main() {
	log := slog.New(slog.NewJSONHandler(os.Stdout, &slog.HandlerOptions{Level: slog.LevelInfo})).With(
		slog.String("version", buildinfo.String()),
	)
	slog.SetDefault(log)
	cfg, err := config.Load()
	if err != nil {
		log.Error("config", "err", err)
		os.Exit(1)
	}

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
	svc.MaxDuration = cfg.MaxDuration
	svc.MaxGuests = cfg.MaxGuests
	svc.MaxPartyGuests = cfg.MaxPartyGuests
	svc.JoinRate = cfg.JoinRatePerM
	svc.MaxQueue = cfg.MaxQueue
	svc.PartySessionLimit = cfg.PartySessionLimit

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go svc.RunGC(ctx, time.Minute)

	srv := httpserver.New(cfg, gw, svc, hub, log)
	if cfg.CloudEnabled() {
		steps, err := library.ParsePipeline(cfg.UploadPipeline, cfg.UploadScriptsDir)
		if err != nil {
			log.Error("cloud pipeline", "err", err)
			os.Exit(1)
		}
		cloudSvc, err := cloud.Open(cloud.Options{
			DBPath:        filepath.Join(filepath.Dir(cfg.KVPath), "cloud.db"),
			Key:           cfg.CloudTokenKey,
			PublicBaseURL: cfg.PublicBaseURL,
			Google:        cloud.Client{ID: cfg.GoogleDriveClientID, Secret: cfg.GoogleDriveSecret},
			OneDrive:      cloud.Client{ID: cfg.OneDriveClientID, Secret: cfg.OneDriveSecret},
			Library: library.Options{
				Root:          cfg.MusicUploadRoot,
				MaxBytes:      cfg.UploadMaxBytes,
				ScriptsDir:    cfg.UploadScriptsDir,
				ScriptTimeout: cfg.UploadScriptTimeout,
				Steps:         steps,
			},
		})
		if err != nil {
			log.Error("open cloud", "err", err)
			os.Exit(1)
		}
		defer func() { _ = cloudSvc.Close() }()
		srv.SetCloud(cloudSvc)
		go cloudSvc.Run(ctx)
	}
	allowOrigins := httpserver.ParseCORSOrigins(cfg.PublicBaseURL, cfg.CORSOrigins)
	// Dual-stack: HTTP/1.1 (healthchecks, older proxies) + unencrypted HTTP/2 (h2c)
	// so Traefik can use loadbalancer.server.scheme=h2c (Go 1.27 Protocols API).
	root := httpserver.CORSMiddleware(allowOrigins, srv.Handler())
	protocols := new(http.Protocols)
	protocols.SetHTTP1(true)
	protocols.SetUnencryptedHTTP2(true)
	httpServer := &http.Server{
		Addr:              cfg.ListenAddr,
		Handler:           root,
		ReadHeaderTimeout: 10 * time.Second,
		Protocols:         protocols,
	}

	go func() {
		log.Info("ftpmusic-session listening",
			"addr", cfg.ListenAddr,
			"nd", cfg.NDBaseURL,
			"static", cfg.StaticDir,
			"protocols", "http/1.1,h2c",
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
	if err := httpServer.Shutdown(shutdownCtx); err != nil {
		log.Error("shutdown", "err", err)
	}
}
