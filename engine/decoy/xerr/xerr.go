// Package xerr is the small part of Xray's common/errors that decoy uses.
package xerr

import (
	"context"
	"errors"
	"fmt"
)

// Log receives the messages; the engine points it at its own log.
var Log = func(level, msg string) {}

func New(v ...any) error { return errors.New(fmt.Sprint(v...)) }

func LogDebug(_ context.Context, v ...any)   { Log("Debug", fmt.Sprint(v...)) }
func LogInfo(_ context.Context, v ...any)    { Log("Info", fmt.Sprint(v...)) }
func LogWarning(_ context.Context, v ...any) { Log("Warning", fmt.Sprint(v...)) }
