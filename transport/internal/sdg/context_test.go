// SPDX-License-Identifier: GPL-3.0-or-later

package sdg

import (
	"context"
	"io"
	"net"
	"testing"
	"time"
)

func TestWatchCtxStopPreservesConnection(t *testing.T) {
	for range 32 {
		conn, peer := net.Pipe()
		ctx, cancel := context.WithCancel(context.Background())
		stop := watchCtx(ctx, conn)
		stop()
		cancel()

		_ = conn.SetReadDeadline(time.Now().Add(time.Second))
		go func() {
			defer peer.Close()
			_, _ = peer.Write([]byte{1})
		}()
		var data [1]byte
		_, err := io.ReadFull(conn, data[:])
		conn.Close()
		if err != nil || data[0] != 1 {
			t.Fatalf("cancellation after stopping the watcher affected the connection: %v", err)
		}
	}
}
