//go:build !windows

package session

import "os/exec"

// attachToJob is a no-op off Windows: the process cleanup it provides is a Windows concern, and the
// tests run on any platform.
func attachToJob(cmd *exec.Cmd) {
}
