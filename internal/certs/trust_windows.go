//go:build windows

package certs

import "os/exec"

// TryInstallTrust installs the local flmw root CA into the Windows Trusted Root
// Certification Authorities store so HTTPS block pages render without TLS warnings.
// Best-effort: requires Administrator privileges (already held by the daemon).
func (s *Store) TryInstallTrust() error {
	cmd := exec.Command("certutil", "-addstore", "-f", "Root", s.CAPath())
	return cmd.Run()
}
