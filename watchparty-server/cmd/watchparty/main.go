package main

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"picktv/watchparty-server/internal/api"
	"picktv/watchparty-server/internal/realtime"
	"picktv/watchparty-server/internal/store"
)

func main() {
	cfg, err := api.ConfigFromEnv()
	if err != nil { slog.Error("configuration", "error", err); os.Exit(2) }
	db, err := store.Open(cfg.DatabasePath)
	if err != nil { slog.Error("database", "error", err); os.Exit(2) }
	defer db.Close()

	rt := realtime.New(cfg.LiveKitAPIURL, cfg.LiveKitKey, cfg.LiveKitSecret)
	app := api.New(cfg, db, rt)
	app.StartCleanup()
	defer app.Close()

	server := &http.Server{Addr:cfg.ListenAddr, Handler:app.Handler(), ReadHeaderTimeout:5*time.Second, ReadTimeout:10*time.Second, WriteTimeout:15*time.Second, IdleTimeout:60*time.Second}
	go func(){ slog.Info("watch party server listening", "address",cfg.ListenAddr); if err:=server.ListenAndServe();err!=nil&&!errors.Is(err,http.ErrServerClosed){slog.Error("http server", "error",err);os.Exit(1)} }()

	stop:=make(chan os.Signal,1);signal.Notify(stop,syscall.SIGINT,syscall.SIGTERM);<-stop
	ctx,cancel:=context.WithTimeout(context.Background(),10*time.Second);defer cancel();_ = server.Shutdown(ctx)
}
