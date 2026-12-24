# Auditoría de arquitectura, patrones y código — Krypta

**Fecha:** 14 de diciembre de 2026
**Commit auditado:** `d820f5f` (rama `main`, árbol limpio)
**Alcance:** los cinco módulos Gradle, el puente Go (`native-bridge/libp2p`), el nodo
(`infra/node`) y la coherencia entre los objetivos escritos y lo que hace el código. Continúa la
[auditoría del 12 oct](AUDITORIA-2026-10-12.md), cuyo plan se ejecutó ese mismo día (su §9), y no
repite la del diseño criptográfico del [11 oct](AUDITORIA-interna-2026-10-11.md).

> **Qué es y qué no es.** Es una auditoría **interna**: la hace el mismo equipo que escribe el
> código, con IA a los dos lados. Tiene los mismos puntos ciegos correlacionados que el resto
> del proyecto y **no sustituye a una revisión independiente**, que sigue sin existir.

---

## 1. Método

He leído completos `ChatService`, `Outbox`, `RatchetSessions`, `FileTransfer`, `ReadReceipts`,
`CapabilityNegotiator`, `ContactService`, `WanLoop`, `SignalingService`, `Libp2pNode`,
`DiskFileStore`, `HeartbeatReceiver`, `IncomingNotifier` y `KryptaApplication`. Del puente Go he
leído el manejador de mensajes, `SendMessage`, `StartDHT`, `MailboxPut` y `MailboxFetch`. Del nodo,
los manejadores del buzón y la configuración del host. También he leído el SQL de `ContactDao` y
`MessageDao`. Lo nuevo desde el 12 oct (la retirada en serie, las horas de las llamadas perdidas,
los fondos y la burbuja) lo he leído entero. El resto de la UI y `CallService` solo en diagonal.

He contrastado todo con `PLAY-STORE.md`, `PRUEBAS-PENDIENTES.md` §13 y §16-§20,
`architecture.md` y `CLAUDE.md`.

| Comprobación | Resultado |
|---|---|
| `./gradlew testDebugUnitTest` | ✅ **348** tests, 0 fallos (259 `:p2p-signaling`, 57 `:app`, 25 `:data`, 7 `:native-bridge`) |
| `go vet ./...` (puente y nodo) | ✅ sin avisos |
| `go test -race ./...` en `native-bridge/libp2p` | ✅ verde |
| `go test ./...` en `infra/node` (Go 1.22, `GOTOOLCHAIN=local`) | ✅ verde |
| `./gradlew :app:lintDebug` | ✅ 0 errores, 49 avisos (25 de versiones de dependencias, 12 `UseKtx`, 1 `OldTargetApi`, 3 `InlinedApi`) |
| Bytes NUL en `.kt/.go/.md` versionados | ✅ ninguno |
| **Sondas temporales** (dos, retiradas con `git checkout`) | ❌ confirman D-1 y la parte de almacén de D-3 (§4) |
| Instrumentados | No ejecutados: desinstalan la app y borran la identidad del móvil del autor |

---

## 2. Veredicto

Los arreglos del 12 de octubre siguen en pie, y los tests que los fijan pasan. El núcleo
criptográfico y el modelo de entrega (ack tras persistir, ratchet con persistencia dentro de la
transacción, umbral por capacidad) siguen bien resueltos y bien probados. El reparto de
`ChatService` (2.122 → 1.323 líneas) se ha sostenido: lo nuevo desde octubre ha entrado en su
pieza y no en la clase central.

El riesgo dominante sigue siendo el mismo que en octubre: **la entrega en segundo plano**, que
falló otra vez el 18 oct (una llamada no sonó) y con la que la app salió a producción. Esta
auditoría encuentra que **dos de los mecanismos en los que el proyecto confía para ese caso son
más débiles de lo que dicen sus documentos**, y los dos fallan justo en ese escenario:

1. **D-1 (confirmado con sonda).** Los plazos del ciclo WAN y del latido (`withTimeoutOrNull`)
   **no cortan las llamadas al puente nativo**. Esas llamadas bloquean un hilo dentro de
   `withContext(Dispatchers.IO)`, y el plazo solo vence cuando la llamada vuelve. La regla «`pollOnce`
   cabe en 45 s» no la garantiza el código: la garantizan, o no, los plazos de Go, y la retirada
   del buzón no tiene plazo en la lectura ni en el procesado.
2. **D-2 (lectura de código).** El latido **solo programa la alarma siguiente cuando termina
   la retirada**. Si el proceso muere o se cuelga a mitad (por ejemplo, por un ANR causado por
   D-1), la cadena de alarmas se corta y nada la vuelve a poner en marcha mientras el proceso
   siga vivo. Los «43 disparos en 13 días» que se midieron en octubre encajan con eso, y hay una
   comprobación barata para distinguirlo del congelado de HiOS (§4, D-2).

Además, **D-3** abre otro camino de la familia de O-1: un archivo recibido se pierde si la
transacción falla después de ensamblarlo, porque el staging se borra antes de confirmar la
fila.

Ningún hallazgo permite a un tercero leer mensajes.

---

## 3. Objetivos: qué cambió desde el 12 de octubre

Solo el delta. El estado anterior está en el informe de octubre, §3 y §9.

| Objetivo | Estado al 14 dic |
|---|---|
| O-1…O-11 de la auditoría del 12 oct | ✅ cerrados en código y con tests, salvo la parte de O-6 que no es código (ver abajo) |
| **Promesa central: entrega con la app cerrada** | ❌ **Falla de nuevo el 18 oct** con el build del 12 oct: de día, con la otra persona escribiendo, y una llamada que no sonó. Desde entonces no se ha medido nada (PRUEBAS §13 sin entradas nuevas) |
| Condiciones propias para publicar (§13: prueba de no regresión y 2-3 marcas) | ❌ Sin cumplir. La app está **en producción desde el 18 oct** (1.7) y la 1.7.1 se aceptó el 12 dic. No hay ninguna decisión escrita de publicar sin ellas (D-4) |
| Pruebas con dos móviles del protocolo v4 y del acuse directo (§19, §20) | ⬜ Pendientes desde octubre. **Ya están en producción** |
| A-13 (`:app` depende de clases concretas) y tests de ViewModel (§6.4 de octubre) | ⬜ Sin cambios: 57 tests en `:app`, ninguno de ViewModel |
| Fase 0: gate de NAT con dos SIM | ⬜ Sin medir (bloqueado por hardware) |
| Revisión externa | Hay una solicitud presentada a NLnet Restack. Revisión externa no hay ninguna |
| Producto (dic) | Burbuja con cola, adjuntos dentro de la burbuja y 5 fondos dibujados por código. Solo UI, sin cambios de protocolo. Los fondos usan `drawWithCache`, así que no repintan en cada frame |

**Lectura:** en dos meses el código apenas ha cambiado (dos arreglos del buzón y la UI). Lo que
no ha avanzado es la verificación: la app está en producción con dos funciones de protocolo
(v4 y `msg/1.1.0`) que nunca se han probado entre dos móviles, y con el bloqueante abierto.

---

## 4. Hallazgos

Ordenados por severidad. Los identificadores `D-n` son de este informe (D de diciembre), para no
chocar con `A-n`, `A-0n`, `H-n`, `W-n` y `O-n`. No tienen nada que ver con el sobre local `D`.

### D-1 (Alto, confirmado) — Los plazos de Kotlin no cortan las llamadas al puente

**Dónde:** [WanLoop.kt:158](../p2p-signaling/src/main/java/chat/neto/krypta/p2p/WanLoop.kt#L158)
(`step`), [ChatService.kt:402](../p2p-signaling/src/main/java/chat/neto/krypta/p2p/ChatService.kt#L402)
(`pollOnce`) y todas las llamadas de
[Libp2pNode.kt](../native-bridge/src/main/java/chat/neto/krypta/nativebridge/Libp2pNode.kt), con la
forma `withContext(Dispatchers.IO) { node?.mailboxFetch(…) }`.

`withTimeoutOrNull` cancela la corrutina, pero una llamada JNI bloqueante no se entera: el hilo
sigue dentro de Go. `withContext` espera a que su bloque termine, así que el plazo **vence pero no
vuelve** hasta que Go devuelve. Por tanto, los plazos por paso (`CONNECT_BUDGET_MS`,
`MAILBOX_BUDGET_MS`…), el del ciclo (`CYCLE_BUDGET_MS`) y los del latido (`POLL_*`) solo valen
lo que valgan los plazos de Go. Lo que tiene Go:

| Llamada | Plazo en Go | Plazo en Kotlin |
|---|---|---|
| `StartDHT` | 20 s por dial (`BootstrapDialTimeout`) | 15 s en el latido, 30 s en el ciclo |
| `MailboxFetch` | 60 s **solo para conectar y abrir el stream**. La lectura de la lista (`ReadSlice`) no tiene `SetReadDeadline`. Después se procesan **todos** los sobres de forma síncrona antes del ack (el 18 oct fueron 152) | 20 s en el latido, 45 s en el ciclo |
| `SendMessage` | `NewStream` sobre `n.ctx`, sin plazo (solo los de libp2p por defecto); `Write` sin plazo; acuse, 20 s | Ninguno en `send`; 30 s en `retryFailed`; 8 s en el anuncio de capacidades |

**Evidencia.** Una sonda en `ChatServiceTest` hizo que el `fetchMailbox` falso bloqueara como lo
hace `Libp2pNode`, con `withContext(Dispatchers.IO) { Thread.sleep(25_000) }`. Después llamó a
`pollOnce()`. El diagnóstico registra «buzón (latido): sin respuesta en 20s» a las 04:36:10,
**25 s** después de empezar (04:35:45), no 20. Es decir, el paso se declara vencido cuando la
llamada ya ha vuelto.

Los tests actuales no pueden verlo porque sus dobles se cuelgan con `awaitCancellation()`, que sí
se puede cancelar (`hangOnFetch`, `hangOnConnect`). Es la regla de «un probe que juzga por su
propio resultado miente», aplicada a los dobles de test.

**Consecuencias:**

- `pollOnce` puede pasar de los 45 s, del wake lock (55 s) y de los ~60 s que el sistema da a un
  broadcast en segundo plano. Pasado ese plazo hay ANR, y en segundo plano eso suele acabar con
  el proceso muerto. O-5 se cerró subiendo el wake lock y bajando los plazos de Kotlin, pero
  esos plazos no se aplican.
- Desde el 18 oct, `fetchMailbox` va bajo un `Mutex`. Una retirada larga retiene el cerrojo y las
  demás esperan. Esa espera sí se puede cancelar, así que el ciclo sigue, pero **sin retirar
  nada** hasta que la primera vuelva.
- El comentario de `ChatService` sobre el 2 de septiembre («una sola llamada de red colgada para
  la entrega entera») sigue siendo cierto allí donde Go no pone plazo.

**Corrección:** los plazos tienen que vivir en Go.

- Pasar el plazo como parámetro a cada llamada del puente (`timeoutMs`) y derivar de él un
  `context.WithTimeout`.
- En los streams, `s.SetDeadline(...)`: el `ctx` de `NewStream` no cubre lecturas ni escrituras
  posteriores.
- En `MailboxFetch`, procesar sobres **hasta el plazo** y confirmar lo procesado. Lo demás se
  queda en el nodo para la siguiente retirada, que es justo el comportamiento ante un corte.

Tests: un doble que bloquee de verdad (`Thread.sleep` dentro de `withContext(IO)`) en lugar de
`awaitCancellation()`, y en Go un nodo de buzón que no envíe nunca el `done`.

### D-2 (Alto, lectura de código) — Una muerte o un cuelgue durante la retirada rompe para siempre la cadena del latido

**Dónde:** [HeartbeatReceiver.kt:42](../app/src/main/java/chat/neto/krypta/HeartbeatReceiver.kt#L42).

```kotlin
CoroutineScope(Dispatchers.IO).launch {
    try { chat.pollOnce() }
    finally { schedule(context) /* … */ ; pending.finish() }
}
```

La alarma es de un solo disparo, y la siguiente se programa **en el `finally`, después** de
`pollOnce`. Además de ahí, solo se programa desde `KryptaForegroundService.onCreate`
(cuando se crea el servicio), `onTaskRemoved` y `onDestroy`. Hay tres formas de que la cadena se
corte:

1. El proceso muere durante `pollOnce`: ANR por D-1, el OEM lo mata o se queda sin memoria. Un
   `kill` no ejecuta `finally` ni `onDestroy`, y ya no queda ninguna alarma pendiente.
2. `pollOnce` no vuelve porque una llamada al puente no vuelve (D-1).
3. `pollOnce` lanza algo que no sea `Exception`. El `finally` sí cubre esto.

En los casos 1 y 2, si el proceso sigue vivo (el FGS ya existe, así que `onCreate` no vuelve a
ejecutarse), **nada vuelve a programar el latido hasta reiniciar el proceso**. La red de
seguridad desaparece sin dejar rastro en el Diagnóstico.

**Relación con el bloqueante.** El 3-4 oct se midieron **43 disparos en 13 días**, con el
proceso vivo durante esos mismos 13 días. Se atribuyó a que HiOS suprime la alarma. Una cadena
que se rompe tras unos 43 ciclos y no vuelve a sembrarse con el proceso vivo **da exactamente
esa cifra**. No lo he reproducido, y puede que pasen las dos cosas, pero distinguirlas es barato:
con el TECNO en el estado malo, `adb shell dumpsys alarm` y buscar `chat.neto.krypta`.

- **Si no hay ninguna alarma de `HeartbeatReceiver` pendiente**, la cadena está rota (D-2).
- **Si la hay pero se aplaza**, es el sistema.

**Corrección:** programar la siguiente alarma **al principio** de `onReceive`, antes de retirar.
Con el mismo `PendingIntent` y `FLAG_UPDATE_CURRENT`, programarla de nuevo sustituye a la
anterior, así que es idempotente. Además, que el ciclo WAN la vuelva a sembrar en cada vuelta, de
modo que cualquier parte viva del proceso la recupere.

### D-3 (Medio, confirmado en el almacén) — Un archivo se pierde si la transacción falla después de ensamblarlo

**Dónde:** [DiskFileStore.kt](../app/src/main/java/chat/neto/krypta/data/DiskFileStore.kt)
(`tryAssemble`, que hace `dir.deleteRecursively()`) y la rama `FileChunk` de `persistEnvelope` en
[ChatService.kt:894](../p2p-signaling/src/main/java/chat/neto/krypta/p2p/ChatService.kt#L894).

Por el ratchet, el último trozo de un archivo se procesa **dentro** de la transacción, en este
orden:

1. `onChunk` escribe el trozo.
2. Ensambla y escribe el archivo final (hasta 8 MB, cifrado).
3. **Borra el staging.**
4. `persistFile` guarda la fila.
5. Se guarda el estado del ratchet.

Si falla el paso 4 o el 5, o el proceso muere entre el 3 y el confirmado, la base vuelve atrás,
pero **el disco no**. El sobre no se confirma y el nodo lo reentrega. Al reentregarse, `onChunk`
encuentra un staging sin meta, guarda el trozo y devuelve `null`. `persistEnvelope` devuelve
`null` sin lanzar nada, el procesador del buzón lo da por bueno, **el sobre se confirma y el
archivo no vuelve nunca**.

El disparador más probable es el **disco lleno**, justo después de escribir un archivo de varios
MB, que es lo que hace el paso 2. También puede ser la muerte del proceso, en una ventana corta.

**Evidencia:** una sonda en `DiskFileStoreTest` ensambla un archivo y vuelve a entregar el último
trozo desde una instancia nueva, como tras la muerte del proceso. La segunda entrega devuelve
`null` y deja `staging/fx/2.chunk` huérfano. El resto de la cadena (`null` → confirmar) es la
misma que documenta O-1. El KDoc de `DiskFileStore` dice lo contrario («un fileId ya ensamblado
se reensambla igual si reaparece»), y eso solo es cierto si vuelven a llegar la meta y todos los
trozos.

Efectos secundarios:

- el archivo ensamblado queda en `krypta_files/<fileId>/` **sin fila**, y ningún barrido lo
  borra;
- el trozo huérfano no se borra hasta el barrido de 24 h.

**Corrección:** confirmar en dos fases.

- `tryAssemble` no borra el staging; devuelve el archivo y deja una marca de «ensamblado».
- `ChatService` llama a `fileStore.commit(fileId)` **después** de que la transacción confirme.
- Si llega un trozo de un `fileId` con marca y sin fila, se devuelve otra vez el archivo
  ensamblado.

Test: repetir `file chunk that fails to stage is redelivered…` con el fallo **en el guardado de
la fila del archivo**, por ratchet, con un doble de `FileStore` que borre el staging como el real.

### D-4 (Medio, objetivos) — En producción sin cumplir ni dejar por escrito las condiciones propias para publicar

`PLAY-STORE.md` y `PRUEBAS-PENDIENTES.md` §13 fijan dos condiciones para publicar:

- **(a)** la prueba de no regresión con la app cerrada («obligatoria antes de publicar»);
- **(b)** probar en 2-3 móviles de otras marcas.

O-6 pidió además **decidir de forma explícita** si publicar sin ellas. Desde entonces:

- la 1.7 salió a producción el 18 oct, **el mismo día** en que el fallo se reprodujo de día y con
  una llamada perdida;
- la 1.7.1 se aceptó el 12 dic;
- no constan ni (a) ni (b), ni ninguna decisión escrita;
- §16, §19 y §20 (ratchet en escenarios límite, protocolo v4, acuse directo) siguen sin probarse
  con dos móviles, y ya están en manos de usuarios.

La ayuda de la app sí avisa («No me llegan los mensajes con la app cerrada»).

**Corrección:** dejar escrita la decisión en `PLAY-STORE.md`, con fecha y con lo que se acepta.
Después, arreglar D-1 y D-2 **antes** de repetir la medición de §13: si D-2 es parte de la causa,
la medición con el código actual mide el fallo equivocado. Y la próxima vez que esté el segundo
móvil, que §19 y §20 vayan por delante de cualquier función nueva.

### D-5 (Bajo-Medio) — Un archivo reensamblado reescribe un id que ya existe

**Dónde:** `persistFile` en
[ChatService.kt:961](../p2p-signaling/src/main/java/chat/neto/krypta/p2p/ChatService.kt#L961).

La guarda de los archivos es más floja que la de los textos. Solo descarta el eco propio y los
ids de otra conversación; si la fila ya existe en **la misma** conversación, la sobrescribe
(`REPLACE`). Esto pasa cuando el emisor reenvía un archivo que el receptor ya tenía: un archivo
quedó FALLIDO porque se perdieron los acuses, `retryFailed` lo reenvía solo y vuelven la meta y
todos los trozos con el mismo id. Entonces la fila vuelve a DELIVERED (otra vez **no leída**),
cambia de hora y **avisa de nuevo**.

Contradice la regla «An id that already exists is never rewritten», que el arreglo de O-7 aplicó
a textos e imágenes. **Corrección:** la misma guarda que en `persistEnvelope`: si el id existe,
devolver `null`, que acusa el sobre sin tocar nada.

### D-6 (Bajo) — Los estados de un mensaje pueden ir hacia atrás

`MessageDao.updateStatus` es un `UPDATE … SET status = :status WHERE id = :id` sin condición.
`Outbox.transmit` escribe SENT **después** de que vuelva el envío, y `FileTransfer` hace lo mismo
tras el último trozo. Si el acuse de lectura llega antes, porque el otro tiene el chat abierto, el
✓✓ (READ) vuelve a ✓ (SENT).

Es poco probable con el acuse directo (el byte de acuse suele llegar antes), pero es la misma
clase de error que H-2 resolvió para `peerProtocol`: un valor que solo debe subir, escrito sin
guarda. No lo he reproducido. **Corrección:** `WHERE id = :id AND status != 'READ'` para SENT y
FAILED, en una constante con su test en JVM, como el resto del SQL.

### D-7 (Bajo) — El nodo no pone plazos a los streams del buzón

**Dónde:** `handlePut`, `handleGet`, `handlePutV2` y `handleGetV2` en
[infra/node/mailbox.go](../infra/node/mailbox.go).

Ningún manejador fija `SetDeadline`. Uno que abre un stream y no envía nunca el `\n` deja una
goroutine esperando para siempre, y lo mismo pasa con un cliente que no manda el ack. El filtro
de conexiones solo existe en los clientes; el nodo es público, así que cualquier identidad libp2p
puede hacerlo. Lo limitan los topes por defecto del gestor de recursos de libp2p, no el código de
Krypta.

**Corrección:** `SetReadDeadline` de ~30 s para la petición y de ~120 s para el ack. El ack tiene
que dejar sitio al procesado del cliente, y con D-1 ese procesado tendrá un tope. Requiere
desplegar en los dos VPS.

### D-8 (Bajo) — Caché de la UI sin sincronizar

`ChatViewModel.decodedCache` es un `LinkedHashMap` en orden de acceso. Un `get` también lo
modifica. Lo usan todos los colectores de `messages(...)` en `Dispatchers.Default`, y con
`WhileSubscribed(5_000)` y la navegación entre chats puede haber dos a la vez. Es la familia de
O-10: lo peor realista es una excepción o una caché corrupta. **Corrección:**
`Collections.synchronizedMap` o un cerrojo.

---

## 5. Arquitectura y patrones

**Lo que se sostiene:**

- El grafo de módulos es el declarado y `:core` sigue sin Android ni DI.
- Los patrones aprendidos se aplican de forma consistente: ganchos directos para los avisos,
  persistencia como lambda dentro de la transacción del ratchet, umbral por capacidad, SQL en
  constantes probadas en la JVM y escrituras de contacto de una sola columna.
- El reparto de octubre ha aguantado dos meses de cambios.

Lo que ve esta auditoría son **cuatro patrones que fallan siempre de la misma manera**. Conviene
convertirlos en regla, como los de octubre:

1. **Plazo en la capa equivocada (D-1).** Un `withTimeoutOrNull` sobre código bloqueante es solo
   decorativo. Regla: *todo plazo que deba cumplirse vive en la capa que bloquea, que aquí es Go,
   y los dobles de test que simulan un cuelgue deben bloquear como el real*.
2. **Efectos fuera de la base dentro de la transacción (D-3).** La transacción del ratchet solo
   abarca Room. Lo que se hace dentro y no es base no se deshace con ella: el staging en disco,
   el archivo ensamblado o el `tryEmit` de las señales de llamada. Una llamada puede «sonar» por
   un sobre cuya transacción luego falla, aunque la deduplicación de H-7 lo tapa. Regla: *dentro
   de la transacción solo se escribe en la base; lo demás, o es idempotente ante la reentrega, o
   va después del confirmado*.
3. **`runCatching` en código `suspend`.** Hay 91 en `:p2p-signaling`, frente a 5 `catch` que
   relanzan la `CancellationException` de forma explícita. Atrapar la cancelación tiene dos
   efectos:
   - **Disfraza un plazo vencido de error de red.** En la sonda de D-1, el diagnóstico registró
     «buzón: Timed out waiting for 20000 ms» como si fuera un fallo del buzón.
   - **Deja que un bucle cancelado siga.** `announceAndFind` registra una línea de error por cada
     contacto que queda después del plazo.

   Una utilidad `runCatchingNonCancellable` (que relance la cancelación) o el `try/catch` de
   `Outbox` resolverían esto.
4. **Las piezas dependen de quien las compone.** Las constantes de protocolo y los plazos siguen
   en `ChatService.Companion`, y siete piezas los importan de ahí (27 importaciones; `WanLoop`
   sola, 9). Además, las piezas se construyen dentro de `ChatService` en vez de inyectarse, así
   que no se pueden probar sin él. No es urgente, pero sacar `ProtocolGates`/`Budgets` a su
   propio `object` es mecánico y rompe la dependencia circular.

**Deuda que sigue abierta:**

- **A-13 / §6.4 de octubre:** `:app` depende de `ChatService` concreto y no tiene un solo test de
  ViewModel. El reparto por pantalla de octubre lo hizo posible, pero falta lo que lo habilita: una
  interfaz en `:core` o `testFixtures` con los dobles de `:p2p-signaling`.
- **Tres preferencias globales con la misma forma** (`ThemePreference`, `NotificationPrivacy` y
  `ChatWallpaperPreference`): un `object` con `init(context)`, un `initialized` sin sincronizar y
  el mismo fichero `krypta_settings`, que también escribe `Libp2pNode`. Funcionan, pero están
  fuera de la DI y no se pueden sustituir en un test. Un único `SettingsStore` inyectado las
  uniría.
- `MessageBubble` decodifica el JPEG de cada foto en el hilo principal, dentro de `remember`, al
  entrar en pantalla. Con la ventana de 100 no se nota; con galerías largas, sí.
  *(Hecho el 14 dic, tarea 12 del §9.)*

---

## 6. Pruebas

La base sigue siendo muy buena: 348 tests JVM, la suite Go con `-race`, fuzzing de parsers,
propiedades del ratchet y modelos Tamarin. Los huecos que deja ver esta auditoría:

1. **Dobles demasiado obedientes.** Los cuelgues se simulan con `awaitCancellation()`, que obedece
   a la cancelación; el puente real no (D-1).
2. **Sin fallos de persistencia después de ensamblar un archivo.** Los tests de ack-tras-persistir
   cubren el fallo al guardar un texto y al poner un trozo en staging, pero no el último trozo
   (D-3).
3. **El latido no tiene test.** Nada comprueba que la alarma siguiente quede programada pase lo que
   pase con la retirada (D-2). Con la reprogramación al principio de `onReceive`, basta un test
   instrumentado de `:app` (los de `:data` no borran nada, pero este sí sería de `:app`) o sacar
   la decisión a una función pura.
4. **Sin tests de ViewModel** (A-13).

---

## 7. Documentación

- **`CLAUDE.md`:**
  - La sección dice «state at 12 Oct 2026», pero su texto llega al 12 dic.
  - Hay una línea suelta que se quedó de una edición: «audits\*\* (never call them independent).»,
    justo después del párrafo de NLnet.
  - La regla «`pollOnce` must fit in 45 s» afirma algo que el código no garantiza (D-1).
- **`DiskFileStore`:** el KDoc promete un reensamblado idempotente que no existe (D-3).
- **`PLAY-STORE.md`:** el recuadro del bloqueante está al día con los hechos, pero le falta la
  decisión (D-4).
- **`architecture.md`** (12 oct) ya recoge la retirada en serie del 18 oct. Lo de diciembre es solo
  UI y no le afecta. **`PRUEBAS-PENDIENTES.md`** no tiene entradas desde el 18 oct; no está
  desfasado, es que no se ha probado nada.

---

## 8. Plan de acción sugerido

**Ya, sin escribir código:**

1. **D-2, diagnóstico:** en el TECNO, con la app en segundo plano un rato, ejecutar
   `adb shell dumpsys alarm` y buscar `chat.neto.krypta`. Así se sabe si queda alguna alarma del
   latido pendiente.
2. **D-4:** dejar escrita en `PLAY-STORE.md` la decisión de publicar sin (a) ni (b).

**Antes de la próxima versión:**

3. **D-2:** reprogramar la alarma al principio de `onReceive` y volver a sembrarla en cada ciclo
   WAN. Son pocas líneas, solo Kotlin.
4. **D-1:** plazos en Go (parámetro de plazo, `SetDeadline` en los streams, retirada que procesa
   hasta el plazo) y dobles que bloqueen. Hay que regenerar el AAR con `build-aar.sh`.
5. **D-3:** confirmar los archivos en dos fases, con su test por ratchet.
6. Con 3-5 instalados: **la medición de §13** con la app cerrada y, cuando esté el segundo móvil,
   **§19 y §20**.

**Siguiente ventana:**

7. **D-5 y D-6:** las guardas de una línea en `persistFile` y en `updateStatus`, con test.
8. **D-7:** plazos en el nodo y despliegue en los dos VPS.
9. **D-8** y la regla de `runCatching` en código `suspend` (§5.3).
10. **§7:** `CLAUDE.md` (cabecera, línea suelta, regla del latido) y el KDoc de `DiskFileStore`.

**Cuando toque:**

11. Tests de ViewModel (A-13), constantes fuera de `ChatService.Companion` y un único
    `SettingsStore`.

---

## 9. Seguimiento (14 dic 2026, el mismo día)

Plan del §8 aplicado punto por punto, con un commit por punto: D-1 `4c17ac3`, D-4 `d2f90a4`,
D-2 `bfe5fb7`, D-3 `2998796`, D-5 y D-6 `957715c`, D-7 `95bfdc8` (y el despliegue, `080eaaf`),
D-8 `a235275`, y el punto 11 `c72e2fd` (constantes) y `7d6727f` (`SettingsStore`). Este informe
y el resto de la documentación van en un commit aparte. El build de depuración con todo ello
está instalado en el TECNO desde el 14 dic. Después del plan, `testDebugUnitTest` pasa
**368** tests JVM con 0 fallos (348 en §1). Lo que solo se puede comprobar con los móviles está
en PRUEBAS-PENDIENTES §21.

| # | Punto | Estado |
|---|---|---|
| 1 | D-2, diagnóstico en el TECNO | ✅ Hecho. Resultado en PRUEBAS-PENDIENTES §13 (14 dic) y en la corrección 1 de abajo |
| 2 | D-4, decisión escrita | ✅ En `PLAY-STORE.md`, escrita a partir de los hechos. **El autor la confirmó sin cambios** el mismo 14 dic |
| 3 | D-2, latido | ✅ Se programa al principio de `onReceive`; cada ciclo WAN lo resiembra si lleva más de 15 min vencido (`HeartbeatPolicy`, `ChatService.setWanCycleHook`) |
| 4 | D-1, plazos en Go | ✅ `timeoutMs` en `StartDHT`, `MailboxFetch`, `MailboxPut` y `SendMessage`; `SetDeadline` en los streams; la retirada procesa hasta el plazo y acusa solo eso. Dobles que bloquean como el puente (`blockLikeTheBridge`). AAR regenerado |
| 5 | D-3, archivos en dos fases | ✅ `FileStore.commit` tras la transacción; marca `assembled` en el staging |
| 6 | Medición §13, §19 y §20 | §13 (a): ❌ medida el 23 dic, no pasa (HiOS congela el uid a los 5 s; PRUEBAS §13). §19 y §20: ⏸ necesitan el segundo móvil |
| 7 | D-5 y D-6 | ✅ `persistFile` no reescribe un id existente; `UPDATE_STATUS_SQL` no rebaja un READ |
| 8 | D-7, plazos en el nodo | ✅ Código y tests (`95bfdc8`). Desplegado el 14 dic en Dallas y luego en São Paulo (binario `626d6d63…`, PeerIDs conservados); `check-nodes.sh` en verde en los cuatro accesos (TCP y wss de cada nodo). El 24 dic se vio que `/krypta/msg` del nodo se había quedado fuera: 30 s también ahí (`b506cb7`), desplegado en los dos nodos el mismo día |
| 9 | D-8 y `runCatching` | ✅ Caché sincronizada; `runSuspendCatching` en el camino del ciclo WAN y del latido |
| 10 | §7, documentación | ✅ `CLAUDE.md` (cabecera, línea suelta, reglas), KDoc de `DiskFileStore`, `PLAY-STORE.md` |
| 11 | ViewModel, constantes, `SettingsStore` | ✅ Constantes en `Budgets` y `Protocol` (y en el companion de cada pieza); `SettingsStore` inyectado con `SettingsStoreTest` (5). Tests de ViewModel (A-13), en tres pasos: **11a hecho**: interfaz `ChatClient` (en `:p2p-signaling`, no en `:core`, porque habla con sus tipos), `ChatViewModel` sin `Context` (`ConversationAlerts`, `PickedContent`) y `ChatViewModelTest` (17). **11b hecho**: `SettingsViewModel` sobre `BackupClient` y `BackupDocuments`, sin `Context`, y `SettingsViewModelTest` (18); de paso, un fallo al guardar el nodo bootstrap ya no se muestra como guardado. **11c hecho**: `CallViewModel` sobre `CallClient` y `CallVideo` y `CallViewModelTest` (21). Los tests encontraron dos carreras al encender el vídeo, ya arregladas: si el usuario lo apagaba mientras se abría el canal, la cámara se encendía igual y salía hacia el otro con el botón en «apagado»; y una segunda `Surface` del PiP en ese rato abría un segundo canal (pendiente en vivo: PRUEBAS-PENDIENTES §21.5) |

Después del plan, la única deuda de código del §5 que quedaba:

| # | Punto | Estado |
|---|---|---|
| 12 | Fotos decodificadas en el hilo principal (§5) | ✅ `rememberDecodedImage` decodifica en `Dispatchers.Default`. En la composición solo lee la cabecera (`ImageCodec.bounds`), y con ese tamaño reserva el hueco exacto (`ImagePlaceholder`), así que la lista no salta. Una caché por chat (`SizedLruCache`: un octavo del heap, 32 MB como mucho) evita decodificar otra vez al volver sobre una foto, y se suelta al salir del chat. El GIF (`AnimatedImage`) también decodifica fuera del hilo principal. `SizedLruCacheTest` (4); en vivo, PRUEBAS-PENDIENTES §21.6 |

**Correcciones a este informe**, encontradas al aplicarlo:

1. **D-2, la comprobación de §4 da un falso positivo en HiOS.** `dumpsys alarm` no imprime en su
   lista de pendientes las alarmas que HiOS retiene: faltaba la de Krypta, y también las de
   WhatsApp, Telegram y Nyx, mientras `Pending alarms per uid` contaba `u0a329:1`. El historial de
   broadcasts mostró que el último latido terminó en 948 ms, así que la alarma se volvió a programar
   y la cadena estaba intacta. Ese día el retraso lo puso el sistema: 26 min o más entre latidos.
   D-2 sigue siendo un riesgo real del código y se corrigió igual, pero no explica esta medición.
2. **§5.3, `withTimeoutOrNull` devuelve null aunque el bloque atrape la cancelación** (lo destapó
   `SuspendCatchingTest`), así que `WanLoop.step` ya anotaba bien «sin respuesta». Lo que sí
   rompía `runCatching` era el código de dentro: el plazo salía como error del buzón y los bucles
   seguían después del plazo.
