# App shell (Android / desktop / web)

One adaptive Compose shell in `:shared` (`StudioAppShell`) backs
all three clients; each host only injects its API-client factory,
connection persistence, and platform extras (dynamic color on
Android API 31+, bundled theme packs on desktop, localStorage on
web). The TUI is a separate surface and does not use this shell.

## Navigation

Destinations: **Proyectos, Editor, Jobs, Ajustes, Acerca de**.
Chrome follows the window class:

| Width | Chrome |
|---|---|
| compact (< 600dp) | bottom navigation bar |
| medium (600–1099dp) | navigation rail |
| expanded (≥ 1100dp) | permanent drawer with connection status |

The top bar always shows the section, the connection phase, and
the server URL, plus a **Conectar** call to action while offline.

## Placeholder mode (no server)

The app always opens on the complete UI, never on an empty or
half-broken error screen. While the connection is checking,
offline, or unauthorized:

- Proyectos, Editor, and Jobs render sample data, every item
  badged **Ejemplo**, under a banner explaining placeholder mode.
- Every section stays navigable; the sample editor supports cue
  selection, timeline, zoom, and local text edits.
- Server-backed actions (create, delete, save, render, cancel)
  are disabled with the visible reason and a connect CTA.
- Sample edits are local only and are discarded.

On a successful authenticated probe the real projects and jobs
replace the sample data wholesale and the editor binds to the
server. A 401 is its own state ("Token rechazado"), distinct
from unreachable.

## Settings

Ajustes edits server URL + token, probes with an authenticated
projects request before saving ("Probar conexión"), and saves
through the host store (Android: private preferences + encrypted
token; desktop: OS preferences; web: localStorage). Appearance
offers Sistema/Claro/Oscuro over the studio seed theme.

## Limits

- The server-hosted DOM client in `:studio:web` is served by the
  server itself, so it cannot render a placeholder when the
  server is down; placeholder mode covers the three app clients.
- Theme-mode choice is session-scoped, not persisted yet.
- Sample data is fixed demo content, not a local project store:
  nothing is saved offline.
