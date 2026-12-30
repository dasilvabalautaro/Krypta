# Krypta

Mensajería cifrada de extremo a extremo para Android, **sin servidor central, sin cuentas y sin
número de teléfono**. Los móviles se encuentran y hablan entre sí sobre
[libp2p](https://libp2p.io) (DHT, Circuit Relay v2 y hole punching), con un buzón cifrado para
cuando el otro está desconectado.

> **Estado: Google Play aprobó el paso a producción (18 oct 2026).** Lo desarrolla y opera **4000MSNM S.R.L.**, un solo
> operador. La criptografía de sesión (un doble ratchet por épocas) es propia y **no ha tenido
> revisión externa**. La solicitud al OTF Security Lab fue rechazada (oct 2026), y desde entonces el
> proyecto hace **sus propias auditorías**, que no son independientes. El protocolo está
> [especificado](docs/ESPECIFICACION-protocolo.md) para poder revisarse; una
> [revisión interna](docs/REVISION-protocolo-2026-09-14.md) del 14 sep 2026 encontró y arregló
> dos fallos graves, y una [auditoría interna](docs/AUDITORIA-interna-2026-10-11.md) del 11 oct
> encontró que el estado guardado reabre los mensajes de la época en curso (cerrado en el protocolo
> v4, aún sin probar entre dos móviles). Otra del 12 oct, de
> [arquitectura y código](docs/AUDITORIA-2026-10-12.md), encontró que se podían perder mensajes sin
> aviso (el buzón confirmaba lo que no se había guardado, y la entrega directa no tenía acuse):
> arreglado el mismo día. La del [14 dic](docs/AUDITORIA-2026-12-14.md) encontró que los plazos
> de la entrega en segundo plano no se cumplían (vivían en Kotlin y no cortaban el puente nativo)
> y que un archivo recibido podía perderse si fallaba su guardado: arreglado el mismo día. Una
> [revisión interna asistida por IA](docs/AUDITORIA-2026-12-18.md) del 18 dic dejó 21 hallazgos
> (E-1…E-21). Ninguno permite a un tercero leer mensajes; los más serios son de disponibilidad del nodo,
> metadatos y bordes del protocolo. Se han trabajado todos: casi todos están arreglados, y lo que queda
> abierto está escrito en ese documento. Los arreglos de la app salen en la 1.9 (aceptada por
> Google Play el 23 dic 2026). La entrega con la app cerrada **falla** en móviles que congelan procesos (TECNO/HiOS);
> la 1.9 lleva una medida contra eso que aguanta horas y luego se pierde (medido el 24–26 dic).
> La causa está arreglada en la 1.9.1 (aceptada por Google Play el 26 dic 2026), pero el arreglo
> aún no se ha medido durante horas.
> Antes de confiarle nada sensible, lee
> [lo que Krypta no protege](docs/security-model.md#9-resumen-honesto-de-lo-que-krypta-no-protege).

*English summary [below](#english).*

---

## Qué hace

- **Identidad sin cuenta.** Tu identidad es un par de claves Ed25519 generado en el móvil, y tu
  PeerID —la clave pública— es tu dirección. Se comparte como texto o QR, y un número de
  seguridad (o el QR) permite comprobar que nadie ha sustituido el PeerID por el camino.
- **Mensajes, fotos, archivos, notas de voz, GIF, respuestas con cita y llamadas de voz y vídeo.**
- **Cifrado de extremo a extremo**: acuerdo X25519 y AES-256-GCM, y un doble ratchet por épocas
  **pensado para dar secreto hacia adelante**, con cada contacto cuya app también lo anuncia. Está
  desplegado, pero **todavía no es una garantía**: la primera época no lo tiene, quien se lleve el
  estado del móvil puede reabrir lo enviado en la época en curso con quien aún tenga la versión
  anterior (con la v4 ya no), entre dos móviles
  solo se ha probado la conversación normal y nadie de fuera lo ha revisado. El tamaño de los
  mensajes va relleno por tramos para que no delate qué son.
- **Sin directorio de usuarios.** Cada pareja se cita en un punto de encuentro de la DHT que
  cambia cada día y solo pueden calcular sus dos miembros.
- **Entrega diferida con depósito ciego**: el buzón del nodo guarda sobres cifrados bajo
  etiquetas opacas, sin remitente ni destinatario en disco. El aviso de «tienes correo» va por
  una conexión propia con el nodo, **sin Google ni FCM**.
- **En el dispositivo**: base de datos cifrada (SQLCipher), adjuntos e identidad cifrados con
  claves del Android Keystore, bloqueo opcional de la app, capturas de pantalla bloqueadas en el
  chat y nada en la copia de Google Drive. La única copia es un `.krbk` cifrado con tu frase-clave.

## Lo que conviene saber

- **Los nodos de infraestructura** (dos VPS, en São Paulo y Dallas) los opera **4000MSNM S.R.L.**:
  un solo operador, y que sea una empresa y no una persona no cambia esa concentración. No ven el
  contenido, pero sí metadatos: quién está conectado, quién habla con quién cuando el tráfico pasa
  por el relay, y el grafo diario de parejas en la DHT.
- **Tus contactos y el operador del nodo pueden ver tu IP.**
- **Quien robe tu identidad y además actúe** (no solo escuche) puede suplantar a tus contactos y
  secuestrar una conversación. El ratchet protege frente a quien solo escucha. Está declarado en
  la [especificación](docs/ESPECIFICACION-protocolo.md#13-debilidades-conocidas).
- **No hay** grupos, multidispositivo, criptografía post-cuántica (diseñada, sin implementar) ni
  rotación de identidad (diseñada, sin implementar).
- **La copia `.krbk` no incluye los mensajes**: perder el móvil es perder el historial.
- En algunos móviles (comprobado en Transsion/HiOS), el sistema congela la app en segundo plano
  **aunque se ajuste la batería**: los mensajes no se avisan hasta abrirla (no se pierden: el nodo
  los guarda 7 días) y las llamadas no suenan, quedan como perdidas. La 1.9 intenta evitar el
  congelado en esos móviles y lo consigue durante horas, no siempre (medido el 24–26 dic 2026); ver [docs/PLAY-STORE.md](docs/PLAY-STORE.md).

El detalle, sin rebajas, está en [docs/security-model.md](docs/security-model.md).

## Estructura

| Módulo | Qué contiene |
|---|---|
| `app/` | Interfaz (Jetpack Compose), servicio en primer plano, notificaciones |
| `core/` | Dominio puro: modelos e interfaces, sin Android |
| `data/` | Persistencia (Room + SQLCipher) |
| `p2p-signaling/` | Lógica de mensajería: `ChatService`, ratchet, buzón, rendezvous, llamadas |
| `native-bridge/` | Envoltorio Kotlin del puente Go (`native-bridge/libp2p/`, compilado con gomobile) |
| `infra/node/` | Nodo de infraestructura: bootstrap, DHT, relay, buzón y aviso |

La arquitectura completa está en [docs/architecture.md](docs/architecture.md).

## Compilar

Requisitos: JDK 25, Android SDK (compileSdk 36.1), NDK `26.1.10909125` y Go 1.26.4. Con
`GOTOOLCHAIN=auto`, Go se descarga solo la versión que pide `go.mod`. `build-aar.sh` comprueba
esas versiones e instala gomobile y gobind a la versión fijada. La app pide Android 11 (API 30) o
superior.

```bash
# 1. El puente Go. El AAR (~75 MB) no se versiona: hay que generarlo en un clon limpio.
native-bridge/libp2p/build-aar.sh

# 2. La app y los tests
./gradlew :app:assembleDebug
./gradlew testDebugUnitTest
```

Usa `:app:assembleDebug`: el `assembleDebug` agregado sin módulo no funciona con AGP 9.

Los binarios exactos de la versión preparada para la revisión externa (el AAR y el APK de
depuración arm64, con su sha256) están en la release
[`revision-externa-1`](https://github.com/dasilvabalautaro/Krypta/releases/tag/revision-externa-1).
Son de depuración, y los de esa etiqueta no son reproducibles; los avisos están en la propia
release.

**El AAR es reproducible desde el commit `8d02875`.** `build-aar.sh` compila el mismo commit a los
mismos bytes desde cualquier carpeta y con la caché vacía, mete el commit dentro de la librería y
comprueba las versiones de Go, gomobile, el NDK y el JDK. Para comprobar un AAR, compila su commit
y compara el sha256 que imprime el script. Solo se ha comprobado en una Mac; entre sistemas
distintos no se ha probado.

Para montar un nodo propio (también sirve para hacer pruebas de carga sin tocar los públicos),
sigue [infra/node/README.md](infra/node/README.md).

## Documentación

Casi toda está en español.

| Documento | De qué trata |
|---|---|
| [security-model.md](docs/security-model.md) | Modelo de seguridad: qué ve cada actor y qué no se protege |
| [ESPECIFICACION-protocolo.md](docs/ESPECIFICACION-protocolo.md) | Especificación normativa del protocolo: bytes, derivaciones, reglas, propiedades y debilidades declaradas |
| [ESPECIFICACION-protocolo.en.md](docs/ESPECIFICACION-protocolo.en.md) | La misma especificación en inglés, para quien la revise |
| [REVISION-protocolo-2026-09-14.md](docs/REVISION-protocolo-2026-09-14.md) | Revisión interna del protocolo, sus hallazgos y el plan de revisión externa y análisis formal |
| [AUDITORIA-interna-2026-10-11.md](docs/AUDITORIA-interna-2026-10-11.md) | Auditoría interna del diseño criptográfico: hallazgos, respuesta y plan de ajustes |
| [AUDITORIA-2026-10-12.md](docs/AUDITORIA-2026-10-12.md) | Auditoría interna de arquitectura, patrones y código: hallazgos O-1…O-11 y plan |
| [AUDITORIA-2026-12-14.md](docs/AUDITORIA-2026-12-14.md) | Auditoría interna de arquitectura, patrones y código: hallazgos D-1…D-8, plan y seguimiento |
| [AUDITORIA-2026-12-18.md](docs/AUDITORIA-2026-12-18.md) | Revisión interna asistida por IA: hallazgos E-1…E-21, qué se comprobó, severidad revisada y plan |
| [formal/](docs/formal/README.md) | Modelos en Tamarin del ratchet y del linaje, y cómo correrlos |
| [SOLICITUD-revision-externa.md](docs/SOLICITUD-revision-externa.md) | Qué se pide en la revisión externa, y los textos para pedirla |
| [architecture.md](docs/architecture.md) | Arquitectura actual |
| [INFORME-tecnico-krypta.md](docs/INFORME-tecnico-krypta.md) ([PDF](docs/INFORME-tecnico-krypta.pdf)) | Informe técnico general, para quien no conoce el proyecto: qué es, arquitectura, criptografía, tecnología propia, límites y estado (30 dic 2026). En inglés: [md](docs/INFORME-tecnico-krypta.en.md), [PDF](docs/INFORME-tecnico-krypta.en.pdf) |
| [DOSSIER-tecnico-operadoras.md](docs/DOSSIER-tecnico-operadoras.md) | Explicación técnica completa para operadoras de telecomunicaciones, con guion de demostración y preguntas frecuentes |
| [HISTORIAL.md](docs/HISTORIAL.md) | Cómo se construyó cada pieza, qué falló en vivo y por qué cada decisión es como es (narrativa, en inglés) |
| [TECNOLOGIA-propia.md](docs/TECNOLOGIA-propia.md) | Qué toma Krypta de terceros y qué construye por su cuenta |
| [DISENO-ratchet.md](docs/DISENO-ratchet.md) | Doble ratchet por épocas y relleno por tramos |
| [DISENO-buzon-ciego.md](docs/DISENO-buzon-ciego.md) | Depósito ciego en el buzón |
| [DISENO-postcuantico.md](docs/DISENO-postcuantico.md) | Híbrido post-cuántico (ML-KEM-768), medido y sin implementar |
| [DISENO-rotacion-identidad.md](docs/DISENO-rotacion-identidad.md) | Rotación y revocación de identidad, sin implementar |
| [PLAN-privacidad-y-confianza.md](docs/PLAN-privacidad-y-confianza.md) | Qué falta para que la apuesta de Krypta sea cierta y comprobable |
| [PRUEBAS-PENDIENTES.md](docs/PRUEBAS-PENDIENTES.md) | Lo implementado que aún no se ha probado con dos móviles |
| [politica-privacidad.html](docs/politica-privacidad.html) | Política de privacidad |

## Seguridad

Para avisar de un fallo de seguridad, lee [SECURITY.md](SECURITY.md) y escribe a
**info@4000msnm.com**. Para el detalle, cifra con la clave PGP [`pgp-key.asc`](pgp-key.asc)
(huella `A2E4 6557 81A7 6D9C 6D32  F668 6775 D859 A5A1 23A8`). Por favor, no hagas pruebas de carga ni de denegación de servicio contra
los nodos públicos: levanta el tuyo.

## Licencia

A tu elección, bajo cualquiera de estas dos licencias:

- MIT ([LICENSE-MIT](LICENSE-MIT))
- Apache 2.0 ([LICENSE-APACHE](LICENSE-APACHE))

Salvo que digas lo contrario, cualquier contribución que envíes para incluirla en Krypta se
entiende licenciada de la misma forma, bajo MIT o Apache-2.0, sin condiciones adicionales.

---


## Transparencia sobre Inteligencia Artificial / Generative AI Transparency

Krypta practica una transparencia técnica radical respecto al uso de herramientas asistidas por IA:
- **Historial de desarrollo:** Los commits históricos declaran de forma legible por máquina (`Co-Authored-By: Claude`) la asistencia interactiva de modelos de lenguaje en tareas de programación por parejas (*pair-programming*), redacción de pruebas y refactorización.
- **Autoría y Dirección Humana:** Todo el diseño arquitectónico, las decisiones criptográficas (Doble Ratchet por Épocas, señalización DHT por HKDF, buzón ciego ZK), la depuración de bajo nivel y las pruebas en dispositivos físicos Android bajo condiciones reales de red celular son concebidos, dirigidos y verificados manualmente por el ingeniero humano David Silva (4000MSNM S.R.L.).
- **Compromiso con la Política de IA v2.0 de NLnet:** El trabajo financiado por subvenciones públicas (NLnet Restack) se rige bajo la Política de IA v2.0 de NLnet: desarrollo estrictamente artesanal y manual por ingenieros humanos, excluyendo cualquier código generado automáticamente de los costes subvencionables y limitando el uso de IA a herramientas de análisis estático en modo solo lectura (*read-only*).

---

## English

Krypta is an end-to-end encrypted Android messenger with **no central server, no accounts and no
phone number**. Phones find and talk to each other over libp2p (DHT, Circuit Relay v2, hole
punching), with an encrypted store-and-forward mailbox for offline delivery and a
Google-free wake channel.

**Status: Google Play approved the move to production (18 Oct 2026).** Built and operated by **4000MSNM S.R.L.**, a single operator.
The session protocol (an epoch-based double ratchet) is custom and **has not been externally
reviewed**. A request to the OTF Security Lab was declined in October 2026, and since then the
project runs **its own audits**, which are not independent. The protocol has a normative
specification
([docs/ESPECIFICACION-protocolo.en.md](docs/ESPECIFICACION-protocolo.en.md), English translation of
the Spanish original), with numbered
properties and declared weaknesses. An internal review on 14 Sep 2026
([docs/REVISION-protocolo-2026-09-14.md](docs/REVISION-protocolo-2026-09-14.md)) found and fixed
a key/nonce reuse race and a permanent message-loss bug; an internal audit on 11 Oct 2026
([docs/AUDITORIA-interna-2026-10-11.md](docs/AUDITORIA-interna-2026-10-11.md), Spanish) found that
a device's stored ratchet state re-opens the messages of its current epoch; protocol v4 closes it
(not yet tested between two phones). An internal architecture and code audit on 12 Oct 2026
([docs/AUDITORIA-2026-10-12.md](docs/AUDITORIA-2026-10-12.md), Spanish) found that messages could be
lost silently (the mailbox acked what had not been stored, and direct delivery had no
acknowledgement); fixed the same day. Another on 14 Dec 2026
([docs/AUDITORIA-2026-12-14.md](docs/AUDITORIA-2026-12-14.md), Spanish) found that the
background-delivery deadlines were not enforced (they lived in Kotlin and could not cut the native
bridge) and that a received file could be lost if storing it failed; fixed the same day. An
internal AI-assisted review on 18 Dec 2026
([docs/AUDITORIA-2026-12-18.md](docs/AUDITORIA-2026-12-18.md), Spanish) left 21 findings
(E-1…E-21). None lets a third party read messages; the most serious concern node availability, metadata
and protocol edge cases. All have been worked through: most are fixed, and what stays open is written
down there. The app-side fixes ship in 1.9 (accepted by Google Play on 23 Dec 2026).
Delivery with the app closed **fails** on phones that freeze processes (TECNO/HiOS); 1.9 carries a
countermeasure that holds for hours and then fails (measured 24–26 Dec 2026). The cause is fixed in
1.9.1 (accepted by Google Play on 26 Dec 2026), but the fix has not been measured over hours yet.
The infrastructure nodes never see content
but do see metadata; see [docs/security-model.md](docs/security-model.md) (Spanish) for the full,
unsoftened threat model.

Build: run `native-bridge/libp2p/build-aar.sh` (Go 1.26 + gomobile + NDK 26.1), then
`./gradlew :app:assembleDebug`. The binaries of the version prepared for external review (AAR and arm64
debug APK, with sha256) are in the release
[`revision-externa-1`](https://github.com/dasilvabalautaro/Krypta/releases/tag/revision-externa-1).
The AAR build is reproducible from commit `8d02875` on: the same commit gives the same bytes, and
the commit is embedded in the library.
Security reports: [SECURITY.md](SECURITY.md),
info@4000msnm.com; encrypt details with [`pgp-key.asc`](pgp-key.asc)
(fingerprint `A2E4 6557 81A7 6D9C 6D32  F668 6775 D859 A5A1 23A8`).

Licensed under either of MIT ([LICENSE-MIT](LICENSE-MIT)) or Apache-2.0
([LICENSE-APACHE](LICENSE-APACHE)) at your option.
