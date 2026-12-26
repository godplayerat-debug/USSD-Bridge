// USSD Bridge for Windows: opens the bridge in its own app window (Edge app mode).
package main

import (
	"os"
	"os/exec"
	"path/filepath"
)

const url = "https://ussd-bridge.artin-clash-player-pro.workers.dev/"

func main() {
	candidates := []string{
		filepath.Join(os.Getenv("ProgramFiles(x86)"), `Microsoft\Edge\Application\msedge.exe`),
		filepath.Join(os.Getenv("ProgramFiles"), `Microsoft\Edge\Application\msedge.exe`),
		filepath.Join(os.Getenv("ProgramFiles"), `Google\Chrome\Application\chrome.exe`),
		filepath.Join(os.Getenv("LocalAppData"), `Google\Chrome\Application\chrome.exe`),
	}
	profile := filepath.Join(os.Getenv("LocalAppData"), "USSDBridge")
	for _, b := range candidates {
		if _, err := os.Stat(b); err == nil {
			if exec.Command(b, "--app="+url, "--user-data-dir="+profile, "--window-size=560,860").Start() == nil {
				return
			}
		}
	}
	exec.Command("rundll32", "url.dll,FileProtocolHandler", url).Start()
}
