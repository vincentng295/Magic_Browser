//go:build !linux

package decoy

import (
	"context"

	errors "vnptengine/decoy/xerr"
	"net"
)

func newDecoyConn(context.Context, net.Conn, *decoyOption, []Controller) (net.Conn, error) {
	return nil, errors.New("Decoy222 works only on Linux, Android and Windows")
}

func MeasureHop(context.Context, net.Conn) int { return -1 }
