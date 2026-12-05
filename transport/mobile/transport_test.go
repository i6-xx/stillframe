// SPDX-License-Identifier: GPL-3.0-or-later

package mobile

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"

	"github.com/borje/unframeo/internal/config"
	"github.com/borje/unframeo/internal/frameo/frameotest"
	"github.com/borje/unframeo/internal/frameo/pb"
	"github.com/borje/unframeo/internal/sdg"
	"github.com/borje/unframeo/internal/sdg/sdgtest"
)

func TestPairAndSendWithSavedIdentity(t *testing.T) {
	grid, err := sdgtest.NewGrid()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { grid.Close() })
	frame := frameotest.New()
	frame.Info.Name = " Test frame\n "
	frame.AsksWhoIsCalling = true
	const code = "8736431965"
	_, err = grid.AddPairing(code[:len(code)-3], sdgtest.PairingDevice(code, func(err error) {
		if err != nil {
			t.Error(err)
		}
	}), func(tunnel *sdgtest.Tunnel) {
		if err := frame.Serve(tunnel); err != nil {
			t.Error(err)
		}
	})
	if err != nil {
		t.Fatal(err)
	}
	backend := relay{endpoints: []sdg.Endpoint{{Host: grid.Host(), Port: grid.Port()}}}
	dir := t.TempDir()
	cfg := filepath.Join(dir, "frameo", "config.json")
	paired, err := backend.pairWithNames(cfg, code, "", "")
	if err != nil || paired != "Test frame" {
		t.Fatalf("automatic frame name = %q, %v", paired, err)
	}
	if names, err := Frames(cfg); err != nil || names != `["Test frame"]` {
		t.Fatalf("paired frames = %q, %v", names, err)
	}
	saved, err := config.Load(cfg)
	if err != nil || saved.ClientName != "Stillframe" {
		t.Fatalf("did not save default sender name: %v", err)
	}
	if err := UpdateNames(cfg, "Test frame", "Renamed frame", "Test sender"); err != nil {
		t.Fatal(err)
	}
	saved, err = config.Load(cfg)
	if err != nil || saved.DefaultFrame != "Renamed frame" || saved.ClientName != "Test sender" {
		t.Fatalf("did not save renamed default frame and sender: %v", err)
	}

	conn, err := backend.connect(cfg, "Renamed frame")
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	// The transport carries encoded bytes without decoding the original image.
	photo := bytes.Repeat([]byte("frame photo"), 10000)
	path := filepath.Join(dir, "photo.jpg")
	if err := os.WriteFile(path, photo, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := conn.Send(path, "First snow", true); err != nil {
		t.Fatal(err)
	}
	if err := conn.Send(path, "Second photo", false); err != nil {
		t.Fatal(err)
	}
	photos := frame.Photos()
	if len(photos) != 2 || !bytes.Equal(photos[0].Data, photo) || !bytes.Equal(photos[1].Data, photo) {
		t.Fatalf("expected two complete photos, received %d", len(photos))
	}
	if media := photos[0].Media; media.GetCaption() != "First snow" || media.GetScaleType() != pb.Media_FIT_INSIDE {
		t.Fatalf("unexpected caption or scale: %v", media)
	}
	if names := frame.ClientNames(); len(names) == 0 || names[len(names)-1] != "Test sender" {
		t.Fatalf("sender names = %q", names)
	}
	if err := Forget(cfg, "Renamed frame"); err != nil {
		t.Fatal(err)
	}
	if names, err := Frames(cfg); err != nil || names != "[]" {
		t.Fatalf("frames after forgetting = %q, %v", names, err)
	}
}
