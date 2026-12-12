# Router Nativo

App Android nativa (Java) para controlar el módem **Huawei HG8145V5V3 (Telmex,
192.168.1.254)** sin WebView y sin JavaScript: habla directo con el módem por HTTP.

Puerto de la v1.0, que era para el FiberHome HG6145F de Totalplay. La interfaz
es la misma; lo que cambia es el protocolo con el que se habla al módem, tomado
de los scripts del módulo MaxG Router (`lib.sh`, `ctl.sh`, `ext.sh`) y de sus
parsers (`RouterState.kt`).

## Qué hace

- **Inicio de sesión** con el usuario y la contraseña del router. Se guardan solo
  en el celular (SharedPreferences), nunca en el repositorio.
- **Dispositivos**: lista propia (nombre + MAC) con estado bloqueado / con internet,
  bloqueo, desbloqueo, bloqueo temporal (se desbloquea solo en X minutos),
  bloquear todos / desbloquear todos, agregar y quitar.
- **Conectados**: lista de clientes WiFi del router con banda (2.4G / 5G), nombre,
  MAC, IP y tiempo conectado. Detecta MAC aleatorias (el segundo dígito en hexadecimal
  tiene el bit 2) y avisa cuando aparece un dispositivo nuevo o cuando un
  dispositivo conocido vuelve con otro MAC.
- **Horarios** (control parental): sin internet desde/hasta una hora, en los días
  elegidos, por dispositivo. El router sigue aplicando el horario aunque el
  celular esté apagado.
- **Vigilancia**: servicio en primer plano que mantiene la app atenta al router y
  avisa con notificaciones (dispositivo nuevo, MAC aleatoria, fin de bloqueo
  temporal).
- **Diagnóstico**: botón en el menú que prueba la conexión y muestra qué páginas
  del módem responden (sirve para confirmar las rutas HTTP del módem en tu red).

## Diseño

Interfaz neumórfica turquesa (referencia smart-home): fondo degradado menta→azul,
panel gris redondeado con marco blanco, tarjetas blancas con sombra suave, gráfica
de barras de estado, tarjeta de totales, chips cuadrados para las pestañas
(Dispositivos / Conectados / Horarios), interruptor animado por dispositivo
(con internet / bloqueado) y barra flotante degradada con Desbloquear / Agregar /
Bloquear. Tema solo claro.

Animaciones: entrada escalonada, cambio de pestaña con deslizamiento, lista que
aparece en cascada, interruptor "líquido", barras que crecen con rebote, números
que cuentan, punto de estado que pulsa, rebote al tocar, hero que se colapsa al
hacer scroll y diálogos con entrada suave. Las listas usan DiffUtil, así que el
sondeo cada 2 s ya no reinicia ni parpadea las tarjetas.

## Cómo se habla con el módem (importante)

La app no usa WebView. Usa `HttpURLConnection` con cookie de sesión
(`RouterClient.java`):

- **Login**: GET `/index.asp` con la cookie inicial
  `Cookie=body:Language:spanish:id=-1`, POST `/asp/GetRandCount.asp` para el
  token, y POST `/login.cgi` con `UserName` en claro, `PassWord` en base64,
  `Language=spanish` y `x.X_HW_Token`. La sesión llega en `Set-Cookie: sid=...`.
  Sin sesión, el módem devuelve la página "Waiting" (`top.location.replace`).
- **Clientes**: GET `/html/bbsp/common/GetLanUserDevInfo.asp`, constructores
  `new USERDevice(...)` (17 argumentos) y `new stWifiWorkingMode(...)` para
  la banda. Solo se muestran los equipos en línea; el módem devuelve el
  arreglo duplicado y se deduplica por MAC.
- **Filtro MAC**: GET `/html/bbsp/macfilter/macfilter.asp`, constructores
  `new stMacFilter(dominio, MAC, alias)`; `enableFilter` y `Mode`
  (`0` = lista negra, `1` = lista blanca). Bloquear: `set.cgi` con
  `x.MacFilterRight=1` y luego `add.cgi` con `x.SourceMACAddress` y
  `x.DeviceAlias`. Desbloquear: `del.cgi` con el dominio completo de la regla.
  Cada escritura lleva un token nuevo (`&x.X_HW_Token=...`).
- **Control parental**: GET `/html/bbsp/common/parentalctrlinfo.asp`, arreglos
  `ChildListArray` y `TemplatesListArray`. Las plantillas viven en
  `InternetGatewayDevice.X_HW_Security.ParentalCtrl.Templates.N`. Las ventanas
  de internet permitido se escriben como `Duration` con `DurationPolicy=1`
  ("Solo internet") y una fila por día (`RepeatDay` es un dígito: `0`=Todos,
  `1`=Lun ... `7`=Dom). El Huawei no tiene interruptor global de control
  parental en el protocolo documentado: el control se activa al vincular una
  plantilla con un MAC.

## ⚠️ NO VERIFICADO — hay que probarlo en tu red

**No se pudo probar la app contra el módem real** (desde aquí no se llega a
`192.168.1.254`). Las rutas vienen de los scripts del módulo MaxG Router, que
sí se probaron en el módem, pero esta app todavía no se ha probado contra el
módem real. Si algo falla, el diagnóstico lo dice claramente en vez de inventar
que funcionó.

En concreto, sin verificar contra el módem real:

- Que el login con token + base64 funcione desde la app (sin root, solo HTTP).
- Que la lista de clientes (`USERDevice`) traiga los equipos en línea con su banda.
- Que el bloqueo/desbloqueo por filtro MAC se confirme releyendo la lista.
- Que los horarios se creen, se lean agrupados y se quiten bien (la traducción
  de ventanas permitidas a filas `Duration` con `DurationPolicy=1` es la parte
  con más supuestos: si el módem no respeta la política 1 como "solo internet",
  los horarios no van a funcionar como se espera).
- Que el control parental no necesite ningún interruptor global además de
  vincular la plantilla (en el protocolo documentado no hay ninguno).

**Primer uso**: conéctate al WiFi de tu casa, abre la app, pon tus datos del
router y usa **⋮ → Probar conexión**. Si algo falla, el diagnóstico te dice
qué página no respondió; con eso se corrige la ruta en `RouterClient.java`.

## Privacidad

- No hay ninguna contraseña del router, clave WiFi, MAC ni número de serie en
  este repositorio.
- La contraseña del router solo vive en tu celular.
- El proyecto incluye un `debug.keystore` fijo para que los APK de depuración
  se instalen encima sin desinstalar (clave de depuración, no de publicación;
  su contraseña está en `app/build.gradle`).

## Compilar

El proyecto se compila con GitHub Actions (`.github/workflows/build.yml`):
Java 17, Gradle 8.7, `gradle assembleDebug`, y sube el APK de depuración como
artefacto `router-nativo`. Firma con el `debug.keystore` fijo del proyecto.

En local, con Android Studio / SDK instalado: abrir el proyecto y
`Run > Run 'app'`.
