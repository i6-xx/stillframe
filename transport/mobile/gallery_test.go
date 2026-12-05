// SPDX-License-Identifier: GPL-3.0-or-later

package mobile

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/borje/unframeo/internal/config"
	"github.com/borje/unframeo/internal/frameo"
	"github.com/borje/unframeo/internal/frameo/frameotest"
	"github.com/borje/unframeo/internal/frameo/pb"
	"github.com/borje/unframeo/internal/sdg"
	"github.com/borje/unframeo/internal/sdg/sdgtest"
	"google.golang.org/protobuf/encoding/protowire"
)

func TestGalleryUsesFramePermissionsAndPreservesOriginal(t *testing.T) {
	frame := frameotest.New()
	frame.Info.HasPermissionViewPhotos = false
	frame.Info.HasPermissionManagePhotos = false
	frame.PermissionType = frameo.TypeRequestPermission
	frame.GrantOnRequest = true
	frame.ListType = frameo.TypeGetAllMediaMetaData
	frame.GetMediaType = frameo.TypeGetMedia
	frame.DeleteType = frameo.TypeDeleteMedia
	frame.VisibilityType = frameo.TypeChangeMediaVisibility
	frame.PreviewBelow = 500
	const photoID int64 = 9_007_199_254_740_995
	const hiddenID int64 = -7
	batch := fmt.Sprintf("[%d,%d]", photoID, hiddenID)
	original := frameotest.WebP(1600, 1200, 20000)
	preview := frameotest.WebP(400, 300, 3000)
	frame.Library = []*pb.MediaMetaData{
		{MediaId: hiddenID, CaptureDate: 100, ReceiveDate: 400},
		{MediaId: -99, ReceiveDate: 300, Type: pb.MediaMetaData_Type_MEDIAMETADATA_TYPE_VIDEO},
		{MediaId: photoID, ReceiveDate: 200, IsVisible: true},
	}
	frame.Servable = map[int64]frameotest.Servable{photoID: {Data: original, Preview: preview, Extension: "webp"}}
	grid, err := sdgtest.NewGrid()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { grid.Close() })
	displayRequests := make(chan []byte, 4)
	peer, err := grid.AddDevice(func(tunnel *sdgtest.Tunnel) {
		if err := frame.Serve(displayRecorder{MessageRW: tunnel, requests: displayRequests}); err != nil {
			t.Error(err)
		}
	})
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	path := filepath.Join(dir, "config.json")
	cfg, _, err := config.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := cfg.AddFrame("Gallery", sdg.PeerID(peer)); err != nil {
		t.Fatal(err)
	}
	backend := relay{endpoints: []sdg.Endpoint{{Host: grid.Host(), Port: grid.Port()}}}
	conn, err := backend.connect(path, "Gallery")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(conn.Close)
	list := func() galleryListing {
		t.Helper()
		data, err := conn.ListPhotos()
		if err != nil {
			t.Fatal(err)
		}
		var listing galleryListing
		if err := json.Unmarshal([]byte(data), &listing); err != nil {
			t.Fatal(err)
		}
		return listing
	}
	if listing := list(); listing.CanView || listing.CanManage || len(listing.Photos) != 0 {
		t.Fatalf("unexpected access before approval: %+v", listing)
	}
	if err := conn.RequestPhotoAccess(false); err != nil {
		t.Fatal(err)
	}
	listing := list()
	if !listing.CanView || listing.CanManage || len(listing.Photos) != 2 || listing.Photos[0].ID != photoID {
		t.Fatalf("expected a sorted photos-only listing with view access: %+v", listing)
	}
	if got := listing.Photos[0]; got.Date != 200 || got.PhotoDate != 0 || got.UploadDate != 200 {
		t.Fatalf("missing capture date should keep the legacy date fallback: %+v", got)
	}
	if got := listing.Photos[1]; got.ID != hiddenID || got.Date != 100 || got.PhotoDate != 100 || got.UploadDate != 400 {
		t.Fatalf("capture and upload dates should stay distinct: %+v", got)
	}
	for _, variant := range []struct {
		preview bool
		want    []byte
	}{{true, preview}, {false, original}} {
		path := filepath.Join(dir, "frame-photo")
		mime, err := conn.FetchPhoto(photoID, variant.preview, path)
		if err != nil || mime != "image/webp" {
			t.Fatalf("photo MIME type = %q, %v", mime, err)
		}
		data, err := os.ReadFile(path)
		if err != nil || !bytes.Equal(data, variant.want) {
			t.Fatalf("unexpected bytes for preview=%t: %v", variant.preview, err)
		}
	}
	if err := conn.DeletePhoto(photoID); err == nil || len(frame.Deleted()) != 0 {
		t.Fatal("view access must not be enough to send a deletion")
	}
	if err := conn.DeletePhotos(batch); err == nil || len(frame.Deleted()) != 0 {
		t.Fatal("view access must not be enough to delete a batch")
	}
	if err := conn.SetPhotosVisible(batch, false); err == nil {
		t.Fatal("view access must not be enough to hide a batch")
	}
	if err := conn.DisplayPhoto(photoID); err == nil {
		t.Fatal("view access must not be enough to send a display request")
	}
	if err := conn.RequestPhotoAccess(true); err != nil {
		t.Fatal(err)
	}
	if listing := list(); !listing.CanManage {
		t.Fatal("the listing did not report management approval")
	}
	if err := conn.DisplayPhoto(hiddenID); err == nil {
		t.Fatal("a hidden photo must not be eligible for display")
	}
	if err := conn.DisplayPhoto(photoID); err != nil {
		t.Fatal(err)
	}
	select {
	case wire := <-displayRequests:
		field, kind, tagLength := protowire.ConsumeTag(wire)
		if field != 1 || kind != protowire.VarintType || tagLength <= 0 {
			t.Fatalf("display request does not contain a valid ID field: %x", wire)
		}
		id, length := protowire.ConsumeVarint(wire[tagLength:])
		if length <= 0 || length+tagLength != len(wire) || protowire.DecodeZigZag(id) != photoID {
			t.Fatalf("display request has the wrong media ID: %x", wire)
		}
	case <-time.After(time.Second):
		t.Fatal("the frame did not receive the display request")
	}
	if err := conn.DeletePhoto(-99); err == nil || len(frame.Deleted()) != 0 {
		t.Fatal("the gallery must not send a deletion for unlisted IDs")
	}
	withVideo := fmt.Sprintf("[%d,-99]", photoID)
	if err := conn.DeletePhotos(withVideo); err == nil || len(frame.Deleted()) != 0 {
		t.Fatal("a batch with an unlisted ID must not delete any photos")
	}
	if err := conn.SetPhotosVisible(withVideo, false); err == nil || !list().Photos[0].Visible {
		t.Fatal("a batch with an unlisted ID must not hide any photos")
	}
	if err := conn.SetPhotosVisible(batch, false); err != nil {
		t.Fatal(err)
	}
	if listing := list(); len(listing.Photos) != 2 || listing.Photos[0].Visible || listing.Photos[1].Visible {
		t.Fatalf("expected both photos to remain in the gallery and be hidden: %+v", listing)
	}
	if err := conn.SetPhotosVisible(batch, true); err != nil {
		t.Fatal(err)
	}
	if listing := list(); !listing.Photos[0].Visible || !listing.Photos[1].Visible {
		t.Fatalf("expected both photos to be shown again: %+v", listing)
	}
	if err := conn.DeletePhotos(batch); err != nil {
		t.Fatal(err)
	}
	if deleted := frame.Deleted(); len(deleted) != 2 || deleted[0] != photoID || deleted[1] != hiddenID {
		t.Fatalf("deleted IDs = %v, want [%d %d]", deleted, photoID, hiddenID)
	}
}

type displayRecorder struct {
	frameotest.MessageRW
	requests chan<- []byte
}

func (r displayRecorder) Recv() ([]byte, error) {
	message, err := r.MessageRW.Recv()
	if err == nil && len(message) >= 8 && binary.BigEndian.Uint32(message[4:8]) == frameo.TypeJumpToMedia {
		r.requests <- bytes.Clone(message[8:])
	}
	return message, err
}
