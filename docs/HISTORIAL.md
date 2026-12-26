# Historial de Krypta

Este documento es la **narrativa completa** de cómo se construyó Krypta: qué se hizo, en qué orden,
qué falló en vivo y por qué cada decisión es como es. Hasta el 12 oct 2026 vivía dentro de
`CLAUDE.md`, que había llegado a ~2.100 líneas y mezclaba el estado actual con el histórico (§7 de
[AUDITORIA-2026-10-12.md](AUDITORIA-2026-10-12.md)). Se movió aquí **literalmente**, sin editar, en
inglés como estaba. `CLAUDE.md` conserva el estado actual, las reglas aprendidas y la operación, y
remite aquí para el detalle.

Las fechas son las de cada entrada. Cuando algo de aquí contradiga a `CLAUDE.md` o a
[architecture.md](architecture.md), manda lo más reciente y, sobre todo, el código.

---

## 1. Producto, red y cifrado (hasta el 11 oct 2026)

Krypta is a **WAN, decentralized, E2EE P2P messenger for Android** (Kotlin + Jetpack
Compose). It replaces the spec's mDNS LAN-only discovery with an internet-wide,
server-less signaling layer: per-pair daily **rendezvous** (`HKDF(shared_secret, date)`),
go-libp2p transport (DHT + Circuit Relay v2 + DCUtR), an E2EE store-and-forward mailbox,
and a UnifiedPush-compatible wake server. The full design and phased roadmap live in
[docs/PLAN-senalizacion-descentralizada.md](docs/PLAN-senalizacion-descentralizada.md);
the current-state architecture is in [docs/architecture.md](docs/architecture.md).

**Status:** multi-module skeleton wired end-to-end (builds, DI works, runs on device).
**Phase 0 done:** go-libp2p is compiled to `native-bridge/libs/krypta-p2p.aar` via
gomobile; a real libp2p host (Ed25519, TCP+QUIC) starts on-device, and **rendezvous
discovery over a Kademlia DHT works** — verified both by a deterministic in-process Go test
and live on-device (the phone discovers a self-hosted `infra/node` over `adb reverse`).
**Messaging over a libp2p stream works too** (protocol `/krypta/msg/1.0.0`): the phone
dials the node and delivers a message, verified live. **Payloads are E2EE**
(`MessageCipher` = AES-256-GCM, key via HKDF from the contact's shared secret): verified by
unit tests and live (the phone sends ciphertext; the relay node logs only opaque bytes).
The **domain loop is closed**: `ChatService` encrypts a **`MessageEnvelope`** (carries the
sender's message id, inside the E2EE) → persists (Room, PENDING→SENT) → sends, and incoming
streams are resolved by PeerID, the envelope decoded: a **text** persists (DELIVERED) with the
sender's id, a **read receipt** (sent by `markConversationRead` when a chat opens) marks the
cited outgoing messages **READ**. `decrypt()` unwraps the envelope (falls back to legacy raw
text). A **FAILED** message is tappable to **retry** (`ChatService.retry`, reuses the stored
ciphertext / same id). `decode` tolerating non-enveloped bytes keeps pre-envelope messages
readable. **Images (v1, inline)**: `sendImage` sends an `I`-type envelope; the client
compresses the photo (`ImageCodec`: ≤1280 px + JPEG ≤58 KiB to fit the mailbox blob limit)
and it travels the same direct→mailbox→wake→notification path; `content()` returns
`MessageContent.Text`/`Image`, the chat renders an image bubble, and notifications show
"📷 Foto". Full-resolution (chunking) is v2. (`Contact` carries `peerId` + `sharedSecret`;
`SignalingService.send` delivers to `contact.peerId`). **Files (v1, chunked)**: `sendFile`
splits the file into 48 KiB chunks under the mailbox limit, sends an `F` (meta) + `K` (chunk)
envelopes via `sendRaw` (encrypted, direct→mailbox, no Message), and shows one file bubble;
the receiver's `FileStore` (`DiskFileStore`) rebuilds it and persists a Message. Cap 8 MB
(mailbox quota limits offline to ~5 MB); large files = later. The v1 fragility (chunks in
memory + mailbox envelopes deleted on ack → a chunk lost mid-transfer silently killed the
file; a 4-chunk .bin was lost live on 4 Jul, and 1 of 3 voice notes on 5 Jul) **was fixed
5 Jul with the v2 reliable path**: (a) `DiskFileStore` now **stages every chunk + meta on
disk** (`krypta_files/staging/<fileId>/`, atomic tmp+rename writes, survives process death,
idempotent on redelivery; `DiskFileStoreTest`); (b) the mailbox is **ack-after-persist** —
`MailboxHandler.OnMailboxMessage` (Go) now returns a bool, and only envelopes the Kotlin
side confirms persisted get ack'd/deleted, the rest are redelivered next fetch (Go
`TestMailboxRedeliverUnacked`, plus panic-recover so a Kotlin exception = no ack); (c) the
mailbox path is **synchronous end-to-end**: `ISignalingService.setMailboxProcessor` →
`Libp2pNode.mailboxProcessor` (runBlocking on the Go thread) → `ChatService.onReceived`,
returning true only if persistence didn't throw — it no longer flows through the event
SharedFlow, whose 64-slot `tryEmit` **silently dropped envelopes under a chunk burst**
(likely the actual voice-note loss); `Libp2pNode`'s remaining event stream is now an
unbounded Channel for the same reason. Covered by `ChatServiceTest` (`mailbox processor
acks after persist…`, `file chunk that fails to stage is redelivered…`) and verified live
(self-send → mailbox deposit → wake fetch → "buzón: 1 mensaje(s) recogido(s)"). **Voice notes
(v1)**: reuse the chunked-file path with zero protocol change — `AudioRecorder` (MediaRecorder,
AAC mono 48 kbps in MP4) records into `filesDir/krypta_files/sent/`; `ChatViewModel.sendVoiceNote`
sends via `ChatService.sendFile(..., localPath=…)` (new param: the sender keeps its copy so its own
bubble is playable); any `audio/*` file with a local copy renders as a play/pause+progress bubble
(`AudioNote`, per-bubble MediaPlayer); the mic button replaces "Enviar" when the draft is empty
(runtime RECORD_AUDIO permission on first use) and notifications show "🎤 Nota de voz". The mic
button deliberately has **no TooltipBox** and uses `combinedClickable`: users press-and-hold
(WhatsApp habit) and the tooltip swallowed the long-press without ever recording — a whole
"can't send voice notes" bug hunt (5–6 Jul) ended there; both tap and long-press now start
recording. Recording failures toast instead of failing silently, and the chat screen toasts
`ChatViewModel.error`. The **Compose UI was redesigned to Material 3 (12 Jul 2026)** with an
own **green-teal brand theme** (full M3 light/dark schemes in `ui/theme/Color.kt`, seed
`#006A60`; dynamic color is opt-in). **Light/dark is user-selectable (16 Jul 2026)**: a
`ThemePreference` singleton (pref in `krypta_settings`, same pattern as `AppLock`) holds a
`ThemeMode` (SYSTEM/LIGHT/DARK, **default SYSTEM**); `MainActivity` combines it with
`isSystemInDarkTheme()` via the pure `ThemePreference.resolveDark(mode, systemDark)` and passes
`darkTheme` to `KryptaTheme` — so SYSTEM still tracks the OS live, and a fixed choice switches
**hot** (StateFlow recomposition, no restart). Picked from an "Apariencia" 3-way
`SegmentedButton` card in Settings; covered by `ThemePreferenceTest` (resolve + prefs
round-trip/fallback), hot-switch verified live on the TECNO. **Two contrast fixes shipped with
it (16 Jul 2026)**: (a) **system-bar icons** (clock/battery/network/notifications) are set from
the app's *resolved* `darkTheme` via a `SideEffect` in `KryptaTheme`
(`WindowInsetsController.isAppearanceLight{Status,Navigation}Bars = !darkTheme`) — `enableEdgeToEdge()`
alone colored them from the *system* mode, so forcing "Claro" on a dark phone left white icons on
a light bar (invisible); now they follow the choice and update on hot switch; (b) the top bars +
chat input strip moved from `surfaceContainer` to **`surfaceContainerHigh`** — one tonal step up
so the bar reads as distinct from the near-black (dark) / near-white (light) background instead of
blending in. Both verified live on the TECNO (dark, and forced light while the phone was dark). Also: custom launcher icon
(bubble+padlock on teal), typography,
no-flash window background (`values{,-night}/themes.xml`) and predictive back. Three screens,
state-based nav in `KryptaApp` (`ui/ChatScreens.kt`): a **conversations list**
(`ui/ConversationsScreen.kt`: per-contact avatar whose **color _and_ shape** derive from
the PeerID — the shape is picked from a curated set of rounded geometric `Shape`s
(circle, squircle, hexagon, pentagon, octagon) via `ui/theme/AvatarShape.kt`
(`RegularPolygonShape` = rounded regular polygon drawn with `Outline.Generic`, no new
dep; `avatarShapeFor(peerId)` uses a hash decorrelated from the color's) — all shapes are
**normalized to equal visual area** (`equalAreaScale`: a square inscribed in the same circle
covers only ~64% of it, so without this the squircle looked smaller than the pentagon; the
target area is the pentagon's, the tightest-fitting shape, so nothing overflows the box) and
the **initial is always the same size** (font scales with the fixed avatar box, not the
shape) and is a **single letter** (`name.take(1)`; the contact name is a free user-set alias,
often one word/nickname, so two-letter initials were considered and deliberately not adopted),
so color+shape
together are a stable visual identity fingerprint and the list isn't all circles — added
16 Jul 2026; the online dot is inset to (0.70, 0.84) of the box so it sits on the body of
any shape, not the empty corner of a hexagon/pentagon; `ContactAvatar` is shared by the
chat top bar and `CallScreen`, so each contact keeps its shape everywhere,
**decrypted last-message preview** with status icon (clock/✓/✓✓, teal ✓✓ = read), relative
time, **unread badge**, verified shield, "Nuevo contacto" FAB, WAN status subtitle), a
**Settings screen** (`ui/SettingsScreen.kt`: PeerID copy/share, bootstrap field, WAN status,
🔔 test-notification / ⚙ system settings / 📞 latency probe, diagnostics panel — all the
technical controls moved off the main screen), and the chat (top bar with avatar + "en línea",
asymmetric-tail bubbles; add-contact stays **name + PeerID only**) — verified on device, light
and dark. **In-app help is done (16 Jul 2026)**: a **Help screen** (`ui/HelpScreen.kt`) shows a
curated, task-oriented FAQ (`ui/HelpContent.kt` — plain testable data, not the full manual;
grouped by category, tap-to-expand cards) reachable from a ? action in both the conversations
and Settings top bars (`showHelp` branch in `KryptaApp`, ordered before `showSettings` so it
overlays and "back" returns to wherever it was opened). Plus **contextual help**: `SettingsCard`
takes an optional `onInfo` that renders an ⓘ opening a short dialog — wired on "Tu identidad"
(what a PeerID is) and "Recepción en segundo plano" (why OEM battery settings matter). Content
is **bundled/offline** (privacy stance; no external link to a hosted manual yet). Icons
`KryptaHelpIcon`/`KryptaInfoIcon`/`KryptaExpandMoreIcon` in `KryptaIcons.kt`; the FAQ data is
covered by `HelpContentTest` (non-blank/unique/concise/category-coverage); screens verified
live on the TECNO. Data side: `MessageRepository` gained `observeLastMessages()`/`observeUnreadCounts()`
(SQL over the existing table, **no schema change**) and `markIncomingRead(conversationId)` —
incoming messages are flipped to local READ when their chat opens (READ on incoming = "I saw
it"; on outgoing it still means "the peer read it"), which is what clears the unread badge;
`ChatService.markConversationRead` does this before sending the network receipt. **UI-3
(chat polish, same day)**: day separators ("Hoy"/"Ayer"/full date), grouping of consecutive
same-side bubbles (tight spacing, corner only opens on the group's first), time + status
checks inside every bubble, an **attachments bottom sheet** (single clip button → Foto /
Archivo), and **hold-to-record voice notes**: hold the mic → record, release → send (<1 s
discards as accidental; haptic on start), short tap still gives the pinned recording bar
with Cancelar/Enviar. Gesture gotcha found live: the mic's Box must **stay in composition
while recording** — swapping the input row for a recording bar cancels its `pointerInput`
and the release ("send") never fires; the input row now swaps its left side only. **Key exchange is X25519 ECDH from the libp2p identity**: each device has a
*persistent* Ed25519 identity (stored Keystore-wrapped since 8 Sep, see below); the shared secret with a
contact is derived from your private key + the public key embedded in their PeerID
(`KeyExchange` / `Bridge.sharedSecretFor`), so onboarding needs only the PeerID — no
passphrase. The app **auto-starts the libp2p host on launch** and enables **mDNS LAN
discovery** (`ChatService.start()` → host + `startMdns`, with a `MulticastLock`); connected
peers show as "● en línea". **mDNS is a LAN-testing shortcut only** — Krypta targets **WAN**,
where the real discovery is **DHT + rendezvous**. mDNS startup is **best-effort** (wrapped in
`runCatching`): on cellular (no multicast interface) it fails, and that must not abort the host
or the WAN loop — verified that a clean install over LTE auto-connects to the DHT. **WAN is now wired end-to-end**: the app
joins the DHT via a bootstrap node and runs a per-contact rendezvous loop
(`advertise`/`findPeers` of `HKDF(sharedSecret, día)`). The bootstrap **defaults to the Krypta
infra node** (`Libp2pNode.DEFAULT_BOOTSTRAP`, the shared public `…/wss/…` multiaddr) so the app
joins WAN on first launch with **no user input**; the "Nodo WAN (bootstrap)" field pre-fills it
and stays editable as an override (a saved empty string = LAN-only; only an *absent* pref falls
to the default). The
**infra node** (`infra/node`, bootstrap + DHT + **Circuit Relay v2**) is built for the user's
**macOS Catalina** host — pinned to **go-libp2p v0.38 + Go 1.22** (v0.48 needs Go ≥1.25 →
macOS ≥11; v0.38 yields `minos 10.13`), interoperating with the v0.48 phones. Binary +
no-Docker deploy guide (launchd) in [infra/node/README.md](infra/node/README.md).
**The Linux/VPS primary node is DEPLOYED (7 Aug 2026)**: **Vultr São Paulo**,
`216.128.169.83`, Ubuntu 24.04, shared-CPU 2 GB, PeerID
`12D3KooWBwcbXveKDSf4LrH9DYnwMDAyagkzh2uPYZyWkeoVMuk5` — installed with the one-command
`deploy-vps.sh` (cross-compiled `dist/krypta-node-linux-{amd64,arm64}` + a hardened
`krypta-node.service`: systemd, `Restart=always`, `LimitNOFILE=65535`; idempotent, keeps
`node.key` so the PeerID survives redeploys). It is now the **first line** of
`Libp2pNode.DEFAULT_BOOTSTRAP` (primary), reached by **direct `/ip4/…/tcp/4001` — no
Cloudflare**, with the Mac and Windows home nodes demoted to **backup** (and on 10 Sep 2026 replaced
altogether by an InterServer VPS in Dallas, see below): the bridge puts to
the first live node and fetches/listens on *all* of them, so any single node dying (the VPS
included) doesn't stop delivery. Validated live from the dev Mac before promotion: mailbox,
wake, a full round-trip (`TestMailboxRoundTripAgainstLiveNode`, added the same day: A puts →
node persists → B fetches, payload byte-exact **and** `from` == A's real PeerID, which
exercises the node's non-spoofable-sender property against production) and latency
**p50 = 107 ms / p95 = 119 ms** from La Paz vs. 146–163 ms through Cloudflare. Provider note:
**DigitalOcean has no South American region at all** (NYC, SFO, Toronto, Atlanta, Richmond,
Kansas City, Amsterdam, London, Frankfurt, Singapore, Bangalore, Sydney), and for a
voice/video relay the region outranks the brand — hence Vultr. Its early open items are
closed: `node.key` backed up off-box (8 Aug), finite relay caps (8 Sep), and — since 10 Sep —
`deploy-vps.sh` sets the QUIC `sysctl` (`rmem_max`/`wmem_max` = 7 500 000, so quic-go no longer
warns about the receive buffer) plus a 30-day journal retention. The box is **1 vCPU / 1 GB**,
not 2 GB as the docs used to say. A **backup VPS** to replace the two home nodes was bought
and **deployed 10 Sep**: InterServer **Dallas**, `163.245.192.235`, PeerID
`12D3KooWQf7ZM3kXxc76XEN3Aj8gxhYorSKViPEGF4zepQuMQVCM` (KVM, 1 vCPU / 1.9 GB, IPv4 only). Hardened
before deploying — SSH key-only via `sshd_config.d/00-krypta-hardening.conf` (the `00-` prefix
matters: first value wins and `50-cloud-init.conf` enables passwords; 14 brute-force attempts
had already arrived in its first 4 minutes) and `ufw` (22, 4001/tcp+udp, 443). Probes green, p50
136 ms TCP / 130 ms QUIC; `node.key` backed up to `~/keystores/krypta/krypta-node-dallas.key`.
**It replaced the two home nodes in `DEFAULT_BOOTSTRAP` the same day**, which is now São
Paulo + Dallas only (`check-nodes.sh` reads the constant, so it follows automatically). This only
reaches phones on a newer build, and a phone with a saved bootstrap pref keeps its own list. The
docs said the Mac and Windows nodes must stay up until older clients were gone, but **the author
had already switched them off around 8 Sep 2026** (approximate; learned 22 Sep): a phone on Play
versionCode 4 knew only those two, so it has **no WAN** until it updates, and anything left in
their mailboxes was lost. The
two-phone failover test is now "stop São Paulo, deliver via Dallas" (PRUEBAS-PENDIENTES).
**Removing the home nodes also removed the only `wss/443` path** (they were the Cloudflare-tunnel
ones), stranding users on networks that only allow 443. Fixed the same day **without a tunnel**:
DNS A records in Cloudflare with the proxy **off** (gray cloud) — `krypta-sp.neto.chat`,
`krypta-dal.neto.chat` — and **Caddy** on both VPS in front of the local `ws` (installed by
`infra/node/deploy-caddy.sh`: official Caddy repo, cert via TLS-ALPN so port 80 stays closed, no
access log and a log filter deleting client IP/port/headers — verified the source IP is absent from
Caddy's journal and syslog after real wss traffic). Each node now appears **twice** in
`DEFAULT_BOOTSTRAP` (tcp/4001 lines first, then wss/443); that's safe because the bridge groups
lines by PeerID. **Gotcha that needed an AAR change**: go-libp2p's default dial ranker treats `wss`
as TCP and dials the **lowest port first**, so 443 beat 4001 and phones would have gone through
Caddy — where the node sees everyone as `127.0.0.1` (libp2p doesn't limit loopback per IP, and the
relay's 256-reservations-per-IP cap becomes shared). `native-bridge/libp2p/dial_ranker.go` adds
`libp2p.DialRanker(directFirstDialRanker)`: direct and WebSocket addrs ranked separately, WebSocket
1 s after the last direct dial (immediately if a peer has only WebSocket). Go `TestDialRanker*`
caught a wrong first version (it only delayed wss, leaving tcp 250 ms behind). Verified live on
the TECNO with the regenerated AAR: after a cold start it holds `tcp/4001` connections to both VPS
and none through Caddy (checked with `ss` on each box). **That was not always true (found 12 Sep
2026)**: twice (once with the app already running, once on a cold start; another cold start was
clean) the phone held a `tcp/4001` **and** a `wss/443` connection to the same VPS at once. The ranker only decides the *order*; a single libp2p dial never leaves two (the
worker cancels the dials still in flight — checked in-process with a slow-TCP proxy, which yields a
lone `ws` conn instead), so the pair comes from overlapping dial episodes (`StartDHT` returns on
the first node while the app's cycle already `Connect`s to the other for relay/mailbox/wake). The
exact trigger was not pinned down; the fix does not depend on it: `native-bridge/libp2p/conn_prune.go`
installs a `Notifiee` that **closes any WebSocket conn to a peer that also has a direct one**
(relayed `/p2p-circuit` conns excluded on both sides of the rule) — **unless it is busy**: a conn to
a node carries the relay circuits to contacts (`/libp2p/circuit/relay/` hop/stop streams) and,
inside them, calls; closing it would cut a call in progress, so a conn with relay/call/video
streams is re-checked every 30 s (max 20 times) and closed once free. `StartDHT` now groups bootstrap
lines by PeerID (it built one `AddrInfo` per line, so the wss-only request reached the ranker with
no direct addr to wait behind), and the relay diagnostics line shows the conns per node
(`1 conn: tcp` / `2 conns: tcp+ws`) plus `wss redundantes cerradas: N` when the pruner acted. Go
`TestWebsocketRedundanteSeCierra` (two hosts with the **same identity** entering via ws and tcp —
the deterministic way to give one swarm two conns from one peer), `TestPodaEsperaAQueLaWebsocketQuedeLibre`
(a ws conn carrying a `/krypta/call/` stream survives until the call hangs up),
`TestPodaNoTocaLoQueNoSobra`, `TestStartDHTUnaConexionPorNodoConDosVias`; Kotlin `RelayStateTest`
pins that the diagnostics line keeps the per-node conn summary but not the reservation expiry
(it is logged only on change). Verified on the TECNO with the regenerated AAR: 6 cold starts, all
with only `tcp/4001` to both VPS (sampled with `ss` every 0.2–0.5 s), and the diagnostics reading
`relay: OK (alcanzable por circuit; 1 conn: tcp | 1 conn: tcp)`. Honest limit: the pruner never had
to act in those runs (no `wss redundantes cerradas` line), so on-device this confirms the end
state, not the pruner itself — that is covered by the Go tests. The wss path still
weakens per-IP limits for anyone who deliberately uses it — accepted for a fallback, noted in
`security-model.md` §8. Located by RTT, not geo-IP (1.3 ms to Vultr's Dallas ping host vs 38.7 ms to NJ) —
which also showed Nyx's "Secaucus" node is in fact in Dallas, the same datacenter. Details in
[infra/node/README.md](infra/node/README.md) "Nodo de respaldo". Both home nodes were
single points of failure for the mailbox/wake/relay of every user, which is why the VPS was
the intended primary — see [docs/PLAY-STORE.md](docs/PLAY-STORE.md).
A public IP also unlocks: real QUIC (better DCUtR, less relay traffic) and no Cloudflare
WebSocket recycling. That needs a **stable** QUIC port, so the node gained a `-quicport` flag
(default `0` = the previous ephemeral behavior, correct behind Cloudflare; the systemd unit
passes `4001`). **The host
has no public IP — it's exposed via Cloudflare Tunnel**, which only carries HTTP/WebSocket, not
raw TCP/UDP/QUIC. So the WAN path is **`wss` over 443**: the node also listens on
`/ip4/0.0.0.0/tcp/8081/ws` (flag `-wsport`); cloudflared maps `krypta.neto.chat → localhost:8081`;
phones use `/dns4/krypta.neto.chat/tcp/443/wss/p2p/<PeerID>` (no app rebuild — libp2p ws
transport is built in). Because Cloudflare Free recycles WebSockets (~100s idle, ~10min total),
`ChatService.wanLoop` is **self-healing**: each cycle it re-runs `connectDht` (made idempotent in
Go: DHT created once, only re-connects the bootstrap) + rendezvous. The cycle interval is
**adaptive** for battery: 30s when the wake stream is down (aggressive mailbox-poll/rediscover,
under the ~100s Cloudflare idle cut), 180s when the wake stream is up (`WakeOnline()` in Go →
`signaling.wakeConnected()`; delivery is push-instant so polling relaxes). Note: direct DCUtR P2P
bypasses Cloudflare entirely (no timeout there). The app has a **diagnostics panel**
(`wanStatus` + `log`) to debug. Verified on one device (phone v0.48 ↔ Catalina node v0.38 over
`adb reverse` → "WAN (DHT): conectado"). **The wss-via-Cloudflare path is now verified live**:
`wscat -c wss://krypta.neto.chat` returns `101` + the libp2p `/multistream/1.0.0` greeting, i.e.
the full chain `wss/443 → Cloudflare → cloudflared → node tcp/8081/ws` reaches a real libp2p
node. The node runs under **launchd** (`KeepAlive`) on Catalina via
[infra/node/deploy-catalina.sh](infra/node/deploy-catalina.sh) +
[infra/node/chat.neto.krypta.node.plist](infra/node/chat.neto.krypta.node.plist) (one-command
deploy that copies the fresh `-wsport` binary, loads the LaunchAgent, and verifies `:8081`/ws).
**WAN messaging over Circuit Relay v2 now works end-to-end between two phones behind NAT**
(verified live: message goes `SENT` over the relay through Cloudflare; also covered by an
in-process Go test `TestRelayMessagingLocal`). Getting there required four fixes, all subtle:
(1) **node** must `ForceReachabilityPublic()` — behind Cloudflare Tunnel it has no public IP, so
AutoNAT thinks it's private and the relay service refuses to offer the `hop` protocol; (2)
**phone** advertises its own `/p2p-circuit` address via a custom `AddrsFactory` (AutoRelay won't,
because the relay can't vouch public addrs from behind Cloudflare); (3) **phone** makes an
explicit `ReserveRelay` each 30s (`wanLoop`) to keep the relay slot; (4) **`SendMessage`** opens
the stream with `network.WithAllowLimitedConn` — relayed conns are "limited"/transient and
go-libp2p otherwise refuses to open a stream on them (→ "context deadline exceeded"); and a
fifth found live 5 Jul: the node's relay must run
`EnableRelayService(relayv2.WithInfiniteLimits())` — go-libp2p's default caps every relayed
conn at **128 KiB or 2 min**, which killed the first live voice call at ~20 s (~5–6 KB/s of
encrypted Opus exhausts 128 KiB; messages/files are short bursts and never noticed). DCUtR
(`EnableHolePunching`) then tries to upgrade the relayed conn to direct. **Offline delivery
via an E2EE store-and-forward mailbox works**: when the direct send fails, `ChatService.send`
falls back to depositing the ciphertext in the infra node's mailbox (`/krypta/mbx/put/1.0.0`)
→ `SENT`; the recipient's `wanLoop` fetches its mailbox every cycle (`/krypta/mbx/get/1.0.0`;
since 5 Jul the client only acks envelopes **after** they persist — see the reliable-path
note above — and redelivery dedups client-side by using the envelope id as the Room
`Message.id`). The node authenticates both ops with the libp2p stream identity
(GET only returns your envelopes; the sender in the envelope is set by the node, not
spoofable), stores only opaque blobs (files under `-mailboxdir`, default `<key dir>/mailbox`),
and enforces quotas (blob ≤ 64 KiB, ≤ 200 msgs / 5 MiB per recipient, TTL 7 days). Covered by
Go tests on both sides (`infra/node`: `TestMailboxStoreAndForward`/`TestMailboxQuotaAndTTL`;
bridge: `TestMailboxPutFetch`) and `ChatServiceTest`, and **verified live two-phone**
(recipient's app closed → sender gets `SENT` via mailbox → message arrives on open); the
deployed node is probeable on demand with `TestMailboxFetchAgainstLiveNode` (does the node
answer the protocol?) and `TestMailboxRoundTripAgainstLiveNode` (does a message actually make
it there and back intact?), both `MBX_ADDR=…`.
Sends that fail both paths are marked `FAILED` (never crash). **Wake is integrated in the
node** (design change vs. the original UnifiedPush wake-server plan, agreed 2 Jul 2026):
since the mailbox lives in the node, a deposit triggers an instant notice over a lightweight
`/krypta/wake/1.0.0` stream the phone keeps open (node sends `{"ping"}` keepalives every 50s
to beat Cloudflare's ~100s idle cut; the Go bridge auto-reconnects every ~10min recycle and
fires an extra fetch on each (re)connect so no notice is lost). On Android a **real
Foreground Service** (`KryptaForegroundService`, now in `:app` — moved from `:native-bridge`
because it injects `ChatService`) holds the node + wake alive with the UI closed
(`START_STICKY`) and posts a notification per incoming message (decrypted
title/text, suppressed while the UI is visible via `ProcessLifecycleOwner`;
`POST_NOTIFICATIONS` runtime permission requested in `MainActivity`). Notification UX is
centralized in `KryptaNotifications`: a high-importance **messages** channel (heads-up +
sound + vibration + badge) and a low **service** channel with `showBadge=false` so the
ongoing FGS notification never inflates the icon count; each message notification carries a
**deep-link** (`EXTRA_OPEN_CONTACT` → MainActivity `singleTop`/`onNewIntent` → Compose
navigates straight to that chat) and is **cancelled when the chat opens** so the unread
badge clears even when you enter via the launcher icon; chat auto-scroll lands on the newest
message (instant first load, animated after). Covered by Go tests
(`TestWakeOnDeposit` node-side, `TestWakeSubscribe` bridge-side) and `ChatServiceTest` (wake
event → immediate fetch; WAN on/off toggles the subscription), and **verified live
two-phone** (3 Jul 2026): a deposit triggers the recipient's fetch in ~3 s (probes
`TestWakeAgainstLiveNode`/`TestMailboxPutAgainstLiveNode`, on-demand via `WAKE_ADDR`/
`MBX_ADDR`+`MBX_TO`), and with the recipient's app closed the message **notification fires
in seconds**. Debugging note: TECNO's OEM log limiter mutes the app's logcat — use the
in-app Diagnóstico panel (readable via `uiautomator dump`), not logcat. **Background
hardening is done**: the FGS type is `specialUse` (not `dataSync` — Android 15 kills
dataSync FGS after 6h, fatal for a persistent messenger; specialUse also allows start from
`BOOT_COMPLETED`); `MainActivity` requests the Doze **battery-optimization exemption**
(`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, verified on-device in the deviceidle whitelist);
a `BootReceiver` re-arms the service after reboot; the service registers a
`registerDefaultNetworkCallback` that calls `ChatService.kickWan()` on WiFi↔cellular
changes to reconnect immediately (the WAN loop's 30s wait is now interruptible via a
CONFLATED `wanKick` channel); and it holds a **`WifiLock` (FULL_HIGH_PERF)** so aggressive
OEMs (Transsion/TECNO, Xiaomi) don't power down WiFi when the screen turns off on battery —
the classic cause of "message arrives but no notification until you open the app". Since OEM
autostart/app-freeze settings can't be toggled programmatically, the contacts screen has a
**"Ajustes de recepción en 2.º plano"** button (`ACTION_APPLICATION_DETAILS_SETTINGS`) to
guide the user there. The FGS suppresses per-message notifications only while the UI is
visible, tracked by a **main-thread `ProcessLifecycleOwner` observer** (a `@Volatile
uiVisible` flag — the old off-thread `currentState` read could misreport when the app was
"almost foreground" over USB). Some OEMs (Transsion/TECNO) keep the process **alive but
suspend its network** when the screen is off on battery, so the persistent wake stream can't
deliver until the app is reopened (message "arrives instantly on open", no notification). A
**`HeartbeatReceiver`** (AlarmManager `setAndAllowWhileIdle` every ~2 min, unthrottled thanks
to the battery exemption; scheduled by the FGS) is the delivery **safety net**: it wakes the
device with a brief network window and runs `ChatService.pollOnce()` (connectDht + mailbox
fetch → notification), so messages land in ≤~2 min even when the wake socket is asleep. **Identity verification (anti-MITM) is done**: since a PeerID
*is* the Ed25519 public key (the ECDH shared secret is derived from it), the key exchange
has no MITM — the only vector is PeerID substitution in the channel where it's shared. So
Krypta shows a Signal-style **safety number** (`SafetyNumber` = 60 decimal digits from
`SHA-256(domain ‖ sorted peerIdA ‖ peerIdB)`, symmetric so both sides see the same);
`Contact.verified` (Room, DB **v3**) is set from a "Verificar identidad" dialog after the
two users compare it out of band, and a shield badge marks verified contacts. The dialog
also offers **QR** (`QrCode` + `zxing-android-embedded`, FOSS/no-Google): each side shows a
QR of `krypta:verify:<own PeerID>` and scans the other's; the app compares the scanned
PeerID to the stored one → match sets `verified`, mismatch warns of substitution. Covered by
`SafetyNumberTest` + `QrCodeTest` (payload round-trip) + `ChatServiceTest` (symmetry,
persistence, re-add keeps verification); QR render + scanner-launch verified on-device (the
two-phone scan-match is in [docs/PRUEBAS-PENDIENTES.md](docs/PRUEBAS-PENDIENTES.md)).
**Voice calls (7b MVP) are implemented** (Option A, decided 4 Jul 2026): audio frames over a
libp2p stream (`/krypta/call/1.0.0`, Go `CallStream` with uint16 framing +
`WithAllowLimitedConn` for relayed conns; `TestCallStreamEcho`), signaling via E2EE `C`
envelopes (invite/accept/reject/hangup/busy + ts; a stale invite → local "📞 Llamada perdida"
row) over the normal direct→mailbox path, `CallService` state machine (per-call key =
`HKDF(sharedSecret, callId)`; caller opens the stream after accept and sends an encrypted
hello the callee validates; ring/connect timeouts; busy; covered by `CallServiceTest` with two
in-memory endpoints incl. bidirectional E2EE audio), and `MediaCodecAudioEngine` in `:app`
(AudioRecord VOICE_COMMUNICATION → MediaCodec **Opus 48k** or **AMR-WB 16k** fallback, codec
announced in-band per direction (`H` frame, no negotiation) → AudioTrack voice stream,
~120 ms jitter cushion; mute sends silence; speakerphone toggle). UI: 📞 button in the chat
top bar (requests mic), full-screen `CallScreen` (accept/reject/hangup/mute/speaker/timer),
looping ringtone + `krypta_calls_v1` notification from the FGS (which also instantiates
CallService early so invites arrive with the UI closed). No WebRTC, no TURN (Cloudflare has
no UDP; DCUtR/relay already traverses NAT). The **7a latency gate PASSED on WiFi and on
mobile data**: `Node.PingProbe` ("📞 Latencia" diagnostics button, also logs MediaCodec
encoders) measured p50≈146–163 ms / p95≤173 ms on WiFi and p50=180 ms / p95=220 ms / 0 loss
on cellular (5 Jul); TECNO encodes Opus. **First live two-phone call (5 Jul): connected,
clear, no echo — but cut at ~20 s** by the relay's default data cap (fix = relay
`WithInfiniteLimits`, see above; node redeploy + retest pending, PRUEBAS-PENDIENTES §9).
The relay fix is deployed and **verified live (6 Jul): calls connect, no echo, no cut, and
the incoming-call notification fires with the app in background/screen off**.
**Video calls (7c) are implemented and verified live two-phone (16 Jul 2026: worked
well with the 6-Jul tuning, on a mixed network — one phone WiFi, the other cellular)**:
video is a **toggle inside the voice call** — either side hits 🎥
during an ACTIVE call; independent per-direction streams (`/krypta/video/1.0.0`, Go
`VideoStream` with **uint32 framing**, 1 MiB cap — H.264 keyframes don't fit the audio's
uint16), so a video failure never kills the voice. `CallService.startVideo()` opens the
stream and sends a distinct `VHELLO:<callId>` E2EE hello (same per-call key; incoming video
streams are validated against the active call); frames go through a DROP_OLDEST TX (loss
heals at the next keyframe); `CallState.videoSending/videoReceiving` + `remoteVideoFrames`
feed the app layer. `MediaCodecVideoEngine` (`:app`): front camera via Camera2 → H.264
encoder input surface → typed frames (`VideoFrame` in `:core`: `R` rotation, `C` SPS/PPS,
`K` keyframe, `F` delta); receive side decodes to the UI's TextureView `Surface`
(pre-config frames buffered; decoder re-created on failure). CallScreen: remote video
full-screen + local PiP; CAMERA runtime permission (already in the manifest for QR).
**Tuned after the first live test (6 Jul: pixelation/freezes and the VOICE froze too —
video saturated the shared relayed wss tunnel; and the screen timing out killed the
call)**: video is now **320×240 / 12 fps / 250 kbps with a 1 s keyframe interval**;
`sendVideoFrame` does **GOP-aware congestion dropping** (past ~12 in-flight frames it
discards everything until the next `K` — clean freeze that recovers, instead of corrupted
H.264, and a short queue keeps audio flowing); and CallScreen holds `keepScreenOn` for the
whole call (screen-off → OEM suspends the network → streams die). Covered by
`TestVideoStreamEcho` (Go, incl. 200 KiB frame) and `CallServiceTest` (E2EE bidirectional
video, on/off, congestion drop, cleanup on hangup). **7d partial (12 Jul 2026)**:
(a) **proximity sensor** — `CallScreen` holds a `PROXIMITY_SCREEN_OFF_WAKE_LOCK` during
voice calls (not with speaker or video; released with `WAIT_FOR_NO_PROXIMITY`), verified
via dumpsys ACQ/REL on device — the cheek can no longer hang up, and it coexists with
`keepScreenOn`; (b) **in-call FGS type** — `KryptaForegroundService.updateForegroundType`
re-declares `specialUse|microphone` while a call is CONNECTING/ACTIVE (manifest declares
both + `FOREGROUND_SERVICE_MICROPHONE`), so the mic survives screen-off and the process
gains priority; the real `phoneCall` type needs Telecom (ConnectionService) and is deferred
with that integration; (c) **camera flip** — `MediaCodecVideoEngine.switchCamera()` restarts
capture on the other lens (🔄 button in CallScreen while sending video); the fresh SPS/PPS
travels in-band and the receiver's decoder is re-created when a **different** CONFIG frame
arrives. **UI-4 (same day)**: `CallScreen` redesigned — voice layout with big avatar +
name + timer; **round icon controls** with labels (mute/speaker/video/flip-camera, red
hang-up, green/red accept-reject; icons added to `KryptaIcons`); on video, **tap toggles
the controls** (auto-hide after 4 s, `AnimatedVisibility`) and the self-preview PiP is
**draggable** (clamped to screen bounds). Verified on device for voice, and the live
two-phone video call passed (16 Jul). Still no bitrate adaptation / orientation-mirror
polish / Telecom (7d rest). **Identity backup is done (12 Jul 2026)**: Settings has a
"Copia de seguridad" card — export writes a `.krbk` file via SAF containing the Ed25519
identity + contacts (name, PeerID, verified; shared secrets are NOT stored — they re-derive
by ECDH on import), encrypted with a user passphrase (`IdentityBackup` in `:p2p-signaling`:
`"KRBK1" ‖ salt ‖ nonce ‖ AES-256-GCM(payload)`, key = PBKDF2-HMAC-SHA256 · 310k iters,
magic as AAD; covered by `IdentityBackupTest` incl. wrong-passphrase and tamper cases).
`BackupManager` orchestrates; `Libp2pNode.importIdentityBytes` validates via
`Bridge.peerIDForIdentity` and persists to the `krypta_identity` prefs — the in-memory
identity is a `lazy` and the host may be running, so **the import only takes effect on
process restart**: the UI shows the imported PeerID and a "Cerrar Krypta" dialog that
`exitProcess(0)`s (the sticky FGS revives the process with the new identity). Verified
live on the TECNO: export → SAF file (289 B) → import same file → restart → same PeerID,
contacts intact and previews decrypting. **Multi-node bootstrap is done (12 Jul 2026,
client side)**: the bootstrap pref/UI now takes a newline-separated **list** of node
multiaddrs (`normalizeBootstrapList` validates every line; all-or-nothing). The Go bridge
(AAR `0.0.17-multinode`) was already list-aware for DHT connect and per-relay
`/p2p-circuit` addresses; now also **`ReserveRelay` reserves on every relay**,
**`MailboxPut` fails over** to the first node that accepts, **`MailboxFetch` drains ALL
reachable nodes** (a deposit may land on any of them, so fetch-all makes split-brain
deliveries converge), and **`StartWake` keeps one wake stream per node** (`WakeOnline` =
any alive). Covered by Go `TestMailboxMultiNode` (failover put + fetch-all + all-down
errors) and `ChatServiceTest` (list normalization/persistence); single-node regression
verified on the TECNO. **`StartDHT` is partial-success too (fixed 17 Jul 2026)**: it used
to return `lastErr` if ANY bootstrap failed, so one downed node flipped the app to "sin
conexión" while messaging kept working through the other (seen live: krypta2 dials in
backoff → status ERROR, yet the mailbox fetched fine via the Mac node). Now ≥1 connected
bootstrap = success; error only when ALL fail (Go
`TestStartDHTPartialBootstrapFailure`); verified live on the TECNO. **The second infra node is DEPLOYED (16 Jul 2026)**: the author's
Windows PC on their LAN, running the cross-compiled
`infra/node/dist/krypta-node-windows-amd64.exe` (pure Go, no Go install on the PC), exposed
via Cloudflare as `krypta2.neto.chat` (runbook: "Segundo nodo en Windows" in
[infra/node/README.md](infra/node/README.md)). Verified from the dev Mac: full libp2p
connect over wss + live probes `TestMailboxFetchAgainstLiveNode` and
`TestWakeAgainstLiveNode` pass against it. Its PeerID
(`12D3KooWNGNzFsntPcabJ3DxmYKuXzSD6skeTaeepsnbntc6JTEm`) was extracted without touching the
PC via a dial-with-wrong-PeerID probe (the Noise handshake error reports the real key —
trick worth remembering). **`Libp2pNode.DEFAULT_BOOTSTRAP` now carries all three nodes**
(newline-separated, in preference order — `MailboxPut` deposits in the first live one, so
line 1 *is* the primary: since 7 Aug that's the São Paulo VPS, with these two as backup);
note a phone that ever saved a bootstrap pref keeps it — the TECNO's
stale single-node pref was deleted via `run-as sed` so it falls to the new default. The
live two-phone failover test (kill Mac node → delivery via the Windows node's mailbox) is
in PRUEBAS-PENDIENTES. Still
`TODO`: DCUtR direct-upgrade verification on cellular (NAT gate, 2 SIMs). **Settings screen
polish (14 Jul 2026)**: three M3 fixes to `SettingsScreen.kt`. (a) Its cards were nearly
invisible against the scaffold background — both used tones one step apart in the same
`surfaceContainer*` ramp (`surfaceContainerLow` on `background`); cards now use
`surfaceContainerHigh` + a 1dp `outlineVariant` border + 1dp elevation, a real jump from
`background` in both themes. (b) Action buttons were a mix of icon-only
(`TooltipIconButton`), icon+text, and text-only `TextButton`s in the same screen; a new
`SettingsActionButton` (`FilledTonalButton`, icon+text, `KryptaIcons.kt` gained
`KryptaUploadIcon`/`KryptaDownloadIcon`/`KryptaBellIcon` for Export/Import/Test-notification)
replaces all of them. Two-button rows that fit share the row via `Modifier.weight(1f)`
(Copiar/Compartir, Exportar/Importar); "Probar aviso"/"Ajustes del sistema" don't both fit
that way without truncating, so that pair stacks as full-width buttons instead — text
truncation silently eating a label is worse than an extra row. (c) The PeerID used to sit
inline right after its description in the same text color family and was easy to misread
as part of it; it now renders in its own `surfaceContainerHighest` chip (monospace, full
width) so identity and description are visually distinct at a glance. Verified live on the
TECNO in both light and dark. **Chat screen polish (14 Jul 2026)**: four fixes to
`ChatScreens.kt`. (a) Auto-scroll only reacted to `rows.size` (send/receive), so opening the
keyboard — which shrinks the `LazyColumn` via `imePadding()` — left the last message hidden
behind it, with no re-scroll on open, while-open, or close. Added a second effect that
follows `WindowInsets.ime` frame-by-frame (`snapshotFlow { imeInsets.getBottom(density) }`,
`rememberUpdatedState(rows)` so it always scrolls to the *current* last row) and snaps the
list to bottom on every change — covers open, the animation while it stays open, and close,
not just the two endpoints. (b) Bubble contrast: text/icons were left on the ambient
`LocalContentColor` (inherited as `onBackground` from Scaffold), not the color actually
paired with each bubble's background; own-message bubbles compute a proper
`(bg, onBg)` pair applied via one `CompositionLocalProvider(LocalContentColor provides onBg)`,
so `FileAttachment`/`AudioNote` inherit it too without threading a color param through each.
Received bubbles moved from `surfaceContainerHigh` to `surfaceContainerHighest` + a 1dp
`outlineVariant` border (same fix pattern as the Settings cards). **Accessibility contrast bump
(16 Jul 2026)**: own bubbles now use **`primary`/`onPrimary`** (was `primaryContainer`) —
`primary` is dark in the light theme and bright in the dark theme, so it sits at the **opposite
luminance** from the neutral received bubble in *both* themes; with `primaryContainer` (bright
mint) vs `surfaceContainerHighest` (pale gray) the two were nearly the same luminance in light,
so a low-vision user couldn't tell who sent what. Failed stays `errorContainer`/`onErrorContainer`.
Because `MessageStatusIcon` hardcoded scheme colors (READ = `primary`), it would render teal ✓✓
on the now-teal own bubble = invisible; it gained optional `mutedTint`/`readTint`/`failedTint`
params (default to the scheme colors for the conversations list), and the in-bubble call passes
`onBg`-derived tints (read = opaque `onBg`, rest = `onBg`@60% so ✓✓-read still reads apart from
✓✓-delivered). Verified live on the TECNO in both themes. (c) "Simple rounded rectangle" turned out to mean:
consecutive same-side bubbles are the exact same flat color 2dp apart, so a grouped run
visually fused into one blob — confirmed live (screenshot showed two stacked audio-note
bubbles reading as a single shape). Fixed with a `1.5.dp` shadow per bubble (`clip = false`
so it isn't clipped away) — cheap and enough for each bubble in a group to read as a
distinct message. (d) The message `OutlinedTextField` was borderless except its focus
outline, so it visually merged with the bar around it; replaced with a `TextField`
(`surfaceContainerHighest` fill, transparent indicators, `shape = RoundedCornerShape(24.dp)`)
and the whole input row now sits on a `surfaceContainer` strip, bookending the screen with
the top bar's tone. The attachment `ModalBottomSheet` had the same bug as the pre-fix
Settings cards — default `surfaceContainerLow` container barely distinguishable from the
scaffold background (confirmed live) — fixed by passing `containerColor =
surfaceContainerHigh` explicitly. Verified live on the TECNO in both light and dark: bubbles
read as distinct messages, keyboard open/hold/close all keep the last message in view,
input pill and attachment sheet both stand out from their backgrounds.
**Conversations list date alignment fix (same day)**:
`ConversationRow`'s last-message date used a `Spacer(Modifier.weight(1f))` inside a `Row`
with no `fillMaxWidth()` to push it flush right — that only reliably fills the available
width when the row's own bounded-width plumbing lines up just right, and in practice it
didn't: dates landed at a different x per row depending on the contact name's length (live
screenshot showed "ayer" flush right but "6/7/26" ~70px short of it). Fixed with the
standard trailing-meta pattern instead: the name+shield sits in its own inner `Row` with
`Modifier.weight(1f)` (on the explicitly `fillMaxWidth()` outer Row), and the date `Text`
follows as the un-weighted last child — its right edge is now always the row's right edge,
by construction, regardless of name length. Bonus while in there: the contact name now goes
`FontWeight.Bold` when `unread > 0`, matching the existing bold-preview-text convention so
unread rows are bold end-to-end (name + preview), not just the preview. Verified live on the
TECNO: both dates align to the same margin now. **App lock is done (16 Jul 2026)**: optional
unlock-to-enter via the framework `BiometricPrompt` (API 30+, no new deps; `USE_BIOMETRIC`
in the manifest — its absence crashed the first on-device try) with `BIOMETRIC_WEAK |
DEVICE_CREDENTIAL`, so fingerprint/face/device PIN all work and **Krypta stores no unlock
secret**. `AppLock` (singleton in `:app`, pref in `krypta_settings`) tracks
enabled/grace/locked as StateFlows; re-lock decisions ride `ProcessLifecycleOwner` (a
rotation is not "leaving the app") with a configurable grace period (immediate/1 min/5 min,
M3 segmented buttons in a new Settings card); cold start = born locked. The gate lives in
`KryptaApp` **after** the CallScreen branch, so an incoming call is answerable without
unlocking (like the native phone app); `LockScreen` auto-fires the prompt on show and shows
no user content. Toggling the setting requires authenticating in **both** directions
(enabling proves unlock works; disabling can't be done by whoever grabs the phone), and
enable is preceded by a `canAuthenticate` check with a human toast ("configura un bloqueo
de pantalla primero"). Prompt/manager calls are wrapped in `runCatching` (OEM failure =
failed auth + retry button, never a crash). Pure relock policy split out as
`AppLock.shouldRelock` and covered by `AppLockTest`; verified live on the TECNO (switch →
system sheet with fingerprint + "Usar patrón"; pref forced on via `run-as` → cold start
lands on "Krypta está bloqueada" with the prompt auto-shown, cancel keeps the gate, button
re-launches it). The author's own fingerprint pass succeeded (16 Jul: enable-by-auth +
relock/unlock worked; they keep the lock off by personal preference — the feature is
optional and operative). **Local data deletion (Fase 8) is done (17 Jul 2026)**: **all
local, zero protocol change**. `ChatService.clearConversation` empties a chat (deletes
its Room messages and, per file bubble, calls `FileStore.deleteLocal(fileId, localPath)`
— pending staging + assembled dir + own copy e.g. a sent voice note; `DiskFileStore`
refuses to delete anything outside `krypta_files/`, since the path comes from a persisted
descriptor); `ChatService.deleteContact` clears the chat and removes the contact — no
wanLoop surgery needed because `announceAndFind` re-reads contacts from Room each cycle,
so the rendezvous stops by itself (re-adding by PeerID re-derives the same secret;
verification must be redone). UI: **long-press a conversation** → actions dialog, and a
**⋮ overflow menu in the chat top bar** (new `KryptaMoreIcon`/`KryptaDeleteIcon`), both
behind a destructive `ConfirmDeleteDialog`; deleting from the chat navigates back, and
the ViewModel cancels the contact's notification. "Delete a single message" was
deliberately excluded (17 Jul decision, see the plan). Covered by `ChatServiceTest`
(clear keeps the contact / delete removes both) + `DiskFileStoreTest` (`deleteLocal`
idempotent, never escapes the store), and verified live on the TECNO with a throwaway
contact (long-press → vaciar → ⋮ → eliminar; real contacts untouched).
**Adding yourself is rejected (23 Jul 2026)**: `ChatService.addContact` now `require`s
`peerId != localPeerId()`. Both PeerIDs (yours and the contact's) get copy-pasted through the
same channel, so pasting your own is easy — and since `Contact.id` **is** the PeerID, the
`upsert` silently landed on the self-send contact used for mailbox testing: it inherited that
chat and looked like a real contact while every message went to the phone itself. That's
exactly what killed the 23 Jul two-phone multi-node test (contact "Jimena" held the TECNO's
own PeerID; diagnosed by pulling `databases/krypta.db` with `run-as` and deriving the PeerID
from `krypta_identity.xml`). `ChatViewModel.addContact` surfaces the `IllegalArgumentException`
message verbatim and, when the PeerID already belonged to a differently-named contact, warns
about the rename instead of merging silently. Covered by `ChatServiceTest` and verified live.
Side effect: the one-phone self-send trick for testing the mailbox is gone (Go tests +
`ChatServiceTest` already cover that path).
**Notification reliability audit (13 Aug 2026)** — chasing "the message arrives but nothing
rings". Five real defects, all in the same family: **the alert depended on a collector that
may not exist**. (1) `ChatService._incoming` is a `SharedFlow(replay = 0)` emitted with
`tryEmit`, and its only subscriber was `KryptaForegroundService`. When an OEM kills the
process and **only the heartbeat alarm revives it**, the FGS isn't there — so the mailbox
envelope was fetched, persisted, **acked (deleted at the node)** and the alert silently
dropped, gone for good; you only saw it on next app open. Fixed with
`ChatService.setIncomingNotifier`, a **direct hook** invoked in place right after persisting
(same pattern as `setMailboxProcessor`), owned by a new `IncomingNotifier` (@Singleton in
`:app`) attached from `KryptaApplication.onCreate` — the Application exists in *every* process
start (Activity, service, or `BroadcastReceiver`). (2) Same defect for **calls**, worse:
`_callSignals`' only subscriber is `CallService`, which only the FGS instantiated, so an
`invite` arriving by mailbox in an alarm-revived process was dropped — no ring, no
notification, no missed-call row. `IncomingNotifier` injects `CallService` so the consumer
exists from process start. (3) `pollOnce()` (the heartbeat safety net) read `bootstrapAddr`,
which only `start()` sets — in an alarm-revived process it was **null**, so the net was a
**no-op in exactly its own scenario**; and even with an address, `Libp2pNode.startDht` is
`node?.startDHT(...)`, a silent no-op with no host. Now it calls `start()` first and falls
back to the persisted bootstrap; `HeartbeatReceiver` also relaunches the FGS. (4) Suppression
was `if (uiVisible) return` — having the app open on *any* screen killed every alert, so a
message from another contact never rang while you sat in the conversation list or another
chat. Now it only mutes the **conversation you're actually looking at**
(`IncomingNotifier.setVisibleConversation`, set by `ChatScreen` via `DisposableEffect`).
(5) Each new message **overwrote** the previous notification's text (same id, plain builder);
now `Notification.MessagingStyle` accumulates the last 6 per contact, with `setNumber`. Also:
**incoming-call notifications** gained `Notification.CallStyle` (API 31+) with answer/decline
actions wired to a new `CallActionReceiver`, and — the big one — **`setFullScreenIntent`**
(new `USE_FULL_SCREEN_INTENT` permission, auto-granted to calling apps; verified `granted=true`
on the TECNO): without it a call with the screen off/locked left only a discreet tray entry
instead of taking over the screen. The ringtone moved out of the FGS to `IncomingNotifier`
with explicit `USAGE_NOTIFICATION_RINGTONE` `AudioAttributes` (it could otherwise play on the
music stream) plus **looping vibration** (`VIBRATE`), so silent mode still alerts. **Clearing
(the second half of the ask)**: `ProcessLifecycleOwner.onStart` → `cancelAllMessages`, which
sweeps the whole messages channel — tray and icon count to zero on app open — while leaving
the FGS ongoing notification (cancelling it would kill the service) and a ringing call alone.
It runs in **two passes, children first**: past 4 notifications the system adds its own
`ranker_group` header, which it **recreates** if removed before its children (found live: an
empty header survived the first attempt; it's hidden by the shade, but it was still there).
Per-contact unread is untouched by design — it lives in Room (`observeUnreadCounts` = incoming
DELIVERED) and only opening the chat clears it (`markIncomingRead`), so the conversation list
keeps its badges exactly as before. Covered by `ChatServiceTest` (notifier fires with **no**
subscriber; a throwing notifier still acks; `pollOnce` starts the host and uses the saved
bootstrap) and a new instrumented `KryptaNotificationsTest` — instrumented on purpose because
`CallStyle` is rejected by the **system at `notify()` time**, never by the build. Verified live
on the TECNO: MessagingStyle notification renders and accumulates, app foreground clears the
whole tray while the service notification survives, 4 instrumented tests green on Android 15.
Still pending two phones: a real incoming message with the app killed and a real incoming call
with the screen locked (see PRUEBAS-PENDIENTES §12).
**Keyboard rich content — GIF / stickers / big emoji (13 Aug 2026)**: the IME's GIF and sticker
tabs answered "this app doesn't support inserting here", because a Compose text field only
advertises `text/*` in its `EditorInfo` unless something declares otherwise. Fixed with
**`Modifier.contentReceiver`** on the chat input, which flips the advertised types to `*/*`
(`TextFieldDecoratorModifierNode` picks `mediaTypesAll` when a receive-content config is
present) and hands over a `TransferableContent`; the handler `consume`s any clip item whose
resolved mime is `image/*` and routes it to the existing `sendImage` path, returning the rest
(plain text) to the field. Compose already calls `InputContentInfoCompat.requestPermission()`
before delivering, so the URI is readable — no extra permission plumbing. **This forced the
input off the legacy `TextField(value, onValueChange)` onto the state-based
`TextField(state: TextFieldState)`** (material3 1.4.0 has the overload): only the new
`BasicTextField` stack (`foundation.text.input.internal`) wires `commitContent`, the legacy
`CoreTextField` never sees it. `draft` is now `draftState.text.toString()` and clearing is
`clearText()`. Needs `@OptIn(ExperimentalFoundationApi::class)`. Second half of the fix, in
`ImageCodec`: stickers and big emoji are PNG/WebP **with alpha**, and JPEG has none — they
arrived with a **black** background. `compress` now picks the format from `bitmap.hasAlpha()`:
**`WEBP_LOSSY`** (alpha-capable, compresses at least as well, decoded by the same
`BitmapFactory` on the far side) for stickers, JPEG for photos — no protocol change, no new
dependency. Verified live on the TECNO: the GIF and sticker tabs open instead of refusing,
a Tenor GIF sends, and a transparent heart sticker renders **on the bubble's teal**, not on a
black box.
**Animated GIF (13 Aug 2026)**: shipped, **no protocol change and no new dependency**.
Transport — `ChatViewModel.sendImage` branches on the resolved mime: `image/gif` and
`image/webp` go **byte-for-byte through the chunked file path** (`sendFile`, 48 KiB chunks,
disk staging, mailbox redelivery), the only one that carries more than the inline image
envelope's ~58 KiB — a keyboard GIF is hundreds of KiB to a few MB. **Never re-encoded**:
running one through `ImageCodec` is exactly what flattened it to frame one. Cap
`MAX_ANIMATION_BYTES` = 4 MB, under the node's 5 MiB per-recipient mailbox quota so a GIF still
lands when the contact is offline. A **local copy** goes to `krypta_files/sent/` and rides as
`localPath` (the voice-note pattern) so the sender's own bubble animates too. Rendering — new
`ui/AnimatedImage.kt`: framework-only `ImageDecoder` + `AnimatedImageDrawable` (API 28+, minSdk
is 30; Coil was considered and rejected for one bubble). Compose can't draw a `Drawable`, so it
paints onto the native canvas and drives repaints with a `withFrameNanos` loop —
`AnimatedImageDrawable.draw()` advances by elapsed time, so redrawing is all that's needed and
no `Drawable.Callback`/scheduler is required. The `tick` is read **inside** the draw block, so
it invalidates draw only, not composition, and the loop dies with the composition (scrolling a
GIF off-screen stops it). `setTargetSampleSize` bounds decode to 720 px. Falls back to the
plain file bubble when the file is gone or won't decode. The chat bubble routes
`localPath != null && mime in ANIMATED_IMAGE_MIMES` here (static WebP works too — a non-animated
decode just draws once), and `notificationText` labels it **"🎞 GIF"** instead of
"📎 archivo.gif", which also fixes the conversation-list preview. Covered by `ChatServiceTest`
(GIF goes out chunked, is labelled 🎞 GIF, keeps its `localPath`, and the receiver reassembles
the bytes **identically**) and verified live on the TECNO: a Tenor GIF sent as "archivo enviado
… (2 trozos)", the bubble **animates** (two screenshots a second apart show different frames),
and the list preview reads "🎞 GIF".
**Copy a message + tappable links (2 Sep 2026)**: chat bubbles had **no way to copy text** —
a plain `Text`, no `SelectionContainer`, no long-press, and no link detection, so received text
was a dead end (a code, an address, a URL). This was never a deliberate security decision:
nothing in the docs recorded it (and this repo *does* record its deliberate omissions), and the
clipboard was already used in Settings for the PeerID. Now a **long-press on a text bubble**
opens a small round **icon-only copy button** in a `Popup`, anchored to the side the bubble sits
on (`combinedClickable`; the tap branch still does the FAILED-retry, in **one** modifier —
chaining two gesture modifiers means the second never sees the event). It started as a
`DropdownMenu` with a "Copiar" item and the author rejected it as "un grito, muy grande": a
single-action menu still pays M3's 112dp minimum menu width plus padding, so it landed as a
placard over the message (224×96 px measured). The button is 40dp visually, and M3 still gives
it the 48dp (80 px) touch target. With the label gone the icon's `contentDescription` is the
only thing left for TalkBack, so it must stay. Copy goes through `ui/MessageText.kt`'s `copyMessageText`, which uses the **platform**
`ClipboardManager` rather than Compose's `LocalClipboardManager` because only the former can set
`ClipDescription.EXTRA_IS_SENSITIVE` (API 33+, guarded) — without it Android 13+ paints the copied
message in the clipboard preview, which is exactly what `FLAG_SECURE` prevents on that screen.
Long-press is only wired when `message.text` is non-blank (image/file/audio/GIF bubbles carry an
empty `text`). Links come from `linkifyText` using `android.util.Patterns.WEB_URL` (no new
dependency) into an `AnnotatedString` with `LinkAnnotation.Url`; a URL without a scheme gets
`https://` prepended. The link colour is passed in, since the readable colour differs between the
own bubble (`primary`) and the received one. The pattern is an injectable parameter **only** so
the offset arithmetic is testable on the JVM (`Patterns` is Android-only and `:app` has no
Robolectric) — `MessageTextTest` pins that the visible text survives linkifying unchanged.
Verified live on the TECNO: long-press shows "Copiar", and pasting into the input field returns
the text.
**Reply to a specific message (3 Sep 2026)**: chat had no way to answer a message other than
the last one. Shipped with **no Room migration and no copy of the quoted text on the wire**.
Transport: a new envelope type `Y` that is a **wrapper**, not a content type —
`"Y\n<replyToId>\n" ++ <the normal envelope>` — so replying works for text, photo, file and
voice note without one new type per content (`MessageEnvelope.wrapReply`/`encodeReply`; a
reply inside a reply decodes to null, so the recursion has a floor). Only the **id** travels:
both ends already store every message under the same id (the one in the envelope), so each
side resolves the quote against its own Room — which also means a quote can't resurrect
content the peer already deleted (a deliberate difference from WhatsApp/Signal, which embed a
copy; the cost is a "Mensaje no disponible" quote when the original is gone, and it heals by
itself when the original merely hasn't arrived yet, since the quote resolves at paint time
over the conversation Flow). `send`/`sendImage`/`sendFile` take an optional `replyTo`;
`onReceived` unwraps before branching; `ChatService.decodeMessage` returns the new
`DecodedMessage(content, replyTo)` (`content()` delegates to it) so the UI decrypts once per
message. For **chunked files** the quote rides in the **meta**, not the chunks
(`IncomingFileMeta.replyTo` → 5th line of the on-disk staging meta, tolerant of a 4-line meta
from an older build → `AssembledFile.replyTo` → local descriptor): the receiver's bubble isn't
born until every chunk is in, and the process can die in between. `decode` also gained
`Unsupported` for a well-formed envelope of an unknown type (a newer client), so its raw
header is never painted as if it were legacy text. UI (`ChatScreens.kt`): **swipe the bubble
right** (`detectHorizontalDragGestures` on the row's Box — deliberately *not* chained onto the
bubble's `combinedClickable`, which still carries tap+long-press together — 56 dp threshold,
haptic on crossing, animated snap-back) **or long-press** → the popup that used to hold only
"Copiar" is now a pill with **Responder** (every bubble, including photo/audio/file) +
**Copiar** (text only); a quote bar sits above the input with an ✕, and **back** dismisses the
reply instead of leaving the chat; the quote renders inside the bubble (`QuotedPreview`) and
**tapping it jumps to the original**, which flashes (`animateColorAsState` blended toward
`tertiary`). Every send path carries it: text, photo, keyboard GIF/sticker, file and voice
note. Covered by `MessageEnvelopeTest` (wrapper round-trip over T/I/F, nesting rejected,
unknown type), `ChatServiceTest` (id travels end to end and the quoted **text** does not; a
voice note keeps its quote through reassembly), `DiskFileStoreTest` (quote survives the
staging across "process death"; a 4-line meta still assembles) and verified live on the TECNO
(long-press and swipe both open the reply bar, the sent reply renders its quote, ✕ and back
dismiss it).
**Two finishing fixes the same day, both cases of "the detail is the product"**: (a) **the
action pill's colour must contrast with BOTH bubbles.** It was `surfaceContainerHighest` —
which *is* the received bubble's background, i.e. **1.0:1** over a received message, invisible.
No flat fill can fix it: in the dark theme the own bubble is bright teal (`#53DBC9`) and the
received one dark grey (`#303635`), and the best possible equidistant colour tops out at
**2.84:1** against both, under WCAG's 3:1 for non-text UI. So the contrast now comes in **two
layers** — `inverseSurface` fill plus a 1.5dp **ring** of `inverseOnSurface` (inverse tones of
each other): over the dark bubble the fill carries it (9.5:1) and over the bright one the ring
does (7.7:1); in the light theme the roles swap (10.7:1 / 5.7:1). Whatever is underneath, one
of the two layers separates the pill from it. (b) **the bubble's silhouette must not be
dictated by its content.** Bubbles had *no* width constraint, so a long text, a wide image or —
new with replies — the quote of a long message stretched them edge to edge and consecutive
messages came out with wildly different shapes. The row is now a `BoxWithConstraints` and the
bubble is capped at `BUBBLE_MAX_WIDTH_RATIO` (0.78) of the row width, so content wraps inside a
stable shape instead of defining it (and the opposite margin always stays visible, which is
half of what makes sender-side legible at a glance). The quote block inside also `fillMaxWidth`s
— it reads as a header of the message rather than a floating chip leaving a ragged interior —
and its coloured bar uses `height(IntrinsicSize.Min)` + `fillMaxHeight` so it spans the real
height of a two-line preview instead of a fixed 34dp. Verified live on the TECNO with a
throwaway contact (in-app ⋮ capture: long text wraps at the cap, the reply's quote spans the
bubble and its bar runs full height). Note for future UI verification: **the action pill cannot
be screenshotted at all** — it's a `Popup`, whose `PopupProperties.securePolicy` inherits the
chat's `FLAG_SECURE`, so `screencap` is black and the in-app capture only draws the decor view,
not other windows. Its colours were verified by computing the contrast ratios from the scheme
values in `ui/theme/Color.kt`.
**The bubble's silhouette now scales with it (6 Sep 2026)** — closing the item deferred on
3 Sep: with a long message the bubble **lost its shape**. The 18dp corners, the 1dp
`outlineVariant` border and the 1.5dp shadow read fine on a short bubble, but on a tall
multi-line one the same radius is a tiny fraction of the silhouette and the shadow vanishes at
that size, so the message stopped reading as a bubble and became a block of text with a hairline
around it. Fix: **what draws the silhouette now grows with it** — a private `BubbleShape`
(`Shape`) plus `bubbleBorderPx`/`bubbleShadowPx`, all three interpolating from the current
values at a one-line bubble (`BUBBLE_SHORT_HEIGHT` = 48dp, below which **nothing changes** —
short bubbles look exactly as before) up to a cap: corner 18→28dp, border 1→1.75dp, shadow
1.5→3dp. It scales with **height**, not area or width: a long single-line message is still
short and its 18dp corners read fine; the contour is only lost growing downwards. Everything is
computed **at draw time from the measured size**, which is the point of doing it as a `Shape`
(`createOutline` receives the size, so the right radius lands on the **first frame**), of moving
the shadow from `Modifier.shadow` to `graphicsLayer { shadowElevation = … }` (its block reads
`size`), and of painting the received bubble's border in a `drawWithCache` instead of
`Modifier.border` — measuring with `onSizeChanged` would need a recomposition and each bubble
would paint one frame with the short-bubble values, a visible corner pop while scrolling. The
border stroke is drawn at **double** width because it is centred on the outline and the
`clip(shape)` above eats the outer half, leaving exactly the intended width inside. The tail
corner stays a fixed 4dp — it is the identity of who wrote the message, not something to scale.
Verified live on the TECNO with a throwaway contact (in-app ⋮ capture, since `screencap` is
black in a chat): a short and a long own bubble in the same run, the tall one visibly rounder
and still reading as a bubble, the 4dp tail intact and the two consecutive bubbles still
separable.
**Bounded read on the inbound message stream (6 Sep 2026)**: the Go handler for
`/krypta/msg/1.0.0` did `io.ReadAll(s)` with no cap — and **any** peer that can dial the phone
can open that stream, because who sent it is not checked in Go but later in Kotlin
(`ChatService.onReceived` resolves the contact by PeerID and drops the unknown one). So a
stranger could make the app allocate as much memory as they cared to write. Now it reads
`io.LimitReader(s, maxIncomingMessage+1)` and resets the stream past `maxIncomingMessage`
(**1 MiB**) — a safety cap, not a product limit: the mailbox refuses blobs over 64 KiB, a file
chunk is 48 KiB and an inline photo ≤58 KiB, so no legitimate send comes near it. The `+1` is
what separates "exactly at the cap" from "went over": with a plain `LimitReader` the two are
indistinguishable and a truncated message would be handed up as if complete (AES-GCM would
reject it, but as "unreadable message", not as what it is). Same one-line fix in
[infra/node/main.go](infra/node/main.go), whose handler had the same unbounded read on a
**public** box (it only logs the bytes, but it is shared infrastructure) — that side takes
effect on the next node redeploy. Covered by Go `TestIncomingMessageIsBounded`, which pins both
edges (exactly at the cap is delivered whole; one byte over delivers nothing) and was checked
to **fail** against the old handler. Note this is about *memory*, not about text length: a
message has no length limit in the UI, and over the mailbox the real ceiling is ~65 KB of text
(64 KiB blob minus the envelope and the GCM nonce+tag). **The two line-based readers were
bounded in the same pass**: `MailboxFetch` and the wake session read the node's answer with
`bufio.ReadBytes('\n')`, which grows without limit if the far end never sends the newline. A
`LimitReader` is the wrong tool there — a legitimate fetch can carry 200 envelopes (several MB)
and would be cut in half — so they now use a **fixed-size buffer + `ReadSlice`**
(`bufio.ErrBufferFull` when a single line overflows it): `mbxMaxLine` 128 KiB, sized for the
largest possible envelope (64 KiB blob → ~87 KiB of base64 plus JSON and the sender's PeerID,
and the same cap the node uses when reading a deposit) and `wakeMaxLine` 4 KiB for the tiny
wake/keepalive lines. Note `ReadSlice`'s slice is only valid until the next read: it is consumed
right there by `json.Unmarshal`, which copies the strings into the struct. An overflow resets
the stream — the unread envelopes stay unacked at the node and come back on the next fetch,
which is the same behaviour as any other interruption. Severity here is lower than the message
handler (the counterparty is a node from your own bootstrap list, not any peer on the internet),
which is why it was worth re-testing rather than skipping. **The AAR was regenerated** twice for
this (`build-aar.sh`; 16 KB pages re-verified on the four ABIs each time). Verified: Go suites
green on both sides; live probes against **all three** nodes (fetch on VPS/Mac/Windows, wake and
a full mailbox round trip on the VPS); and on the TECNO the diagnostics show `DHT: conectado` /
`relay: OK` / `rendezvous: anunciando` / `wake activo`, i.e. both bounded readers work against
production. **The VPS node was redeployed on 6 Sep 2026** (`deploy-vps.sh`, after 29 days of
uptime) so its half of the fix is live: same PeerID (`node.key` untouched), listening again on
`tcp/4001` + `udp/4001` + `ws/8081`, probes green and latency p50 = 104 ms from La Paz. The two
home nodes (Mac/Windows) never got it: they were switched off around 8 Sep 2026.
**Block a contact (6 Sep 2026)**: the last code-level item Play's user-generated-content
policy asked for (block *or* report; there is no server to receive a report, since Krypta is
E2EE and account-less, so blocking is the measure that can actually be enforced on the
device). All **local, no protocol change**: `Contact.blocked` (Room **v5** + `MIGRATION_4_5`)
and `ChatService.setBlocked`, enforced at four points — (a) `announceAndFind` filters blocked
contacts out, so the rendezvous shared with them stops being advertised and they can no longer
even locate the device; (b) `onReceived` drops them **before decrypting**: nothing is
persisted, no notifier fires, and it never reaches `CallService` (no ring, no "missed call"
row) — returning `null` is also what **acks the mailbox envelope**, so the node deletes it
instead of redelivering it every cycle and eating the recipient's quota; (c) a single
`requireNotBlocked` guard covers **every** outgoing path (`send`/`sendImage`/`sendFile`/
`sendRaw`/`retry` — and through `sendRaw` the call signals and file chunks, through `retry`
the tap on an old FAILED bubble); (d)
`markConversationRead` still clears the local badge but **skips the receipt** — a ✓✓ would
tell them you are still reading. The blocked peer gets **no signal at all**: their messages
stay "sent" for them, exactly as if the phone were off. History is kept (clearing/deleting are
still separate actions). The flag rides in the `.krbk` backup as its own `b=<peerId>` lines
rather than a 4th field of the contact line, so a **previous** Krypta can still read the file
(its parser requires exactly 3 fields and ignores lines it doesn't know) — restoring on a new
phone must not quietly bring a blocked person back unblocked. UI: **long-press a
conversation** and **⋮ in the chat**, both without a destructive confirmation (it's
reversible); a 🚫 badge in `error` next to the name, never "en línea", and in the chat the
input strip is replaced by `BlockedInputBar` ("Has bloqueado a X…" + **Desbloquear**) with the
call button disabled ("Contacto bloqueado"). A pinned voice recording is cancelled when
blocking, or the mic would stay held with no on-screen control left to release it. Covered by
`ChatServiceTest` (dropped + acked, nothing sent by any path, no receipt, out of the
rendezvous, unblocking restores delivery), `IdentityBackupTest` (round-trip + an old backup
still reads) and `HelpContentTest`; verified live on the TECNO with a throwaway contact
(block → 🚫 badge, chat shows the notice and the disabled call button, ⋮ → Desbloquear brings
the input bar back, contact deleted afterwards) — and the **v4→v5 migration on the real
device**: `user_version = 5`, both real contacts intact with `verified` preserved.
**Screenshot/screen-recording block (13 Aug 2026; scoped to the chat screen 21 Aug 2026)**:
**`FLAG_SECURE`** is now set **per screen**, not app-wide — `SecureScreenEffect` in
`ui/ChatScreens.kt` calls `ScreenSecurity.setSecure(activity, true)` from a `DisposableEffect`
when the chat screen enters composition and `false` on dispose. It first lived in
`MainActivity.onCreate`, and with a single Activity that covered the **whole** app: the
conversation list, Settings, Help and the call screen couldn't be captured either — no support
screenshots, no Play-listing assets — while protecting nothing that matters, since the
sensitive content is the conversation. (`FLAG_SECURE` only ever affects *this* window; it never
blocked screenshots in other apps.) Compose dialogs and `ModalBottomSheet` live in their own
windows but **inherit** the parent's flag when they open (`DialogProperties.securePolicy`
defaults to `SecureFlagPolicy.Inherit`, and material3's ModalBottomSheet copies the parent
window's flag via its internal `isFlagSecureEnabled`) — so the chat's dialogs/sheets are
covered with no per-dialog wiring. While the flag is on: system screenshots refuse, screen
recorders capture black, the recents thumbnail is blank, and the window won't mirror to a
non-secure display. **Krypta itself can still capture**, which is the point:
`ScreenSecurity.captureToGallery` draws the decor view onto a **software** `Canvas` and saves a
PNG to `Pictures/Krypta` via MediaStore (`RELATIVE_PATH` + `IS_PENDING`, so no storage
permission on minSdk 30). It must be `view.draw(Canvas)` and **not `PixelCopy`** — PixelCopy
reads the surface through the compositor and would come back black under FLAG_SECURE, whereas
an app drawing its own view hierarchy never touches it. Exposed as **⋮ → "Capturar pantalla"**
in the chat top bar; the handler waits **two `withFrameNanos`** after closing the menu, or the
dropdown itself lands in the image. Verified live on the TECNO (13 Aug, when it was app-wide):
`adb shell screencap` of the app is **fully black** (only the system status/nav bars show),
while ⋮ → Capturar produced a correct full-UI PNG in `Pictures/Krypta`. **Consequence for this
repo's workflow**: `adb shell screencap` works everywhere **except an open chat**, where it
comes back black — there, use `uiautomator dump` (the accessibility tree is unaffected) or the
in-app capture. Two trade-offs to keep in mind: casting
/screen mirroring shows black, and a capture saved to the gallery is outside the E2EE boundary
(said as much in the in-app help).

**Audit follow-through (8 Sep 2026)** — the [7 Sep audit](docs/AUDITORIA-2026-09-07.md)'s
action plan, implemented; tests went 116 → **136** JVM plus 4 new Go ones, and `:data` and
`:native-bridge` got their first tests ever. Six things worth knowing:
(a) **`Node.Advertise` was leaking, and the leak was silently breaking a privacy property.**
It called `dutil.Advertise`, which is *not* a one-shot publish: it spawns a goroutine that
re-announces until its context dies — and the context was `n.ctx`, the node's lifetime. Since
`announceAndFind` calls it once per contact per WAN cycle (30–180 s), goroutines piled up
(~8.600/day with 3 contacts) **and every past day's rendezvous kept being published forever**,
so the daily rotation stopped bounding correlation at all — the exact thing Risk 1 of the plan
exists to prevent. Now it's `n.disc.Advertise(ctx, key)` with a 30 s budget; the WAN loop is
what re-announces. `TestAdvertiseIsSinglePass` counts goroutines and was checked to **fail**
against the old code. (b) That fix would have opened a **discovery hole at UTC midnight** —
the stale announcements had been masking it — so `RendezvousService.rendezvousWindow` landed in
the same change: today's key plus the neighbouring day's during 2 h either side of midnight
(the "ventana de solape" Fase 3 asked for and never got). (c) **The chat re-decrypted its whole
history on every keystroke**: `viewModel.messages(contact)` builds a *new* Flow per call and
`collectAsState` is keyed by instance, so each recomposition restarted collection (and blinked
the list to empty); the mapping also ran on Main with no `flowOn`, deriving an HKDF per message.
Fixed with `remember(contact.id)`, `flowOn(Dispatchers.Default)`, a decoded-message LRU in the
ViewModel and a session-key cache in `AesGcmMessageCipher`. Paging the history is deliberately
still open (it changes what the user sees; it needs a "load more"). (d) **The identity is now
wrapped by an Android Keystore AES key** (`IdentityStore` + `KeystoreKeyWrapper` in
`:native-bridge`): it used to sit in plaintext Base64 in SharedPreferences, and it is the root
of every contact's shared secret. The migration is automatic and the rule is *never lose the
identity*: the plaintext copy is deleted only after a verified wrap→unwrap round-trip, a
Keystore failure falls back to plaintext rather than leaving the user with no identity, and an
unreadable wrapped blob never generates a fresh one. No user auth on the key on purpose —
delivery has to work with the phone locked; this protects cold extraction, not a running
attacker. Covered by 6 JVM tests with a fake wrapper. (e) **The node got its anti-abuse layer**
(Fase 6): the mailbox now enforces a *fair share* per sender — one sender may fill a box while
it's the only one depositing (the legitimate big chunked file to an offline contact), nobody
exceeds half once a second sender appears, and a full box evicts the oldest mail of whoever
exceeded their share. That's the real fix for "a stranger who knows your PeerID can deny you
delivery", which is what the quota-only design allowed. The sender is identified by a short
hash in the filename (`<id>.<tag>.json`; the old `<id>.json` is still read and deleted), so
quota accounting never opens an envelope. Relay limits went from `WithInfiniteLimits()` to
finite-but-generous (8 GiB / 6 h per relayed conn) and the *reservation* caps were raised from
the stock 128/8/**32-per-ASN** — an ASN being a whole mobile carrier, that one was a latent
production bug `WithInfiniteLimits()` never touched — to 4096/256/2048; wake caps at 2000
subscriptions. **None of this is live until the three nodes are redeployed.** (f) Smaller ones:
`ChatService.retryFailed` reconciles FAILED messages each WAN cycle (Fase 4's WorkManager item,
done without WorkManager — the loop already wakes on network change and on the alarm); incoming
messages can no longer overwrite a row of a *different* conversation, nor can a read receipt
mark someone else's message (the id is chosen by the sender and is the Room primary key);
`DiskFileStore` validates incoming metas/chunk indices/chunk sizes and sweeps abandoned staging
(a receiver had no size cap at all, and half-finished transfers stayed on disk forever);
`Libp2pNode.dial()` (dead) removed, its stale "STUB" KDoc fixed, `findPeers` deduped and
`ackedReceipts` bounded. **Docs**: [docs/security-model.md](docs/security-model.md) finally
exists — the oldest outstanding deliverable in the plan — and it says plainly what the node
learns (who deposits for whom and when, presence via the wake stream, single-operator
concentration) and what Krypta does not protect (no PFS, unencrypted Room, traffic analysis);
the privacy policy and the in-app help were updated to match rather than left promising more
than the code delivers. AAR bumped to `0.0.18-rdv1pass`.

**The shared secret left the database (8 Sep 2026, DB v6).** `contacts.sharedSecret` was
stored in the clear, and since each message's key is `HKDF(sharedSecret, "krypta-msg-key-v1")`,
**the `krypta.db` file alone decrypted the entire history** — no identity needed, no code
running inside the app. That made the Keystore work of the same day narrower than it looked:
it protects impersonation and key agreement with *new* contacts, not the stored history. The
fix is not to encrypt the column but to stop writing it: the secret is a pure function of the
identity and the contact's PeerID (`Bridge.SharedSecretFor`, ECDH X25519), so
`RoomContactRepository` now derives it when mapping to domain, `Libp2pKeyExchange` caches it in
memory, and `MIGRATION_5_6` drops the column. Nothing else changed — every consumer still sees
a populated `Contact.sharedSecret`. Two details worth keeping: the migration turns on
`PRAGMA secure_delete` first, or SQLite would just mark the old pages free and **leave the
secrets readable inside the file**, which is the whole point; and that pragma **returns a row**,
so it must run as a query — `execSQL` rejects anything that returns results
("Queries can be performed using query or rawQuery methods only") and the app crashed on launch
on the first try. That crash is also the argument for `:data:connectedDebugAndroidTest`, which
catches it in seconds and, unlike `:app`'s, is safe: its APK is `chat.neto.krypta.data.test`
and cannot touch Krypta's data. Verified on the TECNO: `user_version = 6`, the string
`sharedSecret` no longer appears in `krypta.db` **or its WAL**, contacts intact and previews
still decrypting — which is the proof that derivation works, since the value is no longer on
disk. `:data` also got its first JVM tests (the repository mapping) on top of the migration ones.

**The database is encrypted (9 Sep 2026, SQLCipher 4.6.1).** With the shared secret out of the
DB, what `krypta.db` still leaked was the **local metadata** — contact names, PeerIDs,
timestamps, who talks to whom, message sizes — and that is what this closes. The passphrase is
32 random bytes rendered as hex (`DatabaseKey`), wrapped by an AndroidKeyStore AES key and kept
in the `krypta_db` prefs; it is hex on purpose, because the same value has to travel both
through `SupportOpenHelperFactory` and inside a SQL statement during the one-time conversion,
and a binary string there is a quoting accident waiting to happen. Same "never lose it"
discipline as the identity, one notch stricter: if the wrapped passphrase cannot be unwrapped it
**fails loudly** instead of minting a new one, because a new one would leave the history
encrypted under a lost key and silently start an empty database.

**The conversion of the existing plaintext DB is the part that needed care**, since the message
history has no backup of any kind (`.krbk` carries identity + contacts only). Two things are
worth remembering. (a) **The canonical `sqlcipher_export` recipe hung on the TECNO** — process
alive, no error, no progress, with and without WAL — so `DatabaseEncryption` reads with the
framework SQLite and writes with SQLCipher instead: more code, but every step is observable.
(b) It writes to a temp file and **only swaps after re-opening the copy and checking table and
row counts match**; a first draft swapped unconditionally and an instrumented test caught it
producing an *empty* encrypted DB that would have destroyed the user's history. `sqlcipher_export`
also does not carry `user_version`, which Room needs — the manual copy sets it explicitly.
Verified on the TECNO over the real database: header goes from `SQLite format 3` to random
bytes, `grep -c Lucia databases/krypta.db` returns **0** where it previously matched, contacts
and previews intact. Cost: about +5 MB per ABI (the arm64 debug APK went 61 → 66 MB); SQLCipher
4.6.1 ships all four ABIs 16 KB-aligned, so the Play requirement is unaffected. **Testing gotcha:**
running `:data`'s whole instrumented suite in one process hangs after the SQLCipher tests; each
class passes when run on its own (`adb shell am instrument -e class <FQCN>#<method>`), and a
stale `-journal` left by a killed run will block the next READONLY open until deleted.

**Forward secrecy: design decided, core built (9 Sep 2026, fases 1-2 of
[docs/DISENO-ratchet.md](docs/DISENO-ratchet.md)).** Nothing is wired yet — the app still
encrypts exactly as before — but the crypto core exists and the decisions are closed. The
starting fact that shapes everything: `S = X25519(identity, PeerID)` is a **pure function of the
two identities**, so a symmetric-only ratchet would buy nothing (whoever steals the identity
recomputes `S`, recomputes `CK₀` and unrolls the chain); **all the value is in the DH ratchet**.
The construction is a double ratchet **by epochs**: an epoch is the *pair* of live ephemeral
X25519 public keys and you advance «as soon as you hold both», with no initiator/responder —
which is what removes the root-chain fork that Signal's design avoids only because X3DH and a
prekey server assign the roles. Epoch 0 is derivable from `S` (first message with no round trip,
and deliberately no PFS, exactly like Signal's pre-reply message); from there
`RK(e) = HKDF(X25519(…), salt = RK(e-1))`, HMAC chain per message, derived nonce, `MAX_SKIP`
1000, 3 retired chains kept. A `lineage` (unix millis) in the header handles state loss: the
higher one wins, and because epoch 0 is always derivable **a broken session is never permanent** —
the property Signal cannot have without its server. `encrypt`/`decrypt` are **pure functions**
`state → (state', bytes)`: that is what will let fase 3 commit the ratchet advance in the *same*
Room transaction as the message (decrypting mutates state and burns the message key, so dying
between decrypt and persist would lose a mailbox redelivery **for good** — the 5 Jul voice-note
failure class), and it is also why a forged header can move nothing. Three things implementing
it taught, pinned in `RatchetTest`: the epoch advances **per message received**, not per turn (a
DH ratchet per message, one X25519 each — more than designed, not less); a 85-chunk file burst
still costs **one** epoch, not 85; and the two sides never drift more than one epoch apart, which
is the invariant `decrypt` relies on. **The structural consequence, which is the bulk of the
remaining work**: `Message.ciphertext` stores the *wire* bytes and every read path (`decodeMessage`,
`content`, `notificationText`, the conversation-list preview) decrypts on the fly with the static
key — with a ratchet the key is gone after use, so the whole history, **own bubbles included**,
would go unreadable on the next repaint. PFS forces separating transport keys from at-rest keys;
decided: the history moves to **plaintext envelopes inside the SQLCipher-encrypted DB** (which is
why the 9 Sep DB encryption was the prerequisite), lazily migrated row by row. Also decided:
in-band capability announcement per contact (envelope `V`, ignored cleanly by current clients as
`Decoded.Unsupported`) instead of a `BLIND_DEPOSIT`-style global flag; per-call random key inside
the ratcheted invite (calls get PFS with zero streaming changes); and `krypta_files/` attachments
encrypted at rest. Fase 1 = `Ratchet` + `RatchetState` in `:p2p-signaling` (Kotlin puro, 17
tests). Fase 2 = `Bridge.RatchetKeyPair`/`RatchetAgree` in Go (AAR regenerated, 16 KB pages
re-verified on the four ABIs) + `BridgeCurve25519`; `Curve25519` is an interface in `:core`
because Android has no `XDH` until API 33 and `minSdk` is 30, with `JdkCurve25519` for JVM tests.
**Fase 3 (same day)** = the state on disk, **DB v7**: `ratchet_sessions` (opaque blob, so `:data`
never sees the crypto) + `ratchet_seen` (pre-decrypt dedup, pruned to 500 digests per
conversation), `MIGRATION_6_7` (additive; verified on the TECNO with the real database, contacts
and previews intact), and `RatchetSessions`, which is where the atomicity guarantee lives:
`send`/`receive` **take the persistence as a lambda** and run it inside
`TransactionRunner.inTransaction` together with the ratchet advance, so there is no way to write
one without the other; decryption stays outside the transaction on purpose (pure, and may cost an
X25519). An unreadable state blob **re-hooks the conversation instead of breaking it** (fresh
lineage = now, which the peer adopts). 5 more JVM tests, whose fake runner **rolls back** on
throw — without that the rollback test would pass by accident.

**Fase 4 — the history left the transport key (9 Sep 2026, DB v8).** The structural consequence
described above, done: `messages.ciphertext` is now `payload` and holds the **plaintext
`MessageEnvelope`**, with a per-row `encrypted` flag marking the pre-v8 rows that are still
ciphertext under the static key. Reading tolerates both **forever** (not just during the
transition: a row that cannot be converted must never vanish from the conversation), and
`ChatService.unsealHistory` converts in the background at startup. Three things worth keeping:
(a) the pass goes in batches and **skips with an offset** what it cannot open (a deleted contact,
a corrupt row) — without that, one unreadable row would make the query return it forever and the
rest of the history would never convert; it has its own test; (b) `MIGRATION_7_8` **renames**
(`ALTER TABLE … RENAME COLUMN`) instead of copying the table, so the same bytes stay put and there
is no window where a history that has **no backup of any kind** exists only half-written;
(c) `retry` now **re-encrypts** from the stored envelope (same id, so the receiver still dedups),
while a pre-v8 row is resent byte-for-byte as before. `Message.payload`/`encrypted` ripple through
`RoomMessageRepository`, `MessageDao` (`observeLastMessages` selects the new columns) and
`ChatViewModel`'s decode cache key. Verified on the TECNO **over the real database**: the
diagnostics logged "🗄 historial convertido: 47 mensaje(s)", both conversations render intact, and
`grep` for the contact names and message content in `krypta.db` **and its `-wal`** returns 0 with
a random file header — the check that matters now that the plaintext lives inside. 4 new JVM tests
plus a `MigrationTest` case (v7→v8 keeps the bytes and marks the old rows).

**Fase 5 — the client can receive v2, and says so (9 Sep 2026, DB v9).** `onReceived` now
accepts **both** wire formats: `openRatchet` (through `RatchetSessions`, so persistence and the
ratchet advance commit together) with a fallback to `openLegacy` (static key). Sending is still
v1 — `ChatService.RATCHET_SEND = false` — because the version that knows how to receive has to be
out there first. Capability discovery is **in band and per contact**: a new `V` envelope
(`MessageEnvelope.encodeHello`) that current clients ignore cleanly as `Decoded.Unsupported`,
`contacts.peerProtocol` (what they announced) and `contacts.announcedProtocol` (what we told
them), `MIGRATION_8_9`, and a `capacidades` step in the WAN cycle that announces **once per
contact per version** — marked only if the send actually succeeded, so an offline contact gets at
most one mailbox deposit, not one per launch. That is what will let fase 6 turn sending on per
contact instead of shipping a follow-up release to flip a constant. Three things worth keeping:
(a) **the version byte is a hint, not a guarantee** — a v1 ciphertext is `nonce(12) ‖ ct+tag` with
a random nonce, so **1 in 256 v1 messages over 86 bytes starts with the ratchet's version byte**
(photos, file chunks, any two-line text ≈ 0.4% of traffic); hence the v2→v1 fallback, with a test
that forges the disguise on purpose — written first with a short message, where it failed, because
short ciphertexts never reach the minimum header size and can't be confused; (b) **an
undecryptable message no longer paints a garbage bubble** — it used to persist the raw ciphertext
as "legacy text"; now it is dropped with a diagnostics line, which is also what makes the v2→v1
fallback safe; (c) the user-facing alert moved **out** of the transaction and to a single exit
point in `onReceived` (`persistFile` used to notify on its own, which would now have notified
twice for a file). Verified on the TECNO: the app runs on v9, the WAN cycle is healthy, and the
announcement is sent once — the second and third launches log neither "anunciado" nor "pendiente",
which is only possible if the flag persisted (both outcomes are logged precisely so that "nothing
appears" is not ambiguous).

**Fase 6 — sending, gated per contact (9 Sep 2026).** Every outgoing path now goes through two
functions, `seal` (bytes only: file chunks and meta, call signals, read receipts, the capability
announcement itself) and `sealAndPersist` (bytes + the Message, committed in one transaction with
the ratchet advance), so "does this contact get v2?" is **one decision, not seven**. The gate is
`usesRatchet(contact)` = the contact announced `peerProtocol >= 2` — it depends on *them*, not on
which release is out, which is the whole point of fase 5. **`ChatService.RATCHET_SEND` is still
`false`**: the design's own §10 condition (no enabling without a two-phone test of state loss,
mailbox redelivery and a big chunked file crossing an epoch change) stands, and the steps are now
written down in [docs/PRUEBAS-PENDIENTES.md](docs/PRUEBAS-PENDIENTES.md) §16. It is an `internal
var` rather than a `const` so the tests can exercise the send path production still has off —
nothing in production writes it. Two things worth keeping: (a) **the state is persisted before the
bytes go out**; saving after would mean that a failed send leaves the next message encrypting from
the same state — same message key, same AES-GCM nonce, which is the textbook way to break an AEAD
completely (there's a test: a send that fails both ways still advances the ratchet); (b) the
session is forgotten on `deleteContact` but **not** on `clearConversation` — emptying a chat is
not breaking the session. New tests cover a full two-client conversation over the ratchet and a
120 KB chunked file through it; one of them found a self-inflicted trap worth remembering — a test
contact whose `id` was `"self"` collided with the outgoing-sender marker and made both halves of
the conversation indistinguishable.

**Fase 7 — the call key is negotiated (9 Sep 2026).** It used to be `HKDF(static secret, callId)`,
so whoever stole the identity could decrypt **any recorded call**, past or future. Now each side
draws 32 random bytes and sends them inside the `C` envelope — the invite carries the caller's
half, the accept the callee's — and the key is `HKDF(k_caller ‖ k_callee, salt = shared secret)`.
The streaming path does not change by a single byte. Three things worth keeping: (a) **the extra
line can't be sent to just anyone** — the previous parser splits the `C` header into three, so
five lines make `toLongOrNull` fail, the whole signal is dropped and **the call doesn't even
ring**; it rides the same `peerProtocol` gate as the ratchet, and everyone else keeps the old
path; (b) the callee's half is drawn **when the invite arrives**, not when the user accepts, so
the key is settled before the stream opens — the first media byte already uses it; (c) there is a
real gain today even with `RATCHET_SEND` off (an attacker now needs that call's signalling
envelope too), and once sending is on, the invite has forward secrecy and the call inherits it.
The test asserts the consequence rather than the mechanism: the frames on the wire **no longer
open** with the key that used to be derived from the identity — and it was checked to fail
against a non-negotiating peer. It also caught me hand-copying the salt literal (`krypta-call-v1`)
wrong, which made the assertion pass for the wrong reason; it now uses the real constant, which is
why `CallService`'s companion is `internal`.

**Fase 8 — the attachments left the clear (9 Sep 2026).** `krypta_files/` was the last thing in
the clear on the device, and with a ratchet the mismatch was glaring: protecting a photo's
*journey* and leaving its *rest* readable. `FileVault` (`:app`, `data/`) encrypts everything the
store writes — staging chunks and meta, the assembled file and the sender's own copy — with
AES-256-GCM under a 32-byte key wrapped by the Keystore, same "never lose the key" discipline as
the DB (an unreadable stored key **fails loudly** instead of minting a new one). Files carry a
`KFV1` magic and **reads tolerate anything without it**: attachments already on the phone stay
readable (verified live on the TECNO — the pre-existing GIF still animates, and reading it doesn't
even need the key). The read side is where the work was: `FileStore` gained `read(path)`/
`saveSent(name, bytes)`; `MediaRecorder` can only write plaintext, so voice notes now record into
`cacheDir` and move into the store encrypted with the temp deleted; `MediaPlayer` can't open an
encrypted file, so a voice note plays through a `MediaDataSource` over the decrypted bytes in
memory (~360 KB per minute) instead of leaving a plaintext copy on disk; GIFs decode from a
`ByteBuffer`; and the UI reaches all of it through a `LocalAttachmentReader` composition local
provided from the ViewModel, because those bubbles sit deep in the tree. **Opening an attachment
with another app hands it over in the clear** — unavoidable — so it stages a copy in
`cacheDir/krypta_abrir/` (now the only path the FileProvider exposes) which is cleared at process
start, not on resume: yanking a PDF out from under an open viewer would be worse. Old attachments
are deliberately **not** converted: rewriting a user's whole store to cover what was already
exposed isn't worth the risk, and clearing the chat deletes them.

**Fase 9 — the user-facing docs (10 Sep 2026).** The rule while `RATCHET_SEND` is `false`: the
help and the privacy policy **do not claim forward secrecy**. Both still warn that the key does
not change over time and that whoever extracts the identity can decrypt the stored history —
promising it before switching it on is exactly what this project has spent a year not doing. What
was added is what is already true: the database and the attachments are encrypted at rest under
Keystore-held keys, opening an attachment with another app hands that app a plaintext copy, and
each call now uses its own randomly drawn key. `security-model.md` §7/§9/§10 updated to match,
including that pre-existing attachments stay in the clear. One test lesson: `HelpContentTest`
rejected the new answer with "respuesta demasiado corta" when it was in fact too **long** — the
assertion covers a range but its message only described one end, and it sent me looking the wrong
way; it now reports the actual length.

**The ratchet is ON (10 Sep 2026): `ChatService.RATCHET_SEND = true`.** Turned on by the author's
explicit decision **before** the two-phone test the design's §10 asked for — the collaborator who
lends the second phone wasn't answering and it had the work stopped. What it actually means
matters: who gets v2 is decided by `contact.peerProtocol`, so **nothing changes until the other
end updates**; the moment it does, that pair goes to the ratchet without having passed the live
test. The exposure while that's true: a v2 message the peer cannot open is **dropped and acked**,
i.e. lost. It is bounded to pairs where *both* run this build, and `RATCHET_SEND = false` in a
later publish returns everything to v1. The test is partly paid — **10 Sep 2026, two
phones both on that day's build: a real bidirectional conversation over the ratchet, no losses**
(the TECNO's diagnostics show `← mensaje` 08:34:24 / 08:35:58 and `→ enviado` 08:36:13, and both
nodes saw two phones on two different La Paz carriers at once). What is **still owed** is the part
that could actually break: mailbox redelivery, a big chunked file crossing an epoch change, state
loss + `.krbk` import, and a call — [docs/PRUEBAS-PENDIENTES.md](docs/PRUEBAS-PENDIENTES.md) §16.
Note `peerProtocol = 2` could not be read from outside (SQLCipher), so "v2 was in use" is inferred
from both phones running that build, not observed directly. Flipping the default also exposed a latent trap in the
test suite: `conRatchet { }` restored the switch to a hardcoded `false`, so with production now
`true` it would have silently turned sending off for every test after it; it saves and restores
the previous value. **User-facing wording deliberately unchanged**: the help and the privacy
policy still say the key does not change over time, which remains true for every real contact
today, and understating protection is the safe direction to be wrong in — that text moves when the
live test passes, not before.

**The ratchet under chaos, and the two things it found (10 Sep 2026).** `RatchetPropertyTest`
draws random sequences of sends, out-of-order deliveries, drops, duplicates and state losses from
fixed seeds and pins what must never happen: nothing opens as another message (across directions,
epochs or lineages), no `(lineage, epoch, N)` triple ever repeats for a sender — the observable
form of "no message key or nonce is ever reused" — epochs never drift more than one apart, and
after the chaos the conversation recovers **within one round**. Failures print the seed and the
action script, because a property test that fails without the sequence is useless. It found two
things on its first runs, both in `DISENO-ratchet.md` §1.9: (a) **an epoch-0 message can be
replayed** — that epoch is re-derivable from the shared secret, so once its chain is evicted from
the retired ones `openOld` re-derives it and opens the message again; replay protection therefore
rests on the **pre-decrypt dedup** (`RoomRatchetStore`), which is a security component, not a
convenience — its pruning was count-only (newest 500 per conversation), which is backwards for
the real threat: for a chatty pair 500 messages can be half a day, so it stopped protecting
exactly the people who talk most. Fixed the same day to the **union** of two rules — keep a digest
if it is newer than **8 days** (margin over the mailbox's 7-day TTL, which is what actually bounds
legitimate redelivery) **or** among the newest 500 — in `RatchetDao.pruneSeen` (deletes only rows
that are *both* old and surplus; no schema change, the table already had `seenAt` indexed).
**Testing it surfaced a production bug**: `markSeen` runs once per received message and the prune
carries an `ORDER BY seenAt DESC LIMIT 500`, so a 600-message burst (a chunked file) **killed the
test process on the TECNO** — a cost the user was paying per message. It now prunes **one in 64**
inserts (`RoomRatchetStore.PRUNE_EVERY`), which changes nothing about what is kept (the window is
still "8 days or newest 500"; the table just runs up to 64 rows over the cap). Verified by
`RatchetSeenPruneSqlTest`, a **JVM** test that runs the *same string* as the `@Query`
(`RatchetDao.PRUNE_SEEN_SQL`) against sqlite-jdbc in 0.6 s. It started as an instrumented test and
verifying four lines of SQL cost two runs and hours of wall clock: the first died because the
phone dropped off USB — Gradle waited 1h 21m and reported `FAILED` with an **empty** message, the
real cause (`device not found`) buried in `system-err` — and the second killed the process on the
device. **Rule of thumb earned: if the logic is SQL, test it where it can be repeated**; and (b) **the lineage rule lost
messages silently** after a reinstall: the peer who hasn't noticed keeps writing in the old
lineage and everything he sends is dropped (and acked) until the reinstalled side writes.
(b) was fixed the same day with `ChatService.rehook`: the receiver that *fails* to open a
ratchet-looking envelope knows the other side is behind, so it sends the `V` capability envelope
back — reusing an envelope older clients already ignore — **launched off the mailbox path** (that
path is synchronous; the ack waits on `onReceived` returning) and capped at one per contact every
5 minutes, since any contact could feed garbage on purpose. The message that triggered it is
still lost; the window shrinks from "until the other person writes" to one message. **Test-harness
gotcha worth keeping**: work launched into `runTest`'s `backgroundScope` did **not** run under
`advanceUntilIdle()` here — three wrong hypotheses went by before measuring it with a throwaway
probe instead of reasoning about it; those tests now inject a
`CoroutineScope(Dispatchers.Unconfined)` and put the service's own diagnostics log in the failure
message, which is what finally distinguished "not called" from "called and failed".

**The size no longer says what it is (11 Sep 2026, protocol v3).** Fase 2.3 of the privacy plan:
the plaintext is now **padded into bands** inside the encryption (`Padding`, `DISENO-ratchet.md`
§1.10). What it fixes: the node never sees content but always saw **how many bytes**, and that
alone separated a read receipt (~60 B) from a capability announcement (~4 B) from a short "ok" —
i.e. the *structure* of the conversation, who read what and when, legible without decrypting
anything. All of those now measure 160 bytes. Bands are **160 B up to 4 KiB** (Signal's grain,
and for the same reason: that is where control traffic lives) and **1 KiB up to 64 KiB** (covers
the inline photo ≤58 KiB and the 48 KiB file chunk at <2% overhead); **above 64 KiB nothing is
padded**, deliberately — nothing legitimate goes there (the mailbox refuses larger blobs) and the
only thing that can is a huge direct text, where the receiver cuts at 1 MiB, so padding would
risk crossing that cap to hide nothing. Three placement decisions are what make it cheap:
(a) **inside the ratchet, not the envelope**, so one decision covers every type (receipt, hello,
call signal, file meta and chunks, text, photo) — the seven send paths already funnelled through
`seal`/`sealAndPersist` from fase 6, so none of them changed; (b) **the marker is bit 0 of the
header flags**, a byte that was already reserved *and already the AAD*, so it costs nothing and
is authenticated for free — turning it on in transit would eat the message's tail, turning it off
would deliver padding as content, and **both break the AEAD** (there's a test); (c) format
`texto ‖ 0x80 ‖ 0x00…`, Signal's scheme, chosen for its reason too: no explicit length field,
which would be one more thing in the clear. It survives content that ends in zeros (its own stay
*before* the 0x80) and content ending in 0x80 itself.

**The lesson from this one is the version gate, which came within one line of a silent security
regression.** Padding needs the peer to know how to strip it, so it needs a new version —
`PROTOCOL_VERSION = 3`. But `usesRatchet` and the negotiated call key compared
`peerProtocol >= PROTOCOL_VERSION`, so bumping that constant would have **switched the ratchet and
the per-call key negotiation off for every contact that announced 2**, falling back to the static
key: a security regression caused by adding a privacy feature, and invisible, because the v1 path
works fine. Hence a **per-capability minimum** (`RATCHET_MIN_PROTOCOL = 2`,
`PADDING_MIN_PROTOCOL = 3`) with `PROTOCOL_VERSION` now meaning only *what we announce*. **Rule: a
new protocol version is not the threshold of anything — each capability owns its own.** What
padding does **not** fix, said plainly in `security-model.md` §4: a chunked file is still
recognizable (48 KiB padded to a 1 KiB band is still 48 KiB, and a burst still looks like a file)
and a photo still differs from a text; hiding that needs cover traffic and batching, which do not
exist. Covered by `PaddingTest` (8: band edges, content that mimics padding, bounded overhead,
and that a padded chunk **still fits** the mailbox's 64 KiB blob) and `RatchetPaddingTest` (6: the
bit across **both** decrypt paths — the normal one and `openOld` for a retired epoch, which is
separate code — padded and unpadded mixed in one session, and tampering with the bit), plus
`RatchetPropertyTest` now **drawing padding per message**, so the chaos covers it where it can
actually break: out-of-order delivery, duplicates, retired epochs and state loss. JVM suite
**237 tests, 0 failures**. Also corrected while in there: `DISENO-ratchet.md` §1.7 documented an
86-byte header as 70 bytes and put `next_pub` at the wrong offset — the real overhead is 102
bytes per message (header + GCM tag) against v1's 28. **Verified live on the TECNO** right after
installing: the diagnostics log `03:01:57 ↔ protocolo v3 anunciado a 2 contacto(s)` — the
re-announcement fires by itself on a version bump (`announcedProtocol` 2 < 3) and only once —
alongside `DHT: conectado`, `relay: OK`, rendezvous to both contacts and `wake activo`, i.e. the
bump broke nothing. Note **no real contact is padded yet**: `pads()` needs the peer to announce 3,
so padding only engages when the second phone updates — same shape as the ratchet rollout.

**Post-quantum: designed and measured, deliberately not built (11 Sep 2026).**
[docs/DISENO-postcuantico.md](docs/DISENO-postcuantico.md) closes fase 3.2 of the privacy plan as
a *reviewable document with no code*, because the plan's own §3.1 asks for an external protocol
review **before** touching post-quantum and that does not depend on us. The threat is concrete
here and worse than elsewhere: **the PeerID *is* the public key**, `S = X25519(identity, PeerID)`
is a pure function of two long-lived identities, epoch 0 derives from `S` and every later epoch
chains from it with the same curve — so a conversation recorded today is decryptable end to end by
a future quantum adversary without stealing a single device. Measured (Go 1.26.4 `crypto/mlkem`,
JDK 25 `SunJCE`): ML-KEM-768 is **1184 B** of encapsulation key + **1088 B** of ciphertext, and
costs **40–60 µs** — the same order as X25519. **So CPU is a non-issue and size is the entire
problem**: at 2272 B per message a read receipt goes 162 → 2434 B, **×15**, and receipts are not a
rare case (they are what advances epochs just by opening a chat). That kills the plan's original
"re-encapsulate per epoch" wording. The design instead is a **slow PQ ratchet decoupled from the
epoch ratchet**, resting on a property the ratchet already has: the root *chains*
(`salt = RK(e-1)`), so **one successful PQ injection protects everything after it, forever** —
enter early, refresh every ~20 epochs, 2272 B per round instead of per message. Hybrid is
**concatenation, never replacement** (`ikm = X25519(…) ‖ pq`), so a broken ML-KEM leaves exactly
today's security. Feasibility checked rather than assumed: the JDK has ML-KEM-768 natively so JVM
tests keep working (`JdkKem` mirroring `JdkCurve25519`), the **public key is portable** between Go
and the JDK as raw 1184 B plus a fixed 22-byte SPKI prefix (verified both ways), and the **private
key is not** (Go gives a 64 B seed, the JDK a 2400 B expanded key) — which turned out not to
matter, because the ratchet state never travels: it is written and read by the same implementation
on the same device, so the private half stays opaque exactly like `Curve25519.KeyPair` today. Two
gaps stated plainly in the doc: **epoch 0 stays classical** (Signal *does* cover the initial
agreement via PQXDH, because it has a prekey server and we deliberately don't), and
**authentication does not become post-quantum** (that needs ML-DSA and a new PeerID format; Signal
lacks it too). The uncomfortable lesson that shapes its phase 1: **being hybrid hides bugs** — if
ML-KEM were broken, or one AAR ABI shipped garbage, the app would work perfectly and be exactly as
secure as today, with nothing failing and nothing warning, so the property you think you bought
simply wouldn't exist. Hence a FIPS 203 known-answer test is **not optional**; it is the only thing
separating "hybrid" from "classical with 2 KB of expensive padding".

**And its phases 1–2 are built (11 Sep 2026), deliberately: they encode no protocol decision.**
Only the primitive and its vector, so they prejudge nothing the design's §7 leaves open. `Kem` in
`:core` (interface, because **Android has ML-KEM at no API level** — X25519 at least arrives at
33), `BridgeKem` over Go `crypto/mlkem` for the device, `JdkKem` over JDK 25's `SunJCE` for tests,
bound in `SignalingModule` (nothing injects it yet; the consumer is fase 4). JVM suite **246
tests, 0 failures** (`KemTest` 9) plus 4 Go tests, AAR regenerated and re-verified: the three
`kem*` functions are in the generated API and all four ABIs still link at `0x4000`. Four things
worth keeping: (a) **the KAT turned out better than designed** — it is a *cross-implementation*
vector (`native-bridge/libp2p/testdata/mlkem-kat.txt`): the ciphertext was produced by the **JDK**
encapsulating against the raw key **Go** derives from a fixed seed, and the Go test checks Go
recovers the same secret, so if the wire format ever stops matching between the two
implementations the test fails — which is exactly the claim the whole design rests on; (b) **the
unit tests were not running on the JDK everyone assumed**: `KemTest` failed wholesale with
`NoSuchAlgorithmException: ML-KEM-768 KeyPairGenerator not available`, which reads as "this JDK
lacks it", and a throwaway probe showed the test task was on an **autodetected Temurin 21** even
though Gradle's own launcher is 25 — **rule: when an algorithm "doesn't exist", first check which
JVM you are looking at**; (c) fixing that needs `serviceOf<JavaToolchainService>()`, because an
**Android library module under AGP 9 does not apply the `java` plugin**, so
`extensions.getByType<JavaToolchainService>()` dies with "Currently registered extension types:
[ExtraPropertiesExtension]"; (d) **ML-KEM is implicit-rejection** and that is pinned on both sides
on purpose — a tampered ciphertext yields a *different* secret, never an error, so wrapping
`decapsulate` in a `runCatching` validates nothing.

**A crash the ratchet work surfaced (9 Sep 2026): Krypta started once and never again.**
`System.loadLibrary("sqlcipher")` sat *inside* `DatabaseEncryption.encryptInPlace`, **after its
early return**. On the launch that converted the plaintext DB it loaded; on every launch after
that — DB already encrypted, early return — it did not, and Room died opening the database with
`UnsatisfiedLinkError: No implementation found for … nativeOpen`. `net.zetetic:sqlcipher-android`
does not self-load. The bug is invisible to a verification done right after the conversion, which
is exactly how the SQLCipher change was checked, and it had left the author's phone unable to open
the app. Fixed **by construction** rather than by adding a call: a new `SqlCipher` object in
`:data/crypto` whose `openHelperFactory(passphrase)` loads before building the factory, and that
is now the only way `DatabaseModule` gets one. Regression test `SqlCipherTest` (instrumented,
`:data`, so it never touches the app) reproduces the *second* launch — it was checked to fail with
the real `UnsatisfiedLinkError` against the pre-fix code — and the app was re-verified live on the
TECNO: it launches, the conversation list renders with both contacts and their decrypted previews,
and the status reads "conectado".

**Anyone who knows your PeerID can get your public IP (verified 10 Sep 2026).** Two probes in
`native-bridge/libp2p/ip_leak_probe_test.go`, run from an ephemeral identity whose only advantage
is knowing the nodes (they ship in the APK) and the victim's PeerID — which is not a secret:
`TestIPLeakAgainstLiveNode` asks a node `FindPeer(<peerID>)` and it hands over the phone's
addresses (kad-dht's `handleFindPeer` returns peerstore addrs of any connected peer, unfiltered);
`TestIPLeakViaRelayDial` then dials the phone through one of those `/p2p-circuit` addrs — **the
connection is accepted** (there is no `ConnectionGater`; `ChatService.onReceived`'s unknown-peer
drop sits a layer above and is too late) and libp2p **starts hole punching on its own** for any
inbound relayed connection, handing a stranger `/ip4/<phone's public IP>/udp/<port>/quic-v1` in
1.7 s. Contributing factors: `circuitAddrsFactory` **appends** relay addrs without filtering any
of the host's own, and mDNS is always started. Also corrected the same day: `security-model.md` §5
claimed a DHT observer "cannot know who your contacts are" — false, both sides of a pair advertise
the **same** rendezvous key and phones are DHT clients, so the infra nodes hold the daily pair
graph (in memory) for every active pair, blind deposit or not.

**The relay-dial vector was closed the same day** with `native-bridge/libp2p/gater.go`: a
`ConnectionGater` where **outbound is never filtered** (we must be able to dial nodes and
contacts) and **inbound only passes if the PeerID is on a list** the app fills with its
non-blocked contacts plus the infra nodes — `ChatService.pushAllowedPeers`, called from `start()`
and from `announceAndFind` every WAN cycle, so adds/removes/blocks are picked up with no extra
plumbing (blocked contacts are excluded, so they can't harvest the IP either). It cuts at
`InterceptSecured`, i.e. as soon as the handshake reveals who is calling and **before** a
connection exists, so no identify and no hole punching. Wired through `ISignalingService`
(default no-op body so test doubles keep compiling) and exposed for diagnostics as
`filtro de conexiones: N permitido(s) · permitidos=N entrantes=N rechazadas=N`. Verified live on
the TECNO: 4 allowed (2 contacts + 2 nodes), probe now reports *"el filtro cortó al extraño"*,
and no regression (`relay: OK`, rendezvous announcing, both nodes still seeing the phone). Go
tests `TestGater*` include the real shape of the attack — a stranger dialing **through the
relay** — and read the gater's own counters so a failure says which of three things happened
(never consulted / consulted but allowed / list empty = open). Two lessons worth keeping: **a
live probe that judges by its own `Connect` result lies** — the dialer can see success a moment
before the far side closes, which made the first post-fix run look like the leak was still open;
and kad-dht's `PublicQueryFilter` drops peers whose addresses are **all** relay addrs, which is
why `FindPeer` answers `routing: not found` while the phone is on cellular. **mDNS is opt-in since the same day**: it used to start always and announce the PeerID and LAN
address to the whole WiFi (a stable identifier, visible to anyone sharing a café/office network),
while Krypta's real discovery is WAN. The pref (`lan_discovery` in `krypta_settings`, same pattern
as the bootstrap) is toggled from Ajustes → "Red local" and takes effect **immediately in both
directions**: `StartMdns` now stores the service on the Go `Node` (it was a local variable, so it
could never be stopped) and there is `StopMdns`; the Kotlin side also **releases the
`MulticastLock`**, which until now stayed held for the life of the process. Verified on the TECNO:
switch off on a fresh start, toggling logs `descubrimiento LAN activado` / `desactivado`, and WAN
is unaffected. **Still open from §5.1**: the node hands out phone addresses via `FindPeer` — and
note the obvious fix does **not** work: kad-dht applies the same `AddressFilter` to provider
records (`handlers.go:325`), i.e. to the rendezvous, so filtering there would leave contacts
unable to find each other; separating the two needs a kad-dht patch, and the no-patch alternative
(never publish public direct addrs, everything via relay) depends on DCUtR, which is the NAT gate
nobody has measured. Also open: LAN addrs are still advertised, and there is no relay-only mode
(contacts see the IP by design).

**The node's log was keeping user identifiers (found 10 Sep 2026).** The `/krypta/msg` handler in
`infra/node/main.go` printed the sender's PeerID and ciphertext of every direct message, and on the
VPS stdout lands in a **persistent** journal *and* — through rsyslog — `/var/log/syslog`: 12 such
lines were on disk since 7 Aug, contradicting the privacy policy's "no record is kept". Setting
journald to volatile would not have fixed it (rsyslog). Fixed at the source: `msgHandler` writes
nothing unless the new `-debugmsg` flag is passed (local test nodes only); pinned by Go
`TestMsgHandlerNoRegistraIdentificadores` plus a debug-mode twin so the first can't pass by a broken
capture. **Rule: a node log line never carries PeerIDs, IPs or mailbox labels.** **Live on the VPS
since 10 Sep** (redeployed, same PeerID, probes green) and its `/var/log/syslog*` purged, with a
`HUP` to rsyslog so it reopens the rewritten file. Its **journal was deliberately left to rotate**
rather than vacuumed (that would also erase SSH/system logs), and with the 30-day retention set the same day
the old lines age out around **10 Oct 2026**. The Mac and Windows nodes were already off by then
(around 8 Sep), and the author confirmed on 22 Sep that their `node.key`, mailbox dirs and the
Mac's `~/krypta/node.log` were wiped. The operational-trust roadmap this
came out of is in `security-model.md` §10.

---

## 2. Confianza, revisiones y operación (12 sep – 11 oct 2026)

**Privacy/trust roadmap:** what is still missing for Krypta's bet to be *true and checkable* —
metadata (the DHT pair graph, blind deposit, padding, the IP), external crypto review and
post-quantum, transparency (open source, reproducible builds, operator page), identity rotation,
and the product gaps — is ordered in
[docs/PLAN-privacidad-y-confianza.md](docs/PLAN-privacidad-y-confianza.md) (10 Sep 2026). It came
out of verifying an external Signal comparison against the code; the comparison itself is
deliberately not versioned here (circumstantial, others will follow) — the plan is. A **second
comparison was reviewed on 12 Sep 2026** the same way, with conclusions (errors on both sides, what
it misses, proposed plan changes) in
[docs/REVISION-comparacion-signal-2026-09-12.md](docs/REVISION-comparacion-signal-2026-09-12.md).
Two things came out of it the same day. **(a) Blind deposit is ON, per contact**: it had been
waiting for "the receive-capable version to be out there" as a global flag, but the git history
shows blind *receive* (9 Sep, `63222d1`) landed **before** the `V` capability announce (10 Sep,
`afb576a`), so any contact announcing protocol ≥ 2 already fetches by label — `outboxLabel` now
gates on `peerProtocol >= BLIND_MIN_PROTOCOL` (= 2), same shape as the ratchet/padding gates, and
`BLIND_DEPOSIT` stays as the global rollback switch. Both VPS were probed first
(`TestBlindMailboxAgainstLiveNode`). The two-phone check is PRUEBAS-PENDIENTES §16.10. **(b) A
finding about epoch 0**: a test meant to pin "after the capability exchange the first user message
already has PFS" showed it does **not** — each side creates its session with its local clock as
lineage, the receiver creates it later (higher lineage), opens the peer's hello via `openOld`
without adopting the lower lineage, and its first message goes out in epoch 0; only the peer's
first reply moves both. The obvious fix (a session that has encrypted nothing adopts the lower
lineage) was **killed by `RatchetPropertyTest` on its first run** (seed 102): after a reinstall the
session is also "virgin", and adopting an old lineage reuses `(lineage, epoch, N)` triples this
identity already spent — lineages must be monotonic per identity, so it was reverted. Today the
first message's PFS **depends on the clocks** (receiver's clock behind → adopts → epoch 1); the
real fix (receiver answers with a control envelope) is written down in `DISENO-ratchet.md` §1.8.4
and deliberately not built before the external review. Pinned by two `ChatService` tests (one per
clock case, deterministic by seeding A's lineage) and one `RatchetTest`. **(c) `ParserFuzzTest`**:
seeded mutation fuzzing (no new deps, runs in every `testDebugUnitTest`) of everything that parses
outside bytes — `MessageEnvelope.decode`, `Ratchet.decrypt`/`Header.decode`, `Padding.strip`,
`RatchetState.decode`, `IdentityBackup.decode` — each against its **contract** (which exception
types are allowed, mutated envelopes never open, state untouched). It found a real one in
`RatchetState.decode`, and not the expected one: the per-blob bounds check `pos + n <= bytes.size`
**overflows** with `n = 2³¹−1` (the sum goes negative and passes; `Arrays.copyOfRange` then computes
`to − from` = `n` → `new byte[2³¹−1]` → `OutOfMemoryError`). Fixed as `n <= bytes.size − pos`, and
the list counts were bounded by remaining bytes in the same pass (`List(n)` reserves `n` slots
before reading anything). Low severity — the blob lives inside SQLCipher and `stateFor` recovers —
but an eyeball review had passed that line. Go readers were already bounded before allocating.

**Security contact (12 Sep 2026):** [SECURITY.md](SECURITY.md) (Spanish + English) —
`info@4000msnm.com` (PGP key since 22 Sep 2026: [pgp-key.asc](pgp-key.asc), fingerprint
`A2E4 6557 81A7 6D9C 6D32  F668 6775 D859 A5A1 23A8`, Ed25519 + cv25519 subkey, expires 21 Sep 2028 — renew
before then; private key + revocation cert in `~/keystores/krypta/krypta-security-pgp-*`; also in
`security.txt` as `Encryption:`), the same address as the privacy policy; ack within 7 days, coordinated
disclosure at 90 days, no bounty, no load testing against the public nodes. The public copy is
`security.txt` (RFC 9116), source `infra/node/security.txt`, served at
`https://krypta-{sp,dal}.neto.chat/.well-known/security.txt` by Caddy (`deploy-caddy.sh` now copies it
and routes only that path to `file_server`; everything else still reverse-proxies to the node's ws).
Deployed to both VPS the same day and verified: HTTP 200 `text/plain`, libp2p over `wss/443` and
`tcp/4001` still green (`check-nodes.sh`), and the curl's source IP absent from Caddy's journal and
syslog. **`Expires: 2027-09-01`** — renew the field and re-run `deploy-caddy.sh` on both VPS before
then. **The GitHub repo (`dasilvabalautaro/Krypta`) is public since 12 Sep 2026**, so `SECURITY.md`
is public too — and so is the whole git history, which was scanned for secrets and personal data
the same day (see `docs/REVISION-comparacion-signal-2026-09-12.md` §4.8).

**Node monitoring is actually running (12 Sep 2026).** `infra/node/chat.neto.krypta.check.plist`
had existed since 8 Sep but was **never loaded** — there was no monitoring at all. It is now loaded
on the dev Mac (every 15 min, log `/tmp/krypta-check.log`). Two fixes to `check-nodes.sh` first:
(a) **cost** — each probe was a `go test` relinking libp2p: measured 70 s wall / 84 s CPU per run,
~10 % of a core sustained; the probes are now compiled once to `$TMPDIR/krypta-check/probes.test`
(rebuilt only when a `.go`/`go.mod`/`go.sum` is newer), ~23 s / 1.2 s CPU; (b) **alerts on state
change only** (starts failing — naming the node —, what fails changes, recovers), state in
`~/Library/Caches/krypta-check.state` (`KRYPTA_CHECK_STATE` overrides it). Verified with a simulated
failure (closed local port) and recovery. **Real limit**: the Mac sleeps (`pmset sleep 1`) and
launchd runs nothing while asleep, so a night-time outage alerts only when the Mac wakes; a real
alert must come from off the Mac (e.g. each VPS checking the other) over a channel still to be chosen.
**Decided the same day: keep the Mac from sleeping** instead (check `pmset -g`, `sleep` must be `0`).
It proved itself immediately — the launchd run at 12:01 UTC caught Dallas down mid-redeploy. And it
exposed a bug: **only `--notify` (the unattended mode) may touch the state file**. A manual
single-node verification run seconds later overwrote the recorded outage with "all good" (0-byte
state at 12:01:49), so the next unattended run would never have announced the recovery; a manual
run with explicit nodes would also compare against the full-list signature. Fixed by guarding the
whole state block with `NOTIFY`.

**Mailbox fetch is rate-limited (12 Sep 2026, deployed to both VPS).** `handleGet`/`handleGetV2` had
no limit, so anyone could make a node list and read files at will (a v2 GET asks for up to 1024
labels). `infra/node/mailbox.go` now has a token bucket per stream PeerID (burst 60, one token per
5 s; v1 and v2 share it, since the client opens both per fetch) **plus a global bucket** (burst
2000, 200/s), because libp2p identities are free and a per-peer bucket alone doesn't stop someone
rotating them. Over the limit the node answers an **empty fetch that still follows the protocol**
(`{"done":true}` + reads the ack) — closing without reading the ack would make the client see a
write error and count the node as down; this way mail simply stays and comes out on the next fetch.
The deposit limiter was refactored onto the same helpers (`bucketFor`/`topUp`/`pruneMap`) with its
tests unchanged and green. Tests `TestRetirada*` (5) use **real streams**, so any protocol deviation
makes the `mbxGet`/`mbxGetV2` helpers abort; one of them first failed for a test-only reason (the
helper returns right after sending the ack, before the node deletes) and now waits for the delete.
Cost to know: the client does one fetch per wake notice, not coalesced, so during a chunked-file
burst some fetches come back empty and chunks arrive a few seconds later — delay, not loss. Built
with `go1.22.12` (`dist/krypta-node-linux-amd64`, sha256 `9126536c…`), suite green under Go 1.22
and 1.26, deployed São Paulo then Dallas; both hashes match, `check-nodes.sh` green over `tcp` and
`wss`, PeerIDs unchanged, no foreign PeerIDs in either journal. **Verification gotcha found
doing it:** after a node restart the phone reconnects over **QUIC** (`udp/4001/quic-v1`, learned via
identify even though `DEFAULT_BOOTSTRAP` only lists tcp/wss, and libp2p ranks QUIC first), and QUIC
uses an unconnected UDP socket, so `adb shell ss -tn` shows **no** connection to the VPS at all while
the app is perfectly connected. Confirmed with `tcpdump` on the VPS (UDP 4001 to the home IP). Don't
read "no sockets in `ss`" as "disconnected"; the diagnostics `relay:` line says the real transport.

**License, README and commit identity (12 Sep 2026).** Dual-licensed **MIT OR Apache-2.0** at the
user's option (`LICENSE-MIT`, "Krypta contributors"; `LICENSE-APACHE` is the canonical text from
apache.org, sha256 `cfc7749b…`), with a root `README.md` (Spanish + English summary) that states
the beta status, the unreviewed custom protocol and the metadata limits up front. Commits in this
repo now use `info@4000msnm.com` (`git config --local user.email`); the old personal address
remains in the existing history, which was deliberately not rewritten (see
`docs/REVISION-comparacion-signal-2026-09-12.md` §4.8). For GitHub to link new commits to the
account, that address has to be added to it.

**Identity rotation: designed, not built (12 Sep 2026).**
[docs/DISENO-rotacion-identidad.md](docs/DISENO-rotacion-identidad.md), reviewable and code-free like
the post-quantum one. The shape: an `M` envelope inside E2EE carrying a canonical text
(`krypta-rotation-v1`, old/new PeerID, `seq`, `ts`) signed by **both** the old key (authorizes) and
the new one (proves possession, so a key holder can't point contacts at a third party's PeerID); a
14-day grace period where the old key is kept only to fetch mail under the old **blind labels** (bearer
credentials, so no second host is needed), open late messages under the old `S` and re-send the
notice; receivers keep `Contact.id` as the local conversation id and swap `peerId` (network lookups
already go through `findByPeerId`; only `addContact` assumes `id == PeerID`), drop verification
(recommended), forget the ratchet session and answer with a control envelope to leave epoch 0.
**Fork detection** (two valid rotations of the same key → conversation frozen as "disputed") and
revocation without successor are part of it. Stated plainly: it does not help if the key is lost, and
against a thief it only helps if both notices reach the contact. Phases 1–3 don't touch the wire;
4–5 wait for PRUEBAS-PENDIENTES §16 and the external review.

**Protocol review (14 Sep 2026).** An internal review of the ratchet and capability code against
its own design docs, done to address the "custom, days-old, unreviewed protocol" observation.
Findings, and the plan for the external review and the formal model:
[docs/REVISION-protocolo-2026-09-14.md](docs/REVISION-protocolo-2026-09-14.md). The **normative
spec** (bytes, derivations, rules, numbered properties P1–P15, known weaknesses W-1–W-16, questions
for a reviewer) is [docs/ESPECIFICACION-protocolo.md](docs/ESPECIFICACION-protocolo.md). **Keep the
spec in sync with the code in the same change**: if they disagree, the code wins and the spec is
wrong. Since 11 Oct 2026 there is an English translation,
[docs/ESPECIFICACION-protocolo.en.md](docs/ESPECIFICACION-protocolo.en.md), for paid reviewers:
**mirror every spec change there in the same commit**. Every finding was reproduced by a test that
failed before its fix.

- **H-0, critical.** `RatchetSessions` had no per-conversation exclusion, and `load` suspends
  (Room), so two concurrent operations on one conversation started from the same state: 8
  concurrent sends all came out as `(L, 0, 1)`, i.e. the same AES-GCM key **and nonce**, and a
  receive crossing a send rolled `sendN` back. Real triggers: the read receipt on chat open while
  the mailbox delivers, a text during a chunked file, call signals, launched rehooks. Fixed with a
  `Mutex` per conversation around send, receive (dedup included) and forget. Nothing inside awaits
  another ratchet operation; reactions are launched. **Test gotcha:** the first concurrency test
  *passed* because it yielded **before** reading. The window is between read and save, so the fake
  store must read, then `yield()`. `RatchetPropertyTest` is sequential and could never see this.
- **H-1, high.** After deleting and re-adding a contact, or importing a `.krbk` (neither
  `peerProtocol` nor the ratchet session survive, and `.krbk` doesn't carry them), the side that
  lost them believed the peer spoke v1. The peer announces once per version and never repeated it,
  and the rehook was gated on `usesRatchet`, so **every ratchet message from the peer was dropped
  and acked, forever** (PRUEBAS §16.5 would have failed on-device). Fixed with no incompatible wire
  change:
  - `V\n<version>\n<the version I have recorded for you>`; older parsers read line 1 only;
  - `onHello` re-announces **over the static key** to whoever has us recorded below what we
    already announced;
  - crossing into v2 sends a first ratchet envelope, so the peer adopts our lineage;
  - a rehook to a contact recorded < 2 that writes ratchet sends a static `V`;
  - `addContact` kicks the WAN.

  Both ends need this build.
- **H-2 and H-3.** `peerProtocol` could go **down**:
  - from stale contact copies written via `@Insert(REPLACE)`: `setVerified`/`setBlocked` from UI
    state, the `announceCapabilities` snapshot, `addContact`, `.krbk` import;
  - from a forged `V` with a lower version (an S-holder gets a silent, permanent downgrade to v1,
    i.e. passive reading).

  Now it never decreases. `ContactDao.UPSERT_SQL` is a single `INSERT OR REPLACE` taking
  `MAX(new, (SELECT …))`, plus `RAISE_PEER_PROTOCOL_SQL`; the contract lives on
  `ContactRepository.upsert`, with a default `raisePeerProtocol` for test doubles. `learnFromRatchet`
  raises it from authenticated traffic (a v2 envelope that opens → ≥ 2, padded → ≥ 3), which heals
  pairs already hit. `ContactUpsertSqlTest` runs the same SQL strings on the JVM. **No schema
  change: the DB stays v9.**
- **H-4 and H-5, not fixed on purpose.** They are lineage and auth-level design questions and wait
  for the external review. An S-holder hijacks a session with one epoch-0 envelope carrying a huge
  forged lineage, with no way back (pinned in `RatchetTest`). Sender authentication is S-level,
  which includes KCI through blind-deposit labels.
- **H-6.** Re-adding a blocked contact unblocked it. Fixed.

Also, `HkdfTest` pins the only hand-written primitive to the RFC 5869 vectors (recomputed with
Python's standard library first). JVM suite **279, 0 failures**. DISENO-ratchet §8.6 ("no external
review sought") is **reverted**: no more protocol changes (lineage, post-quantum, rotation) until
the review. Installed on the TECNO: it launches, lists conversations with decrypted previews and
shows "conectado". The contact write path (new SQL) and the announcement exchange were not
exercised on-device; they need the second phone (PRUEBAS §16.11). The author confirmed the
on-device verification the same day. **The external review was requested on 22 Sep 2026** through the OTF
Security Lab form (request **#23596**),
with the texts in [docs/SOLICITUD-revision-externa.md](docs/SOLICITUD-revision-externa.md), against
the commit tagged `revision-externa-1`. That tag never moves. **OTF dismissed it** (known 11 Oct
2026): not on technical grounds, but for lacking a substantive user base, community buy-in and a
clear focus on users in repressive contexts. Re-applying unchanged would fail the same way.
**NLnet (Restack) application (re-evaluated 27 Oct 2026)**: Initially paused on 11 Oct due to
questions on AI transparency in commit logs. However, following NLnet's publication of their
**Generative AI Policy v2.0** (20 Oct 2026) — which explicitly endorses machine-readable per-commit
disclosure (`Co-Authored-By`) as a project hygiene best practice — the proposal was formalized and
submitted for the Restack Fund. The grant request strictly funds human engineering effort,
protocol standardization, and formal security review remediation, with zero AI costs claimed. The
wire-format freeze (REVISION §5.4) now **ends on 30 Nov 2026**: if a review is contracted it holds
until the report; if not, tag `revision-externa-2` on the last commit with the current format, fix
H-4 (Tamarin M2 first), and say plainly it shipped without external review. **The English spec is a
translation**: every change to `ESPECIFICACION-protocolo.md` must be mirrored there in the same
change (code wins over both). Play status (11 Oct
2026): in its final verification before production.

**Binaries for the review (14 Sep 2026).**

- **Built from the tag.** The AAR and the arm64 debug APK were rebuilt from a **clean clone** of
  the tag and published in the GitHub release `revision-externa-1` (a prerelease; GitHub's own
  asset digests match the local sha256). `gh` is logged in as `dasilvabalautaro`, with the token
  in the keyring. Hashes: AAR
  `4b7dcd51…49b4`, APK `a30ab852…76ea`. That AAR replaced the local one; the previous one
  (`c1b4f1eb…`) had been built 3 minutes before the last edit to `conn_prune.go`, so nobody could
  say which source it came from. That APK is on the TECNO.
- **`build-aar.sh` failed on a fresh clone**, which the rebuild exposed. `native-bridge/libs/`
  holds only ignored files, so a fresh clone doesn't have it, and gomobile died *after* compiling
  all four ABIs. Fixed with `mkdir -p ../libs`.
- **That tag's binaries are not reproducible.** Their `libgojni.so` embeds local paths and no
  commit id, and they were built with NDK 25.2. Fixed from commit `8d02875` (see the Native Go
  bridge section).
- **The TECNO now runs an APK built from a clone of `8d02875`** (APK `c2e3f5fc…c463`).
- **The APK's `libgojni.so` is `llvm-strip --strip-unneeded` applied to the AAR's.** Same bytes
  (`c7eac43b…`), with either NDK, because AGP strips native libs when packaging. So the native
  library inside an APK can be tied byte for byte to a reproducible AAR. The rest of the APK (dex,
  resources, signature) is not reproducible yet.
- **`gh` is not installable via Homebrew on this Mac.** macOS 26 on Intel is Tier 3: there is no
  bottle, and building from source would upgrade Homebrew's Go, the one that builds the AAR. The
  official binary, checksum-verified, lives in `~/.local/bin/gh`, which is not on `PATH`.

**Independent dynamic check (15 Sep 2026).** A dynamic verification of `a97cbab`, run on an isolated
copy with temporary tests (report not versioned), raised W-8 (call
frames replayable) and C-001 (a future-dated invite rings). Both were first checked read-only against
the code and the plan agreed with the author. Outcome in
[docs/REVISION-protocolo-2026-09-14.md](docs/REVISION-protocolo-2026-09-14.md) H-7 and §8.

- **H-7 (low), fixed. No wire or schema change, so `revision-externa-1` stays valid.**
  - **The bug:** on the v1 path nothing dedups envelopes, so a node could replay a call invite. It
    rang again after reject or hangup, re-sent `busy`, and each stale redelivery added another
    "📞 Llamada perdida" row plus a notification, because `recordMissedCall` used a random UUID.
  - **The fix:**
    - `CallService` handles an invite once per `(contact, callId)`: in RAM, 256 entries, remembered
      for 45 s + 10 min, which is the whole window in which one invite can ring;
    - invites dated more than 10 min ahead are rejected (`INVITE_FUTURE_MS`), recorded as missed and
      logged;
    - `recordMissedCall(contact, callId)` uses `ChatService.missedCallId` (SHA-256 of the domain,
      contact and `callId`) and skips both save and notify when the row exists. `save` is an upsert
      and would re-mark the row unread.
  - **The report's symmetric ±45 s window was deliberately not used:** a receiver whose clock is
    behind would lose every call.
  - **Tests:** 7 new in `CallServiceTest`; the 6 reproducers were checked to fail first. 2 more in
    `ChatServiceTest`. JVM suite **288, 0 failures**.
- **W-8 was verified at the transport, not fixed.** A per-frame counter would change the wire format,
  so it waits for the review.
  - `TestTransporteRechazaBytesManipulados`: a TCP proxy that duplicates, reorders or reflects bytes
    gets `tls: bad record MAC`, the connection dies and nothing is delivered twice. A control case
    delivers normally.
  - `TestRelayNoVeLoQueViajaPorElCircuito`: a relay with a spying TLS sees neither the frame nor a
    protocol negotiated inside the circuit. Controls prove it does see what travels under its own TLS.
  - `TestRelayMessagingLocal` now checks that the circuit session authenticates the far peer, not
    the relay.
- **Two go-libp2p v0.48 facts that cost a wrong test each:**
  - **A relayed conn's `ConnState().Security` is empty even though it is encrypted.** The circuit
    client wraps the upgraded conn in a `capableConn` whose `ConnState()` returns only the transport
    (`circuitv2/client/conn.go:160`). Never use it to judge whether a relayed conn is secure; the app
    cannot check this at runtime.
  - **identify tells the relay each phone's protocol list** (e.g. `/krypta/call/1.0.0`), which looked
    like a circuit leak. The in-circuit probe uses a nonce protocol matched by prefix.
  - Also, by inspection, its QUIC transport does not use 0-RTT.
- **Installed on the TECNO:** cold start, "conectado". **Pending:** PRUEBAS-PENDIENTES §17 (two
  phones) and the port to Nyx.

**Independent design review (15 Sep 2026).** A crypto design review of `a97cbab`, checked against
`fe21111` (report not versioned; the evidence files it cites were not provided). It found nothing undeclared. Evaluation in
[docs/REVISION-protocolo-2026-09-14.md](docs/REVISION-protocolo-2026-09-14.md) §9. The author took
these decisions, and no production code changed:

- **README no longer presents forward secrecy as a guarantee.** It is deployed, but epoch 0 lacks it,
  only a normal conversation was tested on two phones, and it is unreviewed. The review was right that
  declared limitations must not read as proven properties.
- **W-6 is rewritten with its real effect, which is availability, not key reuse.** Pinned by
  `RatchetTest` → `tras perder el estado con el reloj atrasado un sentido queda roto y no se arregla
  solo`.
  - If B loses state while its clock is behind the pair's current lineage, B's new lineage is lower.
  - B→A arrives, via `openOld`, but stays in epoch 0 forever.
  - A→B is lost: it is in epoch > 0 of the current lineage.
  - Fixing the clock does not help, because the lineage is fixed at session creation. Only a new
    lineage from A does (delete and re-add).
  - Key reuse would need a lineage created in the same millisecond as an earlier one.
  - A durable monotonic lineage is not done now. It touches the frozen lineage rule, would not cover a
    `.krbk` import unless the last lineage traveled in the backup, and the H-4 redesign may absorb it.
- **KCI resistance is not claimed**, and neither is deniability (spec W-3, §15.4; security-model
  §9.11). Unsigned envelopes are deniable in practice. security-model used to say "no deniability by
  design", which contradicted H-5.
- **H-7's residual is accepted and declared as W-14.** A replayed invite can ring once more if the app
  restarts within 10 min 45 s. Persisting that memory was rejected:
  - in SharedPreferences, it would leave call metadata outside SQLCipher;
  - reusing `ratchet_seen` would touch a component under review;
  - a new table would need a v10 migration.
- The user-facing effect of W-6 is security-model §9.13. The H-4 candidates analysis is deferred until
  the review starts.
- **W-6 in the in-app help and the manual** (same day).
  - `HelpContent`: the account-recovery answer now says to set automatic date and time before
    importing a `.krbk`.
  - A new "Problemas frecuentes" entry covers the symptom (after importing, one contact's messages
    stop arriving) and the fix: set automatic time, then delete and re-add that contact.
  - The fix is done **on the restored phone** on purpose. It has no history to lose, because
    `.krbk` carries no messages; deleting on the other side would wipe that person's chat.
  - The manual's §2.8 says the same.
- **Retest and H-5 pinned** (same day, REVISION §9.6).
  - The retest of H-4/H-5/W-6 on `f8d9a75` checked out: 289 JVM tests and the bridge's Go suite
    with `-race` pass.
  - H-5 was only declared. It is now pinned by `ChatServiceTest` → `con tu identidad robada te pueden
    escribir como cualquier contacto por el buzon ciego`. With real X25519 keys, the victim's private
    key plus the contact's PeerID give the same `S` as the contact. The forged envelope enters through
    the blind mailbox; it does not enter through the PeerID mailbox with an honest node; it does enter
    if the node lies about `from`.
- **Own hygiene bug, fixed the same day.** `fe21111` put raw NUL bytes in `CallService.kt` and
  `ChatService.kt`: the `(contact, callId)` separators were typed as escapes and the edit tool wrote
  the byte.
  - Behavior was unchanged, but macOS `grep` treated both files as binary and silently matched
    nothing. That matters because `ChatService.kt` is in the external review's scope.
  - Git never flagged it, because its binary check stops at 8000 bytes.
  - The bytes were replaced by the escape text. `el id de la fila de llamada perdida es el de la
    especificacion` recomputes the spec §8 id byte by byte.
- **Findings registry reviewed** (same day, REVISION §9.7). The review's findings log, verified up to
  `ebf2d43`, is faithful, but it still omits W-7, W-11 and W-9, leaves the DHT pair graph out of
  W-13, and repeats the W-8 overstatement. A response asking for those fixes, the concrete pinning
  tests as evidence, and the cost of the W-12/W-6 recommendations was handed to the reviewer.
- **REVISION §3 updated to 15 Sep.** It answers the "mature, audited, formally analyzed protocol"
  observation part by part. The verdict still stands: not mature, not officially audited, not
  formally analyzed.
  - The preparatory independent review is explicitly **not** the audit.
  - Turning the ratchet on before any review had a real cost: H-0 was live from 10 to 14 Sep.
  - 8 findings: 6 fixed with a reproducing test first. The 2 still open (H-4, H-5) are flaws of the
    composition, not of the primitives.
  - Counts across docs now read P1–P15 / W-1–W-14 (SECURITY.md, SOLICITUD, REVISION §5.2).

**The user-facing texts said less than the code did — and one thing more (18 Sep 2026).**
Verifying an external observation about metadata found the versioned security docs current
(`security-model.md` §5/§5.1/§6, `DISENO-buzon-ciego.md` §0/§5) and the **user-facing** texts
stale in both directions.

- **The one error in the unsafe direction: the privacy policy omitted the DHT pair graph.** Its
  §5 implied the node learns who talks to whom only through the mailbox or the relay. Both ends
  publish the **same** rendezvous key and the nodes are what store it, so the pair is known
  **even for conversations that go direct and never touch either**. The README already said this
  (it has since 12 Sep); the policy and the manual did not. The policy now says it in plain
  language, and mentions the **IP** for the first time — it did not appear anywhere in the
  document.
- **The rest understated protection**, which is the safe direction to be wrong in but still
  false: the policy described the mailbox as pre-blind-deposit ("identified by the recipient's
  PeerID"), when since 12 Sep a pair announcing protocol ≥ 2 deposits under an opaque label.
- **`MANUAL.md` claimed "metadatos mínimos"** and, in the comparison table against Signal's
  sealed sender, "Mínimos" — a word that does not survive the pair graph. Two more stale rows
  fixed there: the call key (negotiated since fase 7, `HKDF(k_caller ‖ k_callee, salt = S)`) and
  the payload cipher (ratchet since 10 Sep, written with the "protocolo propio, sin auditoría
  externa todavía" caveat, never as a guarantee).
- **In-app help** (`HelpContent`): the same two corrections; 560 chars, inside `HelpContentTest`'s
  40..600.

**Rule earned: the security docs being current is no evidence that the user-facing ones are.**
Different work updates them — a protocol change forces `security-model.md` and forces nothing
else. When what the node sees changes, check `docs/politica-privacidad.html`, `docs/MANUAL.md`
and `ui/HelpContent.kt` too.

`MANUAL.md` §3.2 said the identity lives in SharedPreferences; fixed 22 Sep 2026 (Keystore-wrapped
since 8 Sep), together with its §3.10/§5 Play checklists, which still listed the production
keystore, the AAB, blocking and the second node as missing. `PLAY-STORE.md` is the source of truth.

**A metadata fact that was never written down, found explaining the above (same day).** The blind
mailbox's live correlation (`DISENO-buzon-ciego.md` §4.2) was documented as a two-step join —
node sees A deposit under label `L`, then sees B ask for `L`. **The wake v2 gives it in one
step**: to subscribe, the client sends `{"v":2,"labels":[…]}` over a stream libp2p authenticates
like any other, so the node gets the subscriber's PeerID **and its entire label set** together
(`bridge.go` `StartWake`, `infra/node/wake.go` `handleV2`). It need not wait for any deposit: it
already knows how many active contacts that PeerID has, and each label later seen in a deposit
names one of them. Nothing changed in the code — this was always true and simply wasn't stated.
Written into `DISENO-buzon-ciego.md` §2.3/§4.2 (and its point 3 on presence) and
`security-model.md` §6.2. **Closing it needs phase 2 applied to the wake too, not just to the
deposit**, which §5 does not currently contemplate.

The framing that came out of explaining all this is now `PLAN-privacidad-y-confianza.md` **§2.0**:
the root is that the PeerID is address and identity at once, so one lever (ephemeral transport
identity, authentication a layer up) moves mailbox, wake and rendezvous — and it costs less than
it looks, because in the blind mailbox the authenticated transport identity **no longer buys any
security property** (v1's non-spoofable `from` is now the E2EE's job); all it still holds up is
anti-abuse. Only the relay is inherent, and only at one hop. **What makes it total today is the
deployment, not the protocol**: in a large DHT each pair's record lands near its key and the key
rotates daily, so no operator holds the whole graph; with two nodes both the author's, they all
land on the same two. So the highest return per unit of cost is **§4.5, an outside second
operator** — no wire change, no review needed — and not a crypto measure. Floor stated there
too: timing and volume stay visible, and a small user base is a small anonymity set.

**The operator is a company, and that changes nothing about the concentration (18 Sep 2026).**
The public docs said the two VPS are run by "una persona (el autor)". They are run by **4000MSNM
S.R.L.**, the company behind Krypta, and the Play developer account is an organization account in
its name. Corrected in `security-model.md` §6.4, `README.md` (both languages), `SECURITY.md` (both
languages), `politica-privacidad.html` (§5 names the operator; §12 now identifies a **responsable
del tratamiento**, which the policy lacked entirely), `PLAN-privacidad-y-confianza.md` §2.0 and
`PLAY-STORE.md`. **Written as a correction of *who*, never as a mitigation**: concentration depends
on how many independent actors there are, not on legal form, so every one of those places keeps
"un solo operador" next to the name. Two consequences worth keeping: `security-model.md` §10's
long-term item asked for "una entidad legal, para que no haya una sola persona a la que presionar"
— the entity now exists and **does not deliver that goal**, which needs operator diversity (§10.5),
so the item says so; and **who holds root, SSH keys and `node.key` is still undefined** — today
they are on the author's Mac (`~/keystores/krypta/`), and if ownership moved to the company, that
access and that backup should follow. If the registry spells the name differently, it is one
search-and-replace: the exact string `4000MSNM S.R.L.` was confirmed by the author, not read from
a document.

**Retrying a failed file resent a phantom (found 21 Sep 2026, fixed the same day).** The two-phone
test of 19–20 Sep delivered text, photos and read receipts, but **no file**, while both phones showed
the files as delivered. `ChatService.retry` (and, since 8 Sep, `retryFailed` every WAN cycle)
retransmitted the message **row**, and for a file that row is the local `D` descriptor
(name/size/path), not the file. Files picked with the file picker kept no copy, so there was nothing
else to resend. The sender went to SENT; the receiver persisted the `D` as a file bubble with no file
(not openable, no "toca para abrir"), and its `staging/` held the real, incomplete transfers.
This had been in the code since the initial commit, and the spec already said `D` "nunca se envía".

- **The sender now always keeps an encrypted copy** (`fileStore.saveSent`, `krypta_files/sent/`).
- **Retry resends meta + every chunk** with the same `fileId` from that copy. With no copy it throws
  "vuelve a adjuntarlo" and sends nothing. `retryFailed` launches file resends in `scope`, because
  they don't fit the 30 s step budget, guarded by an in-flight set.
- **Each piece gets 4 attempts** (2/5/15 s, `PIECE_RETRY_DELAYS_MS`) with the **same** ciphertext. One
  failed chunk among hundreds used to fail the whole file.
- **The receiver drops any incoming `D`.** Its path is sender-chosen and the UI would read it from
  the local store.

No wire-format change, so `revision-externa-1` stays valid. 5 new `ChatServiceTest` cases; JVM suite
**296, 0 failures**. On the TECNO it was installed as an update, and the app launched "conectado" with
its data intact. The two-phone retest is PRUEBAS-PENDIENTES §18, and **both phones need the 21 Sep
APK**, because an older sender still sends descriptors. Test gotcha, seen again: a job launched into
`backgroundScope` does not run under `advanceUntilIdle()` here; use `scopeInmediato()`.

**Internal crypto-design audit (11 Oct 2026).** After OTF dismissed the request and NLnet was
dropped, the author decided **not to pay** for an external review: Krypta runs **its own audits**,
published but never called independent or external (same team, AI on both sides, correlated blind
spots). The first one, on `9017e89`, is answered with a plan in
[docs/AUDITORIA-interna-2026-10-11.md](docs/AUDITORIA-interna-2026-10-11.md) (the auditor's own
report stays in `temp/`). Its new finding, **A-01 → W-15, high**: the ratchet keeps `RK(e)` and
derives both chains of epoch *e* from it at N = 0, so a stolen state re-opens everything sent and
received in the **current** epoch (an unanswered burst = the whole burst). **A-02 → W-16**: a
repeated lineage repeats key and nonce in epoch 0 (the precondition was already in W-6's last line,
but P3 didn't say what failing it means). Both reproduced from the spec, not from the code, in
`RatchetCompromisoTest` — they **pin the weakness**, so they must flip when fixed. Also: P3, P4,
P5, P7, P9 (first negotiation is opportunistic), P11 and P12 rescoped in both spec languages; call
key halves aren't length-checked and fall back to the static key silently (A-09); and
`PRAGMA secure_delete` was only set inside `MIGRATION_5_6`; since phase 1 it is set on every
connection (`DataModule.SecureDeleteCallback`; +21 % per write measured on the TECNO). Plan: phase 0
docs, phase 1 hardening with no wire change, phase 2 **protocol v4** (root KDF with three
independent outputs + epoch-0 chain bound to the sender's proposal), phase 3 lineage/auth redesign
after a Tamarin model. The wire-format freeze is lifted (no review will be contracted); the last v3
commit carries the tag `protocolo-v3` (`4100f5f`). **Phases 0–2 done the same day.** Phase 1:
call key halves must be exactly 32 bytes and a negotiating contact never falls back to the static
key (which also fixed two latent asymmetric-knowledge bugs that made calls silent); epoch-0 seen
digests are never pruned (`pinned`, **DB v10**); the verify dialog shows the effective protection
(`ChatService.protectionOf`); `secure_delete` on every connection. Phase 2: **protocol v4**
(`PROTOCOL_VERSION = 4`, own gate `KDF4_MIN_PROTOCOL = 4`, spec §5.10, `DISENO-ratchet.md` §1.12):
root KDF with three independent outputs and an epoch-0 chain bound to the sender's proposal,
switched on per pair by header flag bits 1 (proposal is v4) and 2 (epoch is v4), **v4 iff both
proposals of the epoch are**; `RatchetState` format 2 (format 1 still read). A proposal's v4 flag
is fixed when it is drawn — if it could change, each side would pick a different KDF. Mutation
checks proved the new tests bite (an AND→OR swap was *not* caught, correctly: it is still
symmetric). **Not yet tested between two phones** (PRUEBAS-PENDIENTES §19). Gotcha found doing it:
**macOS has no `timeout`**, so `timeout N cmd` fails instantly and leaves stale results that look
like a real run. **Formal models exist since the same day** ([docs/formal/](docs/formal/README.md)):
Tamarin 1.12.0 compiled from source with stack (no macOS x86_64 binary; ~4 GB in `~/.stack`, ~1 h),
Maude 3.5.1 behind a `MAUDE_LIB` wrapper in `~/.local/bin` (a plain symlink can't find
`prelude.maude`). **M1 finds W-15 by itself in v3 and verifies v4; M2 finds H-4** — the check that
they model what we think. `docs/formal/verificar.sh` asserts all 16 lemma outcomes (<1 min). Trap
worth remembering: a reveal rule that re-produces its own state fact makes Tamarin chain reveals
forever, so even trivial lemmas never terminate. **Lineage redesign implemented the same day** (author's choice of R1+R2+R3,
`DISENO-ratchet.md` §1.13, spec §5.7): **R1** adopt a higher lineage only if `≤ now + 10 min`
(kills the `Long.MAX_VALUE` lock); **R2 relay**, only with v4 contacts: an envelope that doesn't open
and whose *unauthenticated* header claims epoch ≥ 1 of a higher lineage, or of ours at a later epoch
(a sibling session), makes us restart at `max(now, L_header + 1)` and send `V` through it, at most
once per contact per 5 min — fixes W-6 and makes H-4 last only while the attacker stays active, at
the cost that a malicious node can force epoch-0 resets; **R3** a "sesión reiniciada" system row on
adopting a lineage after epoch 0. `RatchetPropertyTest` with clocks/forgeries/relay found two things:
the sibling-session deadlock (seed 506, fixed by the equal-lineage trigger) and that in **v3** two
relays to the same lineage repeat key and nonce (seed 504) — hence relay is v4-only. M2b
(`docs/formal/krypta_m2b.spthy`) verifies "without S nobody adopts a non-honest lineage" only
**assuming** a helper Tamarin can't close; its recovery traces didn't terminate.

**18 Oct 2026 — a two-phone test on the 12 Oct build, read from the TECNO.** Big files through the
mailbox worked (a 6.5 MB PDF and a 6.1 MB MP3, assembled and encrypted at rest), a call connected
and lasted 5 min, and direct delivery with ack left no `entrante directo sin persistir` line.
Background delivery did not: with the screen off from 07:16 to 08:05 nothing arrived, the
collaborator's call was recorded as missed, and every batch that morning came seconds after an
`ACTIVITY_RESUMED` of Krypta (`dumpsys usagestats`), with the heartbeat alarm overdue and unfired
(PRUEBAS-PENDIENTES §13). The log also showed two client bugs, both fixed the same day: the heartbeat,
the WAN loop and the wake each fetched the mailbox **in parallel**, so the same 152-envelope batch
came down twice over mobile data while the heartbeat timed out waiting (`fetchMailbox` is now
serialized with a `Mutex`). And file bubbles and missed-call rows were dated on arrival, not on
deposit or call time, so a voice note recorded at 07:16 showed at 08:05, after a text from 07:18.

**18 Oct 2026 — Google approves production; versionCode 8 (1.7) built.** Two things worth keeping.
The native AAR in `libs/` carried `0c054eb-modificado`: it had been built from the working tree on
12 Oct before the Go change of that day was committed, so the binary matched no commit. It was
rebuilt from `913d8f8` before the release; check the embedded commit before every release, not
only the 16 KB pages. And the upgrade test (1.6 → 1.7, both release-signed, DB v9 → v10) almost
didn't happen: every system image in the SDK had been emptied, so no emulator could boot, and
`-read-only` refuses an AVD that has never booted. A fresh `google_apis` x86_64 image plus a
throwaway AVD did it. The privacy policy review found one claim the code doesn't keep: "every call
uses its own random key" is only true with contacts that negotiate; with an old-version contact the
call key is still derived from the static secret. The policy says so now.

**14 Dec 2026 — chat UI polish: bubble tail, media bubbles, contrast and wallpapers.** The received
bubble faded into the chat in dark mode: `surfaceContainerHighest` against `surfaceContainerLow` is
1.39:1, and its 50 % `outlineVariant` border barely showed — worse once the chat got a patterned
background. Changing that M3 role would have moved every card and menu in the app, so the chat got
its own colors (`ui/theme/ChatColors.kt`): dark fill `#3D4846` (1.80:1, text on it 7.3:1) and a
`#64716E` border (3.37:1, the WCAG 3:1 for a non-text outline; a fill reaching 3:1 turns into a
light grey that breaks dark mode, so the border carries the contrast); light mode is a white bubble
with a `#94A09D` border (2.45:1 — a 3:1 border there looks like a form field). Own voice notes had an
invisible progress bar (`primary` on a `primary` bubble), fixed by drawing media in the bubble's
content color. The bubble tail copies the launcher icon's and goes on every bubble, as the author
described it; tail-on-the-last-of-a-group (Telegram/iMessage) was offered and not chosen. Five
wallpapers are drawn in code from theme colors only, so none brings a color from outside the palette;
the "Krypta" motifs were toned down (alpha 0.055, 152 dp tile) after the first look, and the author
made Krypta the default. A stored choice, Liso included, is kept.

**14 Dec 2026 — the December audit, worked the same day, and two of its premises corrected.** The
internal audit ([AUDITORIA-2026-12-14.md](AUDITORIA-2026-12-14.md)) found that the Kotlin deadlines
around the native bridge were decorative: a `withTimeoutOrNull` cannot cut a JNI call, the thread
stays in Go, and the test doubles hid it because `awaitCancellation()` obeys cancellation. The
deadlines now live in Go (`timeoutMs` on `StartDHT`, `MailboxFetch`, `MailboxPut`, `SendMessage`;
`ctx` plus `SetDeadline`; the fetch processes until its deadline and acks only that), and the
doubles block like the bridge. The heartbeat now schedules its next alarm before fetching, and a
received file keeps its staging until its row is committed. Two premises did not survive
contact. First, the cheap check proposed for D-2 ("look for the heartbeat in `dumpsys alarm`")
gives a false "chain broken" on HiOS: the printed list hid Krypta's alarm, as well as WhatsApp's,
Telegram's and Nyx's, while `Pending alarms per uid` counted it. The broadcast history showed the
last heartbeat had finished in 948 ms, so the alarm was rescheduled, and HiOS then held it for
26+ minutes. Second, `withTimeoutOrNull` returns null even when the block swallows the
cancellation, so the WAN step already logged a timeout correctly. What `runCatching` really broke
was the inner code: a timeout logged as a mailbox error, and loops that kept going. Both corrections
are in the audit's §9. The node side (D-7, mailbox stream deadlines) went to Dallas first and,
once `check-nodes.sh` was green there, to São Paulo; both kept their PeerIDs.

**23 Dec 2026 — the node limits that were themselves the attack (E-16, E-17).** Three failing tests
came first: a contact subscribing to a shared wake label cut the other side's subscription, a silent
v2 wake stream held a goroutine forever, and 100 deposits went past a 64 KiB store cap. The cap was
the interesting one. Enforcing it on every deposit is easy, but the old hourly sweep evicted the
oldest mail, which is exactly the mail of whoever has been offline longest; and rejecting instead
would let one machine with free identities close the node for everyone until the 7-day TTL. So both
aggregate resources (fetches and disk) are now split by origin IP, with everything behind Caddy
sharing one bucket capped at half. Bytes are counted as disk blocks: a 100-byte envelope under an
invented label really occupies 8 KiB. Found on the way and left alone: libp2p's default of 8
connections per IP is in force on the nodes, so the ninth phone behind a carrier's CGNAT only gets in
through `wss/443`. Deployed the same day, Dallas first. The usual probes can't tell the old binary
from the new one, so a throwaway one did: two peers on one label coexisted in Dallas while São Paulo,
still on the old binary, cut the first one; after its deploy it passed there too.

**23 Dec 2026 — a panic that no machine at hand could show (E-1).** `VideoStream.ReadFrame` built its
4-byte length in an `int`. On the 32-bit ABIs in the AAB, a header of `0x80000000` or more came out
negative, slipped under the 1 MiB cap and made `make` panic, which kills the app; only the contact on
the other end of a call could send it. The fix is one line, but the new test passed on the old code:
the Mac is 64-bit and cannot run 32-bit binaries, the TECNO is arm64-only, and the SDK's x86 image had
lost its `system.img`. What worked was the emulator booting its x86_64 Android kernel with a tiny
initramfs holding the test built for `linux/386`: the old code panicked, the fixed one rejected the
header.

**23 Dec 2026 — background delivery on the TECNO, finally caught in the act (§13).** For three months
the notes listed two separate OEM symptoms, alarms suppressed and sockets dropped, and wavered over
whether the process was frozen. On 14 Dec we wrote that it wasn't, because `dumpsys` said
`isFrozen=false`. That flag belongs to Android's own freezer, which is switched off on this phone.
HiOS has another one, `Hiber`, which works per uid: `/sys/fs/cgroup/uid_<uid>/cgroup.freeze` read 1
while `isFrozen` still said false. Its logcat lines tell the whole story: 5 s after Krypta leaves the
screen it freezes the uid, takes over its alarms and, 3 s later, destroys its sockets. One cause, two
symptoms. The phone was measured before being touched, which is what made the passive sample worth
having: 82 heartbeats in 8.7 days, the last one at the very second the author had opened the app.
Then a probe took 1 s with the app open and 4 min 52 s in the background, until the app was opened.
Autostart and background battery use were both allowed. D-1 and D-2 were real bugs, but not this one.

**23 Dec 2026 — FCM measured, then ruled out; the guard (§13).** If none of our code runs while
frozen, something outside has to wake the app, and the obvious candidate was a content-free push. A
separate probe app measured it instead of arguing about it: all 26 pushes arrived, in about 0.6 s with
the app frozen. The author ruled it out anyway, because Google would learn which phone receives
something and when, which is exactly what Krypta promises not to give away. The same measurements held
the way out: HiOS re-froze the probe after 5 s despite a wake lock and a foreground service, but not
while one of its receivers was still open. HiOS's own configuration says so too (`checkExecutingCmp`).
So instead of being woken, the app can avoid being frozen: a chain of its own receivers, each open for
20 s and queueing the next one before closing. With the screen off for 30 min the probe answered 30
alerts out of 30.

**23 Dec 2026 — the guard goes into Krypta, and what copying the probe would have broken.** The probe
had a single receiver, so it never showed the catch: Android delivers an app's broadcasts one at a time,
and a guard is by definition a broadcast that is always being delivered. Measured on the probe before
porting it, a second broadcast waited 17 s. In Krypta that second broadcast was the Answer button of an
incoming call. Answer and Decline now go to the foreground service, which does not use that queue, and
`CallActionReceiver` is gone. The heartbeat still waits its turn. To measure on the author's phone, which
runs the Play build, a debug build can now take another application id (`-PidPrueba`). With both side by
side and the screen off for 14 min, HiOS kept Play's 1.8 frozen in all 720 samples and the guarded build
in none.

**23 Dec 2026 — the fix that would have looked finished (E-15, E-16 on the client).** The review said
`FindPeers` connected to whoever the DHT returned, and the plan said to filter that call. The test for
it was written with a second variant, a stranger who also runs a DHT server, and that one kept failing
after the planned fix: the lookup itself dials every server it is introduced to, so joining the DHT was
enough to be called by every phone, IP and PeerID included, without knowing any rendezvous key. The
filter therefore moved to the gater and now covers outgoing dials, which its own comment had declared
exempt since September because "nodes and contacts must be dialable". They still are: both are on the
list. The trap was changing the WAN node, where the list is rebuilt only after connecting to the new
one, so nodes the app passes by address are always dialable. Closing the connection of whoever leaves
the list made two old habits dangerous: a WAN cycle could push a contact list it had read before a
block, and a failed database read counted as "no contacts", which would now have hung up on everyone.
For blocked contacts the mailbox rule was reversed. Fetching their mail to delete it was tidy, but they
know the label too and could watch it vanish. Leaving it there has a visible effect: unblock someone
within 7 days and what they wrote meanwhile arrives.

**23 Dec 2026 — the missed call that was never recorded (E-19, E-20).** The review asked for two cheap
fixes and listed several suspicions about the call plane. Reproducing them first changed most of them.
Checking the invite's age before the memory, as the plan said, would have turned a rejected call into a
false missed call when the node replayed it a minute later; the memory still goes first, and stale
invites just don't enter it. The signal collector was blocked for 10 s at most, because libp2p has a
default we didn't know about. But `Close()` on a QUIC stream does not release a blocked write, which it
does over TCP, so hanging up on a stalled network lost a thread. The worst one was in nobody's list: the
call's timer runs `endCall`, `endCall` tears the call down, and tearing down cancels the timer, that is,
the coroutine it is running in. Everything after that line died at its first suspension. When nobody
answered, the hangup was never sent and the missed call was never saved. No test had ever let the timer
run out, and the fakes never suspended, so cancellation had nowhere to show; the new tests `yield()` in
the fakes, as the network and the database do.

**23 Dec 2026 — keeping a digest without keeping the contact (E-12).** In October epoch-0 digests became
permanent, because that epoch is derived from `S` again and only the digest stops a replay. Deleting the
contact still deleted them, and `S` is the same when the contact is added back: a stored envelope brought
a deleted message back to the screen. The planned fix was to skip the pinned rows when deleting. But
their `conversationId` is the contact's PeerID, so "delete contact" would have left that person named in
the database for good. The digest is needed; whose it was is not. On deletion they now move to a common
bucket, with an empty id and no date. Writing the test raised the same question for v1 envelopes, which
have no digest at all: clearing the chat is enough to replay one. That is older, it is confirmed, and it
is written down under E-14 instead of being slipped into this task.

**23 Dec 2026 — the announcement that was sent once (E-13).** Each client told each contact its protocol
version once, and wrote down "announced" when the envelope left. If a node dropped it, or it expired in
the mailbox, neither side ever said it again: 40 messages over a direct connection later, the pair was
still on the static key. The design note had said that losing it was harmless, "until the next
announcement". There was no next one. Now it is repeated until the contact shows it knows, and a new
column starts at 0, so frozen pairs thaw when either side updates. Three things came out of doing it. The
plan's `MAX` on `announcedProtocol` would have broken importing a `.krbk`, where dropping it to 0 was, by
accident, what made us introduce the new identity to everyone. Repeating without asking for an answer
would have left idle pairs announcing every day, so the periodic one asks and the answer never does. And
the step had 8 s for something that can block for 30, so a contact with no route never got the mailbox
copy, nor did anyone behind them in the list. The fake bridge hid that one until it checked for
cancellation on entry, as the real one does. The message retry has the same flaw and it is worse there; it
is written down, not fixed here.

**23 Dec 2026 — the message that said "sending…" for good.** Found while doing E-13, the same flaw one
step earlier: the retry had 30 s, and a direct send with no route blocks for 30 s, so the deadline fell
in the middle, the mailbox copy never left and the message stayed in `PENDING`. Nothing looked at
`PENDING`: the retry reads `FAILED`, and only a `FAILED` bubble can be tapped. Removing the deadline was
half of it. The state itself was the trap, because a process killed mid-send leaves the same row, and so
does closing the screen that was sending, which nobody had listed. The row cannot tell "being sent" from
"abandoned", so something in memory has to: each send now claims its id before the row exists, and a
`PENDING` that nobody claims becomes `FAILED`, at startup and on every cycle. The order matters. Claiming
after saving, as files did, left a gap in which a cycle could take a live send for a dead one.

**23 Dec 2026 — the session you leave still has mail (E-7).** The relay restarts a session because of a
header nobody has authenticated, and restarting threw away the private key for the next epoch, so one fake
header made the message already on its way unreadable, and it was acknowledged and lost. The plan was to
keep the new session as a candidate until something authenticated arrived in it. Two live sessions raise a
question with no good answer, which one to send on, and it turned out not to be needed: the old one only
has to receive, and the other side can only be one epoch ahead in it. So the old session is parked with
the root and one private key, for 8 days at most. Reproducing first widened the problem again. The honest
side lost mail too: the relay's announcement goes direct, overtakes a message sitting in the mailbox, and
adopting the new lineage dropped the key for the older one, with nothing forged anywhere. The two lineage
deadlocks the review had left "unverified" were both real, and one suspicion was not. The random test then
did what it is for: with forged headers and no message allowed to be lost it found the epoch-0 chains
pushing out the ones that cannot be derived again, and with more seeds, a skipped key from a sibling
session hiding the right one. Both were listed under the next task as unverified. It also failed on the
old code with enough seeds, but there the test was wrong, which is why the same seeds were run against
`HEAD` before touching anything. What stays open is said plainly: a fake header can still send a pair back
to epoch 0 every 5 minutes. It costs forward secrecy until the next reply, no longer a message, and it is
still in the way of the post-quantum work.

**23 Dec 2026 — the field that was always zero (E-8).** The epoch moves with every message received and only
three old chains were kept, so an envelope waiting in the mailbox while the pair chatted directly was
unreadable after two round trips, acknowledged and gone. The header has carried `PN`, Signal's answer to
exactly this, since the first version, unused; the review and the plan both said to use it. A test written
to show it working showed it was always 0. Taking turns, the receiver jumps two epochs at once, so each side
writes in every other one and `PN` counts the empty one in between. Making it useful means another header.
Keeping 256 chains for 8 days instead of 3 for ever needs nothing on the wire, and what it exposes is only
what never arrived.

**23 Dec 2026 — the contact that came back after being deleted (E-10).** The review suspected that something
arriving while a contact was being deleted could leave orphan rows. It did, and receiving was the smaller
half: anything holding a copy of the contact read a moment earlier (a send, a file, a missed call, an
announcement) wrote a message or a ratchet session under the PeerID the user had just erased. Checking
before saving is not enough unless deleting waits for the same lock, so now it does. The other defects were
about which side of the commit things belong on. A call signal went out from inside the transaction, even if
it then failed; what an envelope proves was written after it, and lost for good if that failed, because the
redelivery is a duplicate. The rule from D-3 had covered files and stopped there. Making the prune counter
thread-safe, which was only tidiness, showed that it started from zero in every process: on a phone that
kills the app before 64 messages, it had never pruned.

**23 Dec 2026 — the folder called "sent" (E-11).** The file store built its paths from the `fileId` and the
name the other side sends, and only replaced slashes, which stops a path from leaving the store but not from
landing on another part of it. A file whose id was `sent` went into the folder with our own copies, and
emptying that chat deleted what had been sent to everyone. Cleaning names better would have been a longer
list of cases; now no name on disk comes from outside, it is a hash of the conversation and the id. Adding
the conversation was in the plan as a detail, and the probe showed it mattered on its own: two contacts using
the same id overwrote each other's file. The other surprise was next door. D-5 had made sure a known id never
rewrites its row, but the check ran after the chunks had been stored and assembled, so the bubble stayed the
same and the file behind it changed.

**23 Dec 2026 — the size nothing else had (E-14).** The padding added in September was meant to make a read
receipt, a version announcement and an "ok" look alike, and it did, inside the ratchet. The first
announcement does not go through the ratchet: it is what turns it on. It went out over the static key,
unpadded, at 33 bytes, a size no other envelope had, so a node wanting to keep two people on the old key
knew exactly which one to drop. v1 has nowhere to say "this is padded", which is why it had been left alone.
But every client ever published skips blank lines in a receipt and extra lines in an announcement, which
was checked version by version in git, so the filler could go inside the envelope and no new protocol
version was needed. The worse defect had been found on the way to E-12: a v1 envelope left no fingerprint, so
clearing a chat was enough for a recorded one to come back. The list had one item that was not a defect
(4096 is not a multiple of 160, and nothing depends on it); it is now a test and a sentence, so that nobody
has to work it out again.

**23 Dec 2026 — the way out that was locked (E-4).** The finding was about a silence: if the phone's Keystore
fails, the identity is saved unencrypted, on purpose, and only logcat knew. Saying it in Settings and in the
diagnostics was the easy part. The other half of the same decision is what happens when the identity *was*
wrapped and can no longer be opened: Krypta refuses to invent a new one and tells the user to restore the
`.krbk`. That had a test, and the test was right. But the exception came out of the `init` of
`SettingsViewModel`, which exists from the moment the app opens, so Krypta died on every launch and nobody
could have reached the button the message was pointing at. It showed up by reading who calls `myPeerId()`, and
then in an emulator by damaging the stored key. The third defect was two writes where one was needed: a
process killed between them left the unencrypted copy behind for good, next to the wrapped one.

**23 Dec 2026 — the key that was only in memory (E-3).** The passphrase of the database, the key of the
attachments and the identity were saved with `apply()`, which returns before the disk has anything. A process
killed in that gap left a database encrypted with a key nobody had. The review's fix was `commit()` and
checking the result, and a test for the failing case showed that is only half of it: when `commit()` fails,
Android keeps the new value in memory, so the next call finds a key, believes it is saved and encrypts with
it. A failed write is now undone in memory too. How often the old code lost the race was never measured.

**23 Dec 2026 — the contacts at the end of the list (E-18).** The review listed seven concurrency defects in
the bridge without checking them. All seven were there in some form, and none was the interesting one. That
one appeared while adding the last missing deadlines: looking for a contact who announced itself today and has
since gone away takes up to 20 seconds, the step has 45, and it always started from the top of the list. Three
such contacts, and nobody from the fourth on was ever announced. Messages still arrived through the mailbox,
which is why nobody noticed. The test for it passed at first: the fake did not refuse to start when already
cancelled, as the real bridge call does, so the loop ran to the end long after its deadline. The other one was
ours, from that same day: making `start()` recover interrupted messages gave it a point where the heartbeat's
10-second limit could cut it, before switching the WAN on and after noting that it had already run.

**23 Dec 2026 — "sent" without a network stack (task 13b).** The note left by E-18 said that if the native
host failed to start, the app would show "conectado" and never try again. It was filed as a wrong label. The
same `node?.` was in `sendMessage`, and the outbox marks as sent whatever does not throw, so a message
written with no host was shown as sent, never left the phone, never went to the mailbox and was never
retried. It did not even need a failure: writing before the host had finished starting was enough. It had been
there since the first commit. With a host made to fail on purpose, the old build on the TECNO said
"conectado" and "enviado"; the new one said "sin conexión" and "No enviado", and sent the message by itself
once the host came up. Whether it ever happened to a real user is unknown, and nothing in the app could have
told us.

**23 Dec 2026 — the cache that outlived its reason (E-5, E-21).** The cipher kept 64 derived keys because, back
when history was decrypted on screen, every repaint cost one HKDF per message. Since database v8 the history
is stored open and nothing needed the cache, but calls used the same cipher, so the key of every call stayed
in memory long after hanging up. A heap dump inside a unit test showed it, and that test stayed: it takes a
third of a second. The review also asked for buffers to be zeroed everywhere. We looked at what that would buy
and mostly declined: gomobile leaves its own unwiped copy of whatever crosses the bridge, and the backup
passphrase starts life as a Compose `String`. One case would have been harmful: the shared secret in the
cache is the same array every `Contact` in use carries, so zeroing it on delete could send a message
encrypted under a key of zeros.

**23 Dec 2026 — the harmless item that was not (E-6).** E-6 was five "hardening" notes marked not exploitable,
and the task was only to write them down. Four deserved that. The fifth said that encrypting an old plaintext
database does not checkpoint its WAL, which suggests that rows living only in the WAL get lost. They do not:
the probe copied all 500. The damage comes one step later. The encrypted file replaces the old one and only then
is the old `-wal` deleted, so a process death in between leaves a plaintext journal next to an encrypted
database, and SQLite applies it. We first wrote that the database would simply never open again, because the
probe repeated only the opening. Checking one word of that sentence, "plaintext", showed the header had turned
into `SQLite format 3`, and with whole restarts the ending was different: the second start took it for an
unconverted database, the system SQLite declared it corrupt and deleted it, and the third created an empty one.
Only upgrades from 1.5 or earlier can hit it, once, in a very short window, and we know of no case. A
`wal_checkpoint(TRUNCATE)` before copying avoids it; that is task 16.

**23 Dec 2026 — the swap goes last, and the hang that was a freeze (task 16).** The fix is an order: fold the
old `-wal` into the old database, delete its journals, and only then rename the encrypted copy over it. Writing
the tests against the old code first paid off twice. One showed that when the rename failed, the code *deleted
the old database* and tried again, with nothing else holding the history. Another showed that a phone without
WAL, killed in mid-transaction, left a journal that a read-only open refuses to roll back, so the conversion
could never start. The first run on the TECNO also hung for four minutes with the encrypted copy at zero
bytes. It was not SQLite: `Hiber/` in logcat showed HiOS freezing the test package seconds after it started, as an
instrumented test has no screen. One process per test finishes in time. That may also be what happened on
9 Sep 2026, when `sqlcipher_export` "hung" on this same phone (alive, no error, no progress) and we wrote the
copy by hand instead. We have not gone back to check, and the hand-written copy works.

**23 Dec 2026 — the receipts that died with the screen.** Found while porting D-8 to Nyx, after 1.9 was out.
Opening a chat marks its messages as read in one transaction and then sends the receipt, all of it in
`viewModelScope`. Closing the app cancels that scope while the process lives on, and a direct send with no
route blocks for up to 30 s first, so there is time: the mailbox deposit behind it never ran, the ids were not
put back among the pending ones, and the next visit found nothing unread. The other side never saw the ✓✓.
D-8 opened that hole when it stopped swallowing our own cancellation; before it, the ids were at least kept
for the next receipt. Nyx puts the ids back in a `finally`, which leaves two gaps: a cancellation
that lands while the rows are being marked takes the list with it, and what was saved waits until somebody opens that
chat again. Here the work runs in the app's scope and the screen only waits for it. No message was ever at
risk, only its read mark. A process death in that window still loses it.

**24 Dec 2026 — the 17 KB message that closed the app.** Noticed while porting the off-thread decoding to Nyx,
and written down then as "not reproduced": nothing limited how big a received image could be. In an emulator, a
single-colour PNG of 12000×12000 pixels weighs 17 KB, fits in an ordinary envelope and takes 576 MB decoded.
Decoding it worked. Drawing it threw on the main thread, and since the message was already stored, the chat
would close the app again on every visit. The first attempt, at 6000×6000 (144 MB), drew without trouble, so
the system's cap is not the 100 MB we had assumed, and a test at that size would have proved nothing. GIFs
looked safe because they are subsampled, and with 1×1 frames they were. With full-size frames, Android
allocates the whole canvas first: a 350 KB GIF of 16000×16000 peaked at 727 MB. Both limits read only the
header. 1.9 and earlier have the problem; it takes a contact to exploit it, because nobody else can write.

**24 Dec 2026 — the viewer that apologised too early.** Opening a GIF full screen showed «No se pudo abrir la
imagen» until it was decoded. `AnimatedImage` had one `fallback` for "still loading" and for "cannot", which was
true enough in the bubble, where both mean the file card, and false in the viewer, where it is an error message.
Nobody had reported it: on a fast phone it is a blink. Found by reading the code while porting the viewer to Nyx.

**26 Dec 2026 — the guard that holds for hours, and the log that could not say so.** The first 50 hours of 1.9 on
the author's TECNO, off the charger. For 18 hours the guard ran every turn it should, a whole night included;
then HiOS froze the app and it stayed frozen until somebody opened it, 14 hours in the worst case, with messages
waiting in the mailbox. The 14 and 30 minute tests of 23 December could not have shown it. The battery log
nearly hid it: it is written by the WAN cycle, which is frozen too, so the worst stretches showed up as one
long, quiet line. One of them even read "44→99%", because nobody was awake to see the charger. What gave it
away was counting turns by hand against the CPU's awake time, and the log now does that itself. The likely cause is
the millisecond between one turn and the next, when no component is running, but nobody has caught it yet.

**26 Dec 2026 — the gap, caught in half an hour instead of in days.** The guard failed once every several hours, so
waiting to see it would have taken days. Two things avoided that. The freezer's own code, read off the phone, showed
what it does: it freezes first, asks once whether anything is executing, and throws away any broadcast addressed
to a frozen app. And a probe with turns of 20 ms instead of 20 s went through the gap thousands of times a minute;
sooner or later an attempt landed in it, and the log showed the dropped turn and the freeze that stayed. The fix came
from the same code: a service with an order half done counts as executing too, and starting one's own service is
never restricted. It could not be a second receiver, because Android delivers a process's broadcasts one at a time.
The heartbeat had the same gap when it closed, and nobody had looked there.

**26 Dec 2026 — the QR nobody could get out of the viewer.** Somebody receives a payment QR, opens it full screen
and cannot screenshot it: the viewer inherits the chat's `FLAG_SECURE`. Lifting the flag there was the obvious
request and the wrong fix, since it would also let other apps record or cast every photo. The viewer now saves the
original file to the gallery instead, which a bank app reads better than a screenshot anyway. Writing its warning
showed that the in-app screenshot, there since August, had never given one: it only said «Captura guardada», and
that the copy is unencrypted was in the help, for whoever went looking. Both now say it before the first copy, each
on its own, because a loose photo and a whole conversation are not the same thing to give away.
