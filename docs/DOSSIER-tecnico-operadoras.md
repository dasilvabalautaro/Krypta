# Krypta — dossier técnico para operadoras de telecomunicaciones

*19 oct 2026 · 4000MSNM S.R.L. · estado del código en `dc019aa` (versión 1.7, protocolo v4)*

Este documento explica Krypta de punta a punta para preparar reuniones técnicas y demostraciones
en vivo con operadoras. Va de lo general a lo concreto: qué es y qué problema resuelve (§1), cómo
está construido (§2–§9), qué ve cada actor, incluida la propia operadora (§10), en qué estado está
y qué no hace todavía (§11–§12), cómo se ha comprobado (§13), dónde puede encajar una operadora
(§14), un guion de demostración (§15) y respuestas a las preguntas difíciles que es razonable
esperar (§16). Al final hay un glosario (§17).

**Regla de este documento:** todo lo que dice está respaldado por código, tests o mediciones del
repositorio. Lo que solo está diseñado, o probado en un solo móvil, se dice así. En una reunión
técnica, prometer de menos es mucho más seguro que prometer de más: cualquier ingeniero de la otra
parte puede leer el código, porque es público.

---

## 1. Resumen ejecutivo

**Krypta es una mensajería cifrada de extremo a extremo para Android, sin servidor central, sin
cuentas y sin número de teléfono.** Los móviles se encuentran y se hablan directamente entre sí
sobre [libp2p](https://libp2p.io) (la pila de red P2P de IPFS y Ethereum). Cuando el destinatario
está desconectado, el mensaje cifrado espera en un buzón de un nodo de infraestructura, que no
puede leerlo.

| | Mensajería convencional | Krypta |
|---|---|---|
| Identidad | Número de teléfono o cuenta | Un par de claves generado en el móvil; la clave pública **es** la dirección |
| Directorio de usuarios | Servidor central | No existe |
| Ruta del mensaje | Siempre por el servidor | Directa entre móviles; por relay o buzón solo si hace falta |
| Avisos en segundo plano | Google FCM / Apple APNs | Canal propio con el nodo (`wake`), sin Google |
| Qué guarda el servidor | Cuentas, contactos, a veces copias | Solo sobres cifrados en espera (máx. 7 días) |

Funcionalidad entregada: texto, fotos, archivos de hasta 8 MB, notas de voz, GIF y stickers,
respuestas con cita, acuses de lectura, **llamadas de voz y vídeo cifradas**, verificación de
identidad por número de seguridad o QR, bloqueo de contactos, copia de seguridad cifrada, bloqueo
de la app con biometría y bloqueo de capturas en el chat.

**Estado:** Google Play aprobó el paso a producción el 18 oct 2026. La versión 1.7 (protocolo v4)
está compilada para producción. El código es público (MIT o Apache-2.0). Hay un **problema abierto
de entrega en segundo plano** en algunos fabricantes (§12.1) y la criptografía propia **no ha
tenido revisión externa** (§12.2).

---

## 2. Arquitectura general

```
  ┌──────────────── Móvil A ────────────────┐                ┌──────────── Móvil B ────────────┐
  │ UI (Jetpack Compose)                    │                │                                 │
  │ ChatService: cifrar → guardar → enviar  │                │  recibir → abrir → guardar      │
  │ Ratchet · Buzón ciego · Llamadas        │                │                                 │
  │ SQLCipher · Android Keystore            │                │                                 │
  │ go-libp2p (TCP, QUIC, WebSocket)        │                │                                 │
  └──────┬───────────────────────────┬──────┘                └───────┬─────────────────────────┘
         │      ① conexión directa   │  (hole punching DCUtR)        │
         │  ◀════════════════════════╪══════════════════════════════▶│
         │                           │                               │
         │ ② relay / ③ buzón / wake  │                               │
         ▼                           ▼                               ▼
  ┌─────────────────────────────────────────────────────────────────────────────┐
  │  Nodos de infraestructura (un solo binario Go)                              │
  │  bootstrap · DHT Kademlia · Circuit Relay v2 · buzón cifrado · wake         │
  │  São Paulo (Vultr)  —  Dallas (InterServer)                                 │
  └─────────────────────────────────────────────────────────────────────────────┘
```

Tres ideas sostienen el diseño:

1. **Descentralizar la confianza, no necesariamente la infraestructura.** Hay nodos, pero no
   pueden leer nada: la confidencialidad no depende de ellos. Sí dependen de ellos la
   disponibilidad (relay, buzón) y parte de los metadatos (§10).
2. **La dirección es la clave.** Sin cuentas ni directorio, no hay base de datos de usuarios que
   filtrar, vender o entregar.
3. **Directo primero.** Cada conversación que se establece directamente entre móviles es una que
   ningún servidor ve pasar.

### 2.1 Componentes del software

| Módulo | Lenguaje | Qué hace |
|---|---|---|
| `:app` | Kotlin / Compose | Interfaz, servicio en primer plano, avisos, motores de audio y vídeo (MediaCodec), adjuntos cifrados |
| `:p2p-signaling` | Kotlin | Lógica de mensajería: `ChatService`, doble ratchet, buzón ciego, rendezvous, llamadas, copia `.krbk` |
| `:data` | Kotlin | Base de datos Room cifrada con SQLCipher (esquema v11, migraciones probadas) |
| `:core` | Kotlin | Dominio puro: modelos e interfaces, sin Android |
| `:native-bridge` | Go → AAR | go-libp2p compilado con gomobile y envuelto para Kotlin |
| `infra/node` | Go | El nodo de infraestructura |

Tamaño aproximado: ~17.000 líneas de Kotlin de producción y ~9.000 de tests; ~3.200 líneas de Go
propias entre el puente y el nodo. 366 tests JVM/instrumentados en Kotlin y 81 en Go.

### 2.2 Qué es de terceros y qué es propio

- **De terceros, estándar:** go-libp2p (DHT, relay, hole punching, Noise/TLS, QUIC), X25519,
  Ed25519, AES-256-GCM, HMAC-SHA256, SQLCipher, Android Keystore, MediaCodec (Opus, AMR-WB,
  H.264), Camera2, ZXing (QR), Caddy (TLS en 443).
- **Propio:** la combinación — el protocolo de mensajería y su doble ratchet por épocas, el
  descubrimiento por rendezvous diario, el buzón ciego con aviso integrado, el nodo, las llamadas
  sobre streams libp2p (sin WebRTC) y la mecánica de entrega en Android. La única primitiva
  criptográfica escrita a mano es HKDF (38 líneas), fijada contra los vectores del RFC 5869.

---

## 3. Identidad y acuerdo de claves

**Generación.** En el primer arranque el móvil genera un par **Ed25519**. Su clave pública va
embebida en el **PeerID** (formato libp2p, `12D3KooW…`), que es la dirección del usuario. La
privada se guarda **envuelta con una clave AES del Android Keystore** (en el TEE del chip, no
exportable).

**Añadir un contacto** es pegar o escanear su PeerID. No hay intercambio en línea ni servidor de
claves:

```
S = X25519( mi_privada_convertida_a_Montgomery , pública_del_contacto_dentro_de_su_PeerID )
```

`S` (32 bytes) es simétrico (A y B obtienen el mismo), no se negocia, **no se guarda en disco**
(se recalcula al leer el contacto) y es la raíz de todo lo demás: claves de mensaje, punto de
encuentro diario, etiquetas del buzón y claves de llamada, cada una con su etiqueta de dominio
HKDF distinta.

**Anti-suplantación.** Como el PeerID contiene la clave, la matemática no admite intermediario; el
único ataque es **sustituir el PeerID** en el canal por el que se comparte. Para eso existe el
**número de seguridad** (60 dígitos, igual en los dos móviles, `SHA-256` de ambos PeerIDs) y la
**verificación por QR**. Un contacto verificado lleva un escudo en la interfaz; uno sin verificar,
un aviso permanente en el chat.

**Límite que hay que decir:** no hay revocación. Si roban la identidad, la salida es generar otra
y que los contactos vuelvan a añadirte. La rotación firmada está diseñada pero no implementada.

---

## 4. Descubrimiento sin directorio (rendezvous diario)

Dos contactos necesitan encontrarse en internet sin que nadie pueda listar quién busca a quién:

```
rendezvous(fecha) = HKDF( S , "krypta-rdv:" ‖ AAAA-MM-DD (UTC) )   → 32 bytes
```

Los dos móviles **anuncian y buscan esa misma clave** en una DHT Kademlia. Propiedades:

- **No enumerable:** sin `S` no se puede calcular. La DHT nunca ve números de teléfono, correos ni
  identificadores estables.
- **Rotativo:** cambia cada día UTC; la clave de hoy no se liga a la de ayer sin `S`. Durante 2 h a
  cada lado de la medianoche se usan las dos claves contiguas para tolerar relojes desfasados.
- **Coste:** un anuncio por contacto en cada ciclo WAN.

**Lo que no oculta** (está documentado): los nodos que almacenan esos registros ven qué dos
PeerIDs comparten cada punto de encuentro del día, es decir, el grafo de parejas activas. No queda
en disco, pero está en memoria del nodo (§10).

El descubrimiento en red local (mDNS) existe, pero está **apagado de serie**: anunciaría el PeerID
a toda la WiFi.

---

## 5. Transporte y travesía de NAT

Esta es la sección más relevante para una operadora.

### 5.1 Pila de red

Cada móvil ejecuta un host **go-libp2p** completo con:

| Transporte | Puerto en los nodos | Uso |
|---|---|---|
| TCP | `4001/tcp` | Vía preferida hacia los nodos |
| QUIC (sobre UDP) | `4001/udp` | Vía directa, también entre móviles tras hole punching |
| WebSocket seguro | `443/tcp` (`wss`, con Caddy) | Respaldo para redes que solo dejan salir por 443 |

Todo el tráfico va además dentro del canal seguro de libp2p (**Noise** o **TLS 1.3**), salto a
salto, y el contenido lleva su propio cifrado de extremo a extremo por encima (§7). Son **dos
capas independientes**.

El puente tiene tres ajustes propios sobre libp2p:

- **Orden de marcado** (`dial_ranker.go`): las direcciones directas (TCP/QUIC) se marcan antes que
  las WebSocket, que esperan 1 s. Sin esto, el ranker estándar habría preferido el 443.
- **Poda de conexiones** (`conn_prune.go`): si con un nodo hay a la vez una conexión directa y una
  WebSocket, se cierra la WebSocket, salvo que lleve una llamada en curso.
- **Filtro de entrada** (`gater.go`): solo se aceptan conexiones **entrantes** de contactos no
  bloqueados y de los nodos. Un desconocido que conozca el PeerID no puede conectar, y así tampoco
  puede provocar el hole punching que le revelaría la IP pública del móvil.

### 5.2 Cómo se conectan dos móviles tras NAT

```
1. Ambos mantienen una reserva en el relay del nodo (Circuit Relay v2, renovada cada 30 s)
   y anuncian su dirección de circuito  /p2p/<nodo>/p2p-circuit/p2p/<móvil>.
2. A encuentra a B por el rendezvous de la DHT y conecta a través del relay.
3. Por esa conexión, DCUtR coordina un hole punching simultáneo (TCP y QUIC).
4. Si el agujero se abre: conexión directa móvil-a-móvil; el relay deja de ver el tráfico.
   Si no (NAT simétrico, CGNAT estricto, firewall): la conversación sigue por el relay.
```

**Dato honesto y abierto:** la tasa real de conexión directa en redes móviles **no se ha medido**.
Era la puerta de viabilidad de la Fase 0 del plan («dos teléfonos con SIM de operadoras distintas
tras CGNAT real») y quedó bloqueada por falta de hardware. Lo que sí está verificado en vivo es la
mensajería por relay entre dos móviles tras NAT. Es un punto natural de colaboración (§14).

### 5.3 Consumo y dimensionado

| Flujo | Cifra | Fuente |
|---|---|---|
| Voz | Opus 48 kHz a **24 kbps**, paquetes de 20 ms (AMR-WB si el móvil no codifica Opus) | `MediaCodecAudioEngine` |
| Vídeo | H.264 **320×240, ~250 kbps, 12 fps**, keyframe cada 1 s | `MediaCodecVideoEngine`; a 640×480 la vía relayed por WebSocket se saturaba |
| Vídeo por relay | ~**112 MB/h** | Medido para fijar los topes del relay |
| Ciclo WAN | cada **30 s** sin canal de aviso, cada **3 min** con él | `WanLoop` |
| Keepalive del aviso | un `ping` cada **50 s** | `wake.go` |
| Mensaje de texto | 102 bytes de cabecera del ratchet + contenido relleno a tramos de 160 B | Especificación §5.3 y §6 |
| Latencia | p50 = **107 ms** desde La Paz al nodo de São Paulo | Medido el 7 ago 2026 |

Topes del relay por nodo: **4096 reservas totales, 256 por IP, 2048 por ASN**, y por conexión
relayada 8 GiB o 6 h. **Esto importa con CGNAT:** muchos abonados comparten una IP pública, y el
tope de 256 reservas por IP podría alcanzarse con suficiente adopción detrás de una sola IP de
salida. Es un parámetro del nodo, ajustable, que convendría dimensionar con datos de la operadora.

**El consumo de batería con la app cerrada no está medido todavía.** Es una de las dos condiciones
que el proyecto se puso para dar por buena la entrega en segundo plano (§12.1).

---

## 6. Entrega de mensajes

Cada mensaje es un **sobre** (`MessageEnvelope`) con un tipo por función: texto `T`, imagen `I`,
meta de archivo `F`, trozo de archivo `K`, acuse de lectura `R`, señal de llamada `C`, cita `Y` y
anuncio de capacidades `V`. El sobre viaja siempre cifrado. La ruta es, por orden:

```
                ┌──── ① directo  /krypta/msg/1.1.0 ──── receptor guarda → responde 1 byte (acuse)
 enviar ────────┤
                ├──── ② buzón del nodo (si no hay acuse) ── el receptor lo retira y confirma
                │
                └──── ③ FAILED → se reintenta en cada ciclo WAN, y a mano tocando la burbuja
```

**Garantía central: acuse tras persistir, en las dos vías.** El receptor primero guarda y después
confirma. Por la vía directa, el emisor solo da el mensaje por enviado si recibe el byte de acuse;
si no llega en 20 s, lo deposita en el buzón. Por el buzón, el nodo solo borra lo que el receptor
confirmó haber guardado; lo demás se reentrega en la siguiente retirada. Un mensaje duplicado (por
ejemplo, acuse perdido y además depositado) se reconoce por su id y no se vuelve a mostrar.

**Buzón** (en el nodo): sobres de hasta 64 KiB, 200 mensajes o 5 MiB por destinatario, **7 días**
de vida. Reparto justo por remitente (un desconocido no puede llenar el buzón de otro y dejarle sin
entrega) y límites de ritmo en depósito y retirada. Con varios nodos, se deposita en el primero
que acepte y se retira de todos.

**Buzón ciego.** Entre contactos con versiones actuales, el sobre no se deposita a nombre del
PeerID sino bajo una **etiqueta opaca** que solo la pareja puede calcular:

```
etiqueta = HKDF( S , "krypta-mbx:" ‖ semana ‖ ":" ‖ dirección )
```

El disco del nodo guarda `etiqueta → sobre, hora`, sin remitente ni destinatario.

**Aviso sin Google (`wake`).** El móvil mantiene abierto un stream `/krypta/wake/1.0.0` con cada
nodo. Cuando alguien le deposita algo, el nodo escribe `{"wake":true}` (sin contenido ni
remitente) y el móvil retira el buzón al instante: la entrega pasa de «hasta 30 s» a unos 3 s
(medido en vivo). No usa Firebase Cloud Messaging ni ningún servicio de Google.

**Archivos.** Se trocean en piezas de 48 KiB, cada una cifrada y entregada por la misma ruta. El
receptor las va guardando en disco, cifradas, mientras llegan, así que una transferencia a medias
sobrevive a que el sistema mate el proceso.

**Mantener vivo el proceso en Android.** Servicio en primer plano de tipo `specialUse` (el tipo
`dataSync` se corta a las 6 h en Android 15), alarma de latido como red de seguridad, rearranque
tras reiniciar el móvil, reconexión inmediata al cambiar de red (WiFi ↔ datos) y solicitud de
exención de optimización de batería.

---

## 7. Criptografía

### 7.1 Primitivas

| Uso | Primitiva |
|---|---|
| Identidad | Ed25519 |
| Acuerdo de claves | X25519 (RFC 7748) |
| Derivación | HKDF-SHA256 (RFC 5869) y HMAC-SHA256 |
| Cifrado autenticado | AES-256-GCM (nonce de 96 bits, tag de 128) |
| Copia de seguridad | PBKDF2-HMAC-SHA256, 310.000 iteraciones |
| Transporte | Noise / TLS 1.3 de libp2p |

### 7.2 Doble ratchet por épocas

Es una variante propia del Double Ratchet de Signal, diseñada para funcionar **sin servidor de
prekeys**:

- Una **época** es el par de claves efímeras X25519 vigentes de los dos lados. Cada mensaje lleva
  la propuesta de clave para la época siguiente; en cuanto un lado tiene la del otro, avanza.
  No hay roles de iniciador y respondedor, que en Signal requieren el servidor.
- En cada época, la raíz se renueva con un X25519 nuevo, y cada mensaje usa una clave de un solo
  uso derivada por una cadena HMAC. La clave privada efímera consumida no se guarda.
- El avance del ratchet se guarda en la **misma transacción** que el mensaje, y **antes** de que
  los bytes salgan: si no, un envío fallido reutilizaría clave y nonce.
- Cada conversación se serializa con un `Mutex` para que dos operaciones simultáneas nunca usen el
  mismo estado.

**Qué da y qué no** (redacción que conviene respetar en una reunión): el ratchet está **diseñado
para dar secreto hacia adelante** y está desplegado, pero **no es todavía una garantía**. La época
0 de cada conversación no lo tiene; entre dos móviles reales solo se ha verificado la conversación
normal, no los casos límite (reentrega del buzón, archivo grande cruzando un cambio de época,
pérdida de estado, llamada); y nadie de fuera lo ha revisado.

### 7.3 Versiones del protocolo y negociación

Cada móvil anuncia su versión dentro de un sobre `V`, y cada capacidad se activa por contacto según
lo que ese contacto anunció. **La versión no es un umbral único**: cada capacidad tiene su mínimo.

| Capacidad | Versión mínima del contacto |
|---|---|
| Ratchet, clave de llamada negociada, buzón ciego | 2 |
| Relleno de tamaño por tramos | 3 |
| Raíz con salidas independientes y época 0 atada | 4 (la actual) |

Esto permite actualizar a los usuarios poco a poco: dos móviles con versiones distintas siguen
hablando con lo que ambos entienden. La versión aprendida de un contacto **nunca baja**, para que
la red no pueda degradar a una pareja.

### 7.4 Relleno de tamaño

Desde la v3, el contenido se rellena a tramos (múltiplos de 160 B hasta 4 KiB, de 1 KiB hasta
64 KiB). Los acuses de lectura, las señales de llamada y los textos cortos miden lo mismo en la
red. No oculta que una ráfaga de trozos de 48 KiB es un archivo ni que una foto pesa más que un
texto.

### 7.5 Llamadas

- **Señalización** (invitar, aceptar, rechazar, colgar, ocupado) por sobres `C`, por la misma ruta
  que los mensajes, así que una invitación también llega por el buzón.
- **Clave por llamada negociada:** cada lado aporta 32 bytes aleatorios y
  `K_call = HKDF(k_llamante ‖ k_contestador, S, "krypta-call-key-v2:" ‖ callId)`.
- **Medios** por streams libp2p propios, `/krypta/call/1.0.0` (audio) y `/krypta/video/1.0.0`
  (vídeo), **sin WebRTC**. Cada trama va cifrada con AES-GCM; el relay solo mueve bytes opacos.
- Voz y vídeo van por canales independientes: si el vídeo se satura, descarta cuadros hasta el
  siguiente keyframe y la voz no se corta.

---

## 8. Seguridad en el dispositivo

| Dato | Protección |
|---|---|
| Identidad Ed25519 | Envuelta con clave AES del Android Keystore (TEE) |
| Mensajes y contactos | Base de datos entera cifrada con **SQLCipher**; su clave, envuelta por el Keystore; `secure_delete` activo |
| Adjuntos, notas de voz, GIF | Cifrados en disco con AES-256-GCM (`FileVault`) |
| Secreto compartido por contacto | No se guarda: se recalcula |
| Copia de Google Drive | Desactivada (`allowBackup=false`) |
| Copia de seguridad | Archivo `.krbk` cifrado con la frase del usuario (identidad y contactos, **no** mensajes) |
| Pantalla del chat | `FLAG_SECURE`: sin capturas, grabación ni miniatura en recientes |
| Acceso a la app | Bloqueo opcional con huella, cara o PIN del móvil |
| Avisos | Contenido configurable: todo, solo nombre o nada |

Lo que esto no cubre: un móvil con root o con malware dentro del proceso puede pedirle las claves
al TEE igual que la app.

---

## 9. Infraestructura

**Un solo binario Go** (`infra/node`) hace de bootstrap, servidor DHT, Circuit Relay v2, buzón y
canal de aviso. Hoy hay dos nodos, ambos operados por 4000MSNM S.R.L., en dos proveedores
distintos:

| Nodo | Proveedor | Dominio | Rol |
|---|---|---|---|
| São Paulo | Vultr | `krypta-sp.neto.chat` | Primario |
| Dallas | InterServer | `krypta-dal.neto.chat` | Respaldo |

- Los móviles se conectan a los dos. La DHT, el relay y el aviso funcionan con cualquiera; si uno
  cae, la mensajería sigue por el otro.
- **Los registros del nodo no contienen PeerIDs, IPs ni etiquetas de buzón**, y Caddy (TLS en 443)
  no registra accesos. Hay un test que fija ese comportamiento.
- **Monitorización:** `check-nodes.sh` prueba cada 15 min buzón, aviso y relay de los dos nodos con
  una ida y vuelta real.
- **Cualquiera puede montar su nodo** y añadirlo en Ajustes → «Nodo WAN»; el campo acepta una
  lista. Es la vía hacia más operadores (§14).
- La identidad de cada nodo (`node.key`) está respaldada fuera de la máquina: si se perdiera, los
  móviles instalados dejarían de reconocer ese nodo.

---

## 10. Qué ve cada actor

| Actor | Ve | No puede |
|---|---|---|
| **Los dos extremos** | Todo el contenido | — |
| **Nodo de infraestructura** | Sobres cifrados y su tamaño; qué PeerIDs están conectados (aviso); qué dos PeerIDs comparten punto de encuentro cada día (DHT); quién habla con quién y cuánto cuando el tráfico pasa por su relay; con contactos de versión antigua, remitente y destinatario de lo depositado | Leer, alterar sin que se note o suplantar a un remitente |
| **Operadora de red / ISP** | Que el abonado se conecta a un nodo de Krypta (IP y puertos conocidos) o directamente a otro móvil (su IP), cuándo y con qué volumen. El tráfico es identificable como libp2p por su negociación inicial | Leer el contenido o saber a qué contacto corresponde un punto de encuentro |
| **Un observador de la DHT** | Que un PeerID anuncia y busca ciertas claves opacas, y cuántas | Saber qué significan sin `S` |
| **Un desconocido con tu PeerID** | Nada del contenido; no puede conectar contigo (filtro de entrada) | Entregarte mensajes (se descartan) |
| **Tus contactos** | Tu IP, cuando hay conexión directa | — |

**El mayor hueco del modelo son los metadatos frente al operador del nodo**, y así se dice en la
documentación pública. Hoy ese operador es uno solo (4000MSNM S.R.L.). El buzón ciego quita el
grafo social del disco del nodo, pero no de su memoria ni del relay.

---

## 11. Estado del proyecto (19 oct 2026)

| Área | Estado |
|---|---|
| Google Play | Producción aprobada el 18 oct 2026. versionCode 8 (1.7, protocolo v4) compilada para producción |
| Plataforma | **Solo Android**, desde Android 11 (API 30). No hay iOS ni escritorio |
| Tamaño | APK release arm64 ~44 MB (la librería nativa de libp2p ocupa ~34 MB) |
| Código | Público en GitHub, licencia MIT o Apache-2.0 |
| Build | La librería nativa (AAR) es **reproducible** desde el commit `8d02875`: mismo commit, mismos bytes, comprobado en una Mac |
| Especificación | Normativa, en español e inglés, con 16 propiedades declaradas y 16 debilidades conocidas |
| Revisión | **Solo auditorías internas** (14 sep, 11 oct y 12 oct 2026) y modelos formales en Tamarin hechos por el propio proyecto. No son independientes |
| Contacto de seguridad | `info@4000msnm.com`, PGP publicada, `security.txt` en los nodos |

---

## 12. Lo que Krypta no hace todavía o no protege

Conviene llevar esta lista a la reunión en vez de esperar a que la descubran.

### 12.1 Entrega en segundo plano en algunos fabricantes (problema abierto)

En el móvil de pruebas del autor (TECNO, capa HiOS de Transsion), el sistema **congela la app en
segundo plano aunque tenga servicio en primer plano y exención de batería**. Efecto: los mensajes
se reciben al abrir la app (no se pierden: el buzón los guarda 7 días), pero **una llamada entrante
no suena** y queda como perdida. Medido el 3–4 oct (8 h sin ciclo de red) y el 18 oct 2026.

Lo pendiente para decidir: medir el consumo con la app cerrada y probar en 2–3 móviles de **otras
marcas** para saber si es específico de Transsion o general. La ayuda de la app ya lo explica. Es,
además, la razón de fondo por la que las mensajerías comerciales usan FCM, y Krypta lo evita a
propósito.

### 12.2 Criptografía sin revisión externa

El protocolo propio (ratchet, linaje, buzón ciego) solo lo han revisado el propio proyecto y sus
herramientas. La solicitud al OTF Security Lab fue rechazada (oct 2026). **No debe presentarse como
auditado.** La especificación está escrita para que alguien de fuera pueda revisarla.

### 12.3 Resto de límites

- **Sin grupos, sin multidispositivo, sin mensajes efímeros.**
- **Sin criptografía post-cuántica.** El híbrido con ML-KEM-768 está diseñado y medido, no
  implementado. Un adversario que grabe el tráfico hoy y tenga un ordenador cuántico mañana podría
  abrirlo.
- **Sin revocación de identidad** (diseñada, no implementada).
- **La copia `.krbk` no incluye mensajes:** perder el móvil es perder el historial.
- **Sin protección frente a análisis de tráfico a gran escala** (no hay tráfico de relleno ni
  mezcla).
- **Quien robe una identidad y además actúe** puede escribir como cualquiera de sus contactos y
  secuestrar temporalmente una conversación. Krypta no promete resistencia a KCI.
- **Restaurar con el reloj del móvil atrasado** puede perder mensajes con contactos de versión
  antigua. Con la hora automática no ocurre.

El detalle completo está en [security-model.md](security-model.md) §9.

---

## 13. Cómo se ha comprobado

- **Tests automáticos:** 366 en Kotlin (JVM e instrumentados) y 81 en Go, entre ellos:
  - pruebas de propiedades del ratchet con 80 semillas, relojes atrasados y linajes forjados;
  - fuzzing de los parsers;
  - carreras reales sobre el almacén del ratchet;
  - el SQL ejecutado en la JVM con sqlite-jdbc;
  - en Go, entrega con acuse, buzón multinodo, reparto justo, filtro de conexiones, poda de
    WebSocket, transporte que rechaza bytes manipulados y relay que no ve el contenido.
- **Modelos formales (Tamarin)** del ratchet y del linaje. Su valor está en que **encuentran por sí
  solos los fallos ya conocidos** de la versión anterior y verifican que la v4 cierra el de la
  época vigente. Cualquiera puede ejecutarlos ([formal/](formal/README.md)). No cubren todo el
  protocolo: qué queda fuera, y qué lema se verifica con un supuesto, está en ese mismo documento.
- **Sondas contra los nodos en producción** (buzón, aviso, relay, fuga de IP).
- **Pruebas en vivo con dos móviles** registradas en
  [PRUEBAS-PENDIENTES.md](PRUEBAS-PENDIENTES.md), que también lista lo que falta: los casos límite
  del ratchet (§16), el protocolo v4 (§19) y los arreglos del 12 oct (§20).
- **Auditorías internas** con hallazgos publicados y corregidos. Las dos más graves (mensajes que se
  podían perder sin aviso) se confirmaron con una sonda antes de arreglarlas, el mismo día.

---

## 14. Dónde puede encajar una operadora

Son áreas técnicas donde una operadora aportaría algo que el proyecto no puede conseguir solo.
Ninguna está acordada; sirven para orientar la conversación.

1. **Medir la travesía de NAT en su red.** Con SIM de la operadora, y si es posible de otras,
   medir qué porcentaje de conexiones acaba siendo directa (DCUtR) y cuántas necesitan relay, por
   tipo de acceso (4G, 5G, fibra, CGNAT). Es la medición de la Fase 0 que nunca se pudo hacer, y
   decide cuánto tráfico tiene que soportar el relay.
2. **Operar un nodo dentro de su red.** Un nodo cerca del abonado baja la latencia y mantiene el
   tráfico relayed dentro de la red de la operadora. Además, **reduce la concentración de
   operador**, que es el principal hueco de confianza del modelo. Hay que decir con claridad lo que
   eso implica: quien opere un nodo verá los metadatos de §10, nunca el contenido.
3. **Dimensionar los topes bajo CGNAT.** Los límites por IP y por ASN del relay (§5.3) se fijaron
   sin datos de una red móvil real.
4. **Probar la entrega en segundo plano en los terminales que vende.** Es el problema abierto más
   importante (§12.1), y una operadora conoce y tiene los modelos de su parque.
5. **Políticas de red.** Que los puertos `4001/tcp` y `4001/udp` no estén bloqueados ni limitados
   evita caer a la vía WebSocket por 443, que es más lenta y peor para las llamadas.

Lo que **no** se puede ofrecer sin romper el diseño: acceso al contenido, una puerta trasera, un
directorio de usuarios o asociar identidades a números de teléfono. No es una decisión comercial:
el sistema no tiene esos datos.

---

## 15. Guion de demostración en vivo

### 15.1 Preparación (día anterior)

- **Dos móviles Android 11+ con la última versión**, a ser posible **de marcas distintas a
  TECNO/Infinix/itel** (por §12.1). Mejor uno en WiFi y otro en datos móviles: demuestra que
  funciona entre redes distintas.
- En los dos: hora **automática**, exención de batería concedida, notificaciones permitidas, y los
  dos contactos ya añadidos y **verificados** (por si el QR falla con la luz de la sala).
- Comprobar que los dos nodos están bien: `infra/node/check-nodes.sh` o el log de
  `/tmp/krypta-check.log`.
- Tener abierto en un portátil el repositorio público y la especificación, por si piden ver código.
- Plan B de red: si la WiFi de la sala aísla a los clientes o bloquea puertos, usar datos móviles
  en los dos. Krypta cae sola a `wss/443` si el 4001 está cerrado.

### 15.2 Secuencia (unos 20 minutos)

| # | Qué se hace | Qué se explica |
|---|---|---|
| 1 | Ajustes → mostrar el PeerID | No hay cuenta ni número: esta clave pública es la dirección (§3) |
| 2 | Añadir contacto escaneando el QR del otro | El acuerdo de claves sale del PeerID; no ha intervenido ningún servidor |
| 3 | Escudo → «Verificar identidad»: comparar los 60 dígitos en voz alta | Así se descarta que alguien sustituyera el PeerID |
| 4 | Enviar un texto y abrir el chat en el otro | ✓ enviado, ✓✓ leído; el acuse solo existe si el receptor guardó el mensaje (§6) |
| 5 | Ajustes → Diagnóstico | Estado de la DHT, línea `relay:` con el transporte por nodo (`tcp`, `quic`), `permitidos=N` del filtro de entrada, registro en vivo |
| 6 | **Modo avión en B**, enviar desde A | El mensaje queda «enviado» porque está en el buzón del nodo, cifrado |
| 7 | Quitar el modo avión en B | Llega en segundos gracias al aviso `wake`, sin Google (§6) |
| 8 | Enviar foto, nota de voz y un archivo de unos MB | Archivos troceados en piezas de 48 KiB, cifradas también en disco |
| 9 | Llamada de voz; activar vídeo; cambiar de cámara | Clave por llamada negociada; medios por libp2p sin WebRTC; cifras de §5.3 |
| 10 | Intentar una captura de pantalla dentro del chat | Bloqueada (`FLAG_SECURE`); en la lista de conversaciones sí funciona |
| 11 | Bloquear el contacto y escribirle desde el otro | El bloqueado no recibe ninguna señal; sus mensajes se descartan sin descifrar |

### 15.3 Qué puede salir mal y qué decir

- **Un mensaje tarda en llegar con la pantalla apagada:** es §12.1. Abrir la app lo recoge al
  instante. Mejor decirlo antes de que ocurra.
- **«Sin conexión» en la red de la sala:** comprobar en Diagnóstico si la DHT conecta; pasar a
  datos móviles.
- **La llamada de vídeo va entrecortada:** probablemente va por relay y por WebSocket. La línea
  `relay:` del Diagnóstico lo muestra. Es justo lo que mejora con un nodo cerca del abonado (§14).
- **No capturar la pantalla del chat para la presentación**: sale negra a propósito. Para
  diapositivas, usar ⋮ → «Capturar pantalla» dentro del chat, que la app sí permite.

---

## 16. Preguntas difíciles y respuestas honestas

**¿Pueden ustedes leer los mensajes?**
No. Las claves solo existen en los dos móviles y los nodos solo manejan sobres cifrados con
AES-256-GCM. Lo que sí vemos como operadores de los nodos son los metadatos de §10.

**¿Qué entregarían ante una orden judicial?**
Contenido, ninguno, porque no lo tenemos. De los nodos podría obtenerse lo que tienen en ese
momento: sobres cifrados en espera (como mucho 7 días), en memoria qué PeerIDs están conectados y
el grafo de parejas del día. Los registros no guardan PeerIDs ni IPs. La política pública de
respuesta a peticiones legales está en la hoja de ruta, todavía sin publicar.

**¿Y el cumplimiento de la interceptación legal en nuestra red?**
Sobre el tráfico de un abonado, la operadora ve lo mismo que con cualquier servicio cifrado (§10):
destinos, horarios y volúmenes, no contenido. Krypta no tiene un punto donde exista el texto en
claro fuera de los móviles.

**¿Es más seguro que Signal?**
No lo afirmamos. Signal tiene años de revisión externa y análisis formal independiente; el
protocolo de Krypta no. Lo que Krypta hace distinto es **no tener número de teléfono, ni
directorio, ni dependencia de Google para los avisos**, y priorizar la conexión directa. A cambio
tiene huecos que Signal no tiene: post-cuántico, revocación, grupos y multidispositivo.

**¿Qué pasa si sus nodos caen?**
Si cae uno, todo sigue por el otro. Si caen los dos, dos móviles que ya se pueden alcanzar
directamente siguen hablando, pero se detienen el descubrimiento, el relay y el buzón. Cualquiera
puede montar un nodo y configurarlo en la app.

**¿Escala?**
El trabajo pesado (cifrado, almacenamiento, medios) está en los móviles. El nodo almacena sobres
pequeños y temporales y reenvía solo lo que no consigue ir directo. Los límites actuales son
holgados para el uso de hoy, pero **no se ha hecho una prueba de carga**; el dimensionado real
depende de la tasa de relay que se mida (§14.1).

**¿Por qué Go dentro de una app Android?**
go-libp2p es la implementación más madura de libp2p, con relay v2 y hole punching. Se compila a una
librería nativa con gomobile; es la razón de que el APK pese ~44 MB.

**¿Gasta mucha batería?**
No está medido con la app cerrada, y es una condición pendiente (§12.1). Las cifras de diseño son
un keepalive cada 50 s y un ciclo de red cada 3 min cuando el canal de aviso está abierto.

**¿Funciona en iPhone?**
No. iOS no permite mantener una conexión propia en segundo plano y obliga a pasar por APNs, que
cambia el diseño del aviso. No está en la hoja de ruta actual.

**¿Han tenido fallos de seguridad?**
Sí, y están publicados: una carrera que podía repetir clave y nonce (14 sep), una fuga de IP a
desconocidos (10 sep), mensajes que se podían perder sin aviso (12 oct) y el reabrir la época
vigente con el estado robado (11 oct, cerrado en la v4). Todos encontrados por el propio proyecto
y corregidos. Publicarlos forma parte de la propuesta.

---

## 17. Glosario

| Término | Significado |
|---|---|
| **E2EE** | Cifrado de extremo a extremo: solo emisor y receptor tienen las claves |
| **PeerID** | Identificador libp2p del móvil; contiene su clave pública |
| **libp2p** | Pila de red P2P modular (transportes, cifrado, DHT, relay) usada por IPFS y Ethereum |
| **DHT Kademlia** | Tabla distribuida donde los nodos guardan quién anuncia cada clave |
| **Rendezvous** | Punto de encuentro diario de una pareja en la DHT |
| **Circuit Relay v2** | Reenvío del tráfico por un nodo cuando dos móviles no pueden conectar directamente |
| **DCUtR / hole punching** | Técnica para abrir una conexión directa a través de dos NAT coordinándose por el relay |
| **CGNAT** | NAT de la operadora: muchos abonados comparten una IP pública |
| **Noise / TLS 1.3** | Protocolos de canal seguro que libp2p usa en cada conexión |
| **QUIC** | Transporte sobre UDP con cifrado integrado |
| **Buzón (store-and-forward)** | Almacén temporal de sobres cifrados para destinatarios desconectados |
| **Buzón ciego** | Buzón donde los sobres se guardan bajo etiquetas opacas, sin remitente ni destinatario |
| **Wake** | Canal propio que avisa al móvil de que tiene correo; sustituye a FCM |
| **FCM** | Firebase Cloud Messaging, el servicio de avisos de Google |
| **Doble ratchet** | Esquema que renueva las claves continuamente para limitar lo que expone un robo |
| **Secreto hacia adelante (PFS)** | Que robar las claves hoy no permita leer lo de ayer |
| **Época** | En Krypta, el periodo entre dos renovaciones de las claves efímeras |
| **KCI** | *Key Compromise Impersonation*: con tu clave robada, hacerse pasar por otros ante ti |
| **Número de seguridad** | 60 dígitos comunes a la pareja para verificar que nadie sustituyó un PeerID |
| **SQLCipher** | SQLite con cifrado completo del archivo |
| **TEE / Keystore** | Zona segura del procesador donde Android guarda claves no exportables |
| **`.krbk`** | Copia de seguridad cifrada de Krypta (identidad y contactos) |
| **Tamarin** | Herramienta de verificación formal de protocolos criptográficos |

---

## Para profundizar

| Documento | Para qué |
|---|---|
| [architecture.md](architecture.md) | Arquitectura completa, componente a componente |
| [ESPECIFICACION-protocolo.md](ESPECIFICACION-protocolo.md) ([inglés](ESPECIFICACION-protocolo.en.md)) | El protocolo byte a byte, propiedades P1–P16 y debilidades W-1–W-16 |
| [security-model.md](security-model.md) | Modelo de amenazas sin rebajas |
| [TECNOLOGIA-propia.md](TECNOLOGIA-propia.md) | Qué es de terceros y qué es propio |
| [PLAN-privacidad-y-confianza.md](PLAN-privacidad-y-confianza.md) | Hoja de ruta de privacidad y confianza |
| [PLAY-STORE.md](PLAY-STORE.md) | Estado de la publicación y el problema de segundo plano |
| [infra/node/README.md](../infra/node/README.md) | Cómo montar un nodo propio |
