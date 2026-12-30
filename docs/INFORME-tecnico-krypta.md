# Krypta: informe técnico

30 de diciembre de 2026 · 4000MSNM S.R.L.

## Resumen

Krypta es una aplicación de mensajería para Android, cifrada de extremo a extremo, que funciona sin servidor central, sin cuentas y sin número de teléfono. Los teléfonos se encuentran y se hablan directamente por internet. Si el destinatario está desconectado, el mensaje espera cifrado en un nodo que no puede leerlo.

La desarrolla y opera 4000MSNM S.R.L. Está publicada en Google Play para todo el público desde el 14 de diciembre de 2026, y la versión vigente es la 1.9.1, aceptada el 26 de diciembre. El código es público, con licencia MIT o Apache-2.0.

|  | Mensajería convencional | Krypta |
| --- | --- | --- |
| Identidad | Número de teléfono o cuenta | Un par de claves creado en el teléfono; la clave pública es la dirección |
| Directorio de usuarios | En el servidor de la empresa | No existe |
| Ruta del mensaje | Siempre por el servidor | Directa entre teléfonos; por un nodo solo si hace falta |
| Avisos en segundo plano | Servicio de Google o de Apple | Canal propio con el nodo |
| Qué guarda el servidor | Cuentas y, según el servicio, contactos o copias | Sobres cifrados en espera, 7 días como máximo |

Tres límites importan al evaluarla: solo existe para Android, su protocolo propio no ha tenido una revisión de seguridad independiente, y la entrega con la app cerrada aún falla en algunos teléfonos. Se detallan más abajo.

## Qué ofrece al usuario

Krypta cubre lo habitual de una conversación entre dos personas. Para añadir a alguien basta con pegar su código o escanear su QR.

- **Mensajes:** texto, fotos, GIF y stickers, notas de voz, archivos de hasta 8 MB, respuestas con cita y confirmación de lectura.
- **Llamadas:** de voz y de vídeo, cifradas.
- **Verificación del contacto:** número de seguridad de 60 dígitos, igual en los dos teléfonos, o lectura de un QR.
- **Control:** bloqueo de contactos, borrado de chats y avisos que pueden ocultar el texto o también el nombre.
- **Protección en el teléfono:** bloqueo con huella, cara o PIN, y capturas del sistema bloqueadas dentro del chat.
- **Copia de seguridad:** un archivo `.krbk` cifrado con la frase del usuario. Guarda la identidad y los contactos, no los mensajes.

No hay grupos, uso en varios dispositivos ni mensajes que se borren solos.

## Arquitectura

Cada teléfono es un nodo completo de una red entre pares (P2P), construida sobre go-libp2p. Los nodos de infraestructura ayudan a encontrarse, reenvían cuando la red no permite la vía directa y guardan lo que no se pudo entregar.

![Arquitectura de Krypta: dos teléfonos y las cuatro funciones del nodo](informe-tecnico/arquitectura.svg)

El recorrido de un mensaje es este:

1. **Encontrarse.** Cada pareja calcula, con un secreto que solo ella conoce, un punto de encuentro que cambia cada día. Los dos teléfonos lo anuncian y lo buscan en una tabla distribuida (DHT). Quien no tenga el secreto no puede calcularlo.
2. **Conectar.** Los teléfonos intentan una conexión directa a través de los routers (*hole punching*). Si no es posible, el tráfico pasa por el relay del nodo, todavía cifrado de extremo a extremo.
3. **Entregar.** El receptor guarda el mensaje y después confirma. Sin esa confirmación, el emisor deposita el sobre cifrado en el buzón.
4. **Avisar.** El nodo indica al teléfono que tiene correo por una conexión propia, sin contenido ni remitente. El teléfono lo recoge y lo confirma, y solo entonces el nodo lo borra.
5. **Reintentar.** Si ninguna vía funciona, el mensaje queda como fallido y se reintenta solo.

El teléfono acepta y abre conexiones únicamente con sus contactos y con los nodos configurados. Así, un desconocido que tenga el código de un usuario no puede conectarse a su teléfono para averiguar su IP.

Las llamadas usan canales propios sobre la misma red, sin WebRTC. La voz va en Opus a 24 kbps y el vídeo en H.264 a 320×240 y unos 250 kbps. Si la red se satura, el vídeo descarta cuadros para que la voz no se corte.

## Criptografía y protocolo

Krypta usa algoritmos estándar y un protocolo de sesión propio, publicado byte a byte en español e inglés. El contenido lleva dos capas independientes: la del transporte, entre cada par de equipos, y la de extremo a extremo, que solo abren los dos teléfonos.

| Uso | Algoritmo |
| --- | --- |
| Identidad | Ed25519 |
| Acuerdo de claves | X25519 |
| Derivación de claves | HKDF-SHA256 y HMAC-SHA256 |
| Cifrado del contenido | AES-256-GCM |
| Transporte | Noise o TLS 1.3, de libp2p |
| Base de datos local | SQLCipher, con la clave protegida por el Android Keystore |
| Copia de seguridad | PBKDF2-HMAC-SHA256 (310.000 iteraciones) y AES-256-GCM |

### Identidad y secreto de pareja

El teléfono crea su par de claves en el primer arranque. La clave pública va dentro del PeerID, que es la dirección del usuario. Con el PeerID del otro, cada teléfono calcula el mismo secreto compartido, sin servidor de claves. De él se derivan, por separado, las claves de sesión, el punto de encuentro diario y las etiquetas del buzón.

El único hueco para un intermediario es sustituir el PeerID mientras se comparte. Para detectarlo están el número de seguridad y el QR.

### Doble ratchet por épocas

Es una variante propia del *Double Ratchet* de Signal, pensada para una red sin servidor de claves previas. Cada mensaje propone una clave nueva, y la sesión pasa a la época siguiente en cuanto los dos lados tienen la del otro. Cada mensaje se cifra con una clave de un solo uso, y si un teléfono pierde su estado, la sesión se recupera sin ayuda de un servidor.

El diseño busca secreto hacia adelante: que robar las claves hoy no permita leer lo de ayer. **Está desplegado, pero no se presenta como garantía.** La primera época de cada conversación no lo tiene, varios casos límite no se han probado entre dos teléfonos reales y nadie externo lo ha revisado.

### Tamaños y llamadas

Los mensajes se rellenan hasta tamaños fijos, de modo que un texto corto, una confirmación de lectura y una señal de llamada miden lo mismo en la red. Las fotos y los archivos siguen distinguiéndose. Cada llamada usa una clave nueva, a la que los dos teléfonos aportan 32 bytes aleatorios.

### Versiones

La versión actual del protocolo es la 4. Cada teléfono anuncia la suya dentro del cifrado, y cada función se activa por contacto según lo que ambos admiten. Así conviven versiones distintas mientras los usuarios actualizan.

## Tecnología propia

Lo propio de Krypta es el protocolo y la forma de combinar piezas conocidas para que una mensajería funcione sin servidor central ni servicios de Google. Los algoritmos de cifrado no son inventados.

| Pieza propia | Qué resuelve |
| --- | --- |
| Punto de encuentro diario por pareja | Sustituye al directorio central de usuarios |
| Doble ratchet por épocas | Renueva las claves sin servidor de claves previas y recupera sesiones rotas |
| Buzón ciego | Entrega diferida bajo etiquetas opacas que cambian cada semana; el disco del nodo no guarda remitente ni destinatario |
| Canal de aviso (*wake*) | Avisa al instante sin pasar por Google |
| Entrega con confirmación | Un mensaje solo se da por enviado si quedó guardado en el otro teléfono o en el buzón |
| Filtro y gestión de conexiones | Limita con quién conecta el teléfono y prefiere la vía directa |
| Llamadas sobre libp2p | Voz y vídeo sin WebRTC ni servidores de medios |
| Nodo de infraestructura | Un solo programa con las cuatro funciones, que cualquiera puede instalar |
| Permanencia en Android | Mantiene la recepción sin Google, con medidas contra la congelación de apps en teléfonos Transsion |
| Formato de copia `.krbk` | Traslada la identidad a otro teléfono sin nube |

El buzón ciego se usa con los contactos cuya app ya lo anuncia. Con versiones antiguas, el nodo guarda remitente y destinatario junto al sobre cifrado.

**De terceros:** go-libp2p (red, DHT, relay, QUIC), las bibliotecas criptográficas de Go y de Android, SQLCipher, Android Keystore, los códecs del teléfono, ZXing (QR) y Caddy (TLS en los nodos). HKDF es la única primitiva criptográfica con implementación propia, comprobada con los vectores oficiales del RFC 5869.

## Qué protege y qué no

Krypta protege el contenido frente a todos salvo los dos extremos. No oculta los metadatos al operador del nodo, y ese es el mayor límite de su modelo.

| Quién | Qué puede ver | Qué no puede hacer |
| --- | --- | --- |
| Operador del nodo | Qué teléfonos se conectan, desde qué IP y cuándo; qué parejas comparten punto de encuentro cada día; el volumen que pasa por el relay | Leer los mensajes o alterarlos sin que se note |
| Proveedor de internet | Que el usuario conecta con un nodo o con otro teléfono, cuándo y con qué volumen | Leer el contenido |
| Un contacto | Lo que se le envía y, con conexión directa, la IP | Leer las conversaciones con otras personas |
| Un desconocido con el PeerID | Si el usuario está en línea | Conectar con su teléfono o leer algo |
| Quien copie los archivos del teléfono | Datos cifrados, salvo excepciones como la identidad si falla el Keystore | Abrir el historial sin las claves del Keystore |

Otros límites declarados:

- **Un solo operador.** Los dos nodos son de 4000MSNM S.R.L. La app permite configurar otros, pero hoy no hay operadores independientes en la lista por defecto.
- **Teléfono comprometido.** Nada protege frente a programas con acceso total al dispositivo.
- **Robo de identidad.** Quien robe la identidad y actúe con ella puede suplantar a los contactos ante su dueño. Todavía no se puede revocar.
- **Computación cuántica.** No hay cifrado poscuántico. El diseño está escrito, sin implementar.
- **Pérdida del teléfono.** La copia no incluye los mensajes, así que se pierde el historial.

## Infraestructura y base técnica

La red pública funciona con dos nodos en dos países y dos proveedores: São Paulo (Vultr), el principal, y Dallas (InterServer), el de respaldo. Los teléfonos se conectan a los dos. Una comprobación automática prueba el buzón, el aviso y el relay cada 15 minutos.

El registro de los nodos no contiene identificadores de usuario, direcciones IP ni etiquetas del buzón. El trabajo pesado (cifrar, almacenar, procesar audio y vídeo) lo hacen los teléfonos. Todavía no se ha hecho una prueba de carga.

| Componente | Tecnología |
| --- | --- |
| Aplicación | Kotlin y Jetpack Compose, desde Android 11 |
| Red en el teléfono | go-libp2p en Go, compilado como biblioteca nativa; TCP, QUIC y WebSocket seguro |
| Base de datos | Room sobre SQLCipher |
| Nodo | Un solo programa en Go; Caddy para TLS en el puerto 443 |
| Tamaño del código | Unas 25.000 líneas de producción y 21.000 de pruebas |

La biblioteca de red es reproducible: el mismo commit da exactamente los mismos bytes, lo que permite comprobar que corresponde al código publicado. Se ha verificado en un solo equipo, no entre sistemas operativos distintos.

## Calidad y cuestiones abiertas

Todas las comprobaciones hechas hasta hoy son del propio proyecto. No existe una revisión de seguridad independiente.

- **Pruebas automáticas:** 603 pruebas de Kotlin y las suites de Go de la red y del nodo, ejecutadas el 30 de diciembre de 2026 sin fallos. Incluyen secuencias aleatorias del ratchet con pérdidas, desorden y relojes desajustados.
- **Modelos formales:** tres modelos parciales en Tamarin, una herramienta de verificación de protocolos. Reproducen dos fallos ya conocidos y verifican que la versión 4 cierra uno de ellos. No cubren el protocolo completo.
- **Revisiones internas:** seis entre septiembre y diciembre de 2026, publicadas con sus hallazgos y su seguimiento. La última, asistida por IA, dejó 21 hallazgos; ninguno permite a un tercero leer mensajes y casi todos están corregidos.
- **Especificación pública:** 16 propiedades y 16 debilidades conocidas, numeradas para que un revisor pueda contrastarlas.

El desarrollo usa asistencia de IA, declarada en el historial público de cambios.

Quedan cuatro cuestiones abiertas:

1. **Entrega con la app cerrada.** En un teléfono TECNO, el sistema congela la app en segundo plano. Los mensajes llegan entonces al abrirla y una llamada puede no sonar; el buzón conserva los mensajes 7 días. La 1.9.1 corrige la causa encontrada, pero falta medirla durante horas de uso y probar otras marcas.
2. **Pruebas entre dos teléfonos.** La mensajería, los archivos y las llamadas se han probado en vivo. Varios casos límite de la versión 4 y correcciones recientes solo tienen pruebas automáticas.
3. **Conexión directa en redes móviles.** No se ha medido qué parte de las conexiones lo consigue y cuál necesita el relay.
4. **Revisión independiente.** La especificación en inglés, los modelos y la lista de debilidades están preparados para ella.

## Próximos pasos técnicos

Lo primero es cerrar las cuestiones abiertas, antes de añadir funciones. Después, las líneas previstas son:

- **Menos metadatos:** sumar operadores de nodos independientes y evitar que el nodo vea qué parejas se buscan.
- **Rotación y revocación de identidad:** diseñada, sin implementar.
- **Cifrado poscuántico híbrido con ML-KEM-768:** diseñado y medido. Se implementará después de una revisión externa del protocolo.

No hay versión para iPhone prevista: iOS no permite mantener una conexión propia en segundo plano, y eso obligaría a rediseñar los avisos.

## Documentación pública

- [Código fuente](https://github.com/dasilvabalautaro/Krypta)
- [Especificación del protocolo, en inglés](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/ESPECIFICACION-protocolo.en.md) y [en español](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/ESPECIFICACION-protocolo.md)
- [Modelo de seguridad](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/security-model.md)
- [Arquitectura](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/architecture.md)
- [Modelos formales](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/formal/README.md)
- [Última revisión interna](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/AUDITORIA-2026-12-18.md)

Contacto: 4000MSNM S.R.L., info@4000msnm.com.
