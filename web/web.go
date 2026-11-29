package web

import "embed"

//go:embed index.html blocked.html
var FS embed.FS

//go:embed blocked.html
var BlockedHTML string
