//go:build !windows

package certs

// TryInstallTrust is a no-op on non-Windows platforms.
func (s *Store) TryInstallTrust() error {
	return nil
}
