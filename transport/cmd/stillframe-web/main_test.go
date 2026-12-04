// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestWiFiRequiresPassword(t *testing.T) {
	const password = "wifi-test-password-123456"
	handler := requirePassword(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}), password)
	for _, tc := range []struct {
		name, user, password string
		status               int
	}{
		{"anonymous", "", "", http.StatusUnauthorized},
		{"wrong password", "stillframe", "incorrect", http.StatusUnauthorized},
		{"wrong user", "another-user", password, http.StatusUnauthorized},
		{"correct credentials", "stillframe", password, http.StatusNoContent},
	} {
		t.Run(tc.name, func(t *testing.T) {
			request := httptest.NewRequest(http.MethodGet, "/api/frames", nil)
			if tc.user != "" {
				request.SetBasicAuth(tc.user, tc.password)
			}
			response := httptest.NewRecorder()
			handler.ServeHTTP(response, request)
			if response.Code != tc.status {
				t.Fatalf("status = %d, want %d", response.Code, tc.status)
			}
			if tc.status == http.StatusUnauthorized && response.Header().Get("WWW-Authenticate") == "" {
				t.Fatal("missing browser sign-in challenge")
			}
		})
	}
}
