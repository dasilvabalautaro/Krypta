      # Krypta infra node — despliegue (sin Docker)

Nodo **bootstrap + DHT server + Circuit Relay v2 + buzón store-and-forward + wake** de
Krypta (semilla de Fase 1). No lee mensajes (todo E2EE): es punto de encuentro, relé y
buzón de blobs opacos. Los móviles se le conectan para descubrirse por WAN cuando no están
en la misma LAN, para depositar/retirar mensajes cuando el destinatario está offline, y
mantienen un stream ligero de **wake** por el que el nodo avisa al instante cuando llega
un depósito (sin polling; la app recibe con la UI cerrada gracias a su Foreground Service).

> Este README cubre el **despliegue**. Para el día a día del nodo primario de São Paulo —
> dónde vive cada fichero, cómo entrar, qué mirar cuando algo va mal y cómo actualizarlo —
> ver [OPERACION.md](OPERACION.md).

> **Clave (relay tras Cloudflare):** el nodo se compila con `libp2p.ForceReachabilityPublic()`.
> Tras Cloudflare Tunnel no tiene IP pública directa, así que AutoNAT lo creería "privado" y el
> servicio de relay v2 **no ofrecería el protocolo `hop`** → los móviles no podrían reservar slot
> y la mensajería tras NAT fallaría (`protocols not supported: [/libp2p/circuit/relay/0.2.0/hop]`).
> Forzar reachability=public mantiene el `hop` siempre activo. Si redespliegas, **conserva el
> mismo `node.key`** (el PeerID va cableado en la app como bootstrap por defecto).

## Buzón E2EE store-and-forward (entrega offline)

Si el destinatario no está conectado, el móvil emisor **deposita el ciphertext** en este
nodo (`/krypta/mbx/put/1.0.0`) y el receptor lo **retira al conectarse**
(`/krypta/mbx/get/1.0.0`, con ack — solo se borra lo confirmado). Propiedades:

- **E2EE intacto**: el nodo guarda blobs opacos (base64 de AES-256-GCM); no puede descifrar.
- **Autenticación gratis por libp2p**: el GET solo entrega los sobres dirigidos al PeerID
  del stream, y el remitente del sobre lo fija el nodo desde el stream (no suplantable).
- **Anti-abuso**: blob ≤ 64 KiB; por destinatario ≤ 200 mensajes y ≤ 5 MiB; **TTL 7 días**
  (barrido horario). Cada stream tiene plazo (14 dic 2026, D-7): 30 s para la petición y la
  respuesta, 60 s para la lista y 120 s para el ack, así que un peer que se calla no retiene
  una goroutine del nodo. `/krypta/msg/1.0.0`, que no es del buzón, se quedó sin plazo hasta el
  24 dic 2026: ahora son 30 s (desplegado ese mismo día).
- **Topes agregados** (23 dic 2026, E-17): 2 GiB en total, comprobados en cada depósito. Lleno, el
  nodo **rechaza** lo que llega; no borra lo aceptado. Por IP: 200 retiradas de ráfaga y 20/s, y
  64 MiB depositados más 64 al día. Todo lo que entra por `wss/443` comparte un cubo de como mucho
  la mitad de cada recurso. Si se rechaza algo por estos topes, el log lo dice cada hora con una
  línea `buzón saturado…` que solo lleva números: `journalctl -u krypta-node | grep saturado`.
- **Almacenamiento**: archivos JSON en `-mailboxdir` (default: `<dir del node.key>/mailbox`,
  o sea `~/krypta/mailbox` con el plist estándar — no hay que tocar nada al desplegar).

## Wake integrado (aviso instantáneo de buzón)

El móvil mantiene abierto un stream `/krypta/wake/1.0.0`; cuando alguien deposita en su
buzón, el nodo le escribe `{"wake":true}` y el móvil retira al segundo. El nodo envía
`{"ping":true}` cada 50 s como keepalive (Cloudflare Free corta la wss a ~100 s de idle);
el móvil reconecta solo cuando Cloudflare recicla la conexión (~10 min) y retira el buzón
en cada reconexión, así ningún aviso se pierde. El aviso no lleva payload ni remitente, y
nadie puede suscribirse al wake de otro (el registro es el PeerID autenticado del stream).
En v2 (`/krypta/wake/2.0.0`) se suscribe por etiquetas, que conocen los dos de la pareja: cada peer
tiene su propia suscripción y no afecta a las demás (23 dic 2026, E-16). Una por peer, 2000 en
total, y como mucho 1000 por `wss/443`.
No hay servidor de push separado: al vivir el buzón en este nodo, el aviso sale de aquí.

## Binario para macOS Catalina (10.15)

go-libp2p exige Go ≥ 1.25, cuyos binarios piden macOS ≥ 11. Por eso el nodo se compila con
**go-libp2p v0.38 + Go 1.22** (ver `go.mod`), produciendo un binario con `minos 10.13` que
**sí corre en Catalina**. Interopera con los móviles (go-libp2p v0.48): los protocolos
libp2p (Kademlia, Noise, Relay v2) son compatibles entre versiones.

Binario ya compilado (Intel x86_64): [`dist/krypta-node-catalina`](dist/krypta-node-catalina).

Recompilar (en una Mac con Go 1.22 instalado vía `go install golang.org/dl/go1.22.12@latest && go1.22.12 download`):

```bash
cd infra/node
GOTOOLCHAIN=local CGO_ENABLED=0 GOOS=darwin GOARCH=amd64 \
  go1.22.12 build -o dist/krypta-node-catalina .
# Verifica que pide macOS viejo:  otool -l dist/krypta-node-catalina | grep minos   → 10.13
```

> `GOTOOLCHAIN=local` es obligatorio: sin él, Go se auto-actualiza a una versión nueva y el
> binario vuelve a pedir macOS ≥ 11.

## Pasos en la Mac Catalina

1. **Copia** `krypta-node-catalina` a la Mac, p. ej. en `~/krypta/`:
   ```bash
   mkdir -p ~/krypta && cp krypta-node-catalina ~/krypta/ && chmod +x ~/krypta/krypta-node-catalina
   ```
2. **Arráncalo** en un puerto fijo (4001). La primera vez crea `node.key` (identidad estable):
   ```bash
   cd ~/krypta
   ./krypta-node-catalina -listen /ip4/0.0.0.0/tcp/4001 -key ~/krypta/node.key
   ```
   Anota el **PeerID** que imprime (`12D3KooW…`). No cambia entre reinicios.
3. **Permiso de firewall**: Preferencias → Seguridad y privacidad → Firewall → permitir
   conexiones entrantes para `krypta-node-catalina` (o desactívalo si la Mac está en una red
   de confianza).
4. **Puerto accesible desde internet**:
   - Si la Mac tiene IP pública directa: basta con el firewall de macOS.
   - Si está tras un router: reenvía el **puerto 4001 (TCP y UDP)** a la IP LAN de la Mac
     (NAT/port-forwarding en el router). UDP es para QUIC.
5. **Tu multiaddr de bootstrap** (lo que pondrás en la app, en "Nodo WAN"):
   ```
   /ip4/<TU_IP_PUBLICA>/tcp/4001/p2p/<PeerID>
   ```
   (Averigua la IP pública con `curl ifconfig.me`.)

   > El path `/ip4/.../tcp/4001` solo sirve con **IP pública directa** (o LAN). Si te expones
   > con **Cloudflare** (sin IP pública), usa la sección de abajo (WebSocket/`wss`).

## Detrás de Cloudflare Tunnel (sin IP pública) — vía `wss`

Cloudflare **no** transporta TCP crudo/Noise ni UDP/QUIC; solo HTTP/HTTPS y **WebSocket sobre
443**. El nodo ya escucha en WebSocket (`/ip4/0.0.0.0/tcp/8081/ws`, puerto configurable con
`-wsport`). El handshake Noise de libp2p viaja **dentro** del WebSocket → Cloudflare no puede
leer (E2EE) ni suplantar al nodo. Los móviles no necesitan recompilarse (su libp2p ya trae el
transporte WebSocket).

1. **Arranca el nodo** (escucha ws en 8081 además de tcp/quic):
   ```bash
   ./krypta-node-catalina -key ~/krypta/node.key -wsport 8081
   ```
2. **Añade un Public Hostname al túnel apuntando DIRECTO al nodo** (sin pasar por Nginx).

   **Túnel gestionado por dashboard (token).** Si arrancas cloudflared con
   `tunnel run --token …` (vía `launchd`/plist), **no hay `config.yml`**: las rutas se
   configuran en el panel. En **Cloudflare → Zero Trust → Networks → Tunnels → (tu túnel) →
   Public Hostname → Add a public hostname**:
   - Subdomain `krypta` · Domain `neto.chat`
   - Service: **HTTP** → `localhost:8081`

   Eso es todo: cloudflared hace el upgrade de WebSocket automáticamente, **no tocas Nginx**
   ni el `.plist`, y no interfiere con tus otros sitios (que siguen yendo a Nginx en :80).

   <details><summary>Alternativa: túnel con <code>config.yml</code> local</summary>

   Solo si gestionas el túnel con archivo (no es el caso del token):
   ```yaml
   ingress:
     - hostname: krypta.neto.chat
       service: http://localhost:8081
     # … tus otras reglas …
     - service: http_status:404
   ```
   `cloudflared tunnel route dns <TU_TUNEL> krypta.neto.chat` y reinicia el túnel.
   </details>
3. **Comprueba el camino** desde cualquier sitio (debe responder `101 Switching Protocols`):
   ```bash
   npx wscat -c wss://krypta.neto.chat        # o:  websocat wss://krypta.neto.chat
   ```
4. **Multiaddr de bootstrap** (lo que pones en "Nodo WAN" en la app):
   ```
   /dns4/krypta.neto.chat/tcp/443/wss/p2p/<PeerID>
   ```

> **Timeouts de Cloudflare (Free):** ~100 s de inactividad y ~10 min por conexión. La app
> **reconecta sola** (bucle WAN de `ChatService`). Y recuerda: cuando dos móviles logran
> conexión **directa por DCUtR**, el tráfico va P2P directo (no por Cloudflare) y el timeout no
> aplica; el cap de 10 min solo afecta al fallback por relay y al registro en la DHT.

## Mantenerlo vivo con launchd (en vez de Docker)

### Despliegue rápido (script)

En la Mac Catalina, con el repo ya sincronizado (para que llegue el `dist/`
fresco con listener `ws`), corre **un solo comando**:

```bash
bash infra/node/deploy-catalina.sh
```

El script ([deploy-catalina.sh](deploy-catalina.sh)) copia el binario a
`~/krypta`, instala/recarga el LaunchAgent ([chat.neto.krypta.node.plist](chat.neto.krypta.node.plist),
ya relleno con `-wsport 8081` y `KeepAlive`), y al final verifica que el nodo
escucha en `:8081` y que `node.log` lista la addr `.../tcp/8081/ws`. Aborta si el
binario es viejo (sin `-wsport`). Tras correrlo, anota el **PeerID** del
`node.log` — el bootstrap de la app es `/dns4/krypta.neto.chat/tcp/443/wss/p2p/<PeerID>`.

> **Comprobación rápida del origen** (debe dar `HTTP 400`/`426`, **no** "connection
> refused"):
> ```bash
> curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8081
> ```
> Si da 400/426 pero `wss://krypta.neto.chat` sigue en 502, el problema está en la
> regla del túnel (Cloudflare → Zero Trust → Tunnels → Public Hostname →
> `HTTP localhost:8081`), no en el nodo.

Para pararlo: `launchctl unload ~/Library/LaunchAgents/chat.neto.krypta.node.plist`.

### Manual (sin el script)

El plist vive en [chat.neto.krypta.node.plist](chat.neto.krypta.node.plist) (ajusta
las rutas si tu usuario no es `davidsilva`). Cópialo y cárgalo:

```bash
cp infra/node/chat.neto.krypta.node.plist ~/Library/LaunchAgents/
launchctl load ~/Library/LaunchAgents/chat.neto.krypta.node.plist
launchctl start chat.neto.krypta.node
cat ~/krypta/node.log     # ver el PeerID
# node.log no se rota nunca. Si viene de un binario anterior al 10 sep 2026, trae el PeerID
# de cada remitente que habló /krypta/msg con el nodo ("message from 12D3KooW…"): bórralas con
#   sed -i '' '/message from 12D3KooW/d' ~/krypta/node.log
```

## Nodo primario en un VPS Linux (systemd) — recomendado para producción

> **Estado (7 ago 2026): DESPLEGADO.** Vultr São Paulo, `216.128.169.83`, hostname
> `krypta-node-saopaulo`, Ubuntu 24.04, plan compartido de **1 vCPU / 1 GB** (954 MB útiles,
> medido el 10 sep 2026; aquí ponía «2 GB» por error — y le sobra: el proceso usa ~30 MB). PeerID
> `12D3KooWBwcbXveKDSf4LrH9DYnwMDAyagkzh2uPYZyWkeoVMuk5`. Ya es la **primera línea** de
> `Libp2pNode.DEFAULT_BOOTSTRAP` (nodo primario, por `/ip4/…/tcp/4001` directo — sin
> Cloudflare); el respaldo es el VPS de Dallas desde el 10 sep 2026 (antes lo eran el Mac
> Catalina y el PC Windows, ver «Nodo de respaldo»). Validado con las cuatro
> sondas de abajo: buzón, wake, ciclo completo y latencia **p50 = 107 ms / p95 = 119 ms**
> desde La Paz, frente a los 146–163 ms que daban los nodos domésticos vía Cloudflare.
>
> Se eligió Vultr porque **DigitalOcean no tiene ningún datacenter en Sudamérica** (NYC, San
> Francisco, Toronto, Atlanta, Richmond, Kansas City, Amsterdam, Londres, Fráncfort,
> Singapur, Bangalore, Sídney): para un relay de voz/vídeo la región manda sobre la marca.
>
> **Redesplegado el 6 sep 2026** (`bash infra/node/deploy-vps.sh root@216.128.169.83`), tras
> 29 días de uptime sin reinicios, para llevar una corrección de seguridad: el handler de
> `/krypta/msg/1.0.0` leía con `io.ReadAll` **sin tope**, así que cualquier peer de internet
> podía hacerle reservar memoria sin fin; ahora se acota a 1 MiB (`maxInboundMessage`). El
> despliegue **conservó el PeerID** (`node.key` intacta, del 7 ago) y el buzón. Revalidado en
> caliente: buzón, wake, ciclo completo y latencia **p50 = 104 ms / p95 = 114 ms**.
> Los dos nodos domésticos (Mac Catalina y PC Windows) nunca recibieron este binario: se
> retiraron hacia el **8 sep 2026** (ver «Nodo de respaldo»).
>
> Copia de seguridad de la identidad **hecha (8 ago)**: `node.key` está respaldada en
> `~/keystores/krypta/krypta-node-saopaulo.key` en la Mac del autor (`600`, fuera del repo).
> Verificada de verdad: mismo SHA-256 que la del VPS y, al deserializarla, deriva el PeerID
> real del nodo. Para restaurar, cópiala a `/var/lib/krypta/node.key` (dueño `krypta:krypta`,
> permisos `600`) **antes** de arrancar el servicio; si el servicio arranca sin ella, se
> genera una identidad nueva y el PeerID cambia.
>
> Ya no quedan pendientes de los que aparecían aquí: los **topes finitos del relay** están
> desde el 8 sep 2026, y el 10 sep `deploy-vps.sh` pasó a fijar el **`sysctl` de QUIC**
> (quic-go ya no avisa del buffer al arrancar) y una **retención de 30 días en el journal**.
> Redesplegado ese día con las cuatro sondas en verde (p50 = 103 ms).
>
> **Redesplegado el 14 dic 2026** con los plazos de los streams del buzón (D-7, `95bfdc8`;
> binario `626d6d63…`, Go 1.22.12): primero Dallas, comprobado, y luego São Paulo. Los dos
> conservaron el PeerID, y `check-nodes.sh` dio verde en TCP y wss de cada nodo.
>
> **Redesplegado el 23 dic 2026** con los avisos aislados por peer y los topes por origen (E-16 y
> E-17, `563053c`; binario `7f462e92…`, Go 1.22.12), en el mismo orden. Los dos conservaron el PeerID
> y los sobres pendientes. Verde en `check-nodes.sh` y en una sonda de E-16 por TCP y wss.
>
> **Redesplegado el 24 dic 2026** con el plazo de `/krypta/msg` (`b506cb7`; compilado desde
> `2a93629`, binario `db3f8004…`, Go 1.22.12), en el mismo orden. Los dos conservaron el PeerID y los
> sobres pendientes. Verde en `check-nodes.sh`. Una sonda que abre el stream y se calla: los dos nodos
> lo cierran a los 30 s, por TCP y wss; São Paulo, antes de desplegar, seguía abierto a los 45 s.

### Por qué un VPS cambia las cosas (no es solo uptime)

Con **IP pública** te quitas Cloudflare de en medio y desaparecen tres parches:

1. **QUIC/UDP de verdad.** El túnel solo lleva HTTP/WebSocket, por eso hoy todo va por
   `wss`. Con IP pública entra y sale UDP → DCUtR perfora mejor, más conexiones directas y
   **menos tráfico por el relay**.
2. **Se acaba el reciclado de WebSocket** de Cloudflare Free (~100 s de inactividad, ~10 min
   de vida), que es lo que obliga a `ChatService.wanLoop` a reconectar cada 30 s. Con un wake
   estable se puede relajar el ciclo → **menos batería** en el móvil.
3. **Se acaba la zona gris del ToS** de Cloudflare Free con tráfico continuo no-HTML.

### Qué contratar

El nodo es un proceso Go estático sin base de datos: **1–2 vCPU, 2 GB de RAM y 20–40 GB de
disco sobran**. Lo que importa de verdad:

- **IPv4 pública dedicada** y poder abrir puertos TCP **y UDP** (no todos los "VPS baratos"
  dejan UDP libre).
- **Región cerca de los usuarios**: esto es un relay de voz y vídeo, cada milisegundo se suma
  a los 146–180 ms medidos en la sonda de latencia. Para Latinoamérica, São Paulo o Miami;
  un VPS europeo mete ~200 ms extra y se nota en llamada.
- **Tráfico**: una llamada de voz relayada son ~6 KB/s por sentido ≈ **43 MB/hora** de salida;
  una videollamada a 250 kbps ≈ **225 MB/hora** sumando ambos sentidos. Con los cupos
  habituales (1–20 TB/mes) el uso legítimo es despreciable: el primario movió ~2,9 GB en 34
  días. El relay tiene **topes finitos desde el 8 sep 2026** (8 GiB / 6 h por conexión, ver
  [main.go](main.go)), pero acotan cada conexión, no el total: con facturación por GB, pon una
  alerta de gasto en el panel.

### Nodo de respaldo (desplegado y en `DEFAULT_BOOTSTRAP` desde el 10 sep 2026)

Es para **sustituir a los nodos domésticos** (Mac tras Cloudflare y PC Windows). No es un nodo
en reserva: los móviles reservan relay, retiran buzón y mantienen wake con **todos** los nodos
de la lista, así que tiene tráfico real desde el primer día. Hay que exigirle lo mismo que al
primario, y además:

- **Otro proveedor que Vultr** (otra región de Vultr da disponibilidad, no diversidad: misma
  cuenta, misma empresa, mismo punto de presión legal) y, si la latencia lo permite, **otra
  jurisdicción que Brasil**.
- **Latencia desde La Paz de p50 ≤ ~150 ms**, medida antes de pagar.
- **Virtualización completa (KVM/Hyper-V)**, no contenedor: hace falta el `sysctl` de QUIC.
- **Condiciones de uso que permitan relay/P2P**, confirmadas por escrito si son ambiguas.
- **2FA en la cuenta y sin backups automáticos del proveedor** (copiarían el buzón); solo
  `node.key`, a mano y fuera de la máquina.

**Contratado: InterServer, Dallas (Texas)** — `163.245.192.235`, hostname del proveedor
`vps3616309.trouble-free.net`, AS26666. Verificado el 10 sep 2026, antes de desplegar nada:

| | Resultado |
|---|---|
| Máquina | KVM, Ubuntu 24.04.4, 1 vCPU / 1,9 GB / 38 GB, IPv4 pública propia (sin NAT), **sin IPv6** |
| Ubicación | **Dallas**: 1,3 ms a `tx-us-ping.vultr.com` frente a 38,7 ms a `nj-us-ping.vultr.com`, y la ruta pasa por `switch15-dfw1.trouble-free.net`. La geolocalización por IP no sirve para esto |
| Latencia desde La Paz | ICMP 131 ms de media, 0 % de pérdida (São Paulo: ~104 ms) |
| Puertos entrantes | **UDP 4001 y TCP 4001 llegan** desde fuera (listener temporal en el VPS, paquete enviado desde la Mac): el proveedor no los filtra |
| SSH (al contratar) | Entraba con la clave `id_ed25519` de la Mac, pero con **contraseña y login de root habilitados** (`50-cloud-init.conf`): a los 4 minutos de encenderse ya había 14 intentos fallidos desde 2 IPs. Corregido antes de desplegar (abajo) |
| Firewall (al contratar) | `ufw` no instalado; actualizaciones automáticas activas |

Dos correcciones a lo que se evaluó antes de contratar: el nodo de Nyx que se usó como
referencia **también está en Dallas**, no en Secaucus como dicen su nombre y sus documentos, y
la reseña según la cual Dallas no ofrece KVM era falsa. Consecuencia: este respaldo y el segundo
nodo de Nyx **comparten centro de datos**, no solo proveedor — un corte ahí tumba los dos, cosa
que para la redundancia *de Krypta* no importa (el primario está en Vultr São Paulo) pero sí
para el acoplamiento entre productos.

Lo que sigue en pie de la evaluación: VPS aparte de la caja de Nyx (ambos usan el 4001); leer sus
condiciones sobre P2P/proxy (su web no se deja leer de forma automatizada) y qué pasa al pasarse
de tráfico; y que no publica informe de transparencia, cosa que compensa el depósito ciego, no el
proveedor.

**Desplegado el mismo día**, en este orden:

1. **SSH solo con clave**: `/etc/ssh/sshd_config.d/00-krypta-hardening.conf`
   (`PasswordAuthentication no`, `KbdInteractiveAuthentication no`,
   `PermitRootLogin prohibit-password`). El prefijo `00-` es lo que importa: en `sshd_config.d`
   gana el **primer** valor leído, y `50-cloud-init.conf` lo activa. Validado con `sshd -t`
   antes de recargar, y comprobado desde fuera que la clave entra y que un intento solo con
   contraseña recibe `Permission denied (publickey)`.
2. **`ufw`**: entrada denegada por defecto; abiertos 22/tcp, 4001/tcp, 4001/udp y 443/tcp (la
   regla de SSH se añade y se comprueba **antes** de activar). `allow` y no `limit` en el 22:
   `deploy-vps.sh` abre varias conexiones seguidas y `limit` corta a partir de 6 en 30 s; sin
   contraseña, la fuerza bruta ya no tiene por dónde entrar. El 8081 (ws en claro) queda
   cerrado desde fuera, verificado.
3. **`deploy-vps.sh root@163.245.192.235`**: PeerID
   **`12D3KooWQf7ZM3kXxc76XEN3Aj8gxhYorSKViPEGF4zepQuMQVCM`**, `sysctl` de QUIC y retención del
   journal aplicados, sin aviso de buffer al arrancar. Sondas en verde: buzón, ciclo completo,
   wake, y latencia **p50 = 136 ms por TCP / 130 ms por QUIC** (la de QUIC prueba el UDP de
   punta a punta a través de `ufw`).
4. **`node.key` respaldada** en `~/keystores/krypta/krypta-node-dallas.key` (`600`), mismo
   SHA-256 que en el VPS.

Multiaddrs:

```
/ip4/163.245.192.235/tcp/4001/p2p/12D3KooWQf7ZM3kXxc76XEN3Aj8gxhYorSKViPEGF4zepQuMQVCM
/ip4/163.245.192.235/udp/4001/quic-v1/p2p/12D3KooWQf7ZM3kXxc76XEN3Aj8gxhYorSKViPEGF4zepQuMQVCM
```

**Sustituye a los nodos domésticos desde el 10 sep 2026**: `Libp2pNode.DEFAULT_BOOTSTRAP` pasa a
ser São Paulo + Dallas, sin el Mac ni el Windows. Tres consecuencias:

- **Solo llega a quien actualice.** Los móviles con una versión anterior siguen con la lista
  vieja (São Paulo + Mac + Windows), y los que guardaron una lista propia en Ajustes la
  conservan aunque actualicen: esos tienen que editarla a mano.
- **El Mac y el Windows ya están apagados**: el autor los retiró hacia el **8 sep 2026**
  (fecha aproximada), antes de lo que este documento recomendaba, que era esperar a que el
  parque estuviera actualizado y vaciar antes su buzón. Consecuencias: un móvil con la
  **versionCode 4** (1.3, subida a Play) solo conocía esos dos nodos, así que **se queda sin
  WAN** hasta que actualice; uno con la 5 o la 6 sigue funcionando por São Paulo, sin respaldo;
  y lo que hubiera en sus buzones al apagarlos se perdió. El autor confirmó (22 sep 2026) que en
  las dos máquinas se borraron `node.key`, el directorio del buzón y, en el Mac,
  `~/krypta/node.log`. Sus secciones de despliegue más abajo quedan como referencia histórica.
- **La prueba de failover con dos móviles cambia**: ahora es apagar São Paulo y comprobar que la
  entrega sigue por Dallas (ver PRUEBAS-PENDIENTES).

### Despliegue (un comando)

```bash
cd infra/node
# 1. Compila el binario Linux (Go puro, no hace falta Go en el VPS)
GOTOOLCHAIN=local CGO_ENABLED=0 GOOS=linux GOARCH=amd64 \
  go1.22.12 build -o dist/krypta-node-linux-amd64 .

# 2. Despliega (desde la Mac; pide sudo en el VPS)
bash deploy-vps.sh root@<IP_DEL_VPS>          # o: usuario@host arm64
```

[`deploy-vps.sh`](deploy-vps.sh) sube el binario a `/usr/local/bin/krypta-node`, crea el
usuario de sistema `krypta` y `/var/lib/krypta`, instala
[`krypta-node.service`](krypta-node.service) (`Restart=always`, arranca en el boot,
`LimitNOFILE=65535` porque libp2p abre muchos sockets), abre los puertos en ufw si está
activo, y al final imprime el PeerID y los multiaddrs para pegar en la app. Es **idempotente**:
relanzarlo actualiza el binario sin tocar el `node.key`, así que **el PeerID se conserva**.

> Si el `node.key` se pierde, el nodo cambia de PeerID y **los móviles ya instalados dejan de
> encontrarlo**. Guárdalo (`/var/lib/krypta/node.key`) antes de reinstalar la máquina.

Puertos: **4001/tcp** y **4001/udp** (libp2p) al exterior; **8081** es WebSocket en claro y
**no se abre**, lo consume el proxy TLS local.

### Puerto QUIC fijo (`-quicport`)

El nodo escuchaba QUIC en `udp/0` — puerto **efímero**, que es lo correcto detrás de
Cloudflare (el túnel no lleva UDP, así que QUIC ni se usa). En un VPS hay que fijarlo, porque
el multiaddr de bootstrap debe ser estable entre reinicios. De ahí la bandera `-quicport`
(default `0` = comportamiento anterior); la unidad systemd pasa `-quicport 4001`.

### TLS en 443 (desplegado en los dos VPS, 10 sep 2026)

Con IP pública el camino simple es TCP/QUIC en 4001. Pero hay wifis públicas y redes
corporativas que bloquean todo lo que no sea 443, y al retirar los nodos domésticos —los únicos
con `wss`— esos usuarios se habrían quedado **sin ningún nodo**. Así que los dos VPS sirven
también `wss/443` con **Caddy** delante del `ws` local:

| Nodo | Nombre (A, nube gris) | Línea en `DEFAULT_BOOTSTRAP` |
|---|---|---|
| São Paulo | `krypta-sp.neto.chat` → `216.128.169.83` | `/dns4/krypta-sp.neto.chat/tcp/443/wss/p2p/12D3KooWBwcb…Muk5` |
| Dallas | `krypta-dal.neto.chat` → `163.245.192.235` | `/dns4/krypta-dal.neto.chat/tcp/443/wss/p2p/12D3KooWQf7Z…QVCM` |

Se instala con [`deploy-caddy.sh`](deploy-caddy.sh) (`bash infra/node/deploy-caddy.sh
root@<IP> <dominio>`), que comprueba antes que el nombre resuelve a la IP del VPS — con la nube
**naranja** resolvería a Cloudflare, el tráfico volvería a pasar por ellos y el WebSocket se
reciclaría. Lo que hace y por qué:

- **Repositorio oficial de Caddy** (2.11.4 al instalar), no el paquete de Ubuntu.
- **Certificado por TLS-ALPN en el 443** (`disable_http_challenge`): el 80 sigue cerrado en `ufw`.
  Let's Encrypt, renovación automática (el primero caduca el 9 dic 2026).
- **Sin log de accesos** y el log general con un filtro que borra IP, puerto y cabeceras del
  cliente: la misma regla de §6.5 del modelo de seguridad. Verificado tras tráfico real por
  `wss`: la IP de origen no aparece ni en el journal de Caddy ni en `/var/log/syslog`.
- Comprobado con `check-nodes.sh` sobre las líneas `wss`: buzón, wake, relay, ida y vuelta y
  depósito ciego pasan por Caddy.
- **Sirve el contacto de seguridad** (desde el 12 sep 2026): `/.well-known/security.txt` (RFC 9116)
  sale de [`security.txt`](security.txt), que el script copia a `/etc/caddy/www/`; solo esa ruta va
  a `file_server` y todo lo demás sigue yendo al `ws` del nodo. Verificado en los dos VPS: HTTP 200
  `text/plain`, `check-nodes.sh` en verde por `wss` y por `tcp`, y la IP de la petición ausente del
  journal y de syslog. **El campo `Expires` vence el 1 sep 2027**: renovarlo y relanzar el script en
  los dos VPS antes de esa fecha. La política completa está en [SECURITY.md](../../SECURITY.md).

**Dos consecuencias que hay que conocer.** (1) **El orden de marcado**: libp2p trata `wss` como
TCP y, dentro de TCP, marca primero el **puerto más bajo** — 443 antes que 4001. Sin corregirlo,
los móviles habrían preferido pasar por Caddy. El puente usa un ranker propio
([`dial_ranker.go`](../../native-bridge/libp2p/dial_ranker.go)) que retrasa la vía WebSocket 1 s
por detrás de la directa, así que `wss` solo entra cuando el 4001 no conecta — y, desde el 12 sep
2026, si aun así quedan las dos abiertas (pasaba en arranques en frío: dials solapados de varios
llamadores), el puente **cierra la WebSocket** en cuanto hay directa
([`conn_prune.go`](../../native-bridge/libp2p/conn_prune.go)). (2) **Detrás de
Caddy todos llegan desde `127.0.0.1`**: libp2p no limita conexiones por IP en loopback, y el
relay reparte **un solo** cupo de 256 reservas por IP entre todos los usuarios que entren por
`wss`. Vale para una vía de respaldo; no valdría si fuese la principal.

La configuración que escribe el script, para referencia:

```caddyfile
krypta3.tudominio.com {
    reverse_proxy localhost:8081
}
```

Con eso el bootstrap `wss` es `/dns4/krypta3.tudominio.com/tcp/443/wss/p2p/<PeerID>`, igual
que el de Cloudflare pero sin el reciclado de conexiones.

### Validación antes de ponerlo en `DEFAULT_BOOTSTRAP`

Las mismas sondas que se usaron con el nodo Windows, desde la Mac:

```bash
export PATH="/usr/local/bin:$HOME/go/bin:$PATH"
cd native-bridge/libp2p
MBX_ADDR=/ip4/<IP>/tcp/4001/p2p/<PeerID> go test -run TestMailboxFetchAgainstLiveNode -v ./...
WAKE_ADDR=/ip4/<IP>/tcp/4001/p2p/<PeerID> go test -run TestWakeAgainstLiveNode -v ./...
# Ciclo completo (A deposita → nodo → B retira, payload y remitente verificados). Las dos de
# arriba solo comprueban que el protocolo responde; esta prueba que un mensaje llega entero:
MBX_ADDR=/ip4/<IP>/tcp/4001/p2p/<PeerID> go test -run TestMailboxRoundTripAgainstLiveNode -v ./...
# Latencia real (es un relay de voz/vídeo: este número decide si la región elegida sirve):
PING_ADDR=/ip4/<IP>/tcp/4001/p2p/<PeerID> go test -run TestPingAgainstLiveNode -v ./...
```

Cuando pasen, añádelo en el móvil por Ajustes → "Nodos WAN (bootstrap)" y, una vez validado
en vivo, muévelo a `Libp2pNode.DEFAULT_BOOTSTRAP` **como primera línea** (nodo primario),
dejando el de Windows de secundario. La Mac Catalina puede jubilarse a máquina de desarrollo.

> Recuerda que `DEFAULT_BOOTSTRAP` **solo afecta a instalaciones nuevas**: `savedBootstrap()`
> cae al default únicamente si la preferencia está *ausente*, así que un móvil que ya guardó
> la suya se queda con la lista vieja (le pasó al TECNO en julio; se arregló borrando la pref
> con `run-as`). Con la app aún sin publicar da igual; si llega un nodo nuevo cuando ya haya
> usuarios, hará falta fusionar el default con la pref guardada.

## Segundo nodo en Windows (multi-nodo / failover)

> **Estado (16 jul 2026): DESPLEGADO.** Corre en el PC Windows del autor, expuesto como
> `krypta2.neto.chat`; PeerID `12D3KooWNGNzFsntPcabJ3DxmYKuXzSD6skeTaeepsnbntc6JTEm`
> (verificado con las sondas de buzón/wake desde la Mac). **Retirado de
> `Libp2pNode.DEFAULT_BOOTSTRAP` el 10 sep 2026**, junto con el Mac: los sustituye el VPS de
> Dallas (ver «Nodo de respaldo»). Sigue encendido mientras queden móviles con la versión
> anterior, que aún lo usan.

El nodo es Go puro: para Windows basta **cross-compilar un `.exe` y ejecutarlo** (no hay
que instalar Go en el PC). Binario ya compilado (x64):
[`dist/krypta-node-windows-amd64.exe`](dist/krypta-node-windows-amd64.exe). Recompilar:

```bash
cd infra/node
GOTOOLCHAIN=local CGO_ENABLED=0 GOOS=windows GOARCH=amd64 \
  go1.22.12 build -o dist/krypta-node-windows-amd64.exe .
```

> Cada nodo tiene su **propia identidad**: el `node.key` de Windows se crea solo la primera
> vez y su PeerID es distinto del nodo de la Mac. No copies el `node.key` de un nodo a otro.

### Fase A — arrancarlo en la LAN

1. Copia el `.exe` al PC, p. ej. a `C:\krypta\`.
2. (Recomendado) Reserva la IP del PC en el router (DHCP reservation) para que no cambie.
3. Ábrelo desde `cmd`/PowerShell:
   ```bat
   cd C:\krypta
   krypta-node-windows-amd64.exe -key C:\krypta\node.key -wsport 8081
   ```
   Windows Defender Firewall preguntará al primer arranque: **permite redes privadas**
   (si no pregunta: Panel de control → Firewall → permitir una aplicación, o abre los
   puertos TCP 4001 y 8081 a mano). Anota el **PeerID** que imprime.
4. Que el PC no se duerma: Configuración → Sistema → Energía → suspensión **Nunca**
   (al menos enchufado).
5. Prueba desde la Mac (debe dar `400`/`426`, no "connection refused"):
   ```bash
   curl -s -o /dev/null -w "%{http_code}\n" http://<IP_LAN_DEL_PC>:8081
   ```
6. **Prueba LAN con el móvil en la misma WiFi**: añade en "Nodos WAN (bootstrap)" una
   segunda línea `/ip4/<IP_LAN_DEL_PC>/tcp/4001/p2p/<PeerID_windows>` y Aplicar.

### Fase B — exponerlo a internet (nodo WAN real)

Dos variantes; la B2 es la de verdad redundante:

- **B1 (rápida, reutiliza el túnel de la Mac):** en Cloudflare → Zero Trust → Tunnels →
  (túnel existente) → Public Hostname → Add: Subdomain `krypta2` · Domain `neto.chat` ·
  Service **HTTP** → `http://<IP_LAN_DEL_PC>:8081`. No se instala nada en Windows, pero si
  la Mac (cloudflared) cae, caen ambos nodos — vale para probar failover del *proceso* nodo.
- **B2 (independiente):** instala cloudflared en el PC (`winget install Cloudflare.cloudflared`),
  crea un **segundo túnel** en el dashboard (Zero Trust → Tunnels → Create), instálalo como
  servicio con el token que te da (`cloudflared service install <TOKEN>`, arranca con
  Windows) y añádele el Public Hostname `krypta2.neto.chat` → **HTTP** → `http://localhost:8081`.

Comprobación desde cualquier red (debe responder `101` + saludo multistream):
```bash
npx wscat -c wss://krypta2.neto.chat
```
Multiaddr del segundo nodo para la app:
```
/dns4/krypta2.neto.chat/tcp/443/wss/p2p/<PeerID_windows>
```

### Fase C — la prueba de failover (PRUEBAS-PENDIENTES, multi-nodo)

1. En **ambos** móviles, "Nodos WAN (bootstrap)" con las dos líneas (Mac + Windows) → Aplicar.
2. Verifica el caso normal: mensaje con el receptor cerrado → llega (por cualquiera).
3. **Apaga el nodo de la Mac** (`launchctl unload ~/Library/LaunchAgents/chat.neto.krypta.node.plist`).
4. Con la app del receptor cerrada, envía un mensaje: debe salir **SENT** (buzón del nodo
   Windows) y llegar con notificación al abrir/despertar el receptor.
5. Reactiva el nodo de la Mac (`launchctl load …`).

Cuando el nodo Windows quede estable, añadir su multiaddr a `Libp2pNode.DEFAULT_BOOTSTRAP`
(segunda línea) para que los móviles lo traigan de serie.

### Mantenerlo vivo al arrancar Windows (opcional)

Programador de tareas → Crear tarea básica → Desencadenador "Al iniciar el equipo" →
Acción "Iniciar un programa" → `C:\krypta\krypta-node-windows-amd64.exe` con argumentos
`-key C:\krypta\node.key -wsport 8081`. En Propiedades: "Ejecutar tanto si el usuario
inició sesión como si no" y desmarcar "Detener si se ejecuta más de…".

## Vigilancia de los nodos

Hasta el 8 sep 2026 no había ninguna: si un nodo se caía, o se quedaba con un binario viejo,
nadie se enteraba. Ese día el VPS —el nodo **primario**— pasó dos días sirviendo el binario
anterior a la capa anti-abuso, y solo se descubrió mirando a mano.

```bash
bash infra/node/check-nodes.sh        # calla si todo va bien; sale != 0 si algo falla
bash infra/node/check-nodes.sh -v     # detalle siempre
```

Comprueba cada nodo de `DEFAULT_BOOTSTRAP` (los lee de la constante, para no desincronizarse
de la app) en cuatro frentes:

| Sonda | Qué detecta |
|---|---|
| `buzón` | El nodo no responde `/krypta/mbx/get` — caído, o binario sin buzón |
| `wake` | No acepta la suscripción de aviso |
| `relay` | Ofrece relay **sin límites** → corre un binario anterior al anti-abuso, hay que redesplegar |
| `vuelta` | Depósito y retirada reales, byte a byte, con identidades efímeras (se limpia solo) |
| `ciego` | Sirve el **depósito ciego** (v2): direccionado por etiqueta y sin remitente |

Dos de ellas dicen además **qué binario** corre el nodo, sin entrar en la máquina: la del
relay separa "con anti-abuso" de "sin él" (en Circuit Relay v2 la respuesta de reserva solo
trae el límite cuando existe), y la del depósito ciego separa v2 de v1 —contra un nodo antiguo
el depósito cae a v1 y no queda nada bajo la etiqueta—. Lo que ninguna distingue son versiones
posteriores entre sí: para eso, `sha256sum /usr/local/bin/krypta-node` en la máquina, contra el
`shasum -a 256` del binario de `dist/`.

### Que se ejecute solo

En la Mac de desarrollo, que es donde están el repo y Go:

```bash
cp infra/node/chat.neto.krypta.check.plist ~/Library/LaunchAgents/
launchctl load ~/Library/LaunchAgents/chat.neto.krypta.check.plist
```

Cada 15 minutos, log en `/tmp/krypta-check.log` y **aviso del sistema al cambiar el estado**
(`--notify`): cuando algo empieza a fallar (el aviso dice qué nodo), cuando cambia lo que falla y
cuando se recupera. No en cada pasada: un aviso cada 15 minutos durante una caída acaba ignorado.
El estado va en `~/Library/Caches/krypta-check.state`. Para desmontarlo, `launchctl unload` con la
misma ruta. **Cargado en la Mac de desarrollo el 12 sep 2026** (hasta entonces el plist existía
pero nunca se había instalado, así que no había vigilancia de verdad).

**Coste.** Las sondas se compilan una vez en un binario de test (`$TMPDIR/krypta-check/probes.test`)
y se reconstruye solo si cambia algún `.go`, `go.mod` o `go.sum`. Antes cada sonda era un `go test`
que volvía a enlazar libp2p: medido el 12 sep, **70 s y 84 s de CPU por pasada** —casi un 10 % de un
núcleo sostenido— frente a **~23 s y 1,2 s de CPU** ahora, casi todo espera de red.

**La Mac tiene que estar despierta.** Esto vigila **desde la Mac**, y launchd no ejecuta nada
mientras duerme: con el `sleep 1` que tenía en `pmset`, una caída de madrugada no avisaba hasta que
la Mac despertara. **Decidido el 12 sep 2026: la Mac se deja sin suspensión** en vez de montar un
canal de alerta fuera de ella. Compruébalo con `pmset -g` (`sleep` debe ser `0`); si un día vuelve a
dormirse, esta vigilancia deja de serlo sin avisar.

**Solo el modo desatendido (`--notify`) lleva el estado.** Una pasada a mano (`-v`, o con nodos
concretos) no lo lee ni lo escribe. Se aprendió el mismo día: una comprobación manual de Dallas,
lanzada segundos después de que launchd registrara su caída durante un redespliegue, sobrescribió el
estado con «todo bien» y la vigilancia ya no habría avisado de la recuperación.

Con cron sería la línea equivalente:

```cron
*/15 * * * * /bin/bash /ruta/al/repo/infra/node/check-nodes.sh >> /tmp/krypta-check.log 2>&1
```

## En la app (ambos móviles)

Pega tu multiaddr `/ip4/<IP_PUBLICA>/tcp/4001/p2p/<PeerID>` en el campo **"Nodo WAN
(bootstrap)"** y pulsa OK. La app se une a la DHT y empieza a anunciarse/buscar por
rendezvous (`HKDF(sharedSecret, día)`) por cada contacto. Cuando dos contactos coinciden,
se conectan y los mensajes (E2EE) fluyen aunque no estén en la misma WiFi.

> Limitación actual: si ambos están tras NAT simétrico/CGNAT, hará falta que el tráfico pase
> por el **relay** del nodo (ya activado) y/o **DCUtR**; eso es el gate de NAT que se valida
> con 2 móviles en redes de operadora distintas.
