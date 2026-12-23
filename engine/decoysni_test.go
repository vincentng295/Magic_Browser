package engine

import "testing"

func TestDecoyName(t *testing.T) {
	for in, want := range map[string]string{
		"www.speedtest.net":               "www.speedtest.net",
		"104.17.148.22, WWW.Example.com.": "www.example.com",
		"104.17.148.22;[2606:4700::1]":    "",
		"":                                "",
	} {
		if got := decoyName(in); got != want {
			t.Errorf("%q: got %q, want %q", in, got, want)
		}
	}
}
