# Salida a Google Play — estado y pendientes

Auditoría del 23 jul 2026 sobre el build de release real (`:app:bundleRelease`). Marca las
casillas según se vayan cerrando; lo que está hecho lleva la fecha de verificación.

> ## ⛔ Bloqueante técnico abierto (2 sep 2026)
>
> **La entrega en segundo plano no funciona hoy en el móvil del autor.** Medido con la app
> viva y todas las condiciones a favor (servicio en primer plano, exención de batería, WiFi
> validado, pantalla encendida): **4 minutos con 0 conexiones a los nodos y el buzón sin
> retirar**; al abrir la app se recoge al instante. El "latido" de 2 min no lo rescató. Hay
> además **3 mensajes reales a un contacto sin entregar desde el 26 ago**, a punto de caducar
> por el TTL de 7 días del buzón.
>
> **Estado tras los arreglos del mismo día**: se corrigió una causa real y grave —el bucle WAN
> y el latido podían colgarse indefinidamente, y la cadena de alarmas del latido **moría del
> todo**— y ya se sostiene la conexión con el VPS primario, que antes no aparecía nunca. **Pero
> el fallo persiste en el TECNO**: sigue tirando los sockets en 2.º plano y suprimiendo las
> alarmas pese a la exención de batería. Lo que queda es **de nivel OEM (Transsion/HiOS)**, no
> de código.
>
> Detalle, evidencia, arreglos y lo que falta en **§13 de
> [PRUEBAS-PENDIENTES.md](PRUEBAS-PENDIENTES.md)**. Antes de publicar hay que decidir si esto
> es **específico de Transsion** (la colaboradora, con otro modelo, sí recibía) o afecta a
> todos: lo primero es una nota de compatibilidad; lo segundo bloquea la salida.
>
> ✅ **10 sep 2026: funcionó en el TECNO** con el build de ese día, que cambia justo lo que más
> podía influir (nodos por TCP directo en dos VPS, sin el reciclado de WebSocket de Cloudflare,
> y ciclo WAN a 180 s porque el wake se sostiene): el aviso **llegó y sonó con la app en
> segundo plano**. Es **una muestra**, no una regresión cerrada: antes de publicar hay que
> repetir la medición de CPU de §13 con la app cerrada.
>
> ❌ **3-4 oct 2026: volvió a pasar** con el build del 21 sep: **8 horas sin un solo ciclo WAN** con
> el proceso vivo, el servicio en primer plano y el bucket en EXEMPTED, y el latido disparado 43
> veces en 13 días donde tocaban unos 9.000 (detalle en PRUEBAS-PENDIENTES §13). La muestra buena
> del 10 sep **no se sostiene**. No se pierde nada (el buzón guarda 7 días), pero lo de la noche
> esperó a que se abriera la app.
>
> ❌ **18 oct 2026: y de día**, con el build del 12 oct y una conversación en curso: con la pantalla
> apagada de 07:16 a 08:05 no llegó nada, y una **llamada de la colaboradora no sonó**; quedó como
> perdida al abrir la app. Esa mañana, cada lote del buzón entró segundos después de abrir Krypta.
> El efecto para el usuario no es solo un aviso tardío: también se pierden llamadas.
>
> **Estado al 12 oct 2026, vigente el 18 oct** (O-6 de [AUDITORIA-2026-10-12.md](AUDITORIA-2026-10-12.md)): las dos
> condiciones que el propio proyecto se puso para publicar **siguen sin cumplirse**: (a) la
> medición de CPU con la app cerrada (§13, «Prueba de no regresión») y (b) probar en 2-3 móviles de **otras
> marcas** si el fallo es de Transsion o general. La decisión es del autor: esperar a (a) y (b), o
> publicar sabiendo que en algunos móviles los mensajes llegan al abrir la app. Mientras tanto, la
> ayuda dentro de la app ya lo avisa ("No me llegan los mensajes con la app cerrada").
>
> ### Decisión registrada (14 dic 2026, D-4 de [AUDITORIA-2026-12-14.md](AUDITORIA-2026-12-14.md))
>
> **Se publicó sin (a) ni (b).** La 1.7 (vC 8) salió a producción el 18 oct, el mismo día en que el
> fallo se reprodujo de día y con una llamada perdida, y la 1.7.1 (vC 9) se aceptó el 12 dic. No
> quedó ninguna decisión escrita en su momento. Esta nota la deja por escrito a partir de los
> hechos. **El autor la confirmó tal como está escrita el 14 dic 2026.**
>
> **Lo que se acepta al publicar así:**
> - En móviles que congelan procesos o retienen alarmas (comprobado en TECNO/HiOS), los mensajes
>   pueden llegar **al abrir la app**, y una **llamada puede no sonar** y quedar como perdida.
>   No se pierde nada: el buzón guarda 7 días.
> - El protocolo v4 y el acuse directo (`msg/1.1.0`) están en manos de usuarios **sin haberse
>   probado entre dos móviles** (PRUEBAS §16, §19 y §20). Sus tests de JVM pasan.
> - El aviso al usuario es la ayuda dentro de la app («No me llegan los mensajes con la app
>   cerrada») y la guía de ajustes. La ficha de la tienda no lo dice.
>
> **Lo que se compromete a hacer:**
> 1. Corregir D-1 (plazos en Go) y D-2 (latido que no depende del final de la retirada)
>    **antes** de repetir la medición de §13. Con el código actual, la medición podría estar
>    midiendo un fallo del código y no el del sistema.
> 2. Después, (a): la prueba de no regresión con la app cerrada. Y (b) en cuanto haya 2-3
>    móviles de otras marcas.
> 3. La próxima vez que esté el segundo móvil, §19 y §20 van **antes** que cualquier función
>    nueva.
>
> **Seguimiento, 23 dic 2026.** El punto 1 está hecho (sale en la 1.8) y (a) **está medida y no
> pasa**: en el TECNO, HiOS congela Krypta 5 s después de pasar a segundo plano, retiene sus alarmas y
> destruye sus sockets, con todos los ajustes de la guía puestos. Una sonda que con la app abierta
> tarda 1 s esperó 4 min 52 s, hasta abrir la app (PRUEBAS §13, 23 dic). El push de Google queda
> **descartado** por decisión del autor. La vía es una «guardia» de receptores propios que evita el
> congelado: sale en la 1.9 (versionCode 11) y falta repetir (a) con ella. Queda también (b).
>
> **Seguimiento, 26 dic 2026.** 50 h de uso normal con la 1.9 en el TECNO: la guardia funcionó unas 18 h y
> después HiOS congeló la app hasta que alguien la abrió, con mensajes esperando en el buzón. **(a) sigue
> sin cumplirse** (PRUEBAS §13, 24–26 dic). Ese mismo día se confirmó la causa, el hueco entre dos turnos, y se
> cerró con `GuardRelayService`. Va en la 1.9.1 (versionCode 12); (a) hay que repetirla con ella.
>
> **Lo que haría retirar o frenar versiones:** que el fallo aparezca fuera de Transsion, o que
> §19/§20 encuentren un mensaje que no se descifra o que se pierde.

## Registro de versiones generadas

**Anota aquí cada AAB que se genere, y marca cuál se subió**: Play rechaza un `versionCode`
repetido, y el historial de git dice qué versión se compiló, pero no cuál llegó a la tienda
— eso solo lo sabe quien la subió. Los huecos en la numeración sí están permitidos (solo
tiene que ser creciente).

| versionCode | versionName | Fecha        | Estado                                        |
|-------------|-------------|--------------|-----------------------------------------------|
| 3           | 1.2         | 23 jul 2026  | generado (¿subido?)                           |
| 4           | 1.3         | 31 jul 2026  | **subido a Play**                             |
| 5           | 1.4         | 7 ago 2026   | generado — añade el nodo primario de São Paulo |
| 6           | 1.5         | 13 ago 2026  | **subido a Play** (confirmado por el autor el 4 oct) — fiabilidad de avisos, GIF animado, FLAG_SECURE |
| 7           | 1.6         | 4 oct 2026   | **subido a Play** (aceptado el 4 oct) — ratchet, SQLCipher, nodos São Paulo + Dallas, filtro de conexiones, bloqueo, responder citando, reintento de archivos |
| 8           | 1.7         | 18 oct 2026  | **subido a Play** (lo confirma el autor el 12 dic) — protocolo v4, acuse en la entrega directa, acuses de lectura acotados, contenido de los avisos, base v10, una retirada del buzón a la vez |
| 9           | 1.7.1       | 12 dic 2026  | **subido a Play** (aceptado el 12 dic, lo confirma el autor) — mismo código que la 1.7 (solo cambia la versión), tras la aprobación de Google |
| 10          | 1.8         | 14 dic 2026  | **subido a Play** (aceptado el 14 dic, lo confirma el autor) — salida totalmente pública. D-1…D-8 (plazos en Go, latido, staging, ids que no se reescriben, plazos del buzón, cancelación), foto/GIF a pantalla completa, mensaje respondido marcado, lista en tarjetas |
| 11          | 1.9         | 23 dic 2026  | **subido a Play** (aceptado el 23 dic en la primera revisión, lo confirma el autor) — arreglos de la revisión interna del 18 dic (E-1…E-21), guardia contra el congelado de HiOS, registro del gasto de batería, base v11 |
| 12          | 1.9.1       | 26 dic 2026  | **subido a Play** (aceptado el 26 dic, lo confirma el autor) — la guardia de HiOS ya no se pierde entre dos turnos, una imagen recibida enorme ya no cierra la app, acuses de lectura que no se pierden al cerrar, botón «Nuevo contacto», registro de batería más claro |

> **11 oct 2026:** según el autor, Play está en la **última fase de verificación antes de salir a
> producción**.
>
> **18 oct 2026:** según el autor, **Google aceptó el paso a producción**. La versión para
> producción es la **8** (1.7). Lo que se le comprobó está en el bloque «Versión 8» de abajo.

> La 4 se subió **antes** de que el VPS de São Paulo entrara en `DEFAULT_BOOTSTRAP`, así que
> esa versión solo conoce los dos nodos domésticos. De ahí la 5: es lo que lleva el nodo
> primario a los usuarios nuevos.

> **10 sep 2026**: `DEFAULT_BOOTSTRAP` pasa a São Paulo + **Dallas** (VPS de InterServer) y
> saca a los dos nodos domésticos. Solo llega a los usuarios con la **siguiente versión que se
> suba**; hasta entonces, quien tenga una de Play sigue con la lista vieja.
>
> **Los dos nodos domésticos se apagaron hacia el 8 sep 2026** (fecha aproximada del autor).
> Quien tenga la **4** instalada desde Play **no tiene WAN** (solo conocía esos dos nodos); la 5 y
> la 6 siguen por São Paulo, sin respaldo. Es un motivo más para subir pronto una versión con
> São Paulo + Dallas.

> ✅ **Resuelto el 4 oct 2026**: la 6 sí llegó a Play (lo confirma el autor), así que la
> siguiente es la **7**. El AAB de la 7 es `app/build/outputs/bundle/release/app-release.aab`
> (93 MB, del commit que sube la versión). Se comprobó antes de entregarlo:
>
> - firmado con `krypta.jks` (el SHA-256 del certificado coincide con el del keystore);
> - `versionCode 7` / `1.6` en el manifiesto;
> - las 12 `.so` (`libgojni`, `libsqlcipher` y `libandroidx.graphics.path`, en las 4 ABIs) a
>   `0x4000`, y los símbolos nativos en `BUNDLE-METADATA`;
> - el AAR nativo construido desde `58b2286`, sin cambios en Go desde entonces;
> - **sin permisos nuevos** respecto a la 1.5, así que no hay nada nuevo que declarar en Console;
> - **la actualización 1.5 → 1.6** en un emulador desechable (Android 14), con las dos versiones
>   *release* firmadas con la clave real y la 1.5 compilada desde `5b0ab51` con su propio AAR. La
>   1.5 quedó con un contacto y dos mensajes, y tras actualizar se arrancó **dos veces**: el
>   segundo arranque es donde murió el 9 sep. El paso encadena las migraciones v4→v9, el cifrado
>   con SQLCipher, el envoltorio de la identidad en el Keystore y la conversión del historial.
>   Los dos mensajes de la 1.5 se leían, la lista de nodos pasó sola a São Paulo + Dallas, y con
>   red la app quedó en «conectado» (DHT, relay y wake).
>
> Es la versión que lleva **Dallas** a quien tenga la 5 o la 6, y la primera que llega a quien
> se quedó en la 4 sin WAN.

> ✅ **Versión 8 (1.7), 18 oct 2026, para producción.** El AAB es
> `app/build/outputs/bundle/release/app-release.aab` (92,9 MB, SHA-256 `8bca2dfb…d7ab1ad`, del
> commit que sube la versión), con una copia en `~/Desktop/krypta-1.7-release.aab`. Se comprobó
> antes de entregarlo:
>
> - firmado con `krypta.jks`: el SHA-256 del certificado (`77:DA:A5:4C…27:EF:25`) coincide con el
>   del keystore;
> - `versionCode 8` / `1.7`, `minSdk 30`, `targetSdk 36` en el manifiesto (`bundletool dump`);
> - las 12 `.so` (`libgojni`, `libsqlcipher` y `libandroidx.graphics.path`, en las 4 ABIs) a
>   `0x4000`, y los símbolos nativos en `BUNDLE-METADATA`;
> - el AAR nativo **reconstruido desde `913d8f8`**, limpio. El anterior llevaba dentro
>   `0c054eb-modificado`, porque se construyó antes de que el cambio de Go del 12 oct entrara en un
>   commit;
> - **los mismos 17 permisos** que la 1.6, así que no hay nada nuevo que declarar en Console;
> - **la actualización 1.6 → 1.7** en un emulador desechable (Android 15), con las dos versiones
>   *release* firmadas con la clave real, la 1.6 sacada de su propio AAB del 4 oct. Es la primera
>   actualización que migra la base de **v9 a v10**. En la 1.6 se creó un contacto y dos mensajes
>   sin red. Tras instalar la 1.7 encima se arrancó **dos veces** en frío (~1,4 s cada vez, sin
>   cierres): el contacto, los dos mensajes y el PeerID seguían iguales. Con red, «conectado» a los
>   3 s, y el Diagnóstico dio DHT, relay en los dos nodos y wake. Después se borraron el contacto y
>   el AVD, para no dejar sobres en los nodos.
>
> Lo que **no** se comprobó en esta versión: el paso de un estado de ratchet en formato 1 (1.6) al
> formato 2 en un build *release*, porque hace falta un contacto real. Ese paso sí se hizo en vivo
> entre los dos móviles con builds de depuración el 12 oct (PRUEBAS-PENDIENTES §19.2).

> ✅ **Versión 9 (1.7.1), 12 dic 2026, para producción.** El autor avisa de que Google aprobó la
> app. Se sube el `versionCode` a 9 porque entonces no constaba si la 8 había llegado a la Console
> (el autor confirmó después que sí). Desde `dc019aa` solo cambió documentación, así que el código es el de la 1.7. El AAB es
> `app/build/outputs/bundle/release/app-release.aab` (92,9 MB, SHA-256 `4802c7cb…1a7cd77e`), con
> una copia en `~/Desktop/krypta-1.7.1-release.aab`. Se comprobó:
>
> - los 344 tests JVM pasan, y `lintRelease` da 0 errores;
> - firmado con `krypta.jks`, con el mismo certificado SHA-256 (`77:DA:A5:4C…27:EF:25`), y
>   `jarsigner -verify` lo da por bueno;
> - `versionCode 9` / `1.7.1`, `minSdk 30`, `targetSdk 36` en el manifiesto (`bundletool dump`);
> - las 12 `.so` a `0x4000`, y los símbolos nativos y el `proguard.map` en `BUNDLE-METADATA`;
> - `libgojni.so` idéntica byte a byte a la de la 1.7, cuyo AAR se construyó desde `913d8f8`;
> - permisos y servicios del manifiesto idénticos a los de la 1.7, así que no hay nada nuevo que
>   declarar en Console.
>
> No se repitió la prueba de actualización en el emulador: no hay migración nueva (la base sigue
> en v10) ni código distinto respecto a la 1.7, cuya actualización desde la 1.6 sí se probó.

> ✅ **Versión 10 (1.8), 14 dic 2026, para la salida totalmente pública.** La pide el autor tras
> cerrar el seguimiento de [AUDITORIA-2026-12-14.md](AUDITORIA-2026-12-14.md). El AAB es
> `app/build/outputs/bundle/release/app-release.aab` (92,97 MB, SHA-256 `ee70149b…7f390a90fc`), con
> una copia en `~/Desktop/krypta-1.8-release.aab`. Se comprobó:
>
> - los 433 tests JVM pasan, y `lintRelease` termina sin errores;
> - firmado con `krypta.jks`, mismo certificado SHA-256 (`77:DA:A5:4C…27:EF:25`);
> - `versionCode 10` / `1.8`, `minSdk 30`, `targetSdk 36` en el manifiesto (`aapt2 dump xmltree`
>   sobre el manifiesto proto del AAB);
> - las 12 `.so` a `0x4000`, y los símbolos nativos y el `proguard.map` en `BUNDLE-METADATA`;
> - el AAR nativo construido desde `5037412`, limpio, posterior al último cambio en Go (`4c17ac3`,
>   D-1). D-7 es del nodo, no de la app;
> - permisos (18 `uses-permission`), servicios, receptores y sus atributos idénticos a los de la
>   1.7.1, así que no hay nada nuevo que declarar en Console;
> - las claves de `krypta_settings` (tema, fondo, contenido de los avisos) no cambiaron con el
>   `SettingsStore`, y ningún esquema de la base ni formato del ratchet cambió (base en v10);
> - **la actualización 1.7.1 → 1.8** en un emulador desechable (Android 15), con APK universales
>   sacados de los dos AAB (`bundletool build-apks --mode=universal`) y firmados con la clave real.
>   En la 1.7.1, sin red, se creó un contacto con un PeerID desechable y dos mensajes. Tras instalar
>   la 1.8 encima se arrancó **dos veces** en frío (~1,1 s, sin cierres): contacto, mensajes y
>   PeerID iguales. Se borró el contacto antes de dar red, para no dejar sobres en los nodos; con
>   red, «conectado» a los ~10 s, y el Diagnóstico dio DHT, relay en los dos nodos y wake. Después
>   se borró el AVD.
>
> Sigue vigente todo lo aceptado en D-4: §13 (a) y (b) y §16/§19/§20 siguen sin hacerse, y la ficha
> de la tienda no avisa de la entrega en segundo plano en móviles que congelan procesos.
>
> Para repetir la prueba: `bundletool` 1.18.3 está en el caché de Gradle como biblioteca (sin
> `Main-Class`); se lanza con `java -cp` añadiendo sus dependencias del mismo caché (protobuf,
> guava, dagger, `jakarta.inject-api`, jose4j, aapt2-proto…), la clase
> `com.android.tools.build.bundletool.BundleToolMain` y `--aapt2=<build-tools>/aapt2`. El AVD
> `Pixel_8` no arranca: su imagen (`android-35/google_apis_playstore`) está incompleta. La de
> `android-35/google_apis` se reinstaló entera el 14 dic.

> ✅ **Versión 11 (1.9), 23 dic 2026.** Cierra [AUDITORIA-2026-12-18.md](AUDITORIA-2026-12-18.md).
> **Play la aceptó ese mismo día, en la primera revisión** (lo confirma el autor). El AAB es
> `app/build/outputs/bundle/release/app-release.aab` (93,06 MB, SHA-256 `27699a9e…dfe3563dd6b`), con
> una copia en `~/Downloads/Krypta/krypta-1.9-release.aab`. Se comprobó:
>
> - los 582 tests JVM pasan, `lintRelease` da 0 errores, y los tests de Go del puente pasan (69; otros
>   10 se omiten solos);
> - firmado con `krypta.jks`, mismo certificado SHA-256 que la 1.8 (`77:DA:A5:4C…27:EF:25`);
> - `versionCode 11` / `1.9`, `minSdk 30`, `targetSdk 36` en el manifiesto;
> - las 12 `.so` a `0x4000`; el AAR lleva dentro `4d721ca`, limpio, en las 4 ABIs, y Go no ha cambiado
>   desde ese commit; los símbolos nativos y el `proguard.map` van en `BUNDLE-METADATA`;
> - **los mismos 18 permisos** que la 1.8, así que no hay nada nuevo que declarar en Console. Aparte de la
>   versión, el manifiesto solo cambia un receptor no exportado: sale `CallActionReceiver` y entra
>   `DeliveryGuard`;
> - **la actualización 1.8 → 1.9** en un emulador desechable (Android 15), con APK universales sacados de
>   los dos AAB. Es la primera que migra la base de **v10 a v11**. En la 1.8, sin red, se creó un contacto
>   con un PeerID desechable y dos mensajes. Con la 1.9 encima se arrancó **dos veces** en frío (~1,2 s,
>   sin cierres): contacto, mensajes y PeerID iguales. Se borró el contacto antes de dar red, y al volver
>   la red la app pasó sola de «sin conexión» a «conectado». El Diagnóstico dio DHT, relay en los dos
>   nodos y wake. Después se borró el AVD.
>
> Esos dos APK se firmaron con la clave de depuración, no con la real: la firma se comprobó en el AAB.
>
> **Lo que no se comprobó:** nada entre dos móviles (PRUEBAS §16, §19, §20, §23, §24 y §26–§30); el paso
> del estado del ratchet del formato 2 (1.8) al 4 en un build *release*, que pide un contacto real; y la
> guardia de HiOS con mensajes y llamadas de verdad (§13 (a)), que por decisión del autor se mide ya con
> la versión de Play.
>
> Para repetir la prueba: las imágenes de emulador instaladas habían perdido su `system.img`, y se añadió
> `system-images;android-35;default;x86_64`. En ella el modo avión **no corta el WiFi**: hay que apagarlo
> con `cmd wifi set-wifi-enabled disabled` y comprobarlo con un `ping` antes de crear el contacto.

> ✅ **Versión 12 (1.9.1), 26 dic 2026.** **Play la aceptó ese mismo día** (lo confirma el autor). Solo arreglos sobre la 1.9: la guardia
> de HiOS (`60230f4`), el registro de batería (`2dda102`), el límite de píxeles de las imágenes recibidas
> (`775e2b8`), los acuses de lectura al cerrar la app (`4821ab6`), el visor de GIF (`1735a84`) y el botón «Nuevo
> contacto» (`5e9b1a5`). No cambian el protocolo, la base (v11) ni el puente de Go. El AAB es
> `app/build/outputs/bundle/release/app-release.aab` (93,06 MB, SHA-256 `94e15ce7…7d6038e`), con una copia en
> `~/Downloads/Krypta/krypta-1.9.1-release.aab`. Se comprobó:
>
> - los 596 tests JVM pasan y `lintRelease` da 0 errores;
> - de los tests de Go del puente pasan 68, se omiten 10 y **falló uno**, `TestMailboxRedeliverUnacked`: el test
>   vuelve a pedir el buzón antes de que el nodo procese el acuse. Repetido 300 veces, falla 9. Go es el mismo
>   que en la 1.9, y en la app una reentrega así no duplica nada. Falta arreglar el test;
> - mismo certificado que la 1.9 (`77:DA:A5:4C…27:EF:25`), `versionCode 12` / `1.9.1`, `minSdk 30`, `targetSdk 36`;
> - las 12 `.so` a `0x4000`; el AAR lleva `4d721ca`, limpio, en las 4 ABIs; símbolos nativos y `proguard.map` dentro;
> - **los mismos 18 permisos**. Aparte de la versión, el manifiesto solo añade `GuardRelayService`, un servicio
>   normal y no exportado (no es de primer plano), así que no hay nada nuevo que declarar en Console;
> - **la actualización 1.9 → 1.9.1** en un emulador desechable (Android 15), con APK de los dos AAB firmados con la
>   clave de depuración: dos arranques en frío (~0,5 s, sin cierres), con el contacto, los dos mensajes y el PeerID
>   iguales. Se borró el contacto antes de dar red; después conectó sola, con DHT y relay en los dos nodos;
> - **la guardia pasada por R8** en el TECNO (60 s, pantalla apagada): HiOS intentó congelarla 12 veces y se
>   deshicieron las 12.
>
> **Lo que no se comprobó:** la guardia durante horas de uso normal, que es donde falló la 1.9, y nada entre dos
> móviles. El autor decidió publicarla sin esperar a la prueba larga, que se hará con la versión de Play.

> **Para la siguiente versión, después de la 1.9.1:** «Guardar en galería» en el visor, con aviso también en la
> captura (26 dic 2026). Sin permisos nuevos. La política de privacidad cambió: hay que **subir a mano** la copia
> de 4000msnm.com antes de publicarla.

## Listo

- [x] **Keystore de producción**: `keystore.properties` (git-ignored) relleno y apuntando a
      `~/keystores/krypta/krypta.jks`; `hasReleaseKeystore` en
      [app/build.gradle.kts](../app/build.gradle.kts) selecciona la firma real y cae al
      keystore de depuración solo si falta. AAB firmado generado (~82 MB).
- [x] **R8 activo** con las reglas que preservan el puente gomobile (`go.**`,
      `chat.neto.krypta.bridge.**`), verificado en dispositivo.
- [x] **Símbolos nativos para Play**: `ndk { debugSymbolLevel = "FULL" }` (libgojni.so no
      pasa por el build nativo de AGP; sin esto Play no recibe símbolos).
- [x] **targetSdk 36** (por encima del mínimo exigido a apps nuevas).
- [x] **Páginas de 16 KB** (23 jul): `build-aar.sh` enlaza con
      `-extldflags=-Wl,-z,max-page-size=16384`; las 4 ABIs de `libgojni.so` a `0x4000` y
      `zipalign -c -P 16 -v 4` en verde. Requisito de Play para targetSdk ≥ 35 desde el
      1 nov 2025. **Al regenerar el AAR hay que volver a comprobarlo.**
- [x] **Sin copia automática de Google** (23 jul): `allowBackup="false"` + exclusiones
      explícitas en los dos XML. Antes la identidad Ed25519 y la base de mensajes subían al
      Drive del usuario. Verificado: `dumpsys package` ya no lista `ALLOW_BACKUP`.
- [x] **Política de privacidad redactada**: [politica-privacidad.html](politica-privacidad.html).
      Revisada el 10 sep 2026 contra lo que hace el código (cifrado en reposo de base y
      adjuntos, clave por llamada, estado real del ratchet).
- [x] **Cifrado en reposo completo** (8-9 sep 2026): identidad envuelta por el Keystore, base
      entera con SQLCipher y adjuntos de `krypta_files/` cifrados. Era el hallazgo A-4 de la
      auditoría. Ojo al declarar la **sección de seguridad de datos** de la ficha: los adjuntos
      que ya estuvieran en el móvil antes de esa versión siguen en claro, y abrir uno con otra
      app le entrega una copia sin cifrar.
- [x] **FGS `specialUse`, lado app** (31 jul): el manifiesto declara
      `foregroundServiceType="specialUse|microphone"` con su
      `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE">` — verificado en
      el manifiesto **fusionado** del release, no solo en el fuente. El texto de la
      justificación nombra la tecnología y, sobre todo, el motivo por el que ningún otro tipo
      encaja (no hay push de terceros), que es el argumento que busca el revisor. La §6 de la
      política lo explica además en lenguaje de usuario. Falta solo el formulario de Console,
      abajo.
- [x] **Permisos explicados al usuario** (31 jul): la §6 de la política tiene una tabla
      permiso → para qué, y su fila "Servicio en primer plano / inicio automático /
      optimización de batería" cubre también `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
- [x] **Revisión previa a producción (2 sep 2026)** — lo que se comprobó de una pasada:
      **92 tests JVM** en verde (`testDebugUnitTest --rerun`), **Go en verde** en el puente y en
      `infra/node`, **AAB de release firmado con el keystore de producción** (verificado:
      `CN=Arturo Silva`, **no** el de depuración), **16 KB de página** en los 8 `.so` del AAB,
      manifiesto fusionado correcto (`allowBackup=false`, sin `debuggable`,
      `specialUse|microphone`, `USE_FULL_SCREEN_INTENT`), y en el móvil
      `USE_FULL_SCREEN_INTENT: granted=true`. **Los tres nodos vivos**: ciclo completo del buzón
      (depósito → retirada → remitente verificado) y `/krypta/wake/1.0.0` en los tres; VPS con
      **25 días de uptime sin reinicios** y latencia **p50 = 111 ms** desde La Paz.
- [x] **`lintRelease` en verde** (2 sep): fallaba con **2 errores `NewApi`** —
      `IncomingNotifier.vibrator()` usaba `VibratorManager` (**API 31**) con `minSdk 30`. Al ir
      dentro de un `runCatching` no rompía, pero en Android 11 **la llamada entrante no vibraba
      nunca**, y en silencio la vibración es el único aviso. Ahora reparte por versión y cae al
      `Vibrator` clásico por debajo de la 31.

## Requisitos nuevos de Play (anuncio del 26 ago 2026) — **verificado el 2 sep 2026**

Fuente: [Elevating app quality: Reducing memory usage and improving device migration](https://android-developers.googleblog.com/2026/08/app-quality-memory-optimization-secure-onboarding.html)
y la tabla oficial de [requisitos de calidad técnica](https://support.google.com/googleplay/android-developer/answer/17492799).
Entran en vigor en **feb 2027** (memoria, bitmaps, DEX) y **abr 2027** (Zero-Tap Sign-In); el
incumplimiento afecta a **visibilidad y capacidad de publicación**, no es un rechazo de revisión.

> ⚠️ **Cómo leer estas medidas**: Android vitals mide el **percentil 90 sobre 28 días de
> usuarios reales**. Lo de abajo son medidas puntuales en **un** móvil (TECNO KM5s), así que
> son indicativas, no equivalentes. Sirven porque el margen es de dos órdenes de magnitud; si
> estuviéramos cerca del umbral no bastarían.

- [x] **Memoria (RSS anónimo + swap)** — **cumple con muchísimo margen**. Umbral en gama de
      4 GB: **2 GB** en primer plano y **1 GB** en "servicios percibidos por el usuario" (que es
      nuestro caso: el FGS permanente). Medido: **48 MB anon + 35 MB swap = ~83 MB** en primer
      plano y **21 MB anon + 62 MB swap = ~83 MB** en segundo plano. Es **~4 %** del umbral que
      nos aplica pese a llevar el runtime de Go y un host libp2p siempre vivo.
- [x] **Memoria de bitmaps** — **cumple**. Umbral: **> 200 MB** en segundo plano / servicios.
      Medido: `Graphics` cae de **27,5 MB a 3,3 MB** al mandar la app a segundo plano (o sea,
      los bitmaps **sí** se liberan al dejar de ser visibles, que es justo lo que Google mira) y
      el *native heap* —donde viven los píxeles desde Android 8— queda en **7 MB**.
- [x] **Optimización de DEX** — **no nos aplica siquiera**. El requisito solo entra para apps
      con **> 10 MB de DEX**; el AAB de release tiene **3,03 MB** (`base/dex/classes.dex`), casi
      todo el peso de Krypta es `libgojni.so`, que **no es DEX**. Y aunque aplicara, la
      cobertura de ofuscación es del **87,2 %** (3813 de 4372 clases renombradas) frente al
      25 % exigido.
- [x] **Zero-Tap Sign-In / API Restore Credentials (abr 2027)** — **no aplica**: Krypta **no
      tiene inicio de sesión** de ningún tipo. No hay cuentas, ni servidor de autenticación, ni
      `CredentialManager`, ni `AccountManager`, ni dependencias de auth (comprobado por
      búsqueda en todo el código y en `libs.versions.toml`). La identidad es una clave Ed25519
      local. El bloqueo de la app usa `BiometricPrompt`, que es un desbloqueo local, **no** un
      sign-in. *Nota para la ficha*: nuestra historia de migración entre dispositivos es la
      exportación manual `.krbk` — deliberada (§7 de la política: la única copia la controla el
      usuario), y consecuencia directa de `allowBackup="false"`.

### Ajuste aplicado: el AAR de gomobile desactivaba R8 para todo el código propio

- [x] **Corregido el 2 sep 2026.** Al revisar el `mapping.txt` para la métrica de DEX salió que
      las clases de Krypta **no se ofuscaban, ni se optimizaban, ni se podaban** (ni los nombres
      de miembros: `_callSignals -> _callSignals`), mientras las librerías sí. La causa estaba
      en el `configuration.txt` de R8: el AAR `krypta-p2p` trae su propio **proguard de
      consumidor**, que gomobile genera del prefijo `-javapkg`, con

      ```
      -keep class go.** { *; }
      -keep class chat.neto.krypta.** { *; }
      ```

      El paquete bindeado es `chat.neto.krypta.bridge`, pero el prefijo acababa cubriendo **la
      app entera**. Y como las reglas de consumidor viven dentro del AAR, **no se ven** en
      [app/proguard-rules.pro](../app/proguard-rules.pro): solo aparecen auditando la config
      final de R8.

      **Arreglo**: [build-aar.sh](../native-bridge/libp2p/build-aar.sh) reescribe ahora ese
      `proguard.txt` dentro del AAR acotándolo a `chat.neto.krypta.bridge.**` (que es lo que de
      verdad resuelve el JNI, junto a `go.**` y las implementaciones de `go.Seq$Proxy`, ya
      declaradas en `proguard-rules.pro`). Se hace **en el script**, así que sobrevive a cada
      regeneración del AAR.

      **Efecto medido** en el AAB de release:

      | Métrica | Antes | Después |
      |---|---|---|
      | Ofuscación, global | 87,2 % (3813/4372) | **98,2 %** (3945/4017) |
      | Ofuscación, código propio | 12,8 % (75/586) | **92,7 %** (305/329) |
      | Tamaño de DEX | 3,03 MB | **2,73 MB** (−10 %) |

      (Las 355 clases que desaparecen del mapping son código que el shrinker ya puede podar.)

      **Verificado en ejecución, que es donde esto rompe sin dar error de compilación.** No se
      podía instalar el release sobre el móvil del autor —otra firma ⇒ exigiría desinstalar y
      **eso borra la identidad Ed25519**— y las imágenes del emulador están incompletas. Así que
      se compiló el release con `applicationIdSuffix = ".smoke"` (parche temporal, ya revertido)
      y se instaló **junto** al build normal, sin tocarlo. Resultado con el código propio
      ofuscado al 92,7 %: la app arranca sin crash, muestra un **PeerID válido**
      (`12D3KooWAAuWeWae4gVphCp4m7Ho6JgQ1STqcSHGn5juLfd1GhtY` — o sea el puente JNI resuelve),
      abre **conexiones reales al VPS primario `216.128.169.83:4001` y a Cloudflare**, y la
      pantalla principal dice **"conectado"**. Las 16 clases de `chat.neto.krypta.bridge` siguen
      con su nombre original (0 renombradas). Después se desinstaló solo el paquete `.smoke`.

## Bloqueantes de ficha (trámite, no código)

- [x] **Hospedar la política** en una URL pública: la ficha de Play enlaza
      `https://4000msnm.com/politica-privacidad.html` (Play exige URL, no un archivo del repo).
- [ ] **Subir a esa URL la política actual.** Es una copia a mano, y cambiar
      [politica-privacidad.html](politica-privacidad.html) no la actualiza: el 24 dic 2026 seguía
      publicada la del 18 de septiembre. Le faltan el registro de batería, las huellas que quedan
      al borrar, el contenido de los avisos, la identidad guardada sin cifrar si falla el almacén
      seguro, la cámara en las videollamadas y la cuenta por red del nodo.
- [ ] **Formulario de Seguridad de los Datos** coherente con la política (sin recogida, sin
      terceros, E2EE en tránsito y en el buzón).
- [ ] **Clasificación de contenido** (cuestionario) y público objetivo.
- [ ] **Cumplimiento de exportación de cifrado** (la pregunta que hace Play por usar E2EE).
- [ ] **Formulario del FGS `specialUse` en Play Console** (*Contenido de la app*). Es un
      trámite **aparte** de lo que ya está en el código: el
      `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` del manifiesto no lo rellena. Hay que escribir ahí
      por qué ningún otro tipo de FGS sirve, y **lo revisa una persona**, que puede denegarlo
      si cree que encaja otro tipo. El texto ya está redactado: se copia del manifiesto y de
      la §6 de la política. Conviene tener plan B por si lo deniegan.
      *(Marcar como hecho cuando se envíe — a fecha de 31 jul no consta si se hizo.)*
- [ ] **Declarar `USE_FULL_SCREEN_INTENT` en Console** (nuevo en la 1.5). **Play lo reclamó al
      subir la 1.5** ("Debes informarnos si tu app usa permisos de intent de pantalla
      completa"), así que es bloqueante, no opcional. Está en *Contenido de la app → Permiso de
      intent de pantalla completa*. Desde Android 14 el permiso solo se concede por defecto a
      apps cuya función principal son **llamadas o alarmas**. Verificado en el TECNO:
      `dumpsys package` lo da como `granted=true` sin intervención del usuario.

      **Respuestas del formulario** — ¿usa el permiso?: **Sí**. Función principal:
      **llamadas** (no alarmas, no "otro"). Descripción, lista para pegar:

      > Krypta es una app de mensajería descentralizada con llamadas de voz y vídeo cifradas
      > de extremo a extremo.
      >
      > El permiso se usa en un único punto: mostrar la pantalla de llamada entrante cuando el
      > teléfono está bloqueado o con la pantalla apagada. La notificación es de categoría
      > CATEGORY_CALL, usa Notification.CallStyle.forIncomingCall e incluye las acciones de
      > contestar y rechazar, igual que la app de teléfono del sistema.
      >
      > Krypta no utiliza servicios de notificaciones push de terceros: mantiene su propia
      > conexión cifrada para recibir las llamadas. Sin el intent de pantalla completa, una
      > llamada entrante con el móvil bloqueado solo dejaría un aviso discreto en la bandeja y
      > el usuario perdería la llamada.
      >
      > No se usa para ningún otro fin: no hay anuncios, ni promociones, ni avisos que no sean
      > una llamada entrante en curso.

      La declaración es **verificable en el código**: hay un solo `setFullScreenIntent` en todo
      el proyecto (`KryptaNotifications.notifyIncomingCall`), y solo se dispara con la llamada
      en `RINGING` (`IncomingNotifier.onCallState`). Si alguna vez se añade un segundo uso, esta
      declaración deja de ser cierta y hay que rehacerla.

      Lo que ayuda a que la aprueben: (a) que la **ficha de la tienda mencione las llamadas**
      de voz y vídeo — el revisor comprueba que la función principal declarada existe; (b)
      tener listo un **vídeo de demostración** por si lo piden (móvil bloqueado → entra la
      llamada → la pantalla se enciende con contestar/rechazar); ojo, ese escenario sigue
      **sin probarse en vivo** (§12.5 de [PRUEBAS-PENDIENTES.md](PRUEBAS-PENDIENTES.md)):
      probarlo antes de grabar. Lo revisa una persona, así que puede tardar.

      **Plan B si lo deniegan**: quitar el permiso y el `setFullScreenIntent`. La llamada
      seguiría llegando con notificación, timbre y vibración; se pierde solo que tome la
      pantalla completa con el móvil bloqueado.
- [ ] **Justificar `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` en Console** (entrega de mensajes en
      2.º plano sin push de terceros). La política ya lo explica al usuario; esto es la
      declaración ante Play.
- [ ] **Prueba cerrada previa**: Play pide 12 testers durante 14 días antes de habilitar
      producción **a las cuentas personales** creadas después de nov 2023. La cuenta de Krypta
      es de **organización** (4000MSNM S.R.L.), así que no debería aplicar — **confirmarlo en Console
      antes de dar el punto por cerrado**, porque son dos semanas de calendario si aplica.
      El nombre de desarrollador tiene que coincidir con la entidad verificada.
- [ ] **Assets**: icono 512, gráfico destacado 1024×500, capturas, descripción corta y larga
      (reciclables de [MANUAL.md](MANUAL.md)).
      ⚠️ **La captura del chat no se puede hacer con el gesto del móvil**: desde la 1.5 la
      pantalla de chat lleva `FLAG_SECURE` y el sistema devuelve negro. Usa **⋮ → "Capturar
      pantalla"** dentro del chat (guarda en `Galería › Krypta`). El resto de pantallas (lista,
      ajustes, ayuda, llamada) se capturan con el gesto normal.

## Producto / política de contenido

- [x] **Bloquear contacto** (6 sep 2026). La política de contenido generado por usuarios pide
      bloqueo o denuncia en apps de comunicación; ya hay un "Bloquear" explícito además del
      "Eliminar contacto" que existía. Se llega por **pulsación larga** en la conversación y
      por **⋮ → Bloquear** dentro del chat. Al bloquear: se deja de anunciar su rendezvous, lo
      que llegue de él se descarta **antes de descifrarlo** (ni se guarda, ni avisa, ni suena
      una llamada) o se queda en el buzón sin retirar (desde el versionCode 11, E-16), no se le envía nada —ni siquiera el ✓✓ de lectura— y el chat sustituye la
      barra de escribir por un aviso con "Desbloquear". Es **local y silencioso**: el
      bloqueado no recibe ninguna señal (sus envíos le quedan como enviados, igual que si
      estuvieras desconectado). El historial se conserva; para borrarlo siguen estando
      "Vaciar chat" y "Eliminar contacto". Sigue jugando a favor lo de siempre —
      `ChatService.onReceived` descarta a quien no es contacto, así que nadie desconocido
      puede escribir— y **conviene decir ambas cosas en la ficha**.
      *Para la declaración ante el revisor*: no hay "denunciar" porque no hay servidor que
      reciba la denuncia (Krypta no ve el contenido; es E2EE y sin cuentas), y el bloqueo es
      la medida que sí puede aplicarse en el dispositivo.
- [ ] **Textos en `strings.xml`**: hoy todo el UI está hardcodeado en Kotlin y solo en
      español. No bloquea publicar; bloquea traducir.

## Infraestructura (el riesgo real, no lo mira Play)

- [x] **VPS como nodo primario** (7 ago): **contratado y desplegado** — Vultr São Paulo,
      `216.128.169.83`, PeerID `12D3KooWBwcbXveKDSf4LrH9DYnwMDAyagkzh2uPYZyWkeoVMuk5`, ya
      como primera línea de `Libp2pNode.DEFAULT_BOOTSTRAP` por TCP directo (sin Cloudflare).
      El Mac y el PC Windows siguen en la lista de **respaldo**: el bridge retira y escucha
      de todos los nodos, así que la caída de cualquiera —incluido el VPS— no corta la
      entrega. Latencia **p50 = 107 ms** desde La Paz (antes 146–163 ms vía Cloudflare).
      Runbook y pendientes de la máquina en la sección "Nodo primario en un VPS Linux" de
      [../infra/node/README.md](../infra/node/README.md).
- [x] **Copia de `node.key` del VPS fuera de la máquina** (8 ago): en
      `~/keystores/krypta/krypta-node-saopaulo.key` (permisos `600`, fuera del repo, junto al
      keystore de Android). **Verificada, no solo copiada**: el SHA-256 coincide con el del
      VPS y, al deserializarla con `crypto.UnmarshalPrivateKey`, deriva el PeerID real
      `12D3KooWBwcbXveKDSf4LrH9DYnwMDAyagkzh2uPYZyWkeoVMuk5` — o sea que sirve para resucitar
      el nodo con la misma identidad. Importaba porque si esa clave se pierde el nodo cambia
      de PeerID y **los móviles ya instalados dejan de encontrarlo**: habría que publicar otra
      versión de la app. Para restaurar: copiarla a `/var/lib/krypta/node.key` (dueño
      `krypta:krypta`, permisos `600`) antes de arrancar el servicio.
- [x] **Relay abierto sin límites** (8 sep 2026): topes **finitos y holgados** — 8 GiB y 6 h por
      conexión relayada (una llamada de vídeo consume ~112 MB/h, así que ningún uso legítimo se
      acerca) — y cupos de plazas subidos a 4096 reservas / 256 por IP / 2048 por ASN. Ojo con
      esto último: `WithInfiniteLimits()` **nunca** tocó los cupos, así que seguían los de
      fábrica (128 / 8 / **32 por ASN**) — y una ASN es una operadora móvil entera, o sea que
      el usuario 33 de la misma operadora se quedaba sin plaza de relay. **Pendiente de
      redesplegar** para estar en producción.
- [x] **Depósito en buzón sin restricción de origen** (8 sep 2026): era peor que "spam" — al
      llenar la cuota de un destinatario, un desconocido **dejaba sin entrega a sus contactos
      de verdad**. Ahora hay reparto justo por remitente con desalojo del acaparador, sin
      romper el caso legítimo del archivo troceado grande (`infra/node/mailbox.go`, tests en
      `mailbox_fairshare_test.go`). **Pendiente de redesplegar.**
- [x] **Monitorización** de los nodos (8 sep 2026): [`infra/node/check-nodes.sh`](../infra/node/check-nodes.sh)
      sondea los tres —buzón, wake, relay con límites finitos, ida y vuelta— y sale con error
      si alguno falla. Detecta también que un nodo se haya quedado con un binario viejo, que es
      justo lo que pasó ese día sin que nadie lo notara.
- [ ] **Programarlo** (cron en el VPS o launchd en la Mac) y decidir a dónde va el aviso: el
      script está, pero mientras no se lance solo, sigue habiendo que acordarse.
- [x] **Nodos de `DEFAULT_BOOTSTRAP` al día** (10 sep 2026): São Paulo redesplegado con el
      binario actual, y el respaldo pasa a ser un VPS nuevo en Dallas desplegado con ese mismo
      binario; los dos pasan `check-nodes.sh` entero. Los domésticos (Mac y Windows) salen de
      la lista y **siguen con el binario viejo**: solo importan mientras queden móviles con la
      versión anterior.

## Pruebas en vivo que no publicaría sin cerrar

Ver [PRUEBAS-PENDIENTES.md](PRUEBAS-PENDIENTES.md):

- [ ] **Cerrar la fuga de IP antes de publicar** (verificado el 10 sep 2026, ver
      `security-model.md` §5.1). Cualquiera que tenga tu PeerID —que se comparte por WhatsApp o
      QR— obtiene tu **IP pública en segundos**: el nodo entrega tus direcciones por `FindPeer`
      y el móvil, ante una conexión entrante por el relay, inicia el hole punching y manda sus
      direcciones públicas **antes** de que la app pueda descartar a un desconocido.
      Reproducible con `ip_leak_probe_test.go`. **Parcialmente cerrado el mismo día**: el
      `ConnectionGater` del puente ya corta al extraño que marca por el relay —verificado en el
      móvil, sin regresión— así que la IP ya no se entrega, y el **mDNS pasa a opt-in** (ya no
      se anuncia el PeerID a la WiFi de serie). Queda: que el nodo no reparta direcciones de
      móviles por `FindPeer` —y ojo, `dht.AddressFilter` **no** sirve: filtraría también los
      registros del rendezvous—, no anunciar direcciones de red local, y decidir si se ofrece un
      modo "solo relay" (los contactos ven la IP por diseño). Esto no es una nota de compatibilidad: es una promesa de
      privacidad, y la parte grave ya está tapada.
- [ ] §2 Verificación anti-MITM real entre dos móviles (la del 23 jul no vale: se comparó
      contra el propio PeerID).
- [ ] §3 Reinicio del móvil, cambio de red y persistencia > 6 h.
- [ ] Failover multinodo — **media prueba, sola**: el 10 sep 2026 un depósito aterrizó en el
      buzón de **Dallas**, o sea que el cliente cayó al segundo nodo por su cuenta cuando São
      Paulo no aceptó. Falta la otra mitad: que el destinatario **retire** de ese segundo nodo
      (hoy ese sobre sigue sin recoger). La prueba deliberada es parar São Paulo
      (`systemctl stop krypta-node`) y comprobar la entrega, ya no apagar el nodo del Mac.
- [ ] **§16 El ratchet, ya encendido** (10 sep 2026) — **PARCIAL**. Ese mismo día, con los dos
      móviles en el build nuevo, hubo **conversación real en los dos sentidos sin pérdidas**.
      Sigue sin probarse lo que de verdad podía romper: **pérdida de estado**, **reentrega del
      buzón**, **archivo grande cruzando un cambio de época** y **llamada**. Solo afecta a
      parejas donde ambos tengan este build, y `RATCHET_SEND = false` lo revierte — pero
      **esos cuatro escenarios son la prueba que no publicaría sin cerrar**, porque un mensaje
      que el otro extremo no pueda abrir se pierde.
