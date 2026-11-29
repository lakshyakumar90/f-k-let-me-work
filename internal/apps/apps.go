package apps

import (
	"strings"

	"github.com/shirou/gopsutil/v4/process"
)

// TerminateBlocked scans running OS processes and terminates any whose name
// matches a configured blocked application (case-insensitive). It returns the
// deduplicated list of blocked application labels that were terminated.
func TerminateBlocked(blocked []string) ([]string, error) {
	if len(blocked) == 0 {
		return nil, nil
	}
	procs, err := process.Processes()
	if err != nil {
		return nil, err
	}

	type targetApp struct {
		display string
		lower   string
	}
	targets := make([]targetApp, 0, len(blocked))
	for _, b := range blocked {
		trimmed := strings.TrimSpace(b)
		if trimmed != "" {
			targets = append(targets, targetApp{
				display: trimmed,
				lower:   strings.ToLower(trimmed),
			})
		}
	}

	seen := make(map[string]struct{})
	var terminated []string

	for _, p := range procs {
		name, err := p.Name()
		if err != nil || name == "" {
			continue
		}
		ln := strings.ToLower(name)
		for _, target := range targets {
			if ln == target.lower || (!strings.HasSuffix(target.lower, ".exe") && (strings.TrimSuffix(ln, ".exe") == target.lower || strings.Contains(ln, target.lower))) {
				if err := p.Terminate(); err == nil {
					if _, ok := seen[target.lower]; !ok {
						seen[target.lower] = struct{}{}
						terminated = append(terminated, target.display)
					}
				}
				break
			}
		}
	}
	return terminated, nil
}
