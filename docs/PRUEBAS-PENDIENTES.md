# Pruebas pendientes de verificación en vivo (2 móviles)

> Registro vivo de lo que está **implementado + testeado (unit/sonda)** pero aún **no
> confirmado con dos móviles reales**. La colaboradora que presta el segundo móvil no
> siempre está disponible; aquí quedan los pasos exactos para ejecutarlos cuando se pueda.
>
> **Rutina de despliegue:** el móvil del autor (TECNO KM5s, USB) se mantiene siempre con el
> último build (`./gradlew :app:installDebug`). El APK para el segundo móvil se deja en
> `~/Desktop/krypta-arm64-debug.apk` (`./gradlew :app:assembleDebug -PslimAbi` + copia) y lo
> comparte el autor. **Ambos móviles deben tener la misma versión** para cada prueba.
>
> ⚠️ **23 dic 2026: Play aceptó la 1.9.** Tres pruebas necesitan **un móvil que siga en la 1.8**: §23.6,
> §24.1 y §29. Hay que hacerlas **antes de actualizar el segundo móvil**, porque Play no deja volver atrás
> (conviene apagar en él la actualización automática de Krypta). Si los dos ya están en la 1.9, la 1.8 se
> puede poner en un emulador, sacada de su AAB; ahí valen los mensajes, pero no se ha probado una llamada.
>
> Última actualización: **18 oct 2026** — prueba con dos móviles de esa mañana (07:03–08:23),
> revisada desde el TECNO: build del 12 oct (`8fbc5ac`), con el mismo proceso vivo desde la
> instalación del 12 oct a las 14:40 (5 días y 17 h sin reiniciarse). Según el autor, la
> colaboradora llevaba la misma versión; desde el TECNO no se puede comprobar, porque v4 lo
> anuncian los builds del 11 oct y del 12 oct por igual.
>
> - ✅ **Archivos grandes por el buzón** (§19.3): un PDF de 6,5 MB y un MP3 de 6,1 MB, más otro MP3
>   de 3,9 MB, un `.docx`, un PDF de 35 KB y dos notas de voz, todos ensamblados, cifrados en
>   reposo (`KFV1`), y `staging/` vacío.
> - ✅ **Llamada** (§19.4): el TECNO llamó a las 08:05:45, conectó a las 08:05:55 y colgaron
>   normalmente a las 08:10:56, a los 5 minutos.
> - ✅ **Acuse directo** (§20.1, primera mitad): `→ enviado a …` y `← mensaje de …` por la vía
>   directa, y ninguna línea `entrante directo sin persistir`.
> - ✅ **Leído** (§20.3, primera mitad): los cuatro mensajes propios de hoy, la nota de voz incluida,
>   están en «leído».
> - ❌ **Entrega en 2.º plano** (§13): con la pantalla apagada de 07:16 a 08:05 no llegó nada, ni
>   los mensajes de 07:09–07:18 ni una llamada de la colaboradora, que quedó como perdida. Todo
>   entró 15 s después de abrir Krypta. Cada lote recibido esa mañana coincide con un
>   `ACTIVITY_RESUMED` de la app.
>
> Antes, el **4 oct 2026** — prueba con dos móviles del **3 oct** (11:12–11:14),
> revisada desde el TECNO (build del 21 sep, `versionCode` 6; la colaboradora había actualizado el
> 23 sep). **Los archivos ya llegan** (§18):
>
> - ✅ Un PDF de **6,5 MB** recibido **completo**, el mismo tamaño que falló el 20 sep, y una foto de
>   3,8 MB enviada como archivo. Los dos están ensamblados en `krypta_files/<id>/`, empiezan por
>   `KFV1` (cifrados en reposo), y su burbuja dice «toca para abrir».
> - ✅ Un PNG de 1,2 MB **enviado** desde el TECNO: su copia cifrada está en `sent/` y su burbuja
>   también se abre.
> - ✅ `staging/` **vacío**: ni restos de estos envíos ni las cuatro transferencias a medias del
>   20 sep, que se barrieron solas.
> - ✅ Una foto inline (`I`) y texto en los dos sentidos.
> - Sin rastro de: llamadas, notas de voz, respuestas con cita, envío con B cerrado ni reintento
>   automático. El Diagnóstico solo guarda las últimas líneas y ya no mostraba las de la prueba, así
>   que **no consta si algún envío necesitó reintento**.
>
> Antes, el **21 sep 2026** — prueba con dos móviles del **19–20 sep** (el TECNO con
> el build de `58b2286`; qué build llevaba el otro móvil no quedó registrado), revisada desde el
> TECNO:
>
> - ✅ Texto en los dos sentidos, **dos fotos** recibidas y **marca de leído** en los dos mensajes
>   propios que la colaboradora abrió.
> - ❌ **Archivos: no llegó ninguno**, aunque los dos móviles lo daban por entregado. La
>   colaboradora mandó varios PDF (81 KB, 551 KB y uno de 6,5 MB, dos veces); su envío falló, lo
>   reintentó y pasó a «enviado», y en el TECNO aparecieron burbujas con nombre y tamaño que **no
>   se abren**. En `files/krypta_files/` no había ningún archivo ensamblado: solo cuatro
>   transferencias a medias en `staging/` (una de 125 trozos, otra de 29 y dos con solo la meta).
>   **Causa, en el código desde el commit inicial**: reintentar un archivo reenviaba su fila, que
>   es el **descriptor local** (`D`), no el archivo. Arreglado el 21 sep; ver §18. Por qué falló
>   el primer envío no se sabe sin el Diagnóstico del otro móvil; lo más probable es que un solo
>   trozo fallara por las dos vías (los 6,5 MB no caben en la cuota de 5 MiB del buzón si el
>   destinatario no lo vacía a tiempo), y eso bastaba para tirar el archivo entero.
> - Sin rastro de llamadas, notas de voz ni respuestas con cita: §16.3/5/7/11/12 y §17 siguen
>   pendientes.
>
> Antes, el 10 sep 2026 (tarde) — **pruebas con dos móviles hechas**, ambos con
> el build de ese día (nodos São Paulo + Dallas, `wss/443`, ratchet encendido):
>
> - ✅ **§16 ratchet, conversación normal**: intercambio real en los dos sentidos, sin pérdidas
>   (reportado por el autor; el Diagnóstico del TECNO registra `← mensaje` 08:34:24 y 08:35:58 y
>   `→ enviado` 08:36:13 contra el mismo contacto). **Los escenarios concretos de §16 siguen sin
>   hacer**: pérdida de estado, reentrega del buzón, archivo grande cruzando época y llamada.
> - ✅ **§13 entrega en 2.º plano**: llegó **y sonó** con la app en segundo plano, que es lo que
>   estaba roto desde el 2 sep. Es **una muestra** en el TECNO con el build nuevo, no una
>   regresión cerrada: repetirla antes de publicar (§13, prueba de no regresión).
> - ⚠️ Quedan **4 sobres sin recoger** en los nodos (3 en São Paulo, 1 en Dallas) para dos
>   PeerID que **no son** el TECNO ni el contacto de la prueba. Caducan a los 7 días; ver §12.
>
> Después, el 15 sep: §17 añadida (señales de llamada repetidas, H-7), con el build instalado en el
> TECNO; necesita el segundo móvil.
>
> Antes, el 10 sep por la mañana: §16 añadida al encender el ratchet. Y el 2 sep: auditoría
> previa a preparar la versión de producción.
>
> (La videollamada §11 quedó **VERIFICADA** el 16 jul — funcionó bien.)
>
> **APK del 16 jul** (`~/Desktop/krypta-arm64-debug.apk`): todo lo del 12 jul (rediseño M3,
> 7d parcial, multi-nodo cliente, respaldo de identidad) + **bloqueo de acceso a la app**
> (Ajustes → "Bloqueo de la app": huella/cara/PIN del sistema, período de gracia
> configurable). Sin cambio de protocolo ni de DB. Nota histórica: el 12 jul de madrugada
> pudo quedarle a la colaboradora una llamada perdida accidental (prueba de proximidad,
> ~30 s, colgada).

## Cómo leer los diagnósticos en el TECNO
El limitador OEM de Transsion **silencia el logcat de la app**. Para ver el panel de
Diagnóstico in-app sin logcat:
```
adb shell uiautomator dump /sdcard/ui.xml && adb shell cat /sdcard/ui.xml | grep -o 'text="[^"]*"'
```

---

## 1. UX de notificaciones (app cerrada) — **VERIFICADO (4 jul, reporte del autor)**
El autor confirmó (4 jul, tarde) que las pruebas de **notificación funcionaron** entre los
dos móviles junto con las de imagen. Se deja la checklist por si algún matiz (deep-link,
badge, scroll) no se probó explícitamente; si todo estaba bien, mover la sección al histórico.
Cambios del 4 jul (raíz: `KryptaNotifications`, deep-link, cancelación al leer, auto-scroll).
Verificado en un solo móvil: navegación por deep-link (`am start --es krypta.open_contact`)
y config de canales (`messages_v2` importance=4/vibra=true; `service_v2` badge=false). Falta
la prueba real de recepción entre dos móviles:

1. Instalar el **mismo** APK en ambos; añadirse mutuamente como contacto.
2. Cerrar del todo (swipe en recientes) el móvil **receptor**.
3. Enviar un mensaje desde el emisor.
> **Notas (4 jul):**
> - En un móvil conectado por USB el aviso podía no aparecer (app "casi en primer plano");
>   se cambió la detección de visibilidad a un observador en el hilo principal. Probar
>   **DESCONECTADO**, app en 2.º plano, la otra persona enviando.
> - **TECNO/Transsion (HiOS) congela la app a batería** aunque esté en la whitelist de Doze.
>   Mitigación en código: **WifiLock** en el FGS (mantiene el WiFi despierto con pantalla
>   apagada). **Ajustes manuales del móvil (imprescindibles en TECNO)**, vía el botón nuevo
>   "⚙ Ajustes de recepción en 2.º plano": (1) **Inicio automático/Autostart** = ON;
>   (2) **Batería → Sin restricciones**; (3) **Apps protegidas** (Phone Master); (4) bloquear
>   la app en Recientes; (5) **WiFi → mantener activo con pantalla apagada = Siempre**.
> - Confirmado: la colaboradora (otro modelo) **sí recibe**; el fallo es específico del TECNO.
> - **Diagnóstico (4 jul)**: en el TECNO la notificación fija del servicio **sí se ve** (proceso
>   vivo) y el mensaje **aparece al instante al abrir** (se recibió en 2.º plano) → no es freeze,
>   es que el TECNO **suspende la RED** en 2.º plano; el mensaje solo se descarga al abrir y para
>   entonces el aviso se omite (UI visible). Arreglo: **HeartbeatReceiver** (AlarmManager cada
>   ~2 min, `setAndAllowWhileIdle`) que despierta la red y retira el buzón → aviso en ≤~2 min.
>   **Pendiente probar en el TECNO desconectado**: con la app en 2.º plano, que ella envíe y ver
>   si el aviso llega en ≤2 min. Si aún no, el siguiente paso es UnifiedPush (push sin Google).
> - **RESUELTO EL MISTERIO (4 jul)**: una notificación de prueba por el canal real de mensajes
>   (`mImportance=4`) **SÍ aparece en la cortina del TECNO**, pero **sin sonido ni banner** —
>   HiOS silencia las notificaciones de apps de terceros aunque la app pida prioridad alta. El
>   código y el canal funcionan; el "no llega nada" era en realidad "llega en silencio". **Fix =
>   ajuste del móvil**: Ajustes → Notificaciones → Krypta → "Mensajes" → activar Sonido + Banner/
>   Flotante + Pantalla de bloqueo (o en Phone Master → gestión de notificaciones). Se añadió un
>   botón **"🔔 Probar aviso"** en la app para que cada usuario ajuste esto hasta que suene.

4. Verificar en el receptor, uno a uno:
   - [ ] **Suena y vibra** el aviso (heads-up), no solo el conteo silencioso.
   - [ ] Tocar la notificación **abre directo esa conversación** (no la lista).
   - [ ] El chat aparece **con el scroll abajo**, mostrando el mensaje nuevo.
   - [ ] Al abrir/leer, **el conteo del icono se limpia** (probar entrando por el icono de
     la app, no solo por la notificación).
   - [ ] Enviar varios mensajes seguidos: el scroll sigue al último.

## 2. Verificación de identidad anti-MITM (número + QR) — **PENDIENTE**
Verificado en un móvil: el diálogo muestra 60 dígitos, el **QR se genera** (captura ok), el
botón "Escanear" abre la cámara (permiso + `CaptureActivity` de ZXing), "Coinciden,
verificar" marca el contacto y aparece la insignia de escudo (persiste). El parse del payload
QR está cubierto por `QrCodeTest`. Falta confirmar el flujo real entre dos móviles:

1. En ambos móviles, abrir el chat del otro → botón **escudo** → "Verificar identidad".
2. **Número de seguridad**: - [ ] es **idéntico** en los dos móviles.
3. **QR**: - [ ] "Usar QR" en ambos; A escanea el QR de B → toast **"✓ Identidad verificada"**
   y aparece la insignia; B escanea el de A → igual. (Cada uno muestra su QR y escanea el otro.)
4. - [ ] (MITM negativo) Escanear el QR de un tercero / un contacto con PeerID distinto → toast
     **"⚠ El QR NO coincide (posible suplantación)"** y **no** marca verificado.
5. - [ ] Escanear un QR cualquiera (no Krypta) → toast "Ese QR no es de Krypta".

## 3. Endurecimiento de segundo plano — **PARCIAL**
Verificado en un móvil: FGS `specialUse` (`types=0x40000000`), exención de batería en la
whitelist de deviceidle. Falta:

1. - [ ] **Reinicio del móvil**: reiniciar el receptor, **no abrir la app**, enviarle un
     mensaje desde el emisor → debe llegar (lo rearma `BootReceiver`).
2. - [ ] **Cambio de red**: con la app cerrada, pasar el receptor de WiFi a datos (o al revés)
     y enviarle un mensaje → debe llegar rápido (lo dispara `kickWan()` por el NetworkCallback).
3. - [ ] **Persistencia larga**: dejar el receptor con la app cerrada varias horas (>6 h para
     descartar el corte de FGS de Android 15) y comprobar que sigue recibiendo.

## 4. Marca de leído (READ) entre 2 móviles — **VERIFICADO (5 jul)**
Sesión real con la colaboradora: en la Room DB del autor los mensajes salientes figuran
**READ** tras abrirse el chat en el otro móvil (rastro extraído por adb el 5 jul). ✅
El punto 5 (acuse por buzón con B cerrado) no se aisló explícitamente, pero el ciclo
normal funciona. Checklist original:

Verificado en 1 móvil: el sobre (`MessageEnvelope`) viaja bien de punta a punta (texto
correcto tras enviar→buzón→recibir), los mensajes legado siguen legibles, y los estados
salen en español. Falta el ciclo real del acuse entre dos personas:

1. Ambos con el **mismo** APK, contactos añadidos.
2. A envía a B. En A el mensaje sale **"enviado"**.
3. B **abre el chat** con A.
4. - [ ] En A, ese mensaje pasa a **"leído"** (el acuse llegó directo o por buzón).
5. - [ ] Con B cerrado, A envía; luego B abre → el acuse por buzón debe llegar a A al conectar.
6. Nota: el contacto de prueba "SinVerificar" apunta al **propio** PeerID del autor (bucle a
   sí mismo); sirvió para probar el ida-y-vuelta del sobre, pero no es un caso real.

## 5. Reintento de FAILED — **VERIFICADO en 1 móvil (4 jul)**
Con la red cortada, el envío queda **"No enviado · toca para reintentar"**; al restaurar la
red y tocar la burbuja, pasa a **"enviado"**. ✅

## 6. Archivos (v1 troceados) entre 2 móviles — **VERIFICADO (5 jul), fragilidad v1 sigue**
Sesión del 5 jul: dos PDFs multi-trozo llegaron al TECNO y se abren (112 KB ≈ 3 trozos y
72 KB ≈ 2 trozos, en `files/krypta_files/`, mensajes DELIVERED en Room). El autor reporta
"archivos ✅" en ambos sentidos. **La fragilidad v1 quedó ARREGLADA el mismo 5 jul (v2)**: el 5 jul
se perdió 1 de 3 notas de voz (ver §7) por el mismo mecanismo que el .bin del 4 jul. Arreglo
en tres capas: (a) `DiskFileStore` hace **staging de trozos en disco** (sobreviven a la
muerte del proceso, reentregas idempotentes; `DiskFileStoreTest`); (b) el buzón es
**ack-tras-persistir** (el sobre solo se borra del nodo cuando el receptor lo persistió;
Go `TestMailboxRedeliverUnacked` + `ChatServiceTest`); (c) los sobres ya no pasan por un
buffer de 64 que **descartaba trozos en ráfaga** (probable causa real de la nota perdida).
Verificado en vivo en el TECNO (depósito → wake → "buzón: recogido"). **Prueba 2 móviles
pendiente**: reenviar un archivo de varios trozos matando la app receptora a mitad
(desliza en recientes al ver "1 de N") → al reabrir debe completarse solo.

<!-- Historial 4 jul: -->

Verificado en vivo: un **PDF de 84 KB (2 trozos) llegó y fue leído** por la colaboradora ✅.
Pero un **.bin de 150 KB (4 trozos) se envió (SENT en el emisor) y nunca apareció en el
receptor** — algún trozo se perdió en recepción y el reensamblado quedó incompleto. Fragilidad
conocida de v1: el receptor acumula los trozos **en memoria** (`DiskFileStore`) y el buzón
**borra los sobres ya ack'd**; si el proceso receptor muere (o pierde un trozo) a mitad de
transferencia, el archivo es irrecuperable y no hay señal de error. Candidatos de arreglo
(v2): staging de trozos en disco, y/o no ack'ar un trozo hasta persistirlo.

1. - [ ] Repetir el envío de un archivo de varios trozos (>96 KB) con el receptor **abierto**
     y comprobar que reensambla. Si vuelve a perderse, mirar el Diagnóstico del receptor.
2. - [ ] Archivo mediano (1–5 MB): comprueba que reensambla bien. >8 MB se rechaza (límite v1);
     offline (buzón) el límite práctico es ~5 MB por la cuota del buzón. Grandes = v2 (staging).
3. - [ ] Tocar la burbuja en el receptor **abre** el archivo con el visor correspondiente.

## 7. Notas de voz (v1) entre 2 móviles — **RESUELTO EL MISTERIO (6 jul)**
**Por qué el autor "no enviaba": mantenía PULSADO el micro (costumbre WhatsApp) y el
`TooltipBox` del botón se comía la pulsación larga mostrando el tooltip — nunca arrancaba
la grabación** (reproducido en vivo por adb: el toque corto grababa y enviaba perfecto —
258 KB al contacto propio — y la pulsación larga no hacía nada). **Arreglado el 6 jul**:
el micro usa `combinedClickable` (sin tooltip) y **toque corto Y pulsación mantenida
arrancan la grabación** igual (luego se toca "Enviar" en la barra). Instalado en el TECNO
y refrescado `~/Desktop/krypta-arm64-debug.apk`. Nota: sigue sin ser "suelta para enviar"
(estilo WhatsApp completo); si se quiere, es trabajo aparte.
Recepción confirmada por el autor (6 jul): las notas de Lucia llegan todas y **la
notificación suena con la app en 2.º plano y pantalla apagada** ✅. Falta solo confirmar
A→B con el autor enviando (ahora que puede) y una nota larga multi-trozo (punto 5).

<!-- Historial 5 jul: -->
**PARCIAL (5 jul)**
Sesión del 5 jul: la colaboradora envió **3 notas de voz; llegaron 2** (11:22 y 11:25,
`.m4a` presentes en disco y reproducibles); la tercera se perdió por la fragilidad v1 de
trozos (§6) sin ninguna señal de error. El **autor no pudo enviar**: en su TECNO el envío
falló **en silencio** — no quedó archivo en `krypta_files/sent/` ni mensaje propio en Room.
Reproducción por adb el mismo 5 jul: la grabadora **sí funciona** (botón 🎤 → "Grabando…",
archivo crece, Cancelar limpia), así que fue un fallo puntual (micro ocupado justo tras la
llamada cortada, u otro rechazo de MediaRecorder). **Bug UX CORREGIDO (5 jul, mismo día)**:
ahora `recorder.start()` fallido y `recorder.stop()` nulo muestran toast, y el chat también
muestra por toast los errores del ViewModel (imagen/archivo/nota que antes eran invisibles).
Y la **pérdida de trozos quedó arreglada** también el 5 jul (v2 del §6: staging en disco +
ack-tras-persistir): las notas de voz ya no deberían perderse. Instalado en el TECNO y en
`~/Desktop/krypta-arm64-debug.apk` (build de la tarde, con AAR nuevo). Reintentar el envío
A→B (pasos abajo) con el APK nuevo en ambos, incluida una tanda de 3+ notas seguidas.

<!-- Historial 4 jul: -->

Verificado en 1 móvil (TECNO): botón 🎤 (sustituye a "Enviar" cuando no hay texto) → pide el
permiso de micro → barra "Grabando… m:ss" → **Cancelar** borra el archivo y vuelve al chat.
Viaja como archivo troceado (mime `audio/mp4`, AAC mono 48 kbps); el emisor **conserva copia**
(`filesDir/krypta_files/sent/`) así que su burbuja también es reproducible. Tests:
`sendFile with localPath…` en `ChatServiceTest`. Falta el ciclo real:

1. Ambos con el mismo APK (el de hoy o posterior).
2. A mantiene el chat sin texto → toca 🎤 → habla unos segundos → **Enviar**.
3. - [ ] En A la burbuja de audio aparece y **se reproduce** (play/pausa + progreso + duración).
4. - [ ] En B llega la burbuja de audio y **se reproduce**. Notificación **"🎤 Nota de voz"**
     si estaba cerrado.
5. - [ ] Nota larga (1–2 min): llega y reproduce entera (multi-trozo).

## 8. Sonda de latencia de llamadas en datos móviles (Fase 7a) — **VERIFICADO (5 jul): GATE SUPERADO**
El autor corrió "📞 Latencia" con datos móviles (5 jul, 14:37 en el Diagnóstico):
`RTT nodo: n=50/50 min=151ms p50=180ms p95=220ms max=295ms`, 0 pérdidas, Opus enc
disponible. **p95 = 220 ms ≤ 300 ms → gate de celular superado.** Falta solo repetirla en
el móvil de la colaboradora (no bloqueante).

<!-- Historial 4 jul: -->

El gate de llamadas (Opción A) está **superado en WiFi** (TECNO→nodo vía Cloudflare:
p50≈146–163 ms, p95≤173 ms, 0 pérdidas; Opus enc disponible — ver el PLAN, Fase 7a). Falta
la medición en **celular**: el 4 jul la SIM del autor estaba sin plan de datos (Tigo en
CAPTIVE_PORTAL → la operadora resetea toda conexión; no es un fallo de Krypta).

1. Con datos móviles activos, tocar **"📞 Latencia"** (pantalla de contactos).
2. - [ ] El Diagnóstico muestra `📞 RTT nodo: n=50/50 … p95=…` con p95 ≲ 300 ms.
3. - [ ] Repetir en el móvil de la colaboradora (ideal: uno en WiFi y otro en datos).

## 9. Llamada de voz entre 2 móviles (Fase 7b) — **VERIFICADO (6 jul) tras el fix del relay**
Reporte del autor (6 jul), con el nodo ya redesplegado con `WithInfiniteLimits`: **la
llamada funciona bien, sin eco, NO se corta**, y **la notificación de llamada entrante
llega con el móvil "apagado"** (app en 2.º plano / pantalla apagada) ✅. Quedan como
matices no bloqueantes: probar rechazo/perdida/busy (puntos 5-7 de la checklist) y apuntar
si la conexión sube a directa (DCUtR) o va por relay.

<!-- Historial 5 jul: -->
**PARCIAL (5 jul): funcionaba pero SE CORTABA A ~20 s**
Primera llamada real (5 jul): **conecta, sin eco, sonido claro** en ambos sentidos ✅…
pero **se corta a los ~20 segundos**. Causa raíz identificada en los rastros + código: la
llamada va por **Circuit Relay v2** y el nodo usa `libp2p.EnableRelayService()` con los
**límites por defecto de go-libp2p: 128 KiB de datos o 2 min por conexión relayada**. Al
bitrate de la llamada (Opus 24 kbps + AES-GCM por frame + framing + overhead libp2p ≈
5–6 KB/s por sentido), los 128 KiB se agotan en ~20–25 s y el relay **resetea la conexión**
→ `receiveFrame()` devuelve null → "finalizada". (Coincide el appop RECORD_AUDIO del TECNO:
uso de 21 s.) Los mensajes/archivos nunca lo pisan porque son transferencias cortas.
**Fix APLICADO (5 jul)**: `libp2p.EnableRelayService(relayv2.WithInfiniteLimits())` en
`infra/node/main.go` (este nodo ES el relay de Krypta y el tráfico es E2EE); binario nuevo
compilado en `infra/node/dist/krypta-node-catalina` (verificado `minos 10.13`). **Falta:
copiarlo a la Mac Catalina y redesplegar** (`deploy-catalina.sh`, ver README del nodo) y
**repetir la llamada** — debe durar sin corte. Aun con fix conviene vigilar si DCUtR sube la
llamada a directa (menos latencia y sin pasar por Cloudflare). Checklist completa abajo.

<!-- Historial 4 jul: -->

El MVP de llamadas está implementado y probado en JVM (`CallServiceTest`) + smoke en el
TECNO (llamar → "Llamando…" → colgar → "cancelada"). **Imprescindible: ambos móviles con el
APK de hoy o posterior** — un invite a un APK viejo se muestra allí como texto crudo.

1. A abre el chat de B → botón **📞** (junto al escudo) → concede micro si lo pide.
2. - [ ] En B **suena el timbre** y aparece la pantalla "Te está llamando" (o la notificación
     "📞 Llamada entrante" si la app estaba cerrada; tocarla abre la pantalla).
3. - [ ] B toca **Aceptar** → ambos pasan a "Conectando…" y luego al cronómetro. **Se oye la
     voz en ambos sentidos** (probar auricular y 🔊 altavoz; el mute silencia).
4. - [ ] Colgar en cualquiera termina en ambos ("finalizada") y se vuelve al chat solo.
5. - [ ] B **rechaza** una llamada → A ve "rechazada".
6. - [ ] A llama y **cuelga antes de que B conteste** → en B para el timbre y queda la fila
     "📞 Llamada perdida" (con notificación si estaba cerrado).
7. - [ ] A llama con **B sin abrir la app** ≥1 min (invite rancio vía buzón) → B no timbra
     tarde: fila de llamada perdida al conectar.
8. - [ ] Calidad: latencia percibida, eco (el AEC es del chip), cortes. Apuntar si la conexión
     fue directa (DCUtR) o relayed (Diagnóstico). Si el audio va a tirones vía relay, subir el
     colchón (~120 ms) o bajar bitrate — apuntarlo aquí.
9. - [ ] **(7d, APK 12 jul) Proximidad**: en llamada al oído (sin altavoz) la pantalla se
     apaga al acercarla y se reenciende al alejarla; la mejilla no cuelga ni silencia. Con
     🔊 altavoz o vídeo encendido NO debe apagarse.
10. - [ ] **(7d, APK 12 jul) Micro en 2.º plano**: con la llamada ACTIVA, apagar pantalla
     (proximidad) o pasar la app a 2.º plano un momento → la voz sigue fluyendo (el FGS
     declara tipo `microphone`; comprobable con
     `adb shell dumpsys activity services chat.neto.krypta | grep -i foreground`).

## 11. Videollamada (Fase 7c) entre 2 móviles — **VERIFICADO (16 jul)**
Reporte del autor (16 jul): la videollamada real entre los dos móviles **funcionó bien**
con los ajustes del 6 jul (320×240 / 12 fps / 250 kbps, descarte por grupos GOP,
`keepScreenOn`), en red **mixta** (un móvil en WiFi y el otro en datos móviles) ✅. El vídeo es un **toggle dentro de la llamada de voz**: la llamada
arranca como audio y cualquiera enciende su cámara con **🎥 Vídeo** (canales
independientes: si el vídeo falla, la voz sigue). Cubierto por `TestVideoStreamEcho` (Go)
y `CallServiceTest` (vídeo E2EE bidireccional + descarte por congestión). Si en llamadas
futuras aparecieran entrecortes: anotar si era WiFi o datos y bajar a 8 fps / 180 kbps
(la adaptación automática de bitrate es 7d).

<!-- Historial 6 jul: -->
**1.ª prueba en vivo (6 jul): entrecortes** — imagen pixelada/congelada y la VOZ también se
congelaba (el vídeo a 640×480/500kbps saturaba el túnel wss relayed que comparte con el
audio, y el descarte de frames sueltos corrompía el H.264); y **la pantalla se apagaba y la
llamada se cerraba** (el OEM suspende la red con pantalla apagada). **Ajustes aplicados el
mismo día**: vídeo a **320×240 / 12 fps / 250 kbps, keyframe cada 1 s**; descarte **por
grupos** bajo congestión (si la red no da abasto se tira todo hasta el próximo keyframe →
congela limpio y se recompone, en vez de pixelar; y la cola corta deja respirar al audio);
y **la pantalla se mantiene encendida durante la llamada** (`keepScreenOn`).

Checklist original (por si algún matiz — cambio de cámara §11.7, controles/PiP §11.8,
orientación — no se probó explícitamente en la sesión del 16 jul):

1. A llama a B (voz normal); B acepta → cronómetro.
2. A toca **🎥 Vídeo** → concede el permiso de cámara si lo pide.
   - [ ] En A aparece su PiP ("Enviando tu cámara…" hasta que B encienda la suya).
   - [ ] En B aparece el vídeo de A a pantalla completa (fondo negro) con el nombre arriba.
3. B toca **🎥 Vídeo** también.
   - [ ] Ambos se ven (remoto grande + propio en PiP). Apuntar latencia percibida y fluidez.
   - [ ] La voz sigue clara mientras hay vídeo (el audio va por su propio canal).
4. A toca **🎥 Apagar**.
   - [ ] En B desaparece el vídeo de A (vuelve a "pantalla de voz" si B no envía); la
     llamada sigue.
5. Colgar en cualquiera termina limpio (sin vídeo colgado ni cámara encendida).
6. Anotar si la imagen sale girada (la rotación anunciada es la del sensor; el ajuste
   fino de orientación/espejo queda pendiente de 7d) y si hay tirones vía relay (bajar
   bitrate si hace falta).
7. - [ ] **(7d, APK 12 jul) Cambio de cámara**: con tu vídeo encendido, tocar **Cámara**
     (botón redondo) → pasa a la trasera (y de vuelta). En el receptor la imagen se
     recompone en ~1 s (nuevo SPS/PPS en banda re-crea su decoder) y la voz no se corta.
8. - [ ] **(UI-4, APK 12 jul) Controles en vídeo**: durante el vídeo, un toque en la
     pantalla oculta/muestra los controles (se auto-ocultan a los 4 s); el **PiP propio se
     arrastra** con el dedo y queda dentro de la pantalla.

## 12. Fiabilidad de avisos tras la auditoría del 13 ago — **PENDIENTE**
Los cinco fallos y sus arreglos están en CLAUDE.md (bloque "Notification reliability audit").
Lo instrumentado y la limpieza de bandeja ya se verificaron en 1 móvil (ver más abajo); esto
es lo que **solo se puede comprobar con el segundo**, y es justo el escenario del que se
quejaba el autor ("hay mensajes recibidos pero la alarma no suena").

1. - [ ] **Mensaje con el proceso muerto** (el caso que se perdía en silencio). En el móvil
     receptor: `adb shell am force-stop chat.neto.krypta` (o matarlo desde recientes con el
     limpiador del OEM). **No abrir la app.** Enviar un mensaje desde el otro móvil. Esperar
     hasta ~2 min (el latido). **Esperado**: suena y aparece la notificación **sin haber
     abierto la app**. Antes: el mensaje aparecía al abrir, sin haber sonado nunca.
2. - [ ] **Ráfaga**: enviar 4–5 mensajes seguidos con la app cerrada. **Esperado**: **un solo
     aviso** por contacto que los acumula (se despliega y se leen todos), suena en cada uno, y
     el contador del icono no se dispara de más.
3. - [ ] **Dos contactos a la vez**: recibir de A y de B con la app cerrada → dos avisos, uno
     por contacto. Abrir la app por el **icono** (no por una notificación) y quedarse en la
     lista. **Esperado**: la bandeja queda **vacía** de avisos de Krypta (el permanente
     "Conectado —" sigue) y la lista muestra el **badge de no leídos de A y de B**. Entrar en
     el chat de A → solo se limpia el badge de A.
4. - [ ] **Mensaje estando en otro chat**: con la app abierta en el chat de A, recibir de B.
     **Esperado**: suena y sale el aviso de B (antes: silencio total por tener la app abierta).
     Recibir de A estando en el chat de A → sin aviso (correcto).
5. - [ ] **Llamada con la pantalla bloqueada**: bloquear el móvil receptor y llamar.
     **Esperado**: la llamada **toma la pantalla completa** (full-screen intent) con botones
     contestar/rechazar, timbre y vibración. Probar **contestar desde la notificación** sin
     desbloquear → el audio arranca.
6. - [ ] **Llamada en modo silencio**: con el móvil en silencio, llamar. **Esperado**:
     **vibra en bucle** aunque no suene (antes solo daba un pulso al postearse el aviso).
7. - [ ] **Llamada con el proceso muerto**: `force-stop` en el receptor y llamar. **Esperado**:
     el `invite` llega por buzón en el siguiente latido y timbra. (Ojo: si tarda más que el
     `INVITE_FRESH_MS` de `CallService`, lo correcto es una fila de "📞 Llamada perdida" en vez
     de timbrar tarde — anotar cuál de los dos pasa.)

---

## 13. Entrega en 2.º plano detenida — **FALLO REPRODUCIDO EN 1 MÓVIL (2 sep 2026)**

> No es una prueba "pendiente del segundo móvil": es un **fallo ya reproducido** con uno solo.
> Bloquea la salida a producción, porque rompe la promesa central de la app (los mensajes
> llegan sin abrirla).

### Qué se observó (móvil del autor, TECNO KM5s, Android 15)
Condiciones de partida, todas favorables: proceso vivo (pid estable, 67 hilos, `State: S`, no
congelado), `KryptaForegroundService` en primer plano (`isForeground=true types=0x40000000`),
`chat.neto.krypta` en la whitelist de `deviceidle`, bucket de standby **EXEMPTED (5)**,
`netpolicy` con `effective=NONE` (nada bloqueado), **WiFi validado**, pantalla **encendida** y
dispositivo `ACTIVE` (sin doze).

1. Se depositó un sobre de sonda en el buzón del VPS para el PeerID del propio móvil
   (`TestMailboxPutAgainstLiveNode` con `MBX_ADDR`=VPS y `MBX_TO`=PeerID del móvil; un
   remitente desconocido se descarta y **se confirma igual**, así que no deja basura).
2. Durante **4 minutos** (12 muestras cada 20 s) se midió a la vez: sobres en el buzón del nodo
   y conexiones TCP establecidas del uid de Krypta.
   - Resultado: `sobres_en_buzon=1` y `conexiones_establecidas=0` en **las 12 muestras**.
   - El "latido" (`HeartbeatReceiver`, ~2 min) **no lo rescató**: `dumpsys alarm` daba la
     última alarma **18 min antes**.
3. Al **abrir la app**: aparecen 2 conexiones establecidas y el buzón pasa a **0 sobres al
   instante** (diagnóstico: `07:54:03 buzón: 1 mensaje(s) recogido(s)`).

### La prueba de que el bucle estaba parado, no solo dormido
El panel de Diagnóstico guarda las **últimas 30 líneas** y `announceAndFind()` escribe
`rendezvous: anunciando a N contacto(s)` **en cada ciclo**. Las líneas visibles eran contiguas:

```
07:17:09  rendezvous: anunciando a 2 contacto(s)
07:33:45  → enviado a …unNxKaXK
07:54:03  buzón: 1 mensaje(s) recogido(s)
```

Con el intervalo relajado (180 s, "wake activo") deberían verse **~12 ciclos** entre 07:17 y
07:54. No hay ninguno. Y en 07:33 el autor estaba **usando la app** (envió un mensaje), así que
tampoco es solo "el OEM suspende la red con la pantalla apagada": **el bucle WAN estaba parado
incluso con la app en uso**.

### Causa probable (a confirmar)
`wanLoop` es estrictamente secuencial y **ninguna de sus llamadas tiene timeout**:
`connectDht` → `logRelayStatus` (`reserveRelay`) → `fetchMailbox` → `announceAndFind`.
`Node.StartDHT` (Go) hace `n.h.Connect(n.ctx, …)` con el **contexto de vida del nodo**, sin
plazo propio, y recorre los 3 bootstraps **en serie**. Si un dial se queda colgado (típico en
móvil: TCP medio abierto tras un cambio de red, o un nodo que acepta la conexión pero no
completa el handshake), **se congela el bucle entero de entrega**, indefinidamente.

Y el mismo defecto **anula la red de seguridad**: `pollOnce()` hace
`runCatching { signaling.connectDht(bootstrap) }` **antes** de `fetchMailbox()`, también sin
timeout — si el dial cuelga, el latido nunca llega a retirar el buzón. Es decir, el latido
falla justo en el escenario para el que existe.

Pista que encaja: con la app abierta el móvil mantiene conexión con los **dos nodos de
Cloudflare** (104.21.65.68:443 y 172.67.159.8:443) pero **no** con el VPS primario
(216.128.169.83:4001), que es **la primera línea** de `DEFAULT_BOOTSTRAP` y donde
`MailboxPut` deposita primero. El buzón del VPS sí se vació, pero por el `MailboxFetch`
periódico (abre y cierra), no por un stream de wake sostenido.

### Daño real ya causado
En el buzón del VPS había **3 sobres para `12D3KooWHGKAvSx8…` con fecha 26 ago** (el chat de
"Jimena" en la lista sigue en **"enviado"** con esa misma fecha). Con el **TTL de 7 días** del
buzón, esos mensajes **caducan sin haberse entregado nunca** — pérdida silenciosa.

### Arreglado el 2 sep 2026 (mismo día)
1. - [x] **Plazo y paralelismo en el dial (Go, `StartDHT`)**. Los tres bootstraps se dialan
     ahora **en paralelo**, cada uno con su `context.WithTimeout` (`BootstrapDialTimeout`,
     20 s), y la función **vuelve en cuanto UNO conecta** — el paso cuesta lo que el nodo más
     rápido, no la suma de los tres. Los dials restantes no se cancelan: se mueren solos al
     vencer el plazo, así que un nodo algo lento acaba conectando y sirve en el ciclo
     siguiente. Cubierto por `TestStartDHTNotBlockedByStalledBootstrap` (un *black hole* TCP
     —acepta y no habla— el **primero** de la lista: antes bloqueaba, ahora conecta en **2 ms**)
     y `TestStartDHTAllStalledRespectsTimeout` (con todos colgados vuelve con error dentro del
     plazo, en vez de no volver). `StartDHT("")` sigue siendo válido (el nodo de infra arranca
     la DHT en modo servidor sin bootstrap).
2. - [x] **`MailboxFetch` y `ReserveRelay` en paralelo** (Go). Cada uno ya tenía su plazo
     (60 s y 30 s), pero iban **en serie**: con tres nodos, hasta 180 s y 90 s por ciclo.
3. - [x] **Plazos por paso + watchdog del ciclo (Kotlin, `wanCycle`/`step`)**. Cada paso del
     ciclo va acotado (`CONNECT/MAILBOX/RELAY/RENDEZVOUS_BUDGET_MS`) y el ciclo entero bajo
     `CYCLE_BUDGET_MS` (150 s, **menor que el intervalo relajado de 180 s**, así que un ciclo
     malo no puede solaparse con el siguiente ni comerse varios turnos). Un paso que vence se
     **salta**, no para la entrega, y lo dice en el diagnóstico.
4. - [x] **El buzón se retira aunque el DHT falle o cuelgue**. Antes `fetchMailbox()` estaba
     *dentro* del `if` del `connectDht`, así que un fallo de conexión dejaba el correo sin
     recoger; ahora va fuera (el buzón se retira por dial directo a cada nodo, no necesita la
     DHT). Y el **orden cambió**: primero el buzón, después el rendezvous — entregar mensajes
     importa más que descubrir peers, que puede esperar al ciclo siguiente.
5. - [x] **Lo mismo en el latido (`pollOnce`)**, que es donde más dolía: hacía `connectDht` y
     **luego** `fetchMailbox`, ambos sin plazo, así que un dial colgado dejaba la red de
     seguridad sin llegar nunca a retirar el buzón. Regresión fijada por
     `pollOnce still fetches the mailbox when the DHT dial hangs` (**verificado que falla con
     el código anterior**) y su gemelo para el dial que falla rápido.
6. - [x] **Fallo de enganche en `StartWake` (Go)**: guardaba `wakeCancel` **antes** de mirar la
     lista de nodos, así que una llamada sin nodos (host aún sin arrancar, o pref de bootstrap
     todavía vacía) lo dejaba marcado como "arrancado" con **cero** streams, y el guard de
     reentrada impedía reintentarlo **para siempre** — sin push, solo sondeo. Ahora parsea
     primero, y el `wanCycle` **re-arma el wake cada ciclo** (es idempotente).

### Medido tras los arreglos (2 sep, mismo día) — mejora parcial, **el fallo sigue**
- ✅ **El stream con el VPS primario ya se sostiene**: nada más mandar la app a 2.º plano hay
  **tres** conexiones establecidas (`216.128.169.83:4001` + las dos de Cloudflare). Antes el
  VPS no aparecía nunca. Es coherente con los arreglos 1 y 6.
- ❌ **Pero la entrega en 2.º plano sigue sin funcionar en este móvil.** Repetida la medición
  (sonda + muestreo): **5 minutos, buzón a 1, conexiones a 0**. Al ~1–2 min de mandar la app a
  segundo plano, el móvil **tira todas las conexiones** del proceso.
- ❌ Y el latido **tampoco se dispara**: la alarma **sí está programada**
  (`dumpsys alarm` → `Pending alarms per uid: […, u0a311:2, …]`; ojo, esta ROM **no** imprime
  la sección de lotes, así que no verla ahí no significa nada) pero lleva **20 min sin
  ejecutarse** (`appops … WAKE_LOCK` confirma que el receptor no corrió). Y eso con el proceso
  vivo, FGS en marcha, `am get-standby-bucket` = **5 (EXEMPTED)** y el uid en las dos listas de
  exención de `dumpsys alarm`.

**Conclusión honesta:** los arreglos eliminan una causa real y grave (el bucle y el latido se
podían quedar colgados para siempre, y de hecho **la cadena del latido moría del todo**: como
`pollOnce` no volvía, el `finally` que reprograma la siguiente alarma no llegaba a ejecutarse
nunca). Pero **no eran la única causa**. Lo que queda es de **nivel OEM**: Transsion/HiOS le
retira los sockets a la app en segundo plano y le suprime las alarmas
`setAndAllowWhileIdle` pese a la exención de batería. Eso **no se arregla desde el código de
la app**; es lo que ya documenta la §1 (autostart, Phone Master → apps protegidas, batería sin
restricciones, WiFi siempre activo), y hay que **verificar en el móvil que esos ajustes están
puestos** antes de sacar conclusiones sobre el resto.

### CAUSA CONFIRMADA (2 sep 2026, con los ajustes del OEM ya puestos)
El autor aplicó los ajustes manuales (autostart, Phone Master, batería sin restricciones) y se
repitió la medición. **Sigue sin entregar**, y ya se sabe por qué: **HiOS congela el proceso**.

Muestreo de CPU del proceso (`utime+stime` de `/proc/<pid>/stat`) con la app en segundo plano:

```
t=45s   cpu=3378   estado=S
t=90s   cpu=3383   estado=S
t=135s  cpu=3383   estado=S
...
t=360s  cpu=3383   estado=S     ← 4,5 min sin consumir NI UN jiffy
```

Cero CPU a partir del minuto y medio. Un bucle WAN vivo habría gastado algo al vencer su
temporizador de 180 s. **No es que el código falle: es que sus hilos no se planifican.** Lo
confirma el diagnóstico in-app, cuyos ciclos se paran en seco y reanudan al abrir la app:

```
18:01:54  rendezvous: anunciando a 2 contacto(s)
18:05:36  rendezvous: anunciando a 2 contacto(s)
18:15:47  rendezvous: anunciando a 2 contacto(s)   ← 10 min de hueco; reanuda al abrir
18:15:50  buzón: 1 mensaje(s) recogido(s)
```

La sonda se depositó a las **18:09:59**, dentro del hueco. Y la red de seguridad tampoco entra:
la alarma del latido **estaba programada** (`Pending alarms per uid` → `u0a311:1`) pero llevaba
**9 min 42 s sin dispararse**, con el móvil `ACTIVE`, pantalla encendida, bucket **EXEMPTED (5)**
y el uid en las listas de exención de `dumpsys alarm`. O sea: HiOS congela el proceso **y**
suprime la alarma que debería descongelarlo.

**Conclusión: no hay arreglo posible dentro de la app.** Ningún temporizador, corrutina ni
alarma puede ejecutarse en un proceso al que el sistema no da CPU. Los arreglos del bucle WAN y
del latido siguen siendo correctos —quitaron cuelgues reales— pero no pueden resolver esto.

### ✅ FUNCIONÓ EL 10 SEP 2026 (una muestra, build nuevo)

Con el build del 10 sep —que cambia justo lo que más podía influir: los nodos pasan a **TCP
directo** contra dos VPS, sin el reciclado de WebSocket de Cloudflare, y el ciclo WAN se relaja
a 180 s **porque el wake se sostiene**— el autor reporta que el aviso **llegó y sonó con la app
en segundo plano**. Observado desde fuera a la vez: el TECNO mantenía conexión establecida con
**los dos** nodos, y su Diagnóstico anuncia rendezvous cada ~3 min, que es la cadencia de
"wake en pie" (con el wake caído serían 30 s).

Lo honesto: es **una muestra**, en el móvil que fallaba, y no se ha repetido la medición de CPU
de esta sección con la app cerrada. La decisión de abajo **no se revierte todavía**; lo que
cambia es que deja de ser un hallazgo bloqueante y pasa a "prueba de no regresión antes de
publicar" (punto 3 de la lista «Pendiente» de abajo).

### ❌ Vuelve a pasar: noche del 3 al 4 oct 2026 (build del 21 sep)

El Diagnóstico del TECNO registra `rendezvous: anunciando…` a las 00:00:14 y la siguiente línea a
las **08:07:18**: **8 horas sin un solo ciclo WAN**, con el proceso vivo (13 días de uptime), el
FGS en primer plano, el bucket en **EXEMPTED (5)** y el móvil por USB. El latido tampoco lo
rescató: `dumpsys alarm` da **43 disparos** de `HeartbeatReceiver` en esos 13 días, cuando cada
~2 min serían unos 9 000. Es el mismo cuadro que arriba (HiOS congela el proceso y suprime la
alarma), así que **la muestra buena del 10 sep no se sostiene** como arreglo. No se pierde nada,
porque el buzón guarda 7 días, pero lo que llegó de noche esperó a que se abriera la app. No se
repitió la medición de CPU.

### ❌ Y otra vez el 18 oct 2026 (build del 12 oct), de día y con la otra persona escribiendo

Ya no es una noche: es una conversación en curso. Proceso vivo desde el 12 oct, bucket
**EXEMPTED (5)**, FGS en marcha. Cronología, con `dumpsys usagestats` y el Diagnóstico:

- **07:03:22** el TECNO escribe «enviame file, imagen, mensaje de voz y llámame» (llega, «leído»).
  Krypta pasa a segundo plano a las **07:03:26**. Última línea del registro: `wake activo: bucle
  relajado (180s)` a las 07:02:19.
- **07:09–07:18** la colaboradora contesta con texto, una imagen y una nota de voz (grabada a las
  07:16), y llama. Pantalla del TECNO apagada de **07:16:21 a 08:05:12**. **Ninguna línea en el
  Diagnóstico ni ningún aviso** en ese tiempo.
- **08:05:17** el autor abre Krypta. A las **08:05:32** empiezan a entrar los mensajes por el
  buzón: 152 sobres, entre ellos un PDF de 6,5 MB. La llamada aparece como **perdida** a las
  08:05:36, y los primeros avisos salen a las 08:05:48, con la app ya abierta.
- El resto de la mañana (08:18, 08:21, 08:23) va igual: cada lote del buzón entra unos segundos
  después de un `ACTIVITY_RESUMED` de Krypta, nunca antes.

Es decir, **en el TECNO hoy solo se recibe con la app delante**: el wake no despierta a nadie
mientras está en segundo plano. Sigue sin medirse el CPU del proceso, así que no consta si estaba
congelado o vivo pero sordo, aunque el cuadro es el de siempre. Una llamada perdida porque el
móvil no sonó es justo lo que más se nota, así que esto **pesa en la decisión de abajo**.

### 🔎 14 dic 2026: la alarma del latido la retiene HiOS, la cadena no está rota (1.7.1)

Comprobación que pidió D-2 de [AUDITORIA-2026-12-14.md](AUDITORIA-2026-12-14.md). Proceso vivo
desde las 04:07:37, no congelado (`isFrozen=false`), FGS (`procState=4`), bucket 5, exento de
batería. `dumpsys activity broadcasts history` da latidos a las 04:04:07, 04:07:37 y **04:33:39**:
**26 min** entre los dos últimos, cuando tocaba 2. El de las 04:33:39 terminó en **948 ms**, así que
el `finally` corrió y `schedule()` se llamó.

**Ojo con el método:** la lista de `dumpsys alarm` («83 pending alarms») **no muestra** la alarma de
Krypta, pero el contador `Pending alarms per uid` sí la cuenta (`u0a329:1`). Ese contador suma 98
frente a las 83 de la lista, y faltan también las de WhatsApp, Telegram y Nyx: **HiOS no imprime
las alarmas que retiene**. Buscar la alarma en la lista da un falso «cadena rota». Hay que mirar el
contador por uid y el historial de broadcasts.

**Vigilancia de 30 min después** (una muestra por minuto, de 04:47 a 05:17, con el teléfono quieto y
la pantalla apagada): ningún latido nuevo. En todas las muestras el último seguía siendo el de las
04:33:39, con `u0a329:1` pendiente. La alarma, programada a 2 min, estuvo **retenida al menos
41 min**. Al final el proceso era el mismo (mismo pid que a las 04:07) y no estaba congelado.

> ⚠️ El «no congelado» de esta entrada (`isFrozen=false`) **no vale**: ver la corrección del 23 dic.

Conclusión: en esta muestra el retraso lo pone el sistema, no el código. D-2 se corrige igual
(latido sembrado al principio de `onReceive` y en cada ciclo WAN), porque es un riesgo real ante
una muerte o un cuelgue a mitad de la retirada.

### ❌ 23 dic 2026: la condición (a), medida con la 1.8 de Play. **HiOS congela el uid a los 5 s**

La prueba de no regresión que pedía D-4, ya con D-1 y D-2 corregidos. **No pasa.** Condiciones, todas
a favor: 1.8 instalada desde Play el 14 dic, FGS en marcha, bucket 5, exenta de batería, WiFi validado,
pantalla encendida y móvil por USB. En Phone Master, inicio automático **permitido**; en Ajustes, uso
en segundo plano activado; y la lista «Freezer» de Phone Master, vacía. No queda ningún ajuste por
tocar de los que pide nuestra guía.

**Muestra pasiva, antes de abrir la app** (proceso con 37 h de vida):
- **82 latidos en 8,7 días**, donde a uno cada 2 min tocaban unos 6 300 (el 1,3 %). El último, a las
  16:49:44 del 22 dic, coincide al segundo con la vez que el autor abrió la app.
- El uid llevaba **5 813 s (97 min) congelado** sin interrupción, y lo descongeló abrir la app.

**Medición con sonda** (depósito en São Paulo para el PeerID del móvil):

| Sonda | App | Depositada | Recogida | Espera |
|---|---|---|---|---|
| A (control) | delante | 07:15:47 | 07:15:48 | 1 s |
| B | en segundo plano desde las 07:15:56, congelada a las 07:16:01 | 07:16:03 | 07:20:55, 1 s después de abrir la app | 4 min 52 s |

De las 07:16:02 a las 07:20:06, 14 muestras: `cgroup.freeze=1` y CPU clavada en 630/391 en todas.

**Quién lo hace y cómo.** Es `Hiber`, un componente de HiOS dentro de `system_server`, y lo cuenta en
logcat (esas líneas no las silencia el limitador). Al congelar un uid hace, en este orden:
1. `freeze uid`: escribe 1 en el `cgroup.freeze` **del uid**;
2. `proxy alarm`: **retiene sus alarmas**, y por eso no llega el latido;
3. `begin socketDestroy`, 3 s después: **le destruye los sockets**, y por eso cae el wake.

Los dos síntomas que se anotaban por separado desde septiembre (alarmas suprimidas y sockets tirados)
son consecuencia del mismo congelado. A Krypta, en esta sesión, solo la sacó `reason=activity`.

**Corrección a la entrada del 14 dic:** decía que el proceso «no estaba congelado» porque `dumpsys`
daba `isFrozen=false`. Ese indicador es el del congelador de Android, que en este móvil está apagado
(`use_freezer=false`), y **no ve el de HiOS**. Hoy daba `false` con el uid congelado, así que aquella
muestra no probaba nada sobre el congelado. También responde a la duda del 18 oct («congelado o vivo
pero sordo») para el cuadro de hoy: congelado.

**Cómo repetirlo** (sin root; `<uid>` sale de `pm list packages -U chat.neto.krypta`):
```
adb shell cat /sys/fs/cgroup/uid_<uid>/cgroup.freeze      # 1 = congelada
adb logcat -b all | grep -E 'Hiber/.*<uid>'               # quién, cuándo y por qué motivo
```

**Qué significa.** D-1 y D-2 eran fallos reales, pero no la causa de esto. Dentro de un uid congelado
no corre nada nuestro, y lo único que podría despertarlo (la alarma) también está retenido. Para
entregar con la app cerrada en este móvil hace falta que la despierte **algo de fuera**. Queda por
medir (b), otras marcas, y sigue siendo del autor la decisión sobre el push (opciones más abajo).

### 🔎 23 dic 2026: un push FCM ajeno sí saca a una app del congelado, unos 5 s

Visto en el mismo TECNO sin instalar nada: LinkedIn, que HiOS congela igual que a Krypta, recibió dos
push de FCM esa mañana.

- **07:21:41**, con el proceso **muerto**: el push lo arranca y LinkedIn publica su aviso 1,5 s después.
  A los 5 s, congelada.
- **07:23:41.117**, tras **114 s congelada**: `Hiber` la descongela (`reason=wakelock`), Google Play
  Services encola el push 14 ms después y se entrega en 74 ms. **5 s más tarde vuelve a congelarla** y le
  destruye los sockets.

Es una sola muestra de cada caso, de otra app: indica que FCM puede despertar a Krypta, no que baste.
Por eso se midió con una sonda propia (entrada siguiente).

### ✅ 23 dic 2026: medido con una sonda propia. **FCM despierta a la app en ~0,6 s, y se puede aguantar despierta 20 s**

App aparte (`chat.neto.sondafcm`, en `temp/`, fuera del repositorio; Krypta no cambia ni gana
dependencias de Google). Cada ensayo de la tabla: abrir, pasar a segundo plano, esperar a `cgroup.freeze=1`,
enviar un push solo de datos y anotar cuánto corre la app y si conecta por TLS con el nodo de São
Paulo. TECNO por USB, con la pantalla encendida y la sonda **sin** exención de batería.

**Llegaron los 26 push enviados** (27 con el de reposo, al final): 23 con la app congelada (0,54 a 0,83 s), 2 con el proceso muerto (1,3 y
1,5 s) y 1 que no cuenta, porque HiOS la había descongelado antes. La primera conexión buena con el nodo
sale entre 1,2 y 1,9 s después del envío (2,3 s en frío).

| Tras el push | Prioridad | Ensayos | Tiempo despierta |
|---|---|---|---|
| Nada | alta | 3 | 4,8 s |
| Conexiones cortas con el nodo | alta | 3 | 4,8 s, 4,8 s y 10,8 s |
| Lo mismo + wake lock | alta | 3 | 4,8 s |
| Lo mismo + servicio en primer plano corto | alta | 3 | 4,8 s, y otros 5 s cuando Android publica su aviso |
| Lo mismo + servicio permanente, como Krypta hoy | alta | 1 | 4,9 s |
| Lo mismo, proceso muerto | alta | 1 | 4,4 s |
| Descarga seguida a ~1 MB/s | alta | 4 | 4,8 s en dos; los 20 s enteros en las otras dos |
| Conexiones cortas | **normal** | 3 | 20 a 25 s |
| Conexiones cortas + **receptor propio abierto** (`goAsync`) | alta | 3 | 22 a 25 s |
| Lo mismo, proceso muerto | alta | 1 | 22,6 s |

**Qué se saca:**
- HiOS vuelve a congelar a los 5 s. **Ni el wake lock ni el servicio en primer plano lo evitan**: al
  congelar, el wake lock se suelta.
- **No congela mientras se ejecuta un componente de la app**: lo intenta y se echa atrás en milisegundos
  (`reason=executingComponent`). Un receptor propio con `goAsync()` abierto mientras se retira el buzón
  basta. La prioridad normal da lo mismo sin él, pero Android puede retrasarla en reposo, así que no
  sirve como sustituta.
- El tráfico también lo frena, pero no es fiable: congeló con 107 y 129 en su contador `speed` y no con
  201 o más.

**Qué no prueba:** otras marcas, el móvil desenchufado, muchos push seguidos (Google puede rebajar la
prioridad alta si no acaban en un aviso visible), que suene una llamada, ni la retirada real del buzón con
libp2p, que tarda más en arrancar que una conexión TLS. Medirlo no es adoptarlo: la decisión sobre el
push, con su coste en metadatos y en dependencia de Google, sigue siendo del autor.

**Reposo de 30 min con la pantalla apagada: también pasa** (1 ensayo, receptor propio, proceso vivo).
Tras **1 795 s congelada** sin interrupción, el push llegó en 0,94 s, la primera conexión salió a los
2,76 s y aguantó 24,8 s, con 9 conexiones buenas de 9. El móvil estaba cargando por USB, así que Android no
entró en reposo profundo (`deviceidle` en `ACTIVE`): **falta medirlo desenchufado**.

### 🚫 DECISIÓN (23 dic 2026): Krypta **no** usará FCM

La medición de arriba dice que FCM funciona, pero el autor lo descarta: Google sabría qué móvil recibe
algo y cuándo, y Krypta promete justo lo contrario. La sonda queda como referencia técnica.

### ✅ 23 dic 2026: entrega en segundo plano **sin Google**, con una «guardia» de receptores propios

**Qué respeta HiOS**, leído en el propio móvil (`/product/tranusf/config/hiber/hiber.json` 2.0.6 y
`tran_usf.jar`):
- Hay una **lista blanca del fabricante**. Signal (`org.thoughtcrime.securesms`) está en ella y no se
  congela; WhatsApp y Telegram están en otra que les conserva los sockets. Krypta no está en ninguna.
- El **servicio en primer plano está excluido** de las excepciones, con la pantalla encendida y apagada.
- Al congelar se retiran **todas** las alarmas del uid, sin distinguir tipo: `setAlarmClock` no serviría.
- Un widget o el bloqueo de aplicación de HiOS solo eximen con la pantalla encendida; una VPN, siempre.
- **Una app con un componente en ejecución no se congela** (`checkExecutingCmp`). Es una regla expresa de
  HiOS, y vale para cualquier app.

**La guardia**: un receptor propio se queda abierto 20 s con `goAsync()` y deja encolado el siguiente
antes de cerrarse, así que siempre hay uno en marcha. Medida con la sonda, con servicio permanente y una
conexión abierta por WiFi a un Mac que hace de nodo y manda un aviso cada 7 s durante 45 s:

| Guardia | Pantalla | Avisos contestados | Espera (mediana / máx.) | Cortes | Muestras congelada |
|---|---|---|---|---|---|
| no | encendida | 0 de 6 | – | 2 | 35 de 45 |
| **sí** | encendida | **6 de 6** | 111 / 117 ms | 0 | 0 de 45 |
| no | apagada | 1 de 6 | – | 1 | 35 de 45 |
| **sí** | apagada | **6 de 6** | 110 / 290 ms | 0 | 0 de 45 |

**Qué no prueba:** Krypta con libp2p, una llamada, el móvil desenchufado, el gasto de batería, horas
seguidas ni otras marcas. Y es una regla de HiOS 2.0.6: el fabricante puede cambiarla.

- [x] **30 min con la pantalla apagada y un aviso por minuto: pasa.** 30 de 30 contestados, mediana de
  134 ms y máximo de 313 ms, una sola conexión sin cortes, 91 turnos con un hueco máximo de 13 ms entre
  ellos. Salió congelada en 1 de 1 800 muestras: HiOS intenta congelar cada 5 s y deshace el intento en
  milisegundos. La sonda gastó 5,2 s de CPU en total. Fue por USB, así que no dice nada de la batería.
- [x] **Llevarla a Krypta** (`DeliveryGuard`, solo en Transsion): hecho el 23 dic. HiOS no la congela.
  Medido con «Krypta prueba» (`-PidPrueba`, otra identidad, sin contactos) junto a la 1.8 de Play en el
  mismo TECNO, por USB y con la pantalla apagada:

  | 14 min, 720 muestras | Congelada |
  |---|---|
  | Krypta prueba, con guardia | **0 de 720** |
  | Krypta 1.8 de Play, sin guardia | 720 de 720 |

  - **La guardia ocupa la cola de broadcasts de la app.** En la sonda, otro broadcast esperó 17 s. Contestar
    y rechazar eran un broadcast, así que ahora van al servicio, que recibe la orden en ~0,15 s. Se probó
    la entrega de la orden, sin una llamada sonando.
  - **El latido también espera**: 10,6 s en las dos entregas miradas, por 0,4 s de trabajo. Mientras,
    Android mantiene despierta la CPU por la alarma: 41,6 s en unos 16 min, con 4 latidos. Hay que mirarlo al
    medir la batería. La guardia en sí no toma ningún wake lock.
- [ ] ❌ **En el uso normal ya falla** (24–26 dic, entrada siguiente); la prueba dirigida espera al arreglo.
  **Repetir la condición (a) con la versión de Play que lleva la guardia** (la 1.9, versionCode 11,
  aceptada por Play el 23 dic 2026): mensajes
  y una llamada desde otro móvil, con la app cerrada, contestando y rechazando desde la notificación.
  Y horas seguidas, no minutos. Decisión del autor (23 dic): no se instala una build de depuración en
  otro móvil, porque todos usan ya la de Play. La guardia se publica, por tanto, sin esta prueba.
- [ ] **Primera medida hecha el 24–26 dic en el TECNO** (entrada siguiente); falta un móvil de otra marca.
  **Medir la batería con el registro de la propia app** (`BatteryLog`), en móviles con la versión de
  Play. Está en Ajustes → Gasto de batería, con botón de copiar. Pasos: dejar el móvil una noche sin
  enchufar, con Krypta abierta antes de apagar la pantalla, y copiar el registro por la mañana.
  - Lo que decide es **CPU despierta** con la pantalla apagada al 100 %, y el **wake lock** de Krypta,
    que incluye lo que el latido espera a la guardia.
  - Un móvil que no sea Transsion da la referencia sin guardia (`guardia 0`), aunque es otro móvil.
  - Comprobado el 23 dic en el TECNO, 6 min con `dumpsys battery unplug`: coincide con `dumpsys
    batterystats` en wake lock (831 ms) y pantalla apagada (330 s). HiOS no rellena los mAh por app, así
    que esa cifra no sale. Por USB, la CPU siempre aparece despierta al 100 %: ahí no vale.
- [ ] Pedir a Transsion la inclusión en su lista blanca, como tiene Signal.

### ❌ 24–26 dic 2026: 50 h a batería con la 1.9 de Play. **La guardia aguanta horas y luego se pierde**

TECNO del autor, 1.9 de Play, sin enchufar salvo una carga el 25 por la tarde. Datos del registro de
batería, del Diagnóstico y de `dumpsys`. Con la CPU despierta toca un turno de guardia cada 20 s:

| Tramo | Turnos reales / esperados |
|---|---|
| 17 tramos de una hora (18,2 h), la noche del 24 al 25 incluida | 97–106 % |
| 24 dic 09:11–14:35 | 25 / 87 |
| 24 dic 19:01–23:26 | 38 / 159 |
| 25 dic 09:06–10:07 | 28 / 92 |
| 25 dic 10:07–12:03 | 18 / 93 |
| 25 dic 12:03–13:41 | 8 / 55 |
| 25 dic 13:41–16:26 (con la carga) | 1 / 168 |
| **25 dic 16:26 – 26 dic 06:54** | **1 / 207** |

- **Fue congelado, no muerte.** El proceso es el mismo desde el 25 a las 09:58:41, con 34 s de CPU en 21 h, y
  el Diagnóstico dice «guardia: 3415s sin turno, el sistema detuvo la app» y, tras la última noche,
  «4143s sin turno» (en tiempo de CPU despierta).
- **Una vez perdida, no vuelve sola.** Desde ese arranque, cada tramo del registro se cierra segundos después de
  abrir la app (`ACTIVITY_RESUMED` a las 12:03:55, 13:41:16, 16:26:29 y 06:54:22). El ciclo WAN que
  debía reiniciar la guardia está congelado con ella, y HiOS retiene la alarma del latido.
- **Se retrasaron mensajes de verdad**: 3 esperaban en el buzón al abrir la app el 25 a las 12:03, y otro a las
  13:01. La condición (a), por tanto, **sigue sin cumplirse** con la guardia puesta.
- **Dos paradas aparte**: el 24 a las 23:26:58 y el 25 a las 09:58:38 el sistema cerró la app («fully stop …
  by user request»), que puede ser «Cerrar todo» (§14) o un limpiador. La segunda vez estaba de vuelta a los
  3 s, lo que tarda el latido que pide `onTaskRemoved`. No explican los tramos congelados.
- **Batería: no se aprecia lo que cuesta la guardia.** 40 mAh/h la noche con guardia (6,3 h) y 43 mAh/h la noche
  congelada (14,5 h). Es una noche de cada, y el contador salta de 51 en 51 mAh: un gasto pequeño no se vería.
  Con guardia y el móvil en reposo, el wake lock de Krypta llega a unos 140 s por hora.

**Causa probable** (confirmada ese mismo día, entrada siguiente): el relevo entre dos turnos. En el logcat del 26 (por USB, pantalla
encendida) HiOS intenta congelar unas 0,6 veces por segundo, primero congela y a los 2–5 ms lo deshace por
`executingComponent`. Entre cerrar un turno y abrir el siguiente hay unos milisegundos sin componente en
ejecución: si el intento cae ahí, nada lo deshace. A ese ritmo saldría una vez cada varias horas de CPU
despierta, el mismo orden que lo observado. Falta cazar el momento con el `Hiber/` de logcat.

- [x] **Confirmar la causa** y, si es esa, que dos componentes se solapen en el relevo. Hecho el 26 dic.
- [x] **El registro decía menos de lo necesario** (corregido el 26 dic, sale en la próxima versión): el tramo
  «44→99%» mezclaba descarga y carga, y ahora se descarta por el tiempo a batería; cada línea dice cuántos
  turnos tocaban («guardia 1 de 207») y si el proceso es nuevo, y desde qué hora.

### ✅ 26 dic 2026: causa confirmada y hueco cerrado. **Falta medirlo durante horas**

**La causa**, leída en el propio móvil (`tran_usf.jar` y `services.jar`, HiOS 2.0.6 de `hiber.json`). En el
hueco entre dos turnos pasan dos cosas, y cada una basta para perder la guardia:
1. HiOS congela y **después** mira, una sola vez, si hay un componente en ejecución
   (`checkExecutingCmpFrozen`). Si no lo hay, la deja congelada y no vuelve a mirar.
2. Un broadcast que se entrega a una app congelada **se descarta** (`checkReceiverIfRestricted`; en logcat,
   «broadcast restricted queue.uid=…»). El turno siguiente no llega nunca y la cadena se rompe.

**El arreglo**: `GuardRelayService`, un servicio con una orden a medias desde antes de cerrar un receptor hasta
que se abre el siguiente. HiOS también lo cuenta como componente en ejecución, nunca restringe un
`startService` de la app a sí misma y, si está congelada, eso la descongela (`bumpService`). Si el turno no
llega en 500 ms se manda otro. El latido se cierra por la misma vía, porque dejaba el mismo hueco.

**Medido** en el TECNO por USB, con turnos de 20 ms (salvo donde se dice) para que el hueco se repita miles de
veces. «Intentos» son las veces que HiOS la congeló:

| | Rondas | Acaba congelada | Intentos | Deshechos |
|---|---|---|---|---|
| Sonda, sin relevo (una con turnos de 200 ms) | 5 | **4 de 5**, a los 25–107 s de abrirla | 101 | 97 |
| Sonda, con relevo (una con turnos de 200 ms) | 5 de 60 s | **0 de 5** | 113 | 113 |
| Krypta prueba, relevo anulado (control) | 1 | **sí**, a los 18 s de abrirla | 4 | 3 |
| Krypta prueba, con relevo, pantalla encendida | 1 de 60 s | no | 32 | 32 |
| Krypta prueba, con relevo, pantalla apagada | 1 de 60 s | no | 23 | 23 |
| Krypta prueba **tal cual** (turnos de 20 s), pantalla apagada | 45 s y 280 s | no | 128 | 128 |

HiOS descartó un turno en cada ronda que acabó congelada, y en tres de las que llevaban relevo, donde se repitió
y la cadena siguió.

En la ronda de 280 s entró también el latido, y el proceso siguió siendo el mismo. Con turnos de 20 s esas dos
rondas dicen que no se rompe nada, no que el hueco esté cerrado: eso lo dicen las de 20 ms. Una ronda anterior de
390 s se descartó porque la app seguía en primer plano y HiOS no intentó congelarla ni una vez.
**Una ronda sin intentos no cuenta**: hay que mirar siempre cuántos hubo.

**Qué no prueba:** horas de uso normal, sin enchufar, que es justo donde falló la 1.9. La sonda está en
`temp/sonda-relevo` (fuera del repositorio).

- [ ] **Repetir las 50 h a batería con el relevo**, con la 1.9.1 de Play (decisión del autor, 26 dic; Play la aceptó ese
  mismo día, así que se puede empezar en cuanto el TECNO la tenga instalada). El registro de batería lo dice solo: en cada línea, los
  turnos de guardia tienen que ser casi los que tocaban. En el Diagnóstico, «turno sin entregar, se repite» es el
  relevo haciendo su trabajo; «sin turno, el sistema detuvo la app» es que ha vuelto a fallar.

### DECISIÓN (2 sep 2026): se deja como está, a la espera de más móviles
El autor decide **no adoptar push por ahora** y tratar el caso del TECNO como
**posiblemente particular**, hasta tener más muestras. Razonable con lo que hay: dos móviles,
uno que falla (TECNO/HiOS) y uno que recibía bien (el de la colaboradora, §1).

**Lo que haría cambiar la decisión**: que el fallo aparezca en móviles de **otras marcas**. Si
se reproduce fuera de Transsion, deja de ser una nota de compatibilidad y pasa a bloquear la
publicación, porque rompe la promesa central. Para probarlo basta la medición de esta sección:
depositar la sonda y muestrear el CPU del proceso en segundo plano (`utime+stime` de
`/proc/<pid>/stat`); si se queda clavado, es el mismo congelado.

**Lo que NO conviene olvidar**: mientras esto siga abierto, la app entrega en segundo plano en
móviles normales pero **no** en los que congelan procesos, y el usuario no tiene forma de
saberlo. Eso pesa en la ficha de la tienda y en el aviso al usuario, no solo en el código.

### Opciones descartadas por ahora (para cuando haya más datos)
1. - [ ] **Push sin contenido por FCM** (el modelo de Signal). Google Play Services mantiene una
     conexión privilegiada que el OEM **nunca** congela — por eso WhatsApp funciona sin aviso
     fijo. El push no llevaría contenido: solo "despierta y retira tu buzón", así que el E2EE
     queda intacto. Coste: dependencia de Google y metadatos (sabría qué dispositivo recibe algo
     y cuándo). Obliga además a reescribir la justificación del FGS `specialUse` ante Play, que
     hoy dice literalmente "no hay push de terceros".
2. - [ ] **UnifiedPush** (el plan original). Sin Google, con distribuidor propio. Pero la app
     distribuidora sufre el mismo congelado del OEM salvo que el usuario la proteja: mueve el
     problema, no lo elimina.
3. - [ ] **Asumirlo y documentarlo.** Hay indicio de que es específico de Transsion: la §1
     recoge que la colaboradora, con otro modelo, **sí recibía**. Sería publicar con un aviso
     claro y la guía de ajustes. **Antes de decidir esto hay que confirmarlo en 2–3 móviles de
     marcas distintas**, porque si el problema es general, la app no cumple su promesa.
### Pendiente (numerado aparte de las opciones de arriba; antes iban en una sola lista 1-2-3-2-3-4)

1. - [ ] Confirmar si el fallo es **específico del TECNO** (la §1 dice que la colaboradora, con
     otro modelo, **sí recibía**) — es lo que decide si esto bloquea la publicación para todos
     o solo es una nota de compatibilidad para móviles Transsion.
2. - [ ] Avisar al usuario cuando un mensaje lleva demasiado en "enviado" sin confirmar (hoy
     caduca en silencio a los 7 días). **No abordado**: es cambio de producto, no de este fallo.
3. - [ ] ❌ **Hecha el 23 dic 2026 con la 1.8: no pasa** (ver esa entrada). **Prueba de no regresión, obligatoria antes de publicar**: repetir la medición de
     arriba (depositar la sonda + muestrear 4 min con la app cerrada) y ver el buzón a 0 **sin
     abrir la app**. Con dos móviles, además, §12.1.

---

## 14. "Cerrar todo" y borrar notificaciones — **MEDIDO (2 sep 2026)**

Reporte del autor: al usar "Cerrar todo" en recientes, o al borrar todas las notificaciones
desde la cortina, desaparece el aviso "Conectado — recibiendo mensajes cifrados" y Krypta deja
de recibir. Son **dos casos distintos** y solo uno hace lo que parece.

### Caso A — "Cerrar todo" en recientes (`com.transsion.hilauncher:id/ts_btn_recents_clear`)
**Mata Krypta, pero se recupera sola.** Primera medición: el pid desaparece al instante, el
FGS cae y el aviso se va. La **alarma del latido sobrevive** (`Pending alarms per uid` →
`u0a311:1`) y a los **~160 s** el proceso volvió, con el servicio incluido:

```
ActivityManager: Background started FGS: Allowed [callingPackage: chat.neto.krypta;
  code:SYSTEM_ALLOW_LISTED; ...]
```

(se le permite arrancar un FGS desde segundo plano por la exención de batería). O sea: no queda
muerta, queda **ciega ~2–3 min**.

⚠️ **No se pudo reproducir después.** En 4 intentos posteriores la tarea sí se quitaba de
recientes (`dumpsys activity recents` → 0) pero **el proceso sobrevivía** con el FGS en pie. Se
hizo una prueba A/B desactivando el `onTaskRemoved` nuevo y **también sobrevivía**, así que la
diferencia con la primera medición es **ambiental** (probablemente el limpiador de HiOS perdona
a las apps lanzadas hace poco), no mérito del arreglo. Queda pendiente reproducirlo en
condiciones más parecidas a las del autor: app llevando horas abierta, a batería, sin cable.

### Caso B — "Borrar todo" en la cortina — **NO mata nada**
Pulsando el botón real del sistema (`com.android.systemui:id/btn_clear_all`): mismo pid antes y
después, `isForeground=true`, y el aviso **sigue posteado**
(`flags=ONGOING_EVENT|NO_CLEAR|FOREGROUND_SERVICE`). Lo único que ocurre es que **desaparece de
la vista**: desde Android 14 el usuario puede descartar el aviso de un servicio en primer plano
y el servicio sigue corriendo. Krypta **sigue recibiendo**; lo que se pierde es la señal visual.

### Por qué WhatsApp no necesita esto
Es diferencia de arquitectura, no fallo: WhatsApp recibe por **FCM (el push de Google)** y por
eso no necesita aviso permanente. Krypta renunció a los terceros a propósito, así que depende de
mantener su propia conexión, y en Android eso obliga al FGS con su aviso. No se pueden tener las
tres cosas a la vez: sin push de terceros, sin aviso permanente y con entrega instantánea.

### Arreglado
- [x] **`onDestroy` cancelaba el latido.** `HeartbeatReceiver.cancel(this)` corría al destruirse
      el servicio — y como **nada en la app lo para a propósito** (no hay un solo `stopSelf` ni
      `stopService` en todo el código), ese `cancel` solo podía dispararse cuando el sistema o
      el OEM tumbaba el servicio: justo cuando el latido es lo único que puede resucitarlo. Se
      estaba matando la red de seguridad en el único escenario para el que existe. Ahora
      `onDestroy` **pide un latido inmediato** en vez de cancelarlo.
- [x] **`onTaskRemoved` no existía.** Ahora pide un latido inmediato (`scheduleNow`, +3 s) para
      que, cuando el "Cerrar todo" sí mate la app, vuelva en segundos en vez de en ~160 s. No se
      pudo demostrar en vivo por lo dicho arriba, pero es correcto: `START_STICKY` no rearranca
      un servicio cuya tarea ha quitado el usuario.
- [x] **Ayuda in-app**: entrada nueva en "Problemas frecuentes" explicando que "Cerrar todo" sí
      cierra Krypta, que el candado de recientes la excluye, y por qué otras apps no lo
      necesitan. La entrada que ya existía sobre ocultar el aviso fijo era correcta y se
      confirma con la medición del caso B.

### Pendiente
1. - [ ] Reproducir el caso A a batería y con la app llevando horas, para saber si el latido de
     3 s basta o si HiOS también bloquea el rearranque.
2. - [ ] Valorar un aviso en la UI que distinga "aviso oculto" de "servicio parado", ya que hoy
     el usuario no puede saber cuál de los dos tiene.

---

## 15. Bloquear un contacto entre 2 móviles — **PENDIENTE**

Implementado y cubierto por tests JVM (`ChatServiceTest`: descartado y ack'eado, no sale nada
por ningún camino, sin acuse de lectura, fuera del rendezvous, desbloquear restaura) y
verificado en 1 móvil con un contacto desechable (insignia 🚫, aviso en el chat con
"Desbloquear", botón de llamar deshabilitado, migración v4→v5 con los contactos intactos).
Lo que **solo se puede comprobar con el segundo móvil** es la propiedad que de verdad
importa: que el bloqueado **no se entera**.

Usar un contacto desechable, no uno real.

1. - [ ] **El mensaje no llega ni suena.** Bloquear a B en el móvil A. Enviar desde B un
     texto, una foto y una nota de voz. **Esperado en A**: no aparece nada en el chat, no
     suena ninguna notificación y el badge de no leídos no cambia — ni con la app abierta ni
     con la app cerrada (probar ambas).
2. - [ ] **B no se entera.** En el móvil B, esos envíos quedan con el estado normal de
     "enviado" (✓), **nunca** con error, y B no recibe el ✓✓ aunque A abra el chat. Es la
     diferencia con eliminar el contacto, y es lo que hace que el bloqueo sea silencioso.
3. - [ ] **El sobre se queda en el nodo, y A no lo toca** (cambió el 23 dic 2026 con E-16, desde el
     versionCode 11; antes se retiraba y se borraba). Con A bloqueando y B enviando 3–4 mensajes,
     dejar pasar dos ciclos de WAN y mirar el Diagnóstico de A: **no** debe aparecer
     `buzón: N mensaje(s) recogido(s)` por ellos, ni la línea `etiqueta … sin contacto conocido`.
     Los mensajes de otro contacto tienen que seguir llegando.
4. - [ ] **Llamada bloqueada.** B llama a A. **Esperado en A**: no timbra, no sale
     notificación de llamada y **no** aparece la fila "📞 Llamada perdida". En B, la llamada
     se queda sonando hasta que expira, igual que si A estuviera sin cobertura.
5. - [ ] **A no puede escribir ni llamar.** En el chat de B (bloqueado), A no tiene barra de
     escribir —sale el aviso con "Desbloquear"— y el botón de llamar está deshabilitado.
6. - [ ] **Desbloquear restaura la entrega.** A desbloquea a B. **Esperado**: en pocos segundos
     llegan los mensajes que B envió **durante** el bloqueo (los de los últimos 7 días, con una
     llamada como «Llamada perdida»), en orden y sin «mensaje ilegible», y los nuevos llegan con
     normalidad. Hasta el 23 dic 2026 los del bloqueo se perdían.
7. - [ ] **El bloqueo sobrevive al respaldo.** En A: bloquear a B, exportar un `.krbk`,
     importarlo en un móvil de repuesto (o tras reinstalar) y comprobar que B sigue
     **bloqueado**, no desbloqueado.
8. - [ ] **Bloquear corta la conexión** (E-15, 23 dic 2026). Con A y B conectados en directo (misma
     WiFi) y una llamada en curso, A bloquea a B. **Esperado**: la llamada se cae en los dos, y B no
     puede volver a conectar. Al desbloquear, la siguiente llamada va bien.

---

## 16. El ratchet, ya encendido — **PARCIAL: conversación normal ✅ (10 sep 2026), escenarios límite pendientes**

> **Resultado del 10 sep 2026 (tarde).** Los dos móviles con el build de ese día. Conversación
> real en los dos sentidos **sin pérdidas** (punto 2 de la lista), reportada por el autor y
> consistente con lo observado desde fuera: el Diagnóstico del TECNO registra `← mensaje de
> …f47d1JYR` a las 08:34:24 y 08:35:58 y `→ enviado a …f47d1JYR` a las 08:36:13, el ciclo WAN
> anuncia a 2 contactos cada ~3 min (o sea, con el wake en pie) y los dos nodos veían a la vez
> dos móviles de **operadoras distintas de La Paz** (Viva y Tigo). Lo que **no** se pudo
> comprobar desde fuera es la marca `peerProtocol = 2`: la base va cifrada con SQLCipher y el
> panel de Diagnóstico solo guarda las últimas líneas, así que el `↔ protocolo v2 anunciado`
> del punto 1 ya había salido del buffer. Que ambos móviles lleven el build del día es lo que
> hace que la pareja use v2.
>
> **Añadido el 11 sep 2026:** la versión anunciada pasa a ser la **v3**, que suma el **relleno
> por tramos** del tamaño (`DISENO-ratchet.md` §1.10). Para esta prueba no cambia ningún paso,
> pero sí lo que se está probando: con los dos móviles en un build nuevo, **todo lo que viaje va
> además relleno**, así que el punto 4 (archivo grande cruzando época) pasa a cubrir de paso el
> relleno en el peor caso real que existe — una ráfaga de trozos de 48 KiB atravesando un cambio
> de época.
>
> **Sigue pendiente lo que de verdad podía romper**: reentrega del buzón (3), archivo grande
> cruzando época (4), pérdida de estado e importación de `.krbk` (5) y llamada (7).

El secreto hacia adelante está implementado entero (`docs/DISENO-ratchet.md`, fases 1–6) y
cubierto por tests JVM: el ratchet en sí (`RatchetTest`, 17), su persistencia y atomicidad
(`RatchetSessionsTest`, 5) y el cableado en `ChatService` —recepción v1+v2, anuncio de
capacidad, ida y vuelta completa entre dos clientes y un archivo troceado por ratchet—. Lo que
falta no es código: es **la prueba con dos móviles antes de encender el envío**, que es la
condición que puso el propio diseño (§10) y que sigue en pie.

**Estado del interruptor:** `ChatService.RATCHET_SEND = **true**` desde el 10 sep 2026. Se
encendió **antes** de esta prueba, por decisión del autor (la colaboradora no responde y eso
tenía el trabajo parado). Lo que hay que entender: a quién se le escribe con ratchet lo decide
cada contacto (`peerProtocol`, anunciado con el sobre `V`), así que **hasta que el segundo móvil
no tenga este build no cambia nada**. En cuanto lo tenga, la pareja pasa a ratchet **sin haber
pasado esta prueba**: por eso conviene hacerla con un contacto desechable **antes** de fiarle una
conversación real, y por eso el interruptor sigue siendo `var` (ponerlo a `false` y republicar
devuelve todo a v1).

**Antes de empezar:** los dos móviles con el **mismo** build (ya trae el envío encendido); y
**exportar un `.krbk` en los dos** (el historial no tiene copia de seguridad de ninguna clase).
Usar contactos desechables si se puede.

1. - [ ] **Se anuncian y se reconocen.** Con los dos actualizados, esperar un ciclo de WAN y
     mirar el Diagnóstico: debe salir `↔ protocolo v3 anunciado a N contacto(s)` en cada uno, y
     **una sola vez** — si reaparece en cada arranque, la marca no está persistiendo. En el otro
     móvil debe aparecer `↔ …<peer> habla protocolo v3`.

     **Ojo con la versión**: desde el 11 sep 2026 se anuncia la **v3** (trae el relleno por
     tramos), no la v2. Un build anterior anunciaba `v2` y **sigue valiendo para el ratchet**,
     que tiene su propio mínimo (`RATCHET_MIN_PROTOCOL = 2`); lo único que no tendrá esa pareja
     es el relleno. O sea: ver `v2` en un móvil viejo **no es un fallo**, y como los dos móviles
     deben llevar el mismo build, aquí lo que toca ver es `v3`.

     **Media prueba hecha (11 sep 2026)**: en el TECNO, recién instalado, el Diagnóstico registra
     `03:01:57  ↔ protocolo v3 anunciado a 2 contacto(s)` **una sola vez**, con `DHT: conectado`,
     `relay: OK` y `wake activo`. Falta la otra mitad, que necesita el segundo móvil: que allí
     aparezca `↔ …<peer> habla protocolo v3`. Hasta entonces **ningún contacto real va relleno**,
     porque el relleno lo decide lo que anuncie el otro.
2. - [x] **Conversación normal.** ✅ **10 sep 2026**: texto en los dos sentidos, sin pérdidas,
     con los dos móviles en el build del día. Falta repetirlo con **foto, nota de voz y
     respuesta con cita**, que van por caminos distintos (envelope `I`, troceado y `Y`).
3. - [ ] **Reentrega del buzón.** Cerrar la app de B, enviarle 3–4 mensajes desde A, abrirla:
     tienen que llegar **todos y una sola vez**. Después, en dos ciclos seguidos de WAN, el
     Diagnóstico de B no debe volver a recoger los mismos sobres (si reaparecen es que no se
     están ack'eando).
4. - [ ] **Archivo grande cruzando un cambio de época.** ❌ **20 sep 2026: los archivos no
     llegaron** (reintento defectuoso, ver §18); repetir con el APK del 21 sep en los dos.
     A envía un archivo de ~2–4 MB (o un
     GIF) y B **responde con un mensaje mientras se está enviando**. El archivo debe llegar
     completo y abrirse. Es el caso que más partes toca a la vez: ráfaga de trozos, época
     girando a mitad y reensamblado en disco.
5. - [ ] **Pérdida de estado en un extremo.** En B: exportar `.krbk`, desinstalar, reinstalar e
     importar. Con el estado del ratchet perdido, B escribe a A: el mensaje **tiene que llegar**
     (arranca un linaje nuevo en la época 0, que A adopta por ser mayor). Y a la inversa: A
     escribe a B y B lo lee. Esto es lo que hace que una sesión rota nunca sea permanente, y
     es la propiedad que más conviene ver con los ojos.
     **Y lo que hay que mirar además** (lo destapó la prueba de propiedades, ver
     `DISENO-ratchet.md` §1.9): justo **antes** de que B escriba, que A le mande **dos**
     mensajes seguidos. Lo esperado con el reengache del 10 sep 2026: **el primero se pierde**
     (A escribe en el linaje viejo y B descarta lo menor) pero en el Diagnóstico de B debe salir
     `↔ reengache enviado a …`, y **el segundo mensaje de A tiene que llegar** sin que B haya
     escrito nada a mano. Si el segundo también se pierde, el reengache no está funcionando en
     el móvil real y eso sí es un fallo.
6. - [ ] **Los mensajes de antes se siguen leyendo.** Subir de una versión anterior (no
     reinstalar): el historial previo debe seguir legible y el Diagnóstico debe registrar
     `🗄 historial convertido: N mensaje(s)` una sola vez.
7. - [ ] **Llamada.** Una llamada de voz y una de vídeo entre los dos, para confirmar que la
     señalización (que viaja por el mismo camino) no se rompe. La clave por llamada **todavía
     no** va dentro del ratchet: eso es la fase 7.
8. - [ ] **Un contacto sin actualizar sigue funcionando.** Con un tercer móvil (o dejando uno
     sin actualizar), comprobar que la conversación con él sigue en v1 y que no se rompe nada:
     es el caso normal durante semanas.

9. - [ ] **Adjuntos cifrados en reposo** (fase 8, se puede probar ya, con el ratchet apagado):
     enviar una nota de voz y un GIF, y comprobar en el móvil emisor que
     `run-as chat.neto.krypta head -c 4 files/krypta_files/sent/<fichero>` dice `KFV1` y no
     `GIF8`/`ftyp`. Después: que la nota de voz **se reproduce** en su burbuja, que el GIF
     **se anima**, y que un archivo recibido se abre con otra app (deja una copia en claro en
     la caché a propósito). Los adjuntos que ya estaban en el móvil siguen en claro y tienen
     que seguir funcionando: eso ya está verificado en el TECNO con un GIF anterior.

10. - [ ] **Depósito ciego entre dos móviles** (encendido por contacto el 12 sep 2026,
     `BLIND_MIN_PROTOCOL = 2`). Con B cerrado, A le envía 2–3 mensajes; en el VPS,
     `ls` del directorio del buzón debe mostrar los sobres bajo un directorio de **etiqueta**
     (hex) y **no** bajo el PeerID de B; al abrir B, llegan todos (retira por las dos vías) y
     el Diagnóstico de A no muestra caída a v1. Repetir con un archivo troceado (varios sobres
     bajo la misma etiqueta) y con el contacto **bloqueado** en B (desde el versionCode 11, los
     sobres deben **quedarse** en el nodo: E-16). Si B tiene un build anterior al 10 sep, A debe seguir
     depositando por PeerID: eso lo cubre el punto 8.

11. - [ ] **Borrar y volver a añadir un contacto** (revisión del protocolo del 14 sep 2026, H-1).
     **Hace falta el build del 14 sep o posterior en los dos**: un build anterior ni lo pide ni
     responde.

     Pasos, con una conversación que ya vaya por ratchet:
     1. En B: ⋮ → Eliminar contacto, y volver a añadirlo por su PeerID.
     2. Esperar un ciclo WAN (o forzarlo cambiando de red).
     3. Mirar el Diagnóstico:
        - en A: `↔ anuncio repetido a …<B> (nos tenía como v0)`;
        - en B: `↔ …<A> habla protocolo v3` y `↔ primer sobre por ratchet a …<A>`.
     4. **Después**, A escribe a B: **tiene que llegar**.

     Con un build anterior esto fallaba siempre, en silencio: B descartaba todo lo de A con
     `⚠ mensaje ilegible … venía con cabecera de ratchet` seguido de
     `↔ sin reengache … no usa ratchet (v0)`. Lo que A escriba **entre** el borrado y esas líneas se
     pierde, y es lo esperado.

     El **punto 5** (pérdida de estado con importación de `.krbk`) recorre el mismo camino: tras
     importar deben salir las mismas líneas, y sin ellas el punto 5 no se puede dar por bueno.
12. - [ ] **Mensajes cruzados en ráfaga** (H-0). Está cubierto por tests; esto comprueba que no hay
     regresión en el móvil.

     Pasos:
     1. A manda a B un archivo de 2–4 MB.
     2. **Mientras sale**, B abre el chat (eso manda el acuse de lectura) y escribe dos mensajes.
     3. A escribe otro.

     Todo tiene que llegar, y en ninguno de los dos Diagnósticos debe aparecer
     `⚠ mensaje ilegible` ni `ya gastada`.

Si algo falla, el interruptor vuelve a `false` y la conversación sigue en v1 sin perder nada
—salvo lo que se hubiera enviado con ratchet y no se hubiera podido abrir—, que es justo por
lo que esta prueba va antes del encendido.

---

## 17. Señales de llamada repetidas (H-7) — **PENDIENTE**

Arreglado el 15 sep 2026 y cubierto por tests (`CallServiceTest`, siete; `ChatServiceTest`, dos);
detalle en [REVISION-protocolo-2026-09-14.md](REVISION-protocolo-2026-09-14.md) H-7. Una reproducción
maliciosa del nodo no se puede montar con dos móviles, así que esto comprueba sobre todo que **nada
legítimo se ha roto**, y que la fila de llamada perdida sale una vez. Hace falta el build del 15 sep o
posterior **en el móvil que recibe** (la regla es solo del receptor).

1. - [ ] **Llamada normal.** A llama a B: suena, B contesta, hay audio en los dos sentidos, A cuelga.
     Repetir con vídeo. Nada distinto de §9 y §11.
2. - [ ] **Rechazar no vuelve a sonar.** A llama, B rechaza. Durante los 2–3 minutos siguientes
     (incluido un ciclo WAN, que recoge el buzón) B **no** vuelve a sonar. Si en el Diagnóstico de B
     sale `📞 invite repetido de … ignorado`, es la regla nueva actuando (el invite llegó por dos
     caminos), no un fallo.
3. - [ ] **Colgar mientras suena deja una sola perdida.** A llama y cuelga antes de que B conteste. En
     el chat de B aparece **una** fila «📞 Llamada perdida», y una sola notificación.
4. - [ ] **Receptor sin red.** B en modo avión. A llama y cuelga. B vuelve a tener red y abre la app:
     **no** suena, y aparece **una** fila de llamada perdida, no dos.
5. - [ ] **Reloj adelantado.** En A, hora manual 15 minutos adelantada. A llama a B. **Esperado en B**:
     no suena, aparece la fila de llamada perdida y el Diagnóstico dice
     `📞 invite de … con el reloj 15 min adelantado: no timbra`. Con 2–3 minutos de adelanto **sí**
     tiene que sonar. Devolver A a la hora automática al terminar.

---

## 18. Envío de archivos tras el arreglo del reintento — **PARCIAL: con los dos en línea ✅ (3 oct 2026)**

Arreglado el 21 sep 2026 tras la prueba del 20 sep (arriba). Cuatro cambios, todos en
`ChatService`, sin cambio de formato:

- el emisor **guarda siempre una copia cifrada** del archivo (`krypta_files/sent/`), no solo de
  las notas de voz y los GIF; su burbuja pasa a decir «toca para abrir»;
- **reintentar reenvía el archivo entero** (meta + todos los trozos, mismo id) desde esa copia,
  tanto al tocar la burbuja como en la reconciliación de cada ciclo WAN. Sin copia (un archivo
  enviado con un build anterior) sale el aviso «vuelve a adjuntarlo» y no se manda nada;
- cada trozo tiene **4 intentos** (esperas de 2, 5 y 15 s) antes de dar el archivo por fallido;
- el receptor **descarta** un descriptor que llegue por la red (lo que mandaba el reintento
  viejo), en vez de pintar un archivo que no existe.

Cubierto por 5 tests nuevos de `ChatServiceTest`. **Hace falta el APK del 21 sep en los dos
móviles**: un build anterior en el emisor sigue mandando descriptores al reintentar.

1. - [x] **Archivo mediano con los dos en línea.** A manda un PDF de ~1–2 MB. B lo abre (tocar
     la burbuja → visor). En A la burbuja propia también se abre.
     ✅ **3 oct 2026** a medias, visto desde un solo lado: el TECNO mandó un PNG de 1,2 MB, su copia
     cifrada quedó en `sent/` y su burbuja dice «toca para abrir». Que el otro móvil lo abriera no
     se pudo comprobar desde el TECNO.
2. - [x] **Archivo de 6–8 MB con los dos en línea**, el caso que falló. ✅ **3 oct 2026**: un PDF
     de 6,5 MB y una foto de 3,8 MB, de la colaboradora al TECNO, ensamblados enteros (6 843 193 B
     de texto plano + 32 de `KFV1`) y abribles. No consta si hizo falta reintentar. Debe llegar y abrirse. Si
     A lo marca FALLIDO, tocarlo para reintentar: el Diagnóstico de A debe decir
     `↻ reenviando <nombre>` y después `→ archivo enviado … (N trozos)`, y B debe acabar con el
     archivo **abrible**. Una burbuja que no se abre en B es un fallo.
3. - [x] **Con B cerrado**, A manda uno de ~1 MB (cabe en el buzón). Al abrir B, llega y se abre.
     ✅ **12 oct 2026**, más grande de lo pedido: un PDF de 4,5 MB de la colaboradora al TECNO llegó
     **por el buzón**. El Diagnóstico registra `08:37:12 buzón: 102 mensaje(s) recogido(s)`, que son
     los 96 trozos de 48 KiB del PDF (4 674 201 B de contenido) más su meta y el resto de esa tanda.
     En disco quedó entero y cifrado (`KFV1`, 4 674 233 B), `staging/` vacío, y la burbuja dice «toca
     para abrir». No consta si el TECNO estaba con la app cerrada o solo sin conexión directa.
4. - [ ] **Reintento automático.** A en modo avión manda un archivo (queda FALLIDO), quita el modo
     avión y **no toca nada**: en uno o dos ciclos WAN debe salir solo y llegar a B.
5. - [x] **Nada de burbujas vacías.** ✅ **3 oct 2026**: las tres burbujas nuevas dicen «toca para
     abrir»; solo las del 20 sep siguen sin abrirse, como estaba previsto. En B no debe aparecer ninguna burbuja de archivo sin «toca
     para abrir» (salvo las viejas del 20 sep, que siguen ahí: se quitan vaciando el chat).
6. - [x] ✅ **3 oct 2026**: `staging/` vacío en el TECNO, también sin los restos del 20 sep. Tras la prueba, en B: `run-as chat.neto.krypta ls files/krypta_files/staging` no debe
     guardar restos de estos archivos (los del 20 sep se barren solos a las 24 h cuando llegue
     otro archivo).

## 19. Protocolo v4 y endurecimiento de la auditoría interna — **PENDIENTE**

Del 11 oct 2026 ([AUDITORIA-interna-2026-10-11.md](AUDITORIA-interna-2026-10-11.md)). El protocolo
v4 cambia las derivaciones del ratchet (W-15, W-16): la raíz ya no lleva a las cadenas, y la época 0
va atada a la propuesta del emisor. Se activa por pareja cuando los dos anuncian v4. Cubierto en la
JVM (`RatchetCompromisoTest`, y `RatchetPropertyTest` con v4 y con la transición v3→v4), pero
**nunca ha cruzado entre dos móviles**. Los pasos 1 a 3 son el mínimo antes de dar el v4 por bueno.

   **Del 12 oct 2026, comprobado en el TECNO**: el TECNO mandó un PNG de 1,2 MB (llegó el acuse
   «leído»), una imagen, un PDF de 49 KB y una nota de voz de 111 KB, y la colaboradora respondió
   con texto, una imagen y el PDF de 4,5 MB del paso 3. Es decir, conversación de ida y vuelta por
   ratchet con relleno entre dos móviles con el build del 11 oct. No hubo ninguna fila «sesión
   reiniciada», que es lo esperado sin reinstalaciones.

1. - [ ] **v3↔v4.** Con B en un build anterior al 11 oct (v3) y A en el nuevo, una conversación de
     ida y vuelta, una foto y un archivo de ~1 MB. Todo debe llegar. En A, «Verificar identidad»
     debe decir «Clave que cambia (ratchet por épocas) y tamaño relleno.».
2. - [x] **Paso a v4.** ✅ **12 oct 2026**: tras actualizar la colaboradora, el TECNO la tiene
     apuntada como v4 y la conversación siguió sin borrar nada. No se vieron las líneas del
     Diagnóstico porque, con solo 30, ya habían salido; desde el 12 oct guarda 150 y las enseña
     todas. Actualizar B. En el Diagnóstico de los dos debe salir
     `↔ protocolo v4 anunciado a … contacto(s)` y, del otro, `↔ … habla protocolo v4` (o
     `escribe por ratchet: se apunta v4`). Seguir la misma conversación sin borrar nada: los
     mensajes de antes y de después deben llegar.
3. - [ ] **v4↔v4 bajo presión**: un archivo de 6–8 MB (cientos de trozos en una ráfaga, el caso de
     W-15), con B cerrado a mitad para que una parte vaya por el buzón. Debe ensamblarse entero.
     🟡 **12 oct 2026, a medias**: el PDF de 4,5 MB de §18.3 (96 trozos, todos por el buzón) se
     ensambló entero en el TECNO. Los dos móviles tenían, o debían tener, el APK del 11 oct con el
     v4 (`207d6341…`, el mismo que el TECNO). **La pareja va por v4**: el mismo día, con el diálogo
     «Verificar identidad» ampliado para enseñar la versión del contacto, el TECNO dice «Su app
     anuncia el protocolo v4». Falta el tamaño pedido (6–8 MB) y cerrar B a mitad.
     ✅ **18 oct 2026, con el build del 12 oct**: un PDF de 6,5 MB (en disco ocupa 6,8 MB, ya
     cifrado) y un MP3 de 6,1 MB se ensamblaron enteros en el TECNO, y además otro MP3 de 3,9 MB.
     Todo llegó por el buzón: el receptor estaba en segundo plano (§13), que cubre de sobra lo de
     «B cerrado a mitad», porque ningún trozo fue por la vía directa. El MP3 de 6,1 MB entró en
     varias recogidas, no de una vez. `staging/` quedó vacío. Dos veces la recogida del latido no
     respondió en 20 s (`buzón (latido): sin respuesta en 20s`) con lotes de 152 y 166 sobres,
     pero la otra recogida los trajo en el mismo segundo y no se perdió nada.
4. - [ ] **Llamada** entre los dos con el build nuevo: debe conectar y oírse. Repetirla con B todavía
     en v3 (paso 1): debe conectar igual, por la clave negociada.
     🟡 **18 oct 2026**: el TECNO llamó, conectó en 10 s y colgaron normalmente a los 5 min
     (`llamada terminada: finalizada`). Por la duración, se oía, pero eso no consta en el registro:
     **falta que el autor lo confirme**. La llamada que hizo la colaboradora antes, con el TECNO en
     segundo plano, no sonó: llegó como perdida al abrir la app (§13). Falta el caso con B en v3.
5. - [ ] **Reinstalar B** (con `.krbk`) y escribirse: la conversación debe reengancharse sola, y
     en el chat de A debe salir la fila «La sesión con este contacto se ha reiniciado».
6. - [ ] **W-6 con el relevo**: reinstalar B con la **hora automática apagada y el reloj una hora
     atrasado**, importar el `.krbk` y que A escriba dos mensajes. El primero puede perderse; el
     segundo tiene que llegar. En el Diagnóstico de B debe salir `↔ relevo con …` y en el de A el
     aviso de sesión reiniciada. Después, volver a la hora automática.

---

## 20. Arreglos de la auditoría del 12 oct 2026 — **PENDIENTE**

Del 12 oct 2026 ([AUDITORIA-2026-10-12.md](AUDITORIA-2026-10-12.md)). Todo está cubierto en la JVM
(y el acuse directo con tests Go entre dos nodos de verdad), y el build arranca en el TECNO con sus
datos. Lo que falta es verlo entre dos móviles. **Los dos necesitan el build del 12 oct** (APK arm64
de depuración `22bdc8d8…8c30`, el de `~/Desktop/krypta-arm64-debug.apk`) salvo en el paso 2, que
prueba justo la convivencia.

1. - [ ] **Acuse de la entrega directa (O-7).** Con los dos en línea, mandar un texto: debe salir
     `→ enviado a …` en el emisor y `← mensaje de …` en el receptor, y **ninguna** línea
     `entrante directo sin persistir`. Después, con el receptor en el chat, cortarle la red un
     instante mientras el otro escribe: lo que no llegue a guardarse tiene que acabar llegando por
     el buzón (`→ buzón para …`), sin duplicados ni avisos dobles.
     🟡 **18 oct 2026, primera mitad ✅**: `→ enviado a …f47d1JYR` a las 07:03:22, 08:19:09 y
     08:22:08, y `← mensaje de …f47d1JYR` por la vía directa a las 08:11:23 y 08:11:46, sin
     ninguna línea `entrante directo sin persistir` en las 150 del Diagnóstico. Falta el corte de
     red con el chat abierto.
2. - [ ] **Convivencia con un build anterior (O-7).** Con B en el build del 11 oct (solo habla
     `/krypta/msg/1.0.0`) y A en el nuevo, escribirse en los dos sentidos por la vía directa. Todo
     debe llegar: A negocia 1.0.0 con B y da el mensaje por enviado al escribirlo, como antes.
3. - [ ] **Acuses de lectura (O-2).** En un chat con muchos mensajes recibidos, abrirlo: los ✓✓ del
     otro lado deben ponerse en «leído». Cerrar y volver a abrir Krypta (o forzar su cierre) y abrir
     el mismo chat: **no** debe salir otro acuse (en el Diagnóstico del otro, ningún mensaje nuevo
     marcado como leído).
     🟡 **18 oct 2026, primera mitad ✅**: en el TECNO, los cuatro mensajes propios de la mañana
     (el texto de las 07:03, la nota de voz de las 08:11, «ok» y «Bien») están en «leído». Que la
     nota de voz esté en «leído» quiere decir que se ensambló al otro lado, porque la burbuja del
     receptor no nace hasta tener todos los trozos. Falta la segunda mitad (reabrir y que no salga
     otro acuse): eso se ve en el Diagnóstico del otro móvil.
4. - [ ] **Contenido de los avisos (O-4).** En Ajustes → Contenido de los avisos, probar los tres
     modos con un mensaje real y el móvil bloqueado: *Todo* (nombre y texto, según el ajuste de
     pantalla de bloqueo del sistema), *Solo nombre* (nombre y «Mensaje nuevo»/«N mensajes
     nuevos») y *Nada* («Krypta · Mensaje nuevo», un solo aviso aunque escriban dos contactos).
     Con el **bloqueo de la app** activado y *Todo* elegido, el texto no debe salir.
5. - [ ] **Ventana del chat (O-9).** En un chat de más de 100 mensajes, subir hasta arriba: deben
     cargarse los anteriores sin saltar la posición. Tocar la cita de un mensaje antiguo que no esté
     cargado: debe cargar hasta él, saltar y resaltarlo. Un mensaje nuevo con el chat abierto lo
     tiene que bajar al final y marcarse como leído.
6. - [ ] **Arranque (O-8).** Con la base ya cifrada: abrir Krypta en frío varias veces y desde una
     notificación; debe abrir sin pausa y con los datos. (Comprobado el 12 oct 2026 en el TECNO:
     arranca, lista las conversaciones con sus vistas previas y dice «conectado».)
7. - [ ] **Retirada en serie y horas (18 oct 2026).** Con el build del 18 oct en el receptor (APK
     arm64 de depuración `72aa5bdf…f24d`, en `~/Desktop/krypta-arm64-debug.apk`): que
     el otro mande un archivo de varios MB con el receptor en segundo plano, y abrir Krypta. En el
     Diagnóstico, cada `buzón: N mensaje(s) recogido(s)` debe salir **una vez**, no dos con la misma
     N a la vez. La burbuja del archivo debe llevar la hora en que se mandó, no la de abrir la app,
     y una llamada que no sonó debe quedar como perdida a la hora en que llamaron, en su sitio
     entre los mensajes.

---

## 21. Arreglos de la auditoría del 14 dic 2026 — **PENDIENTE**

Lo que los tests de JVM y de Go no pueden ver de D-1, D-2, D-3 y D-7
([AUDITORIA-2026-12-14.md](AUDITORIA-2026-12-14.md)). Los pasos 1 a 3 se hacen con un solo móvil.

1. - [ ] **Latido sembrado** (D-2): con el build nuevo y la app en segundo plano, a los 10 min,
     `dumpsys activity broadcasts history | grep -A2 HeartbeatReceiver` y
     `dumpsys alarm | grep -o "u0a<uid>:[0-9]*"`. Debe haber siempre **1** pendiente. Si en el
     Diagnóstico aparece «latido: estaba vencido, se vuelve a programar», es que la alarma se
     perdió o la retuvo el sistema más de 15 min: apuntar cuándo.
2. - [ ] **Latido con un buzón grande** (D-1): que el otro móvil deposite unos 150 sobres con este
     apagado o sin red, devolverle la red con la app en segundo plano y leer el Diagnóstico. Ya no
     debe salir `buzón (latido): sin respuesta en 20s`. Si el lote no cabe en el plazo, debe
     salir `buzón: N mensaje(s) recogido(s)` en varias tandas y no perderse nada.
3. - [ ] **Mensaje directo con el receptor colgado** (D-1): poco práctico de forzar en vivo. Basta
     con comprobar en el Diagnóstico que no hay pasos «sin respuesta» en un día normal de uso.
4. - [ ] **Nodo** (D-7), después de desplegar: `check-nodes.sh` en verde en los dos VPS y el
     buzón funcionando con un móvil en 1.7.1, que no tiene los plazos nuevos. **(14 dic)**
     Desplegado en los dos VPS y `check-nodes.sh` en verde en los cuatro accesos; falta la mitad
     del móvil en 1.7.1.
5. - [ ] **Encender y apagar el vídeo deprisa** (`CallViewModel`, 11c), en una llamada de voz
     activa entre los dos móviles:
     - pulsar 🎥 y, antes de que salga la imagen propia en el PiP, volver a pulsarlo. El otro
       móvil **no debe** recibir imagen, y en el Diagnóstico de este debe quedar «vídeo
       activado» seguido de «vídeo apagado» (o ninguno de los dos);
     - pulsar 🎥, apagar y volver a encender deprisa. Debe acabar con el PiP mostrando la
       cámara y el otro recibiéndola, sin el aviso «No se pudo encender la cámara».
6. - [ ] **Fotos decodificadas fuera del hilo principal** (§5, tarea 12): en un chat con 20 fotos
     o más y algún GIF:
     - al abrirlo, cada foto ocupa su hueco desde el primer fotograma (un rectángulo tenue del
       mismo tamaño) y la lista **no salta** cuando la foto aparece;
     - al desplazarse arriba y abajo deprisa no hay tirones, y al volver sobre una foto ya vista
       sale directamente, sin hueco;
     - una foto rota sigue mostrando «📷 [imagen no disponible]» y un GIF ilegible, la burbuja
       de archivo.
     **(14 dic)** El TECNO no tenía contactos: queda sin comprobar en vivo.

## 22. Visor de fotos a pantalla completa — **PENDIENTE**

Se hace con un solo móvil si el chat ya tiene fotos (propias o recibidas) y algún GIF.

1. - [ ] **Abrir**: tocar una foto la abre a pantalla completa sobre fondo negro, con el nombre
     (o «Tú») y la fecha arriba. Un GIF se abre animado; mientras carga se ve el indicador de
     carga y no «No se pudo abrir la imagen» (hasta la 1.9 salía ese aviso un momento).
2. - [ ] **Ampliar**: pellizcar amplía hasta 5×; doble toque amplía en el punto tocado y otro
     doble toque vuelve al tamaño normal. Ampliada, arrastrar la recorre y **no deja ver fondo
     negro** más allá de los bordes de la foto (en un GIF puede quedar algo de margen).
3. - [ ] **Cerrar**: atrás, la flecha de arriba, y arrastrar la foto sin ampliar hacia arriba o
     abajo más de un quinto de la pantalla (el fondo se aclara al arrastrar; si se suelta antes,
     vuelve a su sitio). Un toque quieto oculta/muestra la barra de arriba.
4. - [ ] **Responder desde el visor**: la flecha ↩ cierra el visor y deja la cita «📷 Foto» encima
     del cuadro de escribir. Con el contacto bloqueado la flecha no aparece.
5. - [ ] **Sin romper lo de antes**: mantener pulsada una foto sigue abriendo la píldora de
     responder; deslizarla a la derecha sigue respondiendo; tocar una foto propia **fallida**
     reintenta en vez de abrir el visor.
6. - [ ] **Captura bloqueada**: con el visor abierto, la captura del sistema sale en negro (hereda
     el `FLAG_SECURE` del chat).
7. - [ ] **Guardar en galería** (26 dic): el icono de descarga avisa la primera vez de que la copia
     queda sin cifrar; al aceptar, la foto aparece en Galería › Krypta, y la siguiente se guarda sin
     preguntar. Con un GIF, la copia se anima en la galería. Con un QR de pago recibido, la app del
     banco lo lee desde la galería. ⋮ → Capturar pantalla avisa también su primera vez, por separado.

## 23. Llamadas tras E-19 y E-20 — **PENDIENTE**

Arreglado el 23 dic 2026 y cubierto por tests (`CallServiceTest`, trece; Go `media_deadline_test.go`);
detalle en [AUDITORIA-2026-12-18.md](AUDITORIA-2026-12-18.md) §4. Hacen falta dos móviles, los dos con
el build nuevo salvo en el paso 6.

1. - [ ] **Nada se ha roto.** Llamada de voz en los dos sentidos, con vídeo encendido y apagado un par de
     veces, y colgar desde cada lado. El otro pasa a «finalizada» enseguida.
2. - [ ] **Nadie contesta** (el fallo que no estaba en la auditoría). A llama y nadie toca nada hasta que
     se cumplen los 45 s. A muestra «sin respuesta»; en B deja de sonar y queda **una** fila «📞 Llamada
     perdida» con **una** notificación. Antes podía no quedar ninguna.
3. - [ ] **Quien llama se queda sin red.** A llama y, con B sonando, A pasa a modo avión. A los 45 s B deja
     de sonar y queda la perdida.
4. - [ ] **Colgar mientras conecta.** B contesta y cuelga enseguida, antes de oírse. A sale de «conectando»
     en un par de segundos, y el indicador verde del micrófono de Android se apaga en los dos.
5. - [ ] **Vídeo tras un atasco.** Con vídeo en marcha, llevar un móvil a una zona de mala cobertura uno o
     dos minutos y volver. La imagen recupera la fluidez, no se queda a un fotograma cada pocos segundos.
6. - [ ] **Con la 1.8 de Play en un lado.** Repetir el paso 1. Al colgar desde el build nuevo, la 1.8 debe
     acabar la llamada igual (ahora el stream se corta con *reset*). Este paso y el 1 comprueban también
     el cambio de cifrado de los medios (E-21): el formato es el mismo, así que se tiene que oír y ver.
7. - [ ] **Dos llamadas seguidas** (E-21), sin cerrar la app entre una y otra, y la segunda en el otro
     sentido. Se oyen las dos: la clave de la primera se tira al colgar y la segunda estrena la suya.

## 24. El anuncio de versión se repite hasta confirmarse (E-13) — **PENDIENTE**

Arreglado el 23 dic 2026 y cubierto por tests; detalle en
[AUDITORIA-2026-12-18.md](AUDITORIA-2026-12-18.md) §4. Hacen falta dos móviles. Se mira en
Ajustes → Diagnóstico.

1. - [ ] **Actualizar uno solo.** A pasa al build nuevo y B sigue en la 1.8 de Play. Tras el primer ciclo,
     A muestra «↔ protocolo v4 anunciado a N contacto(s)». Se escriben en los dos sentidos: todo llega.
     Pasadas unas horas, A **no** ha vuelto a anunciarse a B (el mensaje de B ya lo confirmó).
2. - [ ] **Los dos con el build nuevo**, sin escribirse. En uno de los dos aparece «↔ anuncio de …
     confirmado», y después ninguno vuelve a anunciarse.
3. - [ ] **Borrar y volver a añadir.** B borra a A y lo añade otra vez. En unos minutos el diálogo de
     verificación de B vuelve a decir que la conversación va por el ratchet, y los mensajes llegan en los
     dos sentidos.

## 25. Mensajes que se quedaban en «enviando…» — **PENDIENTE (basta un móvil)**

Arreglado el 23 dic 2026 y cubierto por tests; detalle en
[AUDITORIA-2026-12-18.md](AUDITORIA-2026-12-18.md) §4, al final de E-13.

1. - [ ] **Proceso muerto a mitad.** Con un contacto desconectado, enviar un texto y, mientras pone
     «enviando…», forzar la detención de Krypta. Al abrirla otra vez pasa a «enviado» en el primer
     ciclo (unos segundos con conexión), y el Diagnóstico dice «se quedaron a medio enviar».
2. - [ ] **Lo mismo en modo avión.** Al reabrir pone «No enviado · toca para reintentar». Al quitar el
     modo avión sale solo.
3. - [ ] **Con un archivo** de varios MB, igual que en 1: sale entero y el otro lo abre, una sola vez.
4. - [ ] **Los que ya estaban atascados** antes de actualizar: los de las últimas 24 h salen solos; los más
     viejos quedan en «No enviado» y se pueden tocar.

## 26. Cambios de sesión sin perder mensajes (E-7) — **PENDIENTE**

Arreglado el 23 dic 2026 y cubierto por tests; detalle en
[AUDITORIA-2026-12-18.md](AUDITORIA-2026-12-18.md) §4. Hacen falta dos móviles, los dos con el build
nuevo. Con el build de pruebas (`-PidPrueba`), que no toca la identidad de la app de Play.

1. - [ ] **Actualizar encima.** Con una conversación empezada en el build anterior, instalar el nuevo y
     escribirse en los dos sentidos: todo llega y **no** sale «La sesión con este contacto se ha
     reiniciado» (el estado guardado se lee, no se empieza de cero).
2. - [ ] **Reloj adelantado.** En B, quitar la hora automática, adelantar 2 horas, borrar a A y volver a
     añadirlo. A escribe un mensaje cada 2 min durante unos 10. Los primeros pueden perderse; los
     últimos llegan sin tocar nada más, y el Diagnóstico de B dice «↔ relevo con …». Devolver la hora
     automática y comprobar que siguen escribiéndose.
3. - [ ] **Reloj atrasado.** Lo mismo, atrasando 2 horas: se pierde como mucho el primero.

## 27. Mensajes que llegan tarde y borrar a mitad (E-8, E-10) — **PENDIENTE**

Arreglado el 23 dic 2026 y cubierto por tests; detalle en
[AUDITORIA-2026-12-18.md](AUDITORIA-2026-12-18.md) §4. El primero y el tercero necesitan dos móviles con
el build nuevo; el segundo, uno que reciba y cualquiera que escriba.

1. - [ ] **Actualizar encima.** Con una conversación empezada en el build anterior, instalar el nuevo y
     escribirse en los dos sentidos: todo llega y no sale el aviso de sesión reiniciada. Vale hacerlo a
     la vez que §26.1.
2. - [ ] **Borrar mientras llega.** Mientras el otro manda un archivo de varios MB, borrar su contacto.
     No reaparece ningún chat ni notificación suya, tampoco tras cerrar y abrir la app. Al volver a
     añadirlo, el chat está vacío y los mensajes nuevos van en los dos sentidos.
3. - [ ] **Llamar y contestar.** Una llamada entrante suena una vez y se contesta como siempre (la señal
     sale ahora después de guardar el sobre).

## 28. Archivos con nombres internos (E-11) — **PENDIENTE**

Arreglado el 23 dic 2026 y cubierto por tests en la JVM; detalle en
[AUDITORIA-2026-12-18.md](AUDITORIA-2026-12-18.md) §4. Dos móviles, el que recibe con el build nuevo.

1. - [ ] **Actualizar encima.** Con fotos, notas de voz y un PDF recibidos y enviados en el build
     anterior, instalar el nuevo: todo se sigue viendo, oyendo y abriendo.
2. - [ ] **Recibir y abrir.** Un PDF, una nota de voz y un GIF llegan y se abren. El PDF aparece en la otra
     app con su nombre de verdad, no con el interno.
3. - [ ] **Nombre muy largo.** Mandar un archivo cuyo nombre pase de 230 caracteres: llega, se abre y
     conserva la extensión.
4. - [ ] **Actualizar a mitad.** Cerrar la app que recibe a mitad de un archivo de varios MB, instalar el
     build nuevo y abrirla: el archivo se completa.
5. - [ ] **Vaciar un chat** con adjuntos de antes y de después: los de los otros chats siguen ahí. Con un
     build de depuración, `run-as <paquete> ls files/krypta_files/received` ya no lista los de ese chat.

## 29. Acuses, anuncios y mensajes repetidos (E-14) — **PENDIENTE**

Arreglado el 23 dic 2026 y cubierto por tests en la JVM; detalle en
[AUDITORIA-2026-12-18.md](AUDITORIA-2026-12-18.md) §4. Dos móviles, **uno con la versión de Play (1.8) y
otro con el build nuevo**: es la única forma de ver que el relleno no molesta a un cliente anterior.

1. - [ ] **Acuses, en los dos sentidos.** Mandar 1 mensaje y luego 10 seguidos con el otro chat cerrado, y
     abrirlo: los once pasan a leído (✓✓). Repetir al revés.
2. - [ ] **Se reconocen.** Añadirse de nuevo entre los dos: en el Diagnóstico de cada uno sale «habla
     protocolo v4», y no aparece ninguna burbuja rara en el chat.
3. - [ ] **Archivo vacío.** Adjuntar un archivo de 0 B: sale «El archivo está vacío» y no queda burbuja.
4. - [ ] **Texto enorme sin conexión.** Con el otro móvil apagado, mandar un texto de unos 65.000
     caracteres sin tildes ni emojis: queda como enviado, y llega al encenderlo.

## 30. Arranque, avisos y rendezvous (E-18) — **PENDIENTE**

Arreglado el 23 dic 2026 y cubierto por tests; detalle en
[AUDITORIA-2026-12-18.md](AUDITORIA-2026-12-18.md) §4. Dos móviles, el que recibe con el build nuevo.

1. - [ ] **Llamada mientras llega un archivo.** A manda a B un archivo de varios MB que vaya por el buzón (B
     en modo avión al enviarlo). B quita el modo avión y, mientras baja, A lo llama: suena en unos
     segundos, no al terminar la descarga.
2. - [ ] **Encender la WAN sin reiniciar.** En B, vaciar «Nodos WAN» y Aplicar; cerrar la app y abrirla;
     volver a poner los nodos y Aplicar. Sin reiniciar, A (en otra red) lo encuentra («rendezvous: ✓») y un
     mensaje llega en los dos sentidos.
3. - [ ] **Varios contactos apagados.** Con cuatro o más contactos que se hayan conectado hoy y estén
     apagados, el Diagnóstico de B acaba diciendo «rendezvous: ✓ encontrado» para uno que sí esté en línea,
     en unos pocos ciclos.

## 31. Acuse de lectura al cerrar la app — **PENDIENTE**

Arreglado el 23 dic 2026 (después de la 1.9, que todavía lo tiene) y cubierto por dos tests en la JVM.
Dos móviles, el que lee (B) con el build nuevo.

1. - [ ] **Cerrar justo al leer.** A manda 3 mensajes a B y se queda en modo avión. B abre el chat y, en
     cuanto se ven, cierra la app quitándola de recientes. Esperar un minuto, quitar el modo avión de A **sin
     volver a abrir la app en B**: los tres pasan a leído (✓✓ en color). Si el sistema de B mata el proceso
     al quitarla de recientes, la prueba no vale: el acuse pendiente vive en memoria.

## 10. DCUtR directo en celular (gate de NAT) — **BLOQUEADO por hardware**
Requiere **2 SIMs de operadoras distintas** (CGNAT real). Medir si la conexión sube a
directa (DCUtR) o se queda en relay.

1. - [ ] Con ambos móviles en datos móviles (operadoras distintas), enviar mensajes y revisar
     el diagnóstico: ¿aparece conexión directa o todo va por relay/buzón?
2. - [ ] Medir latencia directa vs. relay.

---

## Verificado en 1 móvil (no requiere el segundo)
- **Guardar en galería y su aviso (26 dic)**: en un emulador (Android 15, x86_64) contra un nodo local, no
  en el TECNO. En la foto y en la captura: cancelar no guarda nada y vuelve a avisar, aceptar guarda y la
  segunda vez no pregunta. El aviso sale por encima del visor y no aparece en la captura, y `screencap`
  sigue negro con el visor abierto. `SaveToGalleryTest` comprueba en `MediaStore` que se guardan los bytes
  originales (JPEG y GIF) y que lo que no es una imagen, o mide demasiado, no deja nada. Falta con una
  foto recibida de verdad y la app de un banco: §22.7.
- **Límite de tamaño de las imágenes recibidas (24 dic)**: en un emulador (Android 15, x86_64), no en el
  TECNO. `ReceivedImageLimitTest` pinta la burbuja real: sin el arreglo, un PNG de 12000×12000 (17 KB)
  lanza `Canvas: trying to draw too large bitmap`; con él sale «imagen no disponible». Una foto de
  1280×960 y un GIF de 320×240 se siguen pintando. No se ha enviado una imagen así entre dos móviles.
- **Build de H-7 (15 sep)**: instalado en el TECNO con `:app:installDebug`, sin tocar datos. Arranca en
  frío y dice «conectado». Las llamadas no se pueden ejercitar con un solo móvil: van a §17.
- **Ayuda sobre W-6 (15 sep)**: en el TECNO, Ayuda → «Problemas frecuentes» muestra «Importé mi copia
  de seguridad y no me llegan los mensajes de un contacto», se despliega con su respuesta, y la de
  «¿Puedo recuperar mi cuenta…?» pide la hora automática antes de importar. El efecto en sí (restaurar
  con el reloj atrasado) no se ha reproducido en vivo: lo fija `RatchetTest`.
- **Build de la revisión del protocolo (14 sep)**: instalado en el TECNO sobre la base real con
  `adb install -r`, sin tocar datos. Arranca, pinta las conversaciones con su vista previa
  descifrada y dice «conectado»; **el autor confirmó la verificación en el móvil** el mismo día.
  Después se reinstaló el APK compilado **desde un clon limpio de la etiqueta
  `revision-externa-1`** (sha256 `a30ab852…76ea`, el de su release): arranca en 3,7 s y pinta lo
  mismo, con «conectado».
  Más tarde ese día se instaló el APK compilado desde un clon del commit `8d02875`, el primero con
  **AAR reproducible** (sha256 `c2e3f5fc…c463`). La instalación fue correcta, el proceso seguía vivo
  y el servicio en primer plano estaba en marcha, lo que indica que la librería nativa cargó. El
  móvil estaba bloqueado y no se pudo ver la pantalla: **falta abrirlo y comprobar que dice
  «conectado»**.
  Lo que necesita el segundo móvil sigue pendiente en §16.11 (volver a añadir un contacto) y
  §16.12 (ráfagas cruzadas).
- **Bloquear contacto (6 sep)**: en el TECNO, con un contacto de usar y tirar (creado con el
  PeerID del nodo de São Paulo, borrado al terminar; los dos contactos reales no se tocaron).
  La **pulsación larga** en la lista ofrece "Vaciar chat / Bloquear / Eliminar contacto" y el
  bloqueo se aplica sin confirmación (es reversible). Tras bloquear: 🚫 en rojo junto al
  nombre de la lista; dentro del chat, la barra de escribir se sustituye por "Has bloqueado a
  X. No recibirás sus mensajes ni sus llamadas." con **Desbloquear**, y el botón de llamar
  pasa a estar deshabilitado con `content-desc` "Contacto bloqueado" (leído con `uiautomator
  dump`, porque `screencap` sale negro en el chat). ⋮ → **Desbloquear** devuelve la barra de
  entrada, el clip, el micro y el botón de llamar. **Migración v4→v5 en el móvil real**:
  `PRAGMA user_version` = 5 y los dos contactos reales siguen ahí con su `verified` intacto y
  `blocked = 0`.
  - [ ] **Pendiente con 2 móviles**: §15 (que el bloqueado no se entere: sus envíos le quedan
    en ✓, sin ✓✓; que a este lado no llegue nada ni suene; que los sobres del buzón se
    ack'een en vez de reentregarse; y que el bloqueo sobreviva a un `.krbk`).
- **Responder citando (3 sep)**: en el TECNO, con un contacto de usar y tirar. **Mantener
  pulsada** una burbuja abre la píldora con "Responder a este mensaje" + "Copiar mensaje";
  **deslizarla a la derecha** abre directamente la barra de cita (autor + resumen + ✕ sobre el
  campo de escribir). La ✕ y el botón **atrás** la descartan sin salir del chat. Enviada la
  respuesta, la burbuja se pinta con la cita dentro ("Tú" / texto citado) encima del texto
  nuevo (comprobado con la captura propia de ⋮, porque `screencap` sale negro en el chat).
  - [ ] **Pendiente con 2 móviles**: (a) que el receptor vea la cita resuelta con **su** copia
    del mensaje citado (aquí ambos extremos eran el mismo móvil); (b) responder **con** una
    foto y **con** una nota de voz y comprobar que la cita sobrevive al troceado/reensamblado
    (la cita viaja en la meta, no en los trozos); (c) responder a un mensaje que el receptor
    ya **vació** de su chat → debe salir "Mensaje no disponible", no un hueco ni un fallo;
    (d) responder con el receptor **desconectado** (entrega por buzón) y ver la cita al abrir;
    (e) tocar la cita en el móvil receptor debe saltar al mensaje original y destellarlo.
- **Avisos, auditoría del 13 ago**: `KryptaNotificationsTest` (instrumentado, 4/4 en el
  TECNO/Android 15) cubre la acumulación por contacto (MessagingStyle), que cancelar un
  contacto no toca al otro, que `cancelAllMessages` barre el canal **sin** tirar el permanente
  del servicio, y que el sistema **acepta** la notificación de llamada con `CallStyle` +
  full-screen intent (es donde el sistema rechaza en caliente, no en el build).
  `USE_FULL_SCREEN_INTENT` sale `granted=true` en `dumpsys package`. En vivo: tres "Probar
  aviso" seguidos dan **una** notificación de conversación acumulada; ir a inicio y volver a
  abrir la app deja la bandeja limpia de mensajes con el "Conectado —" del servicio intacto
  (comprobado con `dumpsys notification` y captura del panel).
- **Bloqueo de capturas (13 ago)**: con `FLAG_SECURE`, `adb shell screencap` de la app sale
  **totalmente en negro** (solo se ven las barras del sistema, que no son de Krypta), y
  ⋮ → "Capturar pantalla" dentro del chat genera un PNG correcto con toda la UI en
  `Pictures/Krypta` (el menú desplegable no aparece: se esperan dos fotogramas). Queda por
  comprobar a mano en el móvil, sin adb: el gesto nativo de captura (debe salir el aviso del
  sistema), un grabador de pantalla (debe grabar negro) y la miniatura de recientes (vacía).
  **Acotado al chat (21 ago)**: el flag ya no se pone en `MainActivity`, sino al entrar en la
  pantalla de chat y se quita al salir. Pendiente de comprobar en el móvil: (a) `adb shell
  screencap` **con un chat abierto** sale negro; (b) el mismo comando en la **lista de chats,
  ajustes y ayuda** sale con la UI normal; (c) entrar y salir del chat varias veces mantiene
  ese comportamiento (el flag se pone/quita, no se queda pegado); (d) al ir a "recientes"
  desde un chat la miniatura sale vacía, y desde la lista sale normal; (e) ⋮ → "Capturar
  pantalla" sigue guardando el PNG correcto.
- **Contenido del teclado (13 ago)**: en el TECNO, con un contacto de usar y tirar, las
  pestañas **GIF y stickers** de Gboard ya abren (antes: "la app no admite insertar aquí"); un
  sticker con fondo transparente se pinta **sobre el teal de la burbuja**, no sobre un cuadro
  negro (arreglo de `WEBP_LOSSY` en `ImageCodec`). Un **GIF de Tenor se envía troceado**
  (diagnóstico: "→ archivo enviado … (2 trozos)") y la burbuja **se anima**: dos capturas con
  un segundo de diferencia muestran fotogramas distintos. La vista previa de la lista dice
  "🎞 GIF". Las dos entradas nuevas de la ayuda (el aviso fijo del servicio y el contenido del
  teclado) se leen en pantalla.
  - [ ] **Pendiente con 2 móviles**: que el GIF llegue **animado al receptor** (aquí solo se
    comprobó la burbuja propia, que usa la copia local; la del receptor la reensambla
    `DiskFileStore`). Probar también con el receptor **desconectado** (entrega por buzón: 4 MB
    es el tope precisamente para caber en su cupo de 5 MiB).
- **Preparación para Play (23 jul)**: AAR regenerado con alineación de **16 KB**
  (`-extldflags=-Wl,-z,max-page-size=16384`; las 4 ABIs a `0x4000`, `zipalign -c -P 16` OK) y
  **copia automática de Google desactivada** (`allowBackup="false"`; `dumpsys package` ya no
  lista `ALLOW_BACKUP`). Con el AAR nuevo instalado en el TECNO: la app arranca, el estado es
  **"conectado"** (DHT), los contactos siguen y las vistas previas descifran. AAB de release
  firmado regenerado (~82 MB) y verificado por dentro. Checklist completo del lanzamiento en
  [PLAY-STORE.md](PLAY-STORE.md).
- **No puedes añadirte a ti mismo (23 jul)**: `ChatService.addContact` rechaza el PeerID
  propio (`require` → `IllegalArgumentException`) y `ChatViewModel` muestra el motivo exacto;
  además, si el PeerID ya estaba guardado con otro nombre, avisa del renombrado en vez de
  heredar el chat anterior en silencio. Verificado en el TECNO por adb: Nuevo contacto →
  nombre "PruebaAutoAlta" + PeerID propio → **"Ese es tu propio PeerID: pide a tu contacto
  el suyo"** en rojo bajo la barra y **no** se crea el contacto. Unit test
  `addContact rejects your own peerId`. Nota: esto retira el truco de auto-envío que se usaba
  para probar el buzón en un solo móvil (ya cubierto por tests de Go y `ChatServiceTest`).
- **Vaciar chat / eliminar contacto (17 jul)**: pulsación larga en la lista → diálogo
  "Vaciar chat / Eliminar contacto", y menú **⋮** en la barra del chat con las mismas
  acciones; ambas piden confirmación destructiva. Verificado por adb en el TECNO con un
  contacto desechable ("BorrarTest", PeerID del nodo Windows): long-press → vaciar →
  confirmación; abrir su chat → ⋮ → eliminar → vuelve a la lista y la fila desaparece;
  Lucia y SinVerificar intactos. Todo local (sin protocolo); unit tests en
  `ChatServiceTest` + `DiskFileStoreTest`. **Falta un matiz en vivo**: vaciar un chat que
  tenga **archivos/notas de voz reales** y comprobar con `run-as` que los ficheros de
  `files/krypta_files/` (ensamblados y copias en `sent/`) desaparecen del disco — la
  verificación en vivo se hizo sobre un chat sin adjuntos (el borrado de ficheros está
  cubierto por `DiskFileStoreTest`, pero no se observó aún en el móvil).
- **Selector de tema (16 jul)**: Ajustes → tarjeta "Apariencia" con 3 botones
  (Sistema/Claro/Oscuro; por defecto Sistema). `ThemePreference` (pref en `krypta_settings`)
  + `resolveDark` (puro, `ThemePreferenceTest`). Verificado en el TECNO: pulsar "Claro" pasa
  toda la app a tema claro **en caliente** (sin reiniciar) y marca la opción; "Sistema"
  vuelve a seguir el modo del móvil.
- **Ayuda in-app (16 jul)**: icono **?** en la barra superior de conversaciones y de Ajustes
  → pantalla "Ayuda" con un FAQ corto en tarjetas desplegables agrupadas por categoría
  (`ui/HelpScreen.kt` + `ui/HelpContent.kt`). Ayuda contextual: icono **ⓘ** en las tarjetas
  "Tu identidad" y "Recepción en segundo plano" de Ajustes → diálogo breve. Verificado en el
  TECNO (tema oscuro): abrir la Ayuda, desplegar una pregunta (chevron rota, respuesta
  aparece), y el diálogo "Tu PeerID" con botón "Entendido". Datos del FAQ cubiertos por
  `HelpContentTest`. Onboarding de primera vez: pendiente (fase posterior, acordado).
- **Formas de avatar por PeerID (16 jul)**: en la lista de conversaciones el avatar de cada
  contacto ya no es solo un círculo — la **forma** (círculo, squircle, hexágono, pentágono,
  octágono) se deriva del PeerID igual que el color (`ui/theme/AvatarShape.kt`). Verificado
  en el TECNO: Lucia → pentágono redondeado, SinVerificar → squircle, ambos con la inicial
  bien centrada. **Falta comprobar con un contacto EN LÍNEA** que el punto verde de "en
  línea" (reubicado a (0.70, 0.84) del recuadro) quede sobre el cuerpo de una forma no
  circular (hexágono/pentágono) y no flotando en la esquina vacía — no había ningún contacto
  conectado durante la verificación.
- **Bloqueo de la app (16 jul)**: Ajustes → "Bloqueo de la app" → interruptor "Pedir
  desbloqueo para entrar" (huella/cara/PIN del sistema, BiometricPrompt; Krypta no guarda
  secretos) + selector "Al instante / 1 min / 5 min". Verificado por adb en el TECNO: el
  interruptor abre el diálogo nativo (huella + "Usar patrón"), cancelar no lo activa; con
  la pref forzada, el arranque en frío cae en "Krypta está bloqueada" (sin filtrar
  contenido), el prompt salta solo, cancelar mantiene el bloqueo y "Desbloquear" lo
  relanza. **Ciclo con dedo real VERIFICADO por el autor (16 jul)**: activar autenticando,
  bloquear/desbloquear con huella — "marchó bien" (probado con gracia de 1 min); después
  lo dejó desactivado por preferencia personal, la función queda opcional y operativa.
  (Matiz no aislado explícitamente: atender una llamada entrante con la app bloqueada —
  el gate va tras la rama de CallScreen, cubierto por diseño.)
- **Rediseño de UI Material 3 (12 jul)**: tema verde-teal claro/oscuro, icono de launcher
  nuevo, lista de conversaciones (avatar, vista previa descifrada, hora, badge de no leídos
  que se limpia al abrir el chat), pantalla de Ajustes con los controles técnicos, chat con
  burbujas asimétricas. Verificado en el TECNO en ambos temas; **sin cambio de protocolo ni
  de esquema de DB** (mezclar versiones no rompe nada, pero conviene actualizar ambos).
  El APK del 12 jul está en `~/Desktop/krypta-arm64-debug.apk`.
- **UI-3 del chat (12 jul)**: separadores por día ("Hoy"/"Ayer"/"lunes 6 de julio"),
  agrupación de burbujas consecutivas, hora + checks dentro de cada burbuja, hoja inferior
  de adjuntos (Foto/Archivo), y nota de voz **mantener-y-soltar** (mantener graba, soltar
  envía, <1 s se descarta; toque corto = grabación fijada con Cancelar/Enviar). Verificado
  en vivo en el TECNO, incluida una nota enviada por mantener-y-soltar al contacto propio.
  De paso se cazó y arregló un bug del gesto: si la fila de entrada se sustituía durante la
  grabación mantenida, el gesto se cancelaba y "soltar" no enviaba.
- **7d proximidad (12 jul)**: en llamada de voz (sin altavoz/vídeo) se adquiere el
  `PROXIMITY_SCREEN_OFF_WAKE_LOCK` y se libera al colgar — verificado por `dumpsys power`
  (ACQ al llamar, REL al colgar). Falta la prueba física (oreja → pantalla se apaga, se
  reenciende al alejar) en la llamada real de dos móviles (§9.9).
- **Multi-nodo, lado cliente (12 jul)**: el campo de bootstrap acepta varios nodos (uno
  por línea); el bridge deposita en el primero vivo y retira/escucha de todos. Verificada
  la **regresión con un solo nodo** (conecta y envía igual que antes); el **failover real**
  se probará con el segundo nodo. **(16 jul) El segundo nodo está DESPLEGADO**: el PC
  Windows del autor, expuesto como `krypta2.neto.chat` (runbook en la sección "Segundo nodo
  en Windows" de [infra/node/README.md](../infra/node/README.md)). PeerID
  `12D3KooWNGNzFsntPcabJ3DxmYKuXzSD6skeTaeepsnbntc6JTEm`; verificado desde la Mac (conexión
  libp2p completa por wss + sondas de buzón y wake OK). `DEFAULT_BOOTSTRAP` ya trae ambos
  nodos; en el TECNO se borró la pref antigua de un solo nodo para que caiga al default
  (conectado ✓). **Queda la prueba de failover con 2 móviles** (Fase C del runbook): ambos
  con el APK del 16 jul (si el 2.º móvil guardó bootstrap manual alguna vez, pegar las dos
  líneas), apagar el nodo de la Mac (`launchctl unload …chat.neto.krypta.node.plist`),
  enviar con el receptor cerrado → debe salir SENT (buzón del nodo Windows) y notificar al
  abrir; recargar el nodo de la Mac al acabar.
  **(10 sep, tarde) Failover del depósito observado en producción, sin provocarlo**: a las
  12:29 UTC un sobre aterrizó en el buzón de **Dallas**. Como `MailboxPut` deposita en el
  **primer nodo vivo** y São Paulo es el primero de la lista, eso significa que en ese momento
  São Paulo no aceptó el depósito y el cliente cayó al segundo nodo solo. Es media prueba: el
  depósito hizo failover de verdad, pero **el sobre sigue sin recogerse** (ver §12), así que la
  otra mitad —que el destinatario lo retire del segundo nodo— no está demostrada.
  **(10 sep) La prueba cambia de nodos**: `DEFAULT_BOOTSTRAP` es ahora São Paulo + Dallas (los
  domésticos salieron). Pasos: ambos móviles con un APK del 10 sep o posterior y **sin lista
  guardada en Ajustes** (o con esas dos líneas); con el receptor cerrado, parar São Paulo
  (`ssh root@216.128.169.83 systemctl stop krypta-node`) y enviar → debe salir SENT por el
  buzón de Dallas y notificar al abrir el receptor; volver a arrancar São Paulo al acabar
  (`systemctl start krypta-node`) y comprobar que los dos siguen en `check-nodes.sh`.
  **(23 jul) El intento de prueba con una segunda persona ("Jimena") NO llegó a ejecutarse**:
  el PeerID dado de alta era el **del propio TECNO**, no el de ella. Como `Contact.id` **es**
  el PeerID, el alta hizo `upsert` sobre el contacto de auto-envío que ya existía de las
  pruebas de buzón — heredó su chat (mensajes del 4–12 jul, incluido "prueba-multinodo") y
  parecía un contacto real, pero los mensajes iban al propio móvil. Diagnosticado sacando
  `databases/krypta.db` por `run-as` y derivando el PeerID propio de `krypta_identity.xml`
  (coincidían). **Arreglado el mismo día** (ver la entrada del guardarraíl más abajo). Para
  rehacer la prueba: eliminar ese contacto (long-press → Eliminar contacto), pedirle a ella
  su PeerID **desde su pantalla de Ajustes** y volver a darla de alta; la verificación de
  identidad hay que repetirla (el escudo actual no vale, se comparó contra uno mismo).
- **Respaldo de identidad (12 jul)**: ciclo completo en el TECNO — Ajustes → "⬆ Exportar
  copia" (frase-clave + SAF a Descargas, archivo `.krbk` de ~289 B) → "⬇ Importar copia"
  (mismo archivo + frase-clave) → diálogo "Identidad restaurada" con el PeerID → "Cerrar
  Krypta" → al reabrir, **mismo PeerID**, contactos intactos y vistas previas descifrando
  (secretos re-derivados OK). La restauración **en un móvil distinto** (el caso real) se
  probará cuando toque migrar/preparar un segundo dispositivo; los mensajes antiguos no
  viajan en la copia (solo identidad + contactos), y una frase-clave errónea se rechaza
  (cubierto por `IdentityBackupTest`).
- **QR de verificación** (4 jul): el QR se genera y renderiza; el botón "Escanear" pide
  permiso de cámara y abre la `CaptureActivity` de ZXing. Falta el escaneo real entre 2
  móviles (§2).
- **Migraciones Room** (4 jul): un contacto (con su flag `verified`) **sobrevive al salto
  v3→v4** instalando encima sin desinstalar — ya no se pierden datos al actualizar. Nota: al
  cambiar el id de un canal de notificación (no la DB) los datos igual se conservan; lo que
  antes borraba era `fallbackToDestructiveMigration`, ya retirado.
- **Banner "identidad sin verificar"** (4 jul): aparece en el chat de un contacto no
  verificado y desaparece al verificar (Camarada verificado no lo muestra). Clicable → abre
  el diálogo de verificación.
- **Intervalo WAN adaptativo (batería)** (4 jul): con la app conectada al nodo real, el
  diagnóstico muestra "wake activo: bucle relajado (180s)"; sin wake vuelve a 30 s. Falta
  medir el ahorro real de batería en una sesión larga (no bloqueante).

## Ya verificado en vivo con 2 móviles (histórico)
- **Videollamada (7c)** (16 jul): llamada de voz + 🎥 vídeo entre los dos móviles, todo
  funcionó bien con los ajustes del 6 jul (320×240/12fps/250kbps, descarte GOP,
  `keepScreenOn`), en red **mixta** (WiFi ↔ datos móviles). ✅ (§11)
- **Sesión completa 5 jul**: mensajes ✅ (con READ, §4), imágenes ✅, archivos multi-trozo ✅
  (§6), notas de voz 2/3 (§7), primera llamada de voz real: clara y sin eco pero corte a
  ~20 s (§9, causa y fix identificados), latencia en datos móviles p95=220 ms (§8). ✅
- **Imágenes (v1 en línea) + notificación** (4 jul): foto elegida → comprimida → enviada →
  **la colaboradora la recibe** y la notificación funciona. ✅ (antiguo §6)
- **Archivo PDF troceado (2 trozos, 84 KB)** (4 jul): llegó y fue **leído**. El caso
  multi-trozo perdido (.bin de 150 KB) sigue abierto en §6.
- **Mensajería WAN por Circuit Relay v2 tras NAT** (26 jun–1 jul): mensaje `SENT` por relay.
- **Buzón store-and-forward (entrega offline)** (3 jul): receptor cerrado → `SENT` vía buzón
  → al abrir, el mensaje llega y descifra.
- **Wake (aviso instantáneo)** (3 jul): depósito → retirada en ~3 s; con la app cerrada, la
  notificación (versión previa) llegó. *La nueva UX de notificación (§1) reemplaza esa parte
  y vuelve a estar pendiente.*
