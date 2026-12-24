# Revisión interna asistida por IA — Krypta

**Fecha del informe:** 18 de diciembre de 2026
**Commit revisado:** `52a36a2` (rama `main`; app 1.8, versionCode 10, protocolo v4, base v10)
**Respuesta y plan:** 23 de diciembre de 2026, sobre el mismo commit
**Alcance:** la ruta criptográfica en Kotlin, el puente Go (`native-bridge/libp2p`), el buzón y
los avisos del nodo (`infra/node`), la especificación y los modelos formales.

> **Qué es y qué no es.** Es una revisión **interna**. La escribió un agente de IA a partir de un
> encargo de auditoría, leyendo el repositorio sin modificarlo. La respuesta y las comprobaciones
> las hace el mismo equipo que escribe el código, también con IA. **No es independiente ni
> externa**. Tiene los mismos puntos ciegos correlacionados que el resto de auditorías del
> proyecto, y **no sustituye a una revisión independiente**, que sigue sin existir. El informe
> original queda fuera del repositorio. Aquí están sus hallazgos, renumerados **E-1…E-21**, con
> lo que hemos comprobado y lo que vamos a hacer.

---

## 1. Cómo se hizo y cuánto vale

El agente leyó el código y los documentos, y **no ejecutó nada**: ni los tests, ni sondas, ni
la app. Todos sus hallazgos salen de leer el código y ninguno se reprodujo. Entregó 21 hallazgos
con severidad propia: 1 alto, 13 medios, 5 bajos y 2 informativos.

Al pasarlo al repositorio corregimos tres cosas del informe:

1. **«Cobertura 100 %».** Significa que se leyeron todos los archivos de la lista, no que se
   encontraran todos los defectos. Tampoco hubo ejecución que lo respalde. Aquí no se usa.
2. **Propiedades «verificadas».** P1–P16 se contrastaron leyendo el código. Ninguna se demostró,
   ni formalmente ni con pruebas nuevas. Donde el informe dice «verificada», aquí se lee «el
   código revisado no la contradice».
3. **Severidades.** Varias estaban infladas porque no contaban quién puede llegar al defecto.
   E-1 aparecía como «Alta», pero solo puede dispararlo el contacto con el que hay una llamada en
   curso, y solo en las ABIs de 32 bits. E-2 aparecía como «Media» y no es alcanzable con el
   código actual. Cada una está revisada en el §3.

**Nuestra comprobación (23 dic, HEAD `52a36a2`)** fue una lectura de código dirigida a cada
hallazgo, todavía sin sondas. La regla del proyecto se mantiene: **cada arreglo empieza con un
test que reproduce el fallo** y falla antes del cambio. Hasta entonces, «confirmado» significa
«el código hace lo que dice el informe», no «el impacto está medido».

---

## 2. Veredicto

**Ningún hallazgo permite a un tercero leer mensajes.** Los más serios afectan a la
disponibilidad, a los metadatos y a los bordes del protocolo:

1. **El nodo (E-16, E-17)** es lo que afecta a más gente. Cualquiera puede generar identidades
   libp2p gratis y vaciar el cubo global de retiradas: entonces el buzón contesta «vacío» a
   todos los usuarios, sin dar error. El tope de disco solo se aplica en el barrido de cada hora,
   y al aplicarlo desaloja primero el correo más antiguo, que es el legítimo. Una suscripción a
   avisos sobre una etiqueta tumba la de otro peer. Todo esto se arregla en los VPS, sin publicar
   una versión nueva de la app.
2. **El filtro de conexiones (E-15)** tiene una puerta lateral: `FindPeers` conecta con cualquier
   proveedor que la DHT devuelva para la clave de rendezvous, y una conexión saliente no pasa por
   el filtro. Además, bloquear a un contacto no cierra la conexión que ya tenía abierta. Esto
   debilita lo que el modelo de seguridad promete del filtro (no filtrar la IP).
3. **El almacén de archivos (E-11):** un contacto puede enviar un archivo con `fileId` igual a
   `sent`. Si luego el usuario vacía o borra ese chat, se borran las copias locales de **todo lo
   que envió a todos sus contactos**.
4. **Los bordes del protocolo (E-7, E-12, E-13):** el relevo R2 se dispara con una cabecera sin
   autenticar y destruye la clave efímera vigente. Borrar un contacto borra las huellas fijadas
   de la época 0, y con ellas la defensa contra repetir mensajes de esa época. Un único anuncio
   `V` suprimido deja a la pareja en una versión vieja para siempre.
5. **Un cierre de la app en 32 bits (E-1):** basta una cabecera de vídeo con el bit alto
   encendido. El arreglo cuesta una línea.

El informe también confirma, leyendo el código, cosas que ya creíamos bien resueltas: la
separación de dominios de las derivaciones, KDF4 y la atadura de la época 0 en v4, el estado del
ratchet guardado en la misma transacción que el mensaje, el acuse tras persistir y la etiqueta
ciega en el disco del nodo. Es una lectura más, no una prueba.

---

## 3. Resumen

Severidad revisada: **Alto / Medio / Bajo-Medio / Bajo / Informativo**. «Tarea» remite al plan
del §6.

| E-n | Tema | Informe | Revisada | Estado al 23 dic | Tarea |
|---|---|---|---|---|---|
| E-1 | `VideoStream.ReadFrame` lee la longitud con un `int` con signo: panic en 32 bits | Alta | **Medio** | Reproducido y arreglado | 1 ✅ |
| E-2 | Carrera al crear la clave de adjuntos (`FileVault`/`KeystoreVault`) | Media | **Informativo** | No alcanzable; cerrojo puesto | 12 ✅ |
| E-3 | Claves raíz guardadas con `.apply()`; `exitProcess(0)` tras importar `.krbk` | Media | **Bajo-Medio** | Arreglado; la probabilidad no se midió | 12 ✅ |
| E-4 | La identidad cae a claro si falla el Keystore, sin avisar | Baja | Bajo | Confirmado y arreglado, con dos defectos más que salieron al reproducirlo | 11 |
| E-5 | Secretos sin borrar de memoria; caché de `S` sin desalojo | Baja | Bajo | Caché confirmada y arreglada; poner a cero el resto se descarta, con motivo | 14 ✅ |
| E-6 | Endurecimientos: arranque del nodo sin cerrojo, tipo Ed25519, tope de HKDF, Base64 del `.krbk`, WAL al cifrar la base | Inform. | **Bajo** (por el WAL) | Comprobado: uno ya arreglado, tres sin efecto, y el del WAL reproducido y arreglado | 15 ✅ y 16 ✅ |
| E-7 | R2 reinicia la sesión con una cabecera sin autenticar y destruye `nextPriv` | Media | Medio | ✅ Pérdida reproducida y arreglada (23 dic 2026) | 7 |
| E-8 | `past`/`skipped`: desalojo prematuro, contaminación desde la época 0, `SkippedKey` sin `bound` | Media | Medio | Los tres confirmados y arreglados (tareas 7 y 8). `PN` no era el arreglo | 7 y 8 |
| E-9 | `openDetachedZero` inalcanzable; P7/W-2 desfasadas; alcance de Tamarin | Inform. | Informativo | P7/W-2 y el alcance de M2b confirmados y corregidos; `openDetachedZero` sí se alcanza | 5 ✅, 8 ✅ y 15 ✅ |
| E-10 | Atomicidad: efectos dentro de la transacción, `sincePrune`, borrado de contacto, `PENDING` | Media | Medio | Confirmado y arreglado (tareas 6b y 8) | 6b y 8 |
| E-11 | `DiskFileStore`: `fileId` = `sent`/`staging`, colisiones entre chats, 32 MiB en memoria | Media | Medio | Reproducido y arreglado (23 dic 2026) | 9 |
| E-12 | `deleteSession` borra las huellas fijadas de la época 0; bloqueos de linaje | Media | Medio | Borrado y bloqueos confirmados y arreglados | 5 ✅ y 7 ✅ |
| E-13 | Un `V` suprimido congela la versión; `announcedProtocol` sin `MAX` | Media | Medio | Confirmado | 6 |
| E-14 | `V` estático sin relleno (33 B); bordes del relleno; validación de sobres; reproducción por v1 | Baja | Bajo | **Confirmado y arreglado** (23 dic 2026), salvo `SMALL_MAX`, que no era un defecto | Oleada 3 |
| E-15 | `FindPeers` conecta sin pasar por el filtro; bloquear no cierra conexiones | Media | Medio | Confirmado; hecho | 3 ✅ |
| E-16 | Avisos del nodo: una etiqueta tumba la suscripción de otro; bloqueados en `inboxLabels` | Media | Medio | Confirmado; hecho | 2 ✅ y 3 ✅ |
| E-17 | Buzón del nodo: tope de disco solo cada hora; cubo global de retiradas | Media | Medio | Confirmado; nodo hecho | 2 ✅ |
| E-18 | `StartDHT` sin cerrojo; colector de eventos bloqueado; más de 1024 etiquetas | Baja | Bajo | **Confirmado** | ✅ Tarea 13 |
| E-19 | `seenInvites` se rellena antes de mirar la ventana; REJECT/BUSY/HANGUP sin contacto | Media | **Bajo** | Confirmado | 4 |
| E-20 | `connectAsCaller` bloquea el colector de señales; streams de llamada sin plazos | Media | Medio | Parcial (ver §4) | 4 |
| E-21 | Claves de llamada retenidas en la caché de `AesGcmMessageCipher` | Baja | Bajo | Reproducido en un volcado de memoria y arreglado | 14 ✅ |

---

## 4. Hallazgos

Solo lo necesario para entender cada uno y lo que hemos comprobado. Las referencias de línea son
de `52a36a2`.

### E-1 (Medio, confirmado) — Panic al leer una trama de vídeo en 32 bits

`bridge.go:928` arma la longitud de 4 bytes como `int`. En `armeabi-v7a` y `x86`, que van en el
AAB, el `int` de Go tiene 32 bits con signo, así que una cabecera ≥ `0x80000000` da un número
negativo. Ese número pasa la comprobación `n > videoMaxFrame` y `make([]byte, n)` provoca un
panic que tumba el proceso. El audio lee 2 bytes y no tiene el problema.

**Por qué baja a Medio:** `onIncomingVideo` solo lee del stream si hay una llamada en curso
(`CONNECTING` o `ACTIVE`) con ese mismo peer. Solo puede dispararlo el contacto con el que se
está hablando, y solo en móviles de 32 bits. El arreglo cuesta una línea, así que va primero
igualmente: `binary.BigEndian.Uint32`, comparar antes de convertir y un test con `0x80000000`
y `0xFFFFFFFF`.

**Hecho el 23 dic 2026 (tarea 1).** Reproducido antes de tocar nada, con el test compilado para
`linux/386` y ejecutado sobre un kernel de Android x86: las dos cabeceras daban
`panic: makeslice: len out of range`. Con el arreglo se rechazan como cualquier longitud por encima
de 1 MiB, y el tope justo sigue entrando. **En 64 bits el test pasa también con el código viejo**,
así que ejecutarlo solo en el Mac no protege de que vuelva. Es el único punto del puente que armaba
una longitud de 4 bytes. No se ha probado en un móvil de 32 bits. El arreglo va en el AAR, así
que **la 1.8 y las anteriores tienen el fallo**; sale arreglado en la 1.9 (versionCode 11, aceptada por
Play el 23 dic 2026). Test:
`TestVideoReadFrameCabeceraHostil`.

### E-2 (Informativo, no alcanzable hoy) — Carrera al crear la clave de adjuntos

Es cierto que `FileVault.key()` y `KeystoreVault.key()` no tienen cerrojo propio. Pero **todas**
las llamadas a `FileVault` salen de `DiskFileStore` (`read`, `saveSent`, `onMeta`, `onChunk`),
y todas pasan por su `Mutex`. La clave de la base va serializada aparte, y los dos alias son
distintos. Con el código actual no hay dos hilos que lleguen a la vez. Queda como endurecimiento
barato (un `synchronized` en `key()`) por si un día hay otro llamador.

**Hecho el 23 dic 2026 (tarea 12, con E-3).** Cerrojo en `FileVault.key()`, `DatabaseKey.passphrase()`,
las dos clases que crean alias en el Keystore y lo público de `IdentityStore`. En esta última había una
carrera propia: importar un `.krbk` mientras se migraba la identidad anterior perdía la importada. Tampoco
es verosímil en uso normal, porque la migración ocurre al arrancar. Las dos carreras se reproducen en tests
(`FileVaultTest`, `DurableIdentityPrefsTest`).

### E-3 (Bajo-Medio, sin medir) — `.apply()` en las claves raíz

Los tres adaptadores de `SharedPreferences` que guardan la frase de SQLCipher, la clave de
adjuntos y la identidad usan `.apply()`, que escribe en segundo plano. Tras importar un `.krbk`,
el botón «Cerrar Krypta» llama a `exitProcess(0)`, que no espera a esas escrituras. Si se pierden,
el daño es grande (la base o la identidad), pero hace falta que el proceso muera en el
instante justo. **Arreglo:** `.commit()` comprobando el resultado; los tres se llaman fuera del
hilo principal.

**Hecho el 23 dic 2026 (tarea 12).** `DurableKeyPrefs` (`:data`) y `DurableIdentityPrefs`
(`:native-bridge`): cada escritura vuelve con el valor en disco, o lanza. El informe no recogía que con
`commit()` a secas no basta: si falla, el valor nuevo **se queda en memoria**, así que el siguiente intento
encontraría la clave y cifraría la base con algo que no está guardado. Por eso el fallo se deshace también
en memoria. Qué pasa entonces con cada una:

- **Base y adjuntos:** no se crea nada con esa clave, y se reintenta en el siguiente uso.
- **Importar un `.krbk`:** falla con un mensaje, no se tocan los contactos y sigue la identidad anterior.
- **Identidad en claro que no se puede envolver o borrar:** se usa igual y se sigue avisando (E-4).

Comprobado con `SharedPreferences` y Keystore de verdad en el TECNO, con la app de prueba: cuatro
instalaciones limpias, matando el proceso (`kill -9`) en cuanto aparecía `krypta.db`; las claves ya estaban en
disco y la app volvió a abrir con las mismas. No se repitió con el código anterior, así que no mide con
qué frecuencia fallaba. El disco lleno y la importación solo están probados en la JVM. Los ajustes (tema,
nodo, bloqueo) siguen con `apply`.

### E-4 (Bajo) — La identidad cae a claro si falla el Keystore

`IdentityStore.persist` guarda la semilla en Base64 (`KEY_PLAIN`) si el Keystore falla, y solo lo
apunta en `Log.i`. En el código es una decisión deliberada (disponibilidad antes que perder la
identidad). Lo que no se sostiene es la documentación: `security-model.md` §7 dice sin matices
que la identidad está «envuelta con una clave AES del Android Keystore». **Arreglo:** reflejar la
caída en el Diagnóstico y en el modelo de seguridad, y avisar si se sobrescribe una identidad
que sí estaba envuelta.

**Hecho el 23 dic 2026 (tarea 11).** Caer a claro sigue siendo la decisión, pero ya no es muda:

- El Diagnóstico dice en cada arranque cómo está guardada la identidad, también cuando está bien, y con
  el tipo de excepción si el Keystore falló. Ajustes → «Tu identidad» muestra un aviso fijo, y el diálogo
  de «Identidad restaurada» lo repite si la importada ha quedado sin cifrar.
- Se avisa siempre que la importada quede en claro, no solo si la anterior estaba envuelta. Que lo
  estuviera se apunta en logcat.

**Y dos defectos que el informe no vio**, reproducidos con el código anterior:

- **Con la identidad ilegible, Krypta se cerraba al abrirla.** Si el Keystore pierde su clave, la app falla
  a la vista y pide restaurar el `.krbk`, pero la excepción salía del `init` de `SettingsViewModel`, que se
  crea al arrancar: no había app desde la que restaurar. Visto en un emulador (Android 14), estropeando la
  envuelta. Ahora abre, lo explica en Ajustes e importar la copia recupera el mismo PeerID.
- **Una copia en claro podía quedarse para siempre.** Pasar de claro a envuelta eran dos escrituras. Un corte
  entre ellas dejaba las dos copias, y `load()` abría la envuelta sin mirar la otra. En sentido contrario,
  importar con el Keystore caído podía acabar con la identidad anterior. Ahora es una sola escritura, y la
  copia que sobre se retira si es la misma identidad; si es otra se conserva y se avisa.

Tests: siete en `IdentityStoreTest`, uno en `ChatServiceTest` y cuatro en `SettingsViewModelTest`. En el
emulador se comprobó también, con el Keystore de verdad, que una identidad en claro se envuelve al arrancar
y que la copia sobrante desaparece. **Sin comprobar en un dispositivo:** el aviso de «sin cifrar», porque no
hay manera de hacer fallar el Keystore de un móvil sano.

### E-5 y E-21 (Bajo, confirmados) — Secretos en memoria

El informe juntaba dos cosas: claves que alguien **sigue guardando** cuando ya no hacen falta, y restos que
nadie guarda pero que tampoco se ponen a cero.

**Arreglado: lo que se guardaba (tarea 14, 23 dic 2026).**

- **La clave de cada llamada (E-21).** La caché del cifrador la conservaba después de colgar, con la de los
  medios, hasta 64 llamadas. Reproducido con un volcado de la memoria viva: tras colgar aparecían las dos.
  Lo que se perdía era parte de P12: una llamada grabada podía abrirse con la memoria del móvil horas
  después. La caché era de cuando el historial se descifraba al pintarlo (hasta la base v8), así que se ha
  quitado entera. La llamada abre una sesión de cifrado propia (`MessageCipher.session`), que se cierra al
  colgar; cerrada, falla en vez de cifrar. El formato del cable no cambia.
- **El secreto de un contacto borrado (E-5).** `Libp2pKeyExchange` lo tenía hasta cerrar la app, junto con su
  PeerID. Ahora `deleteContact` lo saca (`KeyExchange.forget`). Vale sobre todo por el PeerID: el secreto se
  puede volver a derivar con la identidad, que está en memoria mientras la app vive.

**No se hace, a propósito: poner a cero lo demás.**

- **En Go** no serviría. Lo que devuelve el puente pasa por una copia de gomobile en memoria nativa, que se
  libera sin borrar, y por el propio array devuelto. Limpiar nuestras variables dejaría esas dos copias.
- **La frase del `.krbk`** llega de un campo de texto de Compose, que trabaja con `String`: borrar el
  `CharArray` posterior no quita el original. No se guarda en ningún sitio después de usarla.
- **Un secreto compartido no se puede poner a cero al soltarlo**: es el mismo array que llevan los `Contact`
  que alguien tenga en uso, y un envío a medias saldría cifrado con una clave de ceros, que conoce cualquiera.

En la JVM el recolector puede además haber copiado antes lo que se borra. Un volcado de la memoria viva sigue
fuera de lo que Krypta protege (`security-model.md` §9, punto 3).

**Visto de paso, sin tocar:** `ChatViewModel.decodedCache` guarda mensajes ya descifrados y no se vacía al
borrar un chat, así que su texto puede seguir en memoria hasta que lo desalojen otros o se cierre la app.

Tests: dos en `CallServiceTest`, que buscan las claves en un volcado (`HeapProbe`) y fallan si se vuelve a
guardar una; tres en `AesGcmMessageCipherTest` y uno en `ChatServiceTest`. **Sin comprobar en un móvil:** una
llamada real (PRUEBAS-PENDIENTES §23).

### E-6 — Endurecimientos

El informe juntaba cinco puntos, todos «no explotables en el uso normal». Comprobados uno a uno el 23 dic
2026 (tarea 15). Cuatro no tienen efecto hoy. El quinto **puede destruir el historial** y sube a Bajo.

| Punto | Resultado |
|---|---|
| `Libp2pNode.start()` sin cerrojo | **Era cierto; ya arreglado** en la tarea 13b. Dos llamadas a la vez podían crear dos hosts con la misma identidad. `HostHolder` crea uno solo (`HostHolderTest`) |
| El puente no comprueba que la clave sea Ed25519 | **Sin efecto.** Un PeerID de contacto RSA, ECDSA o secp256k1 se rechaza siempre, también con la clave embebida a la fuerza, y uno Ed25519 de orden bajo también (sonda en Go). Una identidad **propia** de otro tipo sí se acepta, pero solo puede venir de un `.krbk` cuya frase conoce quien lo hizo, que ya tendría esa identidad |
| `Hkdf.derive` sin tope de 255·32 bytes | **Sin efecto.** Todas las longitudes son constantes del código y la mayor es 96. Ninguna depende de lo que llega de fuera |
| `IdentityBackup.decode` ante Base64 corrupto | **Cierto, sin efecto.** Lanza `IllegalArgumentException` en vez de `InvalidBackup`, pero solo si el contenido ya se autenticó, o sea en un archivo mal hecho por quien tiene la frase. No se cambia nada, y la app dice «No se pudo importar la copia». `ParserFuzzTest` no lo ve porque altera el archivo cifrado, que falla antes |
| La conversión de la base en claro no hace checkpoint del WAL | **Confirmado, con pérdida.** Ver abajo |

**La conversión de la base (Bajo, arreglada en la tarea 16).** Lo que el informe daba a entender, que se
perdieran las filas que solo están en el WAL, **no pasa**: se copian (500 de 500 en la sonda, con y sin
`-shm`). El fallo está después. `encryptInPlace` ponía la base cifrada en el sitio de la vieja y **luego**
borraba el `-wal` de la vieja, que seguía entero. Si el proceso moría entre las dos cosas:

1. En el siguiente arranque la base ya consta como cifrada, así que nadie borra ese `-wal`.
2. SQLite lo toma por suyo y **vuelca sus páginas en claro sobre la base cifrada**.
3. La base queda dañada para siempre. No hay otra copia del historial, y de los contactos solo la del
   `.krbk`, si se hizo. Lo que pasa después depende de qué páginas llevara el `-wal`. En la sonda salieron dos casos:
   - **Todas** (base pequeña): no abre («file is not a database») y su contenido vuelve a estar en claro. En
     el segundo arranque parece una base sin convertir, el SQLite del sistema la da por corrupta y **la
     borra**. El tercero crea una vacía: la app quedaría sin contactos ni mensajes, y sin ningún aviso.
   - **Una parte**: abre, pero leer los mensajes falla («database disk image is malformed») en todos los
     arranques.

Reproducido en el TECNO con una sonda en el paquete de pruebas de `:data`, reponiendo el `-wal` para simular
el corte. Que ese `-wal` sigue ahí en ese momento se comprobó aparte.

**A quién afecta:** solo a quien pase de la 1.5 o anterior a la 1.6 o posterior, una vez, y si el corte cae
en ese instante. No se sabe de ningún caso, y la ventana no se midió. Quien ya tiene la base cifrada no
corre este riesgo.

**Hecho el 23 dic 2026 (tarea 16).** Sustituir la base es ahora lo último que se hace: antes se vuelca el
`-wal` en la base vieja (`wal_checkpoint(TRUNCATE)`; si no se puede entero, no se sigue) y se borran sus
diarios. Al reproducirlo con tests salieron otros dos defectos en la misma función:

| Caso | Antes | Ahora |
|---|---|---|
| Morir justo tras sustituir, con todo o con parte de los datos en el `-wal` | Base destruida | 500 de 500 filas en tres arranques seguidos, y nada en claro en el disco |
| Fallo al renombrar | **Borraba la base vieja**, la única copia, y lo reintentaba | La vieja se queda y se reintenta en el siguiente arranque |
| Un `-journal` a medias (móviles que no usan WAL) | **No se podía abrir**: se leía en solo lectura, y SQLite se niega (`SQLITE_READONLY_ROLLBACK`) | Se deshace lo que estaba a medias y se copia |

Tests: cinco nuevos en `DatabaseEncryptionTest` (instrumentados, en el TECNO). Cuatro fallaban con el código
anterior; el quinto, morir **antes** de sustituir, no llegó a terminar con él. La muerte se simula con una
excepción en el momento de sustituir. **Sin comprobar:** una actualización real desde la 1.5, y un corte de
corriente, que no es lo mismo que la muerte del proceso.

**Lo que no arregla:** a quien ya le hubiera pasado con la 1.6, la 1.7 o la 1.8 no le devuelve nada. Y si la
base vieja ya venía corrupta de antes, el SQLite del sistema la sigue borrando sin avisar.

### E-7 (Medio, mecanismo confirmado) — R2 destruye la clave efímera con una cabecera sin autenticar

`relay()` toma el linaje y la época de una cabecera que no ha autenticado y reinicia la sesión.
El estado solo guarda **un** `nextPriv`, que se pierde en el reinicio. Un sobre falso con
`(L, e+1)`, que cualquiera que vea cabeceras sabe construir, hace que el mensaje legítimo de la
época `e+1` ya no abra. Como el relevo queda bloqueado 5 min, el sobre legítimo se acusa y se
pierde. Hay más casos: el relevo con un reloj del otro un poco atrasado, el `lastRelay` que
queda puesto aunque falle el envío del `V`, y R3, que no avisa tras un relevo. Solo pasa en v4 y
como mucho una vez cada 5 min.

Está en el código. **Que el mensaje se pierda de verdad hay que probarlo con un test antes de
arreglarlo.** **Arreglo:** R2 como sesión *candidata*, que no destruye la vigente hasta abrir un
sobre autenticado del linaje nuevo. Es condición previa del trabajo post-cuántico: si R2 puede
devolver la sesión a la época 0 clásica cada 5 min, anularía lo que acumule el ratchet PQ.

**Hecho el 23 dic 2026 (tarea 7).** La pérdida es real, y más amplia de lo que dice arriba. Reproducido
con tests que fallaban en el código anterior:

| Caso | Resultado |
|---|---|
| Cabecera falsa con el mensaje del otro en vuelo | **Se perdía.** Arreglado |
| Adoptar el linaje de un relevo antes de recibir algo que el otro escribió antes | **Se perdía**, en el otro extremo. No estaba en el informe. Arreglado |
| Reloj adelantado más de 10 min al perder el estado (de E-12) | **Atasco** mientras dure el desfase. Arreglado: se pierde lo de los primeros 5 min |
| Hermanas en la misma época (de E-12) | **Atasco permanente.** Arreglado |
| R3 callado tras un relevo | **Confirmado**: un secuestro justo después no dejaba aviso. Arreglado |
| `lastRelay` puesto aunque el `V` no salga | **No es un defecto**: el siguiente sobre que no abre provoca un reengache. Queda el test |

En vez de la sesión candidata, la que se deja queda **aparcada**, con lo justo para abrir la época
siguiente; el porqué está en [DISENO-ratchet.md](DISENO-ratchet.md) §1.14. No cambia nada en el cable ni
la versión de la base: el estado del ratchet pasa al formato 3, y los anteriores se siguen leyendo.

**Queda abierto:** una cabecera falsa sigue devolviendo la pareja a la época 0 cada 5 min. Ya no pierde
mensajes, pero **la condición previa del trabajo post-cuántico no está cumplida** y pasa a ese diseño.

### E-8 (Medio, provisional) — Claves pasadas y saltadas

Tres defectos acoplados, sin verificar todavía:

- `SkippedKey` no guarda `bound`, así que dos sesiones hermanas v4 de la época 0 (el caso W-16)
  pueden pisarse las claves.
- `openOld` mete cadenas y claves de la época 0 de cualquier linaje en los mismos cupos que las
  épocas ≥ 1 (`MAX_PAST_CHAINS = 3`, `MAX_SKIPPED_KEYS = 2000`). Quien tenga `S` puede desalojar
  las legítimas con dos o tres sobres.
- Con `PN` sin usar y la época avanzando por mensaje recibido, un mensaje retrasado deja de
  abrir tras dos idas y vueltas. Esto amplía W-9.

La severidad queda pendiente del test de propiedades.

**Parcial, 23 dic 2026 (con la tarea 7).** Los dos primeros se confirmaron al ampliar
`RatchetPropertyTest` y se arreglaron. El primero dejaba sin leer un sentido de la conversación (semilla
1253): las claves saltadas dicen ahora de qué propuesta son. Del segundo, las **cadenas** de la época 0
tienen su propio cupo; las **claves saltadas** siguen compartiendo las 2000. El tercero, sin empezar.

**Hecho el 23 dic 2026 (tarea 8).** Lo que faltaba, reproducido antes de arreglar:

- **El sobre retrasado se perdía**, a las dos idas y vueltas, y se confirmaba en el buzón. La severidad
  se queda en media: hace falta que un sobre espere mientras la pareja habla por otro camino, pero
  entonces la pérdida es segura y nadie la ve.
- **`PN` no lo arregla**, y el plan lo daba por hecho: hablando por turnos vale siempre 0. Se guardan 256
  cadenas retiradas durante 8 días en vez de 3 sin plazo. El porqué y el coste, en
  [DISENO-ratchet.md](DISENO-ratchet.md) §1.15.
- **Las claves saltadas** de la época 0 ya no comparten cupo con las demás.

Nada cambia en el cable ni en la versión de la base; el estado del ratchet pasa al formato 4. La prueba de
las cabeceras falsas (E-7) corre ahora con 40 sobres atascados por sentido; antes el límite era 6.

### E-9 (Informativo) — Especificación y modelos

**Confirmado:** P7 y W-2 dicen que fuera de la ventana de 8 días ∪ 500 la época 0 se puede
reproducir. Desde la base v10, las huellas de la época 0 se fijan para siempre (`pinned`), salvo
al borrar el contacto (E-12) o al migrar con `.krbk`. La especificación va por detrás del código
y se corrige con E-12, en los dos idiomas (hecho el 23 dic 2026).

**Descartado el 23 dic 2026:** que `openDetachedZero` fuera inalcanzable, y por tanto que §5.10 («sin
tocar el estado») no se cumpliera. La alcanza `RatchetPropertyTest`, por ejemplo con la semilla 897.

**Confirmado el 23 dic 2026:** M2b solo modela relevos hacia un linaje estrictamente mayor. No cubre el
mismo linaje, ni bajar cuando nadie contesta, ni las sesiones aparcadas. Está dicho en
[formal/README.md](formal/README.md); el modelo no se ha ampliado.

**Cerrado con la tarea 15 (23 dic 2026).** Ese alcance faltaba donde se cita el resultado sin abrir el
README de los modelos: la especificación (§5.7, en los dos idiomas), [DISENO-ratchet.md](DISENO-ratchet.md)
§1.13 y el dosier técnico. Además, el plan de privacidad decía aún que no había nada modelado.

### E-10 (Medio, parcial) — Atomicidad

- **Confirmado, y va contra una regla del proyecto (D-3):** `persistEnvelope` se ejecuta
  **dentro** de la transacción de `RatchetSessions.receive` (`RatchetSessions.kt:114`). Desde ahí
  emite la señal de llamada (`_callSignals.tryEmit`, `ChatService.kt:949`) y lanza el hello
  (`caps.onHello`, `:932`). Si la transacción falla, esos efectos ya salieron y se repiten en la
  reentrega.
- **Confirmado:** `learnFromRatchet` y `recordSessionRestart` corren después del commit. Si
  fallan, la reentrega sale como duplicado y no vuelven a correr, así que el aviso R3 se pierde.
- **Matizado:** `sincePrune` es un mapa sin sincronizar, pero solo se toca dentro de la
  transacción de Room, que ya serializa a los escritores. Con el código actual la carrera
  probablemente no se da. Es frágil y se arregla igual.
- **Sin verificar:** la carrera entre borrar un contacto y recibir de él (dejaría
  filas huérfanas).
- **Confirmado y arreglado el 23 dic 2026:** los mensajes que quedaban en `PENDING` para siempre si el
  proceso moría a mitad de envío. Ver el final de E-13.

**Hecho el 23 dic 2026 (tarea 8).** Cada caso, reproducido en `ChatServiceTest` antes de arreglarlo:

- **Efectos dentro de la transacción.** Si el guardado fallaba, la señal de llamada **salía igual**, y otra
  vez en la reentrega (`CallService` descarta la repetida por su `callId`), y la respuesta a un anuncio salía por un anuncio sin guardar y gastaba su tope de
  5 min. Ahora esperan a que la transacción confirme.
- **Lo que se apuntaba después de confirmar** (la versión que demuestra el sobre, el aviso R3) va ahora
  dentro. Si falla, el sobre no se confirma y vuelve entero.
- **La carrera al borrar un contacto existe, y era más ancha.** No solo dejaba mensajes sin contacto:
  también una **sesión con el PeerID del borrado**, y no solo al recibir. Un envío, un archivo, una llamada
  perdida o un anuncio que estuviera en marcha hacían lo mismo. Borrar toma ahora el cerrojo de la
  conversación y es una sola transacción; quien llega después no guarda nada.
- **Vaciar el chat** tenía la misma ventana: un archivo que llegara en medio perdía su fila y se quedaba
  en disco para siempre.
- **`sincePrune`** es ahora concurrente. Al mirarlo salió otra cosa: contaba desde cero en cada proceso, así
  que uno que muriera siempre antes de 64 mensajes **no podaba nunca** las huellas. La primera de cada
  proceso también poda.

La transacción del borrado se probó en el TECNO con Room (`DeleteContactTransactionTest`, base en memoria).

### E-11 (Medio, confirmado) — Nombres remotos en el almacén de archivos

`DiskFileStore` construye las rutas con el `fileId` y el nombre que manda el otro, y solo cambia
las barras. `deleteLocal(fileId)` borra `File(baseDir, fileId)` entero (`DiskFileStore.kt:153`).
Un contacto que mande un archivo con `fileId = "sent"` lo deja dentro de `sent/`. Cuando el
usuario vacía o borra ese chat, desaparecen las copias locales de todo lo que envió a cualquiera.
Con `staging`, desaparece lo que se esté recibiendo de otros.

Además, `isSaneMeta` no comprueba que la suma real de los trozos coincida con `meta.size`: hasta
512 × 64 KiB (32 MiB) se ensamblan en memoria y se vuelven a cifrar enteros. Y un nombre de más
de 255 bytes, o con un NUL, hace fallar la escritura. Eso no es un `RatchetException`, así que el
sobre vuelve del buzón en cada ciclo durante 7 días. **Arreglo:** nombres internos derivados por
hash (`conversationId`, `fileId`), suma real igual a `size`, y validar longitud y caracteres.

**Hecho el 23 dic 2026 (tarea 9).** Todo se reprodujo antes contra el almacén anterior: `sent` y
`staging` borraban lo ajeno, los nombres imposibles hacían fallar la escritura, y un trozo de 60.000 B
completaba un archivo anunciado de 4. Ahora:

- **Nombres internos.** En disco todo se llama con el SHA-256 de (conversación, `fileId`), en
  `incoming/` y `received/`; también las copias propias de `sent/`. De paso, el nombre de un adjunto deja
  de leerse en el disco.
- **Suma exacta.** Si los trozos no suman `size`, el archivo no se completa. La memoria queda acotada
  por el tamaño anunciado (12 MiB como mucho).
- **Nombre y tipo solo para mostrar.** `FileNames` quita controles y marcas de dirección (con ellas un
  `.apk` se lee como `.jpg`) y recorta a 200 bytes conservando la extensión. Al abrir con otra app se
  usa el mismo nombre saneado.
- **Lo anterior sigue valiendo.** Los adjuntos ya guardados se leen y se borran por su ruta, sin tocar
  las carpetas del almacén aunque su `fileId` se llamara como una de ellas. Una transferencia a medias
  se completa tras actualizar.

**Hallado al hacerlo, y arreglado:**

- Dos contactos con el mismo `fileId` se **pisaban el archivo**.
- Un `fileId` que ya estaba en el historial no reescribía la fila (D-5), pero **sí el contenido**: un
  contacto podía cambiar por dentro un archivo ya recibido. Con el id de un mensaje de texto, dejaba en
  disco un archivo sin fila, que nada borra.
- Un archivo propio con un nombre de más de unos 218 bytes se quedaba **sin copia**, y no se podía
  reenviar.

**Queda abierto:** un contacto puede dejar a medias muchos archivos distintos y ocupar disco hasta el
barrido de 24 h, que solo corre cuando llega otra pieza. El `fileId` en blanco fue con E-14 (tarea 10).

### E-12 (Medio) — Las huellas fijadas se borran con el contacto

**Confirmado:** `RoomRatchetStore.deleteSession` borra todas las filas de `ratchet_seen`,
también las `pinned`. Como la época 0 se rederiva de `S`, y `S` no cambia al borrar y volver a
añadir al contacto, quien haya guardado un sobre de la época 0 puede volver a entregarlo, y entra
como mensaje nuevo. También, la subconsulta de `PRUNE_SEEN_SQL` no filtra `pinned = 0`, así que
las fijadas gastan cupo de las 500.

**Sin verificar:** dos bloqueos de linaje que R2 no resuelve. Uno, cuando el reloj de quien
recupera va más de 10 min **adelantado** (lo contrario de W-6). Otro, dos sesiones hermanas en la
misma época. **Arreglo:** conservar las fijadas al borrar, corregir la subconsulta, test JVM con
sqlite-jdbc. Los bloqueos van con E-7.

**Hecho el 23 dic 2026 (tarea 5).** Reproducido antes de arreglar: con el código anterior, Bob borra a
Ana, la vuelve a añadir, se le reentrega el primer sobre y el mensaje borrado reaparece
(`ChatServiceTest`); al azar pasa ya con la primera semilla, y siempre con la época 0
(`RatchetSessionsTest`). Ahora:

- Al borrar, las huellas fijadas pasan a `conversationId` vacío y `seenAt` 0, y `COUNT_SEEN_SQL` mira
  también ahí. Conservarlas tal cual habría dejado en la base el PeerID de alguien a quien el usuario
  acaba de borrar. No cambia el esquema: la base sigue en v10.
- Todo el borrado va en una transacción (`RatchetDao.forget`).
- La subconsulta de la poda ya no cuenta las fijadas.
- `RoomRatchetStoreForgetTest` prueba el almacén de verdad sobre SQLite con las cadenas del DAO. Si
  no se conservan las fijadas fallan sus cuatro tests; con la subconsulta anterior, el nuevo de
  `RatchetSeenPruneSqlTest`.

**Queda abierto** (W-2 de la especificación): el `.krbk` no lleva huellas, y las anteriores a la base v10
no están fijadas. El caso v1, que se encontró al hacer esto, se arregló con E-14 (tarea 10).

### E-13 (Medio, confirmado) — Un anuncio suprimido congela la versión

`announceCapabilities` marca `announcedProtocol = 4` en cuanto el `V` sale, sin esperar a que el
par lo confirme. Si ese único depósito se pierde (lo descarta un nodo, que lo reconoce por su
tamaño, o caduca a los 7 días), ninguno de los dos vuelve a anunciar. La pareja queda en v1, v2
o v3, aunque más tarde hablen directamente. Esto rompe lo que P9 y A-07 daban por bueno: que la
supresión solo dura mientras dura el ataque. Además, `UPSERT_SQL` no aplica `MAX` a
`announcedProtocol`, y una importación `.krbk` lo baja a 0. **Arreglo:** volver a anunciar
(con espera creciente) hasta que el par confirme, y poner `MAX` en el SQL con su test.

**Hecho el 23 dic 2026 (tarea 6).** Reproducido antes de arreglar: se pierden los dos primeros anuncios,
la pareja se cruza 40 mensajes directos y sigue en la clave estática. Ahora:

- El anuncio se repite a 1, 2, 4, 8, 16 h y luego cada 24 h, hasta que el contacto lo confirma: con su
  propio `V`, o escribiendo por un ratchet v4. Lo confirmado va en una columna nueva
  (`confirmedProtocol`, **base v11**) que arranca en 0, así que las parejas que ya estuvieran congeladas
  se descongelan al actualizar **uno** de los dos.
- El `V` periódico lleva una tercera línea que pide respuesta, y la respuesta nunca la lleva. Los
  clientes hasta la 1.8 no la leen; a esos se les repite una vez al día hasta que escriban algo.
- `MAX` en `announcedProtocol`. Solo con eso, importar un `.krbk` habría quedado **peor** que antes: al
  cambiar de identidad hay que volver a anunciarse a todos, y era justo bajarlo a 0 lo que lo lograba. Lo
  hace ahora `forgetConfirmations`.
- **No estaba en el informe:** el paso tenía 8 s de plazo y un directo sin ruta bloquea hasta 30, así que
  se cortaba antes de llegar al buzón, y ni ese contacto ni los de detrás recibían el anuncio. La pasada
  va ahora lanzada, sin plazo.

Tests: diez en `ChatServiceTest`, uno en `MessageEnvelopeTest`, cuatro en `ContactUpsertSqlTest` y la
migración en `MigrationTest`. Quitando cada pieza del arreglo falla al menos uno.

**Hallazgo aparte (tarea 6b, arreglado el 23 dic 2026):** `retryFailed` tenía el mismo defecto, y
ahí costaba un mensaje. Su plazo era de 30 s, lo mismo que puede bloquear un directo. Si el plazo vence
durante ese envío, el mensaje ya está en `PENDING`, no llega al buzón y no vuelve a `FAILED`, que es lo
único que mira el reintento. Se queda en «enviando…» para siempre, y el usuario tampoco puede
rescatarlo: tocar la burbuja solo reintenta los que están en `FAILED`. Nada recupera un `PENDING`, así
que por lectura del código pasaría lo mismo si el proceso muere a mitad de un envío.

Reproducido con tests antes de arreglarlo, por tres caminos: el plazo, un proceso que muere a mitad y
**una pantalla que se cierra** mientras envía (el envío corre en su `viewModelScope`; este no estaba
visto). Ahora:

- Los reintentos van lanzados y sin plazo, como el anuncio, y una pasada no se solapa con otra.
- Al arrancar y en cada ciclo WAN, con o sin conexión, un `PENDING` que nadie está enviando pasa a
  `FAILED`. Si es de las últimas 24 h se reenvía solo; si es más viejo, se puede tocar. Los que ya
  estuvieran atascados se recuperan al actualizar.
- Para no confundirlo con un envío en curso, que en la base está igual, cada envío reserva su id en
  memoria antes de guardarse (`InFlight`). De paso, un toque del usuario y una pasada ya no mandan el
  mismo mensaje dos veces.
- Un mensaje que no se puede cifrar ya no corta la pasada: antes dejaba sin reintento a los de detrás, y
  a él en `PENDING`.

Siete tests en `ChatServiceTest`; quitando cada pieza principal falla al menos uno. Falta verlo en un
móvil: PRUEBAS-PENDIENTES §25.

### E-14 (Bajo) — Metadatos y validación de sobres

**Confirmado el 23 dic 2026, al trabajar en E-12:** un sobre v1 guardado se reproduce con solo
**vaciar el chat**. El camino v1 no apunta huellas; lo único que lo para es el id del mensaje en el
historial, y vaciar lo borra. Comprobado con una sonda en la JVM (recibir, vaciar, volver a entregar:
reaparece). Afecta a los mensajes que se cruzaron sin ratchet, y a cualquiera que hubiera guardado uno,
porque v1 se acepta siempre (W-5). **Arreglo posible:** apuntar también la huella de los sobres v1,
fijada.

**Hecho el 23 dic 2026 (tarea 10).** Todo se reprodujo con tests antes de arreglarlo (doce, que fallaban
con el código anterior), menos un punto que no era un defecto:

| Sospecha | Resultado | Ahora |
|---|---|---|
| Un sobre v1 se reproduce tras vaciar el chat | Confirmado; también los archivos, y al borrar y volver a añadir al contacto | Cada sobre v1 deja su huella, fijada, en la transacción que lo guarda (`RatchetSessions.receiveStatic`) |
| Un `V` por v1 repetido provoca un eco cada 5 min | Confirmado | Lo para esa misma huella: se contesta una vez |
| El `V` por v1 mide 33 B exactos | Confirmado: nada más medía eso, y tirarlo bastaba para dejar a la pareja en v1 (P9) | Mide 149 B dentro del cifrado, como un acuse corto |
| Los acuses crecen por escalones | Confirmado: 37 B por mensaje en v1 y v2, un tramo cada cuatro en v3 | Dos tamaños: hasta 4 mensajes, y más |
| Los textos de 64.512–65.535 B, rellenos, no caben en el buzón | Confirmado, hasta 65.433 B; los mayores no cabían de ninguna manera | Un escalón más, en 65.434 B |
| `SMALL_MAX = 4096` no es múltiplo de 160 | **No es un defecto.** El último escalón fino es 4160 y los tamaños posibles siguen siendo una lista fija | Escrito y fijado con un test |
| `F`/`K` con `fileId` en blanco | Confirmado | `Unsupported` |
| `fromHex` acepta signos | Confirmado, y también dígitos de otros alfabetos | Solo `0-9a-fA-F` |
| `Y` puede envolver sobres de control | Confirmado, sin nada que ganar: el mismo contacto puede mandarlos sueltos | Solo contenido |
| Un archivo de 0 B consta como enviado | Confirmado | No se envía, y se dice «El archivo está vacío» |
| `Contact.toString()` imprime `sharedSecret` | Confirmado. No hay ninguna línea de registro que lo hiciera | No lo imprime; tampoco las claves del ratchet ni la mitad de clave de una llamada |

El relleno de `V` y `R` son líneas en blanco dentro del sobre. Se miró el decodificador de cada versión
publicada: todas las ignoran, así que no hace falta versión de protocolo nueva.

**Queda abierto:**

- Los sobres v1 recibidos **antes** de actualizar no tienen huella, y el `.krbk` no lleva ninguna (W-2).
- Con un contacto que ya habla v2, un `V` por la clave estática se sigue distinguiendo: no lleva
  cabecera de ratchet. Solo sale así cuando uno de los dos ha perdido la sesión.
- Quien suprime puede guiarse por el momento en que sale un anuncio, no solo por el tamaño.
- Las huellas v1 no se podan. Con un contacto que no actualice nunca son unos 300 B por sobre
  (estimado, sin medir), también por cada trozo de archivo.

### E-15 (Medio, confirmado) — `FindPeers` se salta el filtro de conexiones

`FindPeers` llama a `h.Connect` con **cada** proveedor que devuelve la DHT para la clave de
rendezvous, y las conexiones salientes no pasan por `peerGater`. Quien pueda anunciarse como
proveedor bajo esa clave (un nodo de la DHT que la vea pasar) recibe una conexión del móvil, y
con ella su IP. `SetAllowedPeers` solo cambia la lista para conexiones futuras: un contacto
bloqueado o borrado conserva la conexión que ya tenía. Sin verificar: que la lista vacía vuelva
a dejar el filtro abierto (al arrancar, o en modo LAN sin contactos). **Arreglo:** conectar solo
con el peer buscado y cerrar las conexiones de quien sale de la lista.

**Hecho el 23 dic 2026 (tarea 3); llega a los usuarios con el versionCode 11.** Reproducido antes
con tres tests que fallaban. **El arreglo propuesto no bastaba**: con `FindPeers` ya filtrado, un
extraño que se uniera a la DHT como **servidor** seguía recibiendo la conexión del móvil, porque
la propia consulta va saltando a los nodos que le presentan. Esto era peor que lo que decía el
hallazgo: no hacía falta conocer ninguna clave de rendezvous. Por eso el filtro cubre ahora también
las **salidas**, en el gater, y no en `FindPeers`. Los nodos que la app pasa por su dirección se
pueden marcar siempre, porque si no cambiar de nodo WAN dejaría la app sin red. Quien sale de la
lista pierde la conexión en el acto.

Lo que estaba sin verificar: la lista vacía **sí** deja el filtro abierto, a propósito. Con la WAN
encendida no se vuelve a ese estado, porque los nodos siempre están en la lista; queda la ventana
del arranque, y lo que entre en ella se cierra al fijar la lista. En el cliente aparecieron otros
dos fallos: un ciclo WAN que hubiera leído los contactos antes de un bloqueo podía volver a meter al
bloqueado en la lista, y un error al leer la base pasaba por «no hay contactos», que ahora habría
cortado la conexión de todos. Tests: `gater_block_test.go`, `gater_test.go` y `ChatServiceTest`.

### E-16 (Medio, confirmado) — Avisos del nodo y contactos bloqueados

En `wake.go`, una suscripción por clave (PeerID o etiqueta) sustituye a la anterior con
`old.s.Reset()`. La etiqueta de un sentido la conocen los dos miembros de la pareja, así que un
contacto puede suscribirse a ella y tumbar la suscripción **entera** del otro. Al reconectar
este, se lleva el reset el atacante, y eso le dice cuándo se conectó la víctima. Además, el
cliente incluye en `inboxLabels()` las etiquetas de los contactos **bloqueados**: un bloqueado
puede dejar un sobre y ver cuándo desaparece, lo que es otro oráculo de presencia. Eso
contradice lo que promete la ayuda: que para el bloqueado es «igual que si tuvieras el móvil
apagado».

Más: `handleV2` lee la petición sin plazo, el tope de 2000 suscripciones es global, y el
cliente tampoco pone plazos al stream de avisos, así que `WakeOnline()` puede seguir diciendo que
sí con el stream muerto. **Arreglo:** en el nodo, suscripciones por (peer, etiqueta) sin resetear
la de otro peer, `SetReadDeadline` y tope por peer (tarea 2). En el cliente, sacar a los
bloqueados de `inboxLabels` y poner plazos al stream (tarea 3).

**Hecho el 23 dic 2026 (tarea 2, solo el nodo; desplegado el mismo día).** Reproducido antes con
dos tests que fallaban. Varios peers conviven en una clave y ninguno afecta a los demás; solo una
suscripción del **mismo** peer sustituye a la anterior, así que cada peer ocupa como mucho una
plaza. Leer la petición tiene 30 s de plazo y escribir un aviso otros 30. Avisar ya no bloquea a
quien deposita: antes un suscriptor que no leyera podía retrasar a los demás. Lo que entra por
`wss/443` no puede ocupar más de la mitad de las 2000 plazas. Sigue abierta la parte del cliente
(tarea 3). Tests: `wake_isolation_test.go`.

**Hecho el 23 dic 2026 (tarea 3, el cliente); llega a los usuarios con el versionCode 11.** Las
etiquetas de los bloqueados ni se retiran ni se escuchan, y un sobre suyo que llegue en una retirada
ya en marcha no se confirma: se queda en el nodo hasta que caduca, como con el móvil apagado.
**Cambio visible**: si se desbloquea antes de 7 días, llega lo que escribió mientras tanto (antes se
perdía). El stream de avisos se da por muerto a los 130 s sin nada, ni el keepalive de 50 s.

**Lo que no cierra**: otras formas de saber si alguien está en línea que no dependen del bloqueo y
están al alcance de cualquiera con el PeerID. Están en `security-model.md` §5.1.

### E-17 (Medio, confirmado) — Buzón del nodo

`enforceTotal` (tope de 2 GiB) solo corre dentro de `sweep()`, que `main.go` lanza una vez por
hora. `storeBlind` no lleva cuenta global de bytes. Con identidades desechables se puede llenar
el disco antes del barrido, y el barrido desaloja por antigüedad: primero el correo legítimo que
espera a alguien desconectado. Las retiradas comparten un cubo global (`getGlobal`, ráfaga de
2000, 200/s). Si se vacía, el nodo contesta `{"done":true}` a todos y el cliente lo toma por un
buzón vacío, sin error.

Sin verificar: el `json.Unmarshal` antes del límite de tasa, el mutex global mientras se leen
hasta 1024 etiquetas, que el cliente acumule los sobres sin tope y que `MailboxPut` no mire
`resp.OK`. **Arreglo (tarea 2):** contar los bytes en cada depósito, límites que no apaguen el
buzón a todos en silencio y tope por peer. El lado del cliente va en la oleada 3.

**Hecho el 23 dic 2026 (tarea 2; desplegado el mismo día).**

- **Disco.** El tope de 2 GiB se comprueba en cada depósito y, si está lleno, **se rechaza el que
  llega** en vez de borrar lo aceptado. El emisor recibe el error, prueba el otro nodo y si no
  reintenta. Se cuenta lo que ocupa de verdad (bloques de 4 KiB y el directorio): contando solo el
  contenido, un sobre de 100 bytes en una etiqueta inventada ocupaba 80 veces lo contado.
- **Reparto por origen** (`origin.go`). Un tope por peer no basta, porque las identidades son
  gratis, y rechazar con el disco lleno permitiría a una sola máquina cerrar el nodo. Así que las
  retiradas y los bytes se reparten por IP (/56 en IPv6): 200 retiradas de ráfaga y 20/s; 64 MiB de
  depósitos y otros 64 al día, como mucho la cuarta parte del almacén. Todo lo de `wss/443` llega
  desde `127.0.0.1` y comparte un cubo, limitado a la mitad de cada recurso. La IP solo está en
  memoria, como hash con una sal de cada arranque, y se olvida en el barrido.
- **Sin silencio.** La retirada limitada contesta `{"done":true,"limited":true}` (los clientes de
  hoy ignoran el campo) y el log apunta cada hora **cuántos** rechazos hubo, sin decir de quién.
- **Lo que queda.** Quien tenga una decena de IPs todavía puede agotar el ritmo global de
  retiradas, y con unas pocas, el disco. Quien abuse por el 443 deja sin buzón a los que entran por ahí, no a los
  directos.
- **Comprobado al hacerlo.** `MailboxPut` no mira `ok`, pero sí `err`, que es lo que manda el nodo:
  un rechazo no se toma por éxito. El mutex global se toma por etiqueta, no durante las 1024.
- **Visto de paso, sin tocar.** libp2p trae un tope de fábrica de **8 conexiones por IP** (salvo
  loopback) y el nodo no lo cambia. Tras el CGNAT de una operadora, el noveno móvil no entra
  directo y depende del `wss/443`. Hay que decidirlo aparte: subirlo ayuda a esos usuarios y también
  a quien ataca.

Tests: `mailbox_total_test.go`.

### E-18 (Bajo, confirmado) — Concurrencia en el puente

La lista de la revisión, y lo que resultó ser cada punto. Todo se reprodujo antes con un test que
fallaba, menos los plazos del último punto, que se leyeron en el código.

| Punto | Resultado |
|---|---|
| `StartDHT` sin cerrojo | **Confirmado.** Con 16 llamadas a la vez quedaban hasta 12 DHT vivas; en la app pueden coincidir dos, el ciclo WAN y el latido |
| `FindPeers` sin comprobar `n.disc == nil` | **Confirmado**, y un panic de Go cierra la app. No se conoce camino normal: solo se busca tras conectar |
| La retirada dentro del único colector de eventos | **Confirmado.** Lo paraba hasta 45 s, y cada aviso pedía su propia retirada |
| `startWake`/`stopWake` sin orden | **Confirmado.** Apagar la WAN mientras se encendía dejaba el wake abierto en «solo LAN» |
| De LAN a WAN sin direcciones de circuito | **Confirmado.** Lo mismo al cambiar de nodo: se anunciaba el relay anterior |
| Más de 1024 etiquetas | **Confirmado.** Con más de unos 500 contactos, parte del correo ciego no se retiraba, y con unos 1000 no se retiraba nada ni había aviso |
| `ReserveRelay`, `Advertise` y `FindPeers` sin plazo | **A medias.** Tenían el suyo (30, 30 y 20 s), pero no el del paso, así que podían pasarse |

**Arreglado el 23 dic 2026 (tarea 13).**

- **Puente.** La DHT se crea y se lee bajo cerrojo. Las direcciones `/p2p-circuit` son las de los nodos
  del último `ReserveRelay`. La retirada pide las etiquetas en lotes de 1024. Los tres pasos reciben su
  plazo.
- **Kotlin.** La retirada por aviso tiene su propia corrutina, y los avisos que llegan mientras tanto
  piden una más, no una cada uno. Encender y apagar el wake pasan de uno en uno por `WanLoop.syncWake`,
  que mira el estado al entrar.
- **Límite que queda.** El nodo admite una suscripción de aviso por móvil, con 1024 etiquetas. Van
  delante las de la semana en curso, que son las que reciben depósitos: hay aviso inmediato para 1024
  contactos, y lo de los demás llega con el ciclo WAN (3 min).

**Tres que la revisión no vio:**

- **Contactos que no se anunciaban nunca.** Buscar a uno que se anunció hoy y ya no contesta cuesta hasta
  20 s, y el paso tiene 45. Con tres así al principio de la lista, del cuarto en adelante no se anunciaba
  ni buscaba a ninguno, ciclo tras ciclo: sin conexión directa con ellos, solo buzón. Ahora cada ciclo
  sigue por donde se quedó el anterior.
- **El aviso se quedaba en el nodo viejo.** `StartWake` solo comparaba las etiquetas. Al cambiar de nodo
  en Ajustes, la suscripción seguía en el anterior hasta que rotaran, una semana como mucho.
- **Un arranque cortado dejaba el proceso sin WAN** (regresión de la tarea 6b, sin publicar). El latido
  da 10 s a `start()`. Si vencían, moría a medias, constaba como hecho y el bucle WAN no se encendía ni
  al abrir la app. Ahora corre en el scope de la app, y quien llama solo espera.

**Visto de paso, y arreglado después (tarea 13b, 23 dic 2026): sin host, «conectado» y «enviado».** Si el
host nativo no llegaba a crearse, `Libp2pNode.startDht` no daba error (`node?.`): la app ponía
«conectado» y nadie volvía a intentar crearlo. Al ir a arreglarlo resultó peor, porque `sendMessage`
hacía lo mismo y `Outbox` da por enviado lo que no lanza. El mensaje quedaba en **«enviado» sin haber
salido ni ido al buzón**, y no se reintentaba. No hacía falta que el host fallara: bastaba con escribir
antes de que terminara de crearse, algo menos de dos segundos en el TECNO. Está en el código desde la
versión 1.3, así que la 1.8 de Play lo tiene. No se sabe si le ha pasado a alguien.

- **Ahora** quien necesita el host lo pide a `HostHolder`: espera al que se esté creando, lo crea si
  falta y lanza si no se puede. Cada ciclo WAN y cada envío son así un reintento, y el motivo sale en el
  Diagnóstico («el nodo no arranca: …»).
- **La lista de permitidos** también se perdía sin host, y uno creado después habría nacido con el filtro
  abierto. Se guarda y se pone al crearlo.
- **Comprobado en el TECNO** con la app de prueba y un fallo inyectado. La versión anterior: «conectado» y
  «enviado». La nueva: «sin conexión» y «No enviado», y al crearse el host, a los 60 s, el mensaje salió
  solo. Tests: `HostHolderTest` y uno en `ChatServiceTest`.

**Comprobado.** Suite de Go con y sin `-race`. Sonda en vivo del puente contra los dos nodos, desde el
Mac: dos identidades que nacen en «solo LAN» se conectan, reservan, se encuentran por rendezvous, cambian
el wake de nodo y retiran con 2500 etiquetas. En el TECNO, con la app de prueba: arranque en «solo LAN» y
WAN encendida sin reiniciar. Falta con dos móviles: PRUEBAS-PENDIENTES §30.

Tests: `concurrency_test.go` y el bloque E-18 de `ChatServiceTest`.

### E-19 (Bajo, confirmado) — Señales de llamada

`firstSighting` apunta el invite en `seenInvites` **antes** de mirar si está dentro de la ventana,
así que los invites caducados también ocupan sitio y pueden echar a uno reciente. REJECT, BUSY y
HANGUP solo comparan el `callId`, no el contacto. **Por qué baja a Bajo:** todo va cifrado; el
`callId` de una llamada saliente es aleatorio, y para echar a un invite reciente hacen falta 256
invites auténticos previos. Los arreglos (mirar la ventana primero, atar la señal al contacto)
son baratos.

**Arreglado el 23 dic 2026**, no como decía el plan. Mirar la ventana *antes* que la memoria habría
creado un fallo: un invite rechazado que el nodo devolviera pasados los 45 s dejaría una llamada
perdida que no lo fue. El orden es memoria → ventana → apuntar, y los rancios no se apuntan. REJECT,
BUSY y HANGUP exigen también el contacto; REJECT y BUSY, además, que la llamada sea saliente (de
quien llama hacia aquí servían para hacer sonar el teléfono sin dejar la perdida).

### E-20 (Medio, parcial) — Plano de llamadas sin plazos

**Confirmado:** al recibir `accept`, `connectAsCaller()` se ejecuta **dentro** del único colector
de `callSignals` (`CallService.kt:250`), y la rama del llamante no arma `CONNECT_TIMEOUT_MS`
(solo lo hace `accept()`). Si abrir el stream se queda colgado, se queda colgado todo el plano de
señales, colgar incluido.

**Sin verificar:** que `CallStream`/`VideoStream` no tengan plazos de lectura (el mismo problema
que resolvió D-1, ahora en las llamadas), `Close()` en lugar de `Reset()`, `videoInFlight` que no
baja con `DROP_OLDEST`, y varias lecturas de estado fuera del `mutex`.

**Arreglado el 23 dic 2026.** Todo se reprodujo antes con un test que fallaba. Lo que resultó ser:

- **El bloqueo del colector era de hasta 10 s, no indefinido:** libp2p pone ese plazo a `NewStream` si
  no recibe otro. Ahora se abre fuera del colector, con 19 s que cumple Go, y quien llama también
  arma `CONNECT_TIMEOUT_MS`. Las respuestas `busy` y `hangup` tampoco se esperan ya ahí.
- **Leer y escribir no tenían plazo: confirmado.** El `withTimeoutOrNull` del hello no cortaba nada
  (D-1 otra vez). Ahora el plazo va a Go. Escribir un frame tiene 30 s y, si se agotan, se corta el
  stream. Leer en una llamada en marcha sigue sin plazo **a propósito**: si el otro desaparece cae la
  conexión, y si solo calla decide la persona.
- **`Close()` en lugar de `Reset()`: confirmado, solo en QUIC.** Cerrar no soltaba una escritura
  bloqueada, y al colgar con la red atascada se perdía un hilo hasta que caía la conexión.
- **`videoInFlight`: confirmado.** Tras un atasco largo ya no volvía a salir ningún delta. La cuenta
  es ahora de cada encendido de cámara y descuenta lo que tira `DROP_OLDEST`.
- **Estado fuera del `mutex`: confirmado, con tres efectos.** Un stream que abría tarde podía entrar en
  la llamada siguiente; un vídeo cuyo hello llegaba tras colgar quedaba «recibiendo»; y colgar justo
  al conectar podía dejar el micrófono capturando sin llamada (el audio no salía del teléfono).

**Y uno que la auditoría no vio.** El temporizador de la llamada cancelaba su propia corrutina al
desmontarla, así que lo que venía después moría cancelado: al agotarse los 45 s **ni salía el
`hangup` ni se guardaba la llamada perdida**, y al no poder conectar tampoco se avisaba al otro.
Ningún test dejaba agotarse el temporizador, y los dobles no cedían el hilo como Room y la red.
Reproducido en la JVM; falta verlo en un móvil (PRUEBAS-PENDIENTES §23).

---

## 5. Documentación que hay que corregir

Cada punto se corrige en la tarea de su hallazgo, en el mismo commit que el código:

| Documento | Qué dice | Qué hay que decir | Con |
|---|---|---|---|
| ✅ `security-model.md` §7 | La identidad está envuelta por el Keystore | Que cae a claro si el Keystore falla, y que el Diagnóstico lo muestra | E-4 |
| ✅ `security-model.md` §5 (vector 2) | Los bloqueados quedan fuera del filtro y no pueden sacar la IP | Que hoy conservan la conexión ya abierta y que `FindPeers` conecta sin filtro, hasta que se arregle E-15 | E-15 |
| ✅ `HelpContent.kt` y `MANUAL.md` §2.11 (bloquear) | Para el bloqueado es «igual que si tuvieras el móvil apagado» | Que hoy puede saber cuándo te conectas, hasta que se arregle E-16. Revisar el texto tras el arreglo (`HelpContentTest`: 40..600 caracteres) | E-16 |
| ✅ Especificación (ES y EN), P7 y W-2 | La época 0 se reproduce fuera de la ventana | Las huellas fijadas, y sus dos excepciones (borrar el contacto, `.krbk`) | E-12 |
| ✅ Especificación (ES y EN), P9 | La supresión del `V` dura lo que dura el ataque | Lo que pasa tras arreglar E-13 | E-13 |
| ✅ Especificación (ES y EN), W-6 | Arreglada en v4 por R2 | El reloj adelantado y la misma época, confirmados y arreglados | E-7, E-12 |
| ✅ Especificación (ES y EN), §5.10 | Las hermanas de la época 0 se abren sin tocar el estado | Nada: es lo que hace el código en el linaje vigente (E-9) | E-8, E-9 |
| ✅ `formal/README.md` | — | Que M2b solo modela linajes estrictamente crecientes | E-9 |
| ✅ Especificación (ES y EN) §5.7, `DISENO-ratchet.md` §1.13 y dosier técnico | Citan M2b sin su alcance | Lo mismo que `formal/README.md` | E-9 |
| ✅ `PLAN-privacidad-y-confianza.md` §3 | «Nada modelado todavía» | Que M1, M2 y M2b existen desde el 11 oct 2026, y qué falta | E-9 |
| ✅ Especificación (ES y EN) §2 | — | Que un PeerID que no sea Ed25519 no tiene `S` y se rechaza | E-6 |
| ✅ `security-model.md` §7 | La conversión de la base solo sustituye tras comprobar la copia | Que un corte justo después podía destruirla, hasta la 1.8 (tarea 16) | E-6 |

---

## 6. Plan

Una tarea cada vez y un commit por tarea, con parada entre tareas. **Reproducir antes de
arreglar.** Lo que sale hacia fuera (desplegar en los VPS, publicar en Play) va siempre como tarea
aparte.

**Orden acordado:** primero la tarea 2 (solo el nodo) y la tarea 1 (E-1). Después se vuelve a
D-1/D-2 y a la medición de PRUEBAS-PENDIENTES §13: es el compromiso de la decisión D-4 de
`PLAY-STORE.md`, que estas tareas no desplazan. El resto, a continuación.

- **Tarea 0.** Este documento y sus referencias en `CLAUDE.md` y `README.md`.
- **Oleada 1**
  1. **E-1:** `binary.BigEndian.Uint32` y comparar antes de convertir; test en Go con
     ≥ `0x80000000`; regenerar el AAR.
  2. **Nodo (E-16 y E-17):** suscripción de avisos por (peer, etiqueta), sin resetear la de otro
     peer; tope por peer; `SetReadDeadline`; `maxTotal` comprobado en cada depósito. El despliegue
     en São Paulo y Dallas es una tarea aparte.
  3. **Cliente (E-15 y E-16):** sacar a los bloqueados de `inboxLabels`; cerrar las conexiones al
     bloquear o borrar; que `FindPeers` solo conecte con peers permitidos.
  4. **Llamadas (E-19 y E-20):** mirar la ventana antes de `firstSighting`; atar REJECT, BUSY y
     HANGUP al contacto; que `connectAsCaller` no bloquee el colector de `callSignals`.
- **Oleada 2.** Primero tests de propiedades; la especificación ES/EN cambia en el mismo commit.
  5. **E-12:** conservar `pinned` al borrar; subconsulta de `PRUNE_SEEN_SQL`; test JVM con
     sqlite-jdbc.
  6. **E-13:** `MAX` en `announcedProtocol`; volver a anunciar hasta que el par confirme.
  7. **E-7:** R2 como sesión candidata que no destruye nada hasta abrir un sobre autenticado.
     Es condición previa al trabajo post-cuántico.
  8. **E-8 y E-10:** `past`/`PN`/`bound` en `SkippedKey`; `sincePrune`; efectos después del commit.
- **Oleada 3:** E-2/E-3 (tarea 12), E-11, E-14, E-18 (tarea 13), E-4, E-5/E-21 (tarea 14), la documentación de E-6/E-9 (tarea 15) y el corte al
  cifrar la base (tarea 16, hallado en la 15).
- **Cierre:** versionCode 11 con todo lo que toque el AAR; actualizar `PLAY-STORE.md` y
  `PRUEBAS-PENDIENTES.md`.

---

## 7. Seguimiento

| # | Tarea | Estado |
|---|---|---|
| 0 | Este documento | ✅ 23 dic 2026 |
| 1 | E-1 | ✅ 23 dic 2026 (código y test en 32 bits; AAR regenerado desde `a5f5e11`); llega a los usuarios con el versionCode 11 |
| 2 | Nodo, E-16/E-17 (código y tests) | ✅ 23 dic 2026 (la parte del nodo) |
| 2b | Despliegue en los dos VPS | ✅ 23 dic 2026. Sonda de E-16 en vivo: fallaba en São Paulo antes de desplegar; pasa en los dos nodos, por TCP y `wss` |
| 3 | Cliente, E-15/E-16 | ✅ 23 dic 2026 (código y tests; AAR regenerado desde `b9423a5`). Sonda en vivo del puente, desde el Mac y con dos identidades efímeras: DHT, relay, rendezvous, mensaje directo, buzón y wake (140 s) van bien contra los dos nodos con el filtro puesto, y al salir de la lista se corta la conexión. Falta en móvil: PRUEBAS-PENDIENTES §15. Llega a los usuarios con el versionCode 11 |
| 4 | Llamadas, E-19/E-20 | ✅ 23 dic 2026 (código y tests; AAR regenerado desde `03c6682`). Falta en móvil: PRUEBAS-PENDIENTES §23. Llega a los usuarios con el versionCode 11 |
| 5 | Huellas de la época 0, E-12 | ✅ 23 dic 2026 (código y tests; solo Kotlin, el AAR no cambia). Los dos bloqueos de linaje sin verificar van con la tarea 7. Llega a los usuarios con el versionCode 11 |
| 6 | Anuncio hasta confirmar, E-13 | ✅ 23 dic 2026 (código y tests; solo Kotlin, el AAR no cambia; **base v11**). Falta en móvil: PRUEBAS-PENDIENTES §24. Llega a los usuarios con el versionCode 11 |
| 6b | Mensajes en «enviando…» para siempre (hallado en la 6; parte de E-10) | ✅ 23 dic 2026 (código y tests; solo Kotlin, ni el AAR ni la base cambian). Falta en móvil: PRUEBAS-PENDIENTES §25. Llega a los usuarios con el versionCode 11 |
| 7 | Cambios de linaje sin pérdidas, E-7 (y dos defectos de E-8) | ✅ 23 dic 2026 (código y tests; solo Kotlin, ni el AAR ni la base cambian; estado del ratchet en formato 3). Falta en móvil: PRUEBAS-PENDIENTES §26. Llega a los usuarios con el versionCode 11 |
| 8 | Lo que queda de E-8, y E-10 | ✅ 23 dic 2026 (código y tests; solo Kotlin, ni el AAR ni la base cambian; estado del ratchet en formato 4). Falta en móvil: PRUEBAS-PENDIENTES §27. Llega a los usuarios con el versionCode 11 |
| 9 | Nombres del almacén de archivos, E-11 | ✅ 23 dic 2026 (código y tests; solo Kotlin, ni el AAR ni la base cambian). Falta en móvil: PRUEBAS-PENDIENTES §28. Llega a los usuarios con el versionCode 11 |
| 10 | Tamaños, validación y reproducción por v1, E-14 | ✅ 23 dic 2026 (código y tests; solo Kotlin, ni el AAR ni la base cambian). Falta en móvil: PRUEBAS-PENDIENTES §29. Llega a los usuarios con el versionCode 11 |
| 11 | La identidad en claro se avisa, y una ilegible no cierra la app, E-4 | ✅ 23 dic 2026 (código y tests; solo Kotlin, ni el AAR ni la base cambian). Comprobado en un emulador, salvo el aviso de «sin cifrar». Llega a los usuarios con el versionCode 11 |
| 12 | Claves en disco antes de usarse, E-3, y cerrojos, E-2 | ✅ 23 dic 2026 (código y tests; solo Kotlin, ni el AAR ni la base cambian). Comprobado en el TECNO con la app de prueba, salvo disco lleno e importación. Llega a los usuarios con el versionCode 11 |
| 13 | Concurrencia en el puente y en el bucle WAN, E-18 | ✅ 23 dic 2026 (código y tests; AAR regenerado desde `4d721ca`; la base no cambia). Sonda en vivo contra los dos nodos y arranque en el TECNO, bien. Falta con dos móviles: PRUEBAS-PENDIENTES §30. Llega a los usuarios con el versionCode 11 |
| 13b | Sin host, «conectado» y «enviado» (hallado en la 13) | ✅ 23 dic 2026 (código y tests; solo Kotlin, ni el AAR ni la base cambian). Comprobado en el TECNO con un fallo inyectado. Llega a los usuarios con el versionCode 11 |
| 14 | Claves que se quedaban en memoria, E-5/E-21 | ✅ 23 dic 2026 (código y tests; solo Kotlin, ni el AAR ni la base cambian). Arranque comprobado en el TECNO. Falta una llamada entre dos móviles: PRUEBAS-PENDIENTES §23. Llega a los usuarios con el versionCode 11 |
| 15 | Documentación de E-6 y E-9 | ✅ 23 dic 2026 (solo documentos; los cinco puntos de E-6 comprobados, dos con sondas que no se quedan en el repo) |
| 16 | Un corte al cifrar la base vieja la destruye (hallado en la 15; parte de E-6) | ✅ 23 dic 2026 (código y tests; solo Kotlin, ni el AAR ni la base cambian). Tests en el TECNO; sin probar una actualización real desde la 1.5. Llega a los usuarios con el versionCode 11 |
| — | Cierre (versionCode 11) | ✅ 23 dic 2026: AAB de la 1.9 generado y comprobado ([PLAY-STORE.md](PLAY-STORE.md)). Play la aceptó el mismo día. Faltan las pruebas entre dos móviles |
