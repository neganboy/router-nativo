# Router Nativo

App Android nativa (Java) para controlar el router **FiberHome HG6145F (Totalplay,
192.168.100.1)** sin WebView y sin JavaScript: habla directo con el router por HTTP.

Hecha desde cero tomando la lógica y las funciones del repositorio original
`Router-app` (dispositivos, bloqueos, horarios / control parental, avisos), pero
con interfaz 100% nativa y un diseño distinto y más limpio.

## Qué hace

- **Inicio de sesión** con el usuario y la contraseña del router. Se guardan solo
  en el celular (SharedPreferences), nunca en el repositorio.
- **Dispositivos**: lista propia (nombre + MAC) con estado bloqueado / con internet,
  bloqueo, desbloqueo, bloqueo temporal (se desbloquea solo en X minutos),
  bloquear todos / desbloquear todos, agregar y quitar.
- **Conectados**: lista de clientes WiFi del router con banda (2.4G / 5G), nombre,
  MAC, IP y velocidad. Detecta MAC aleatorias (el segundo dígito en hexadecimal
  tiene el bit 2) y avisa cuando aparece un dispositivo nuevo o cuando un
  dispositivo conocido vuelve con otro MAC.
- **Horarios** (control parental): sin internet desde/hasta una hora, en los días
  elegidos, por dispositivo. El router sigue aplicando el horario aunque el
  celular esté apagado.
- **Vigilancia**: servicio en primer plano que mantiene la app atenta al router y
  avisa con notificaciones (dispositivo nuevo, MAC aleatoria, fin de bloqueo
  temporal).
- **Diagnóstico**: botón en el menú que prueba la conexión y muestra qué páginas
  y formularios del router se pudieron descubrir (sirve para confirmar las rutas
  HTTP del router en tu red).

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

## Cómo se habla con el router (importante)

La app no usa WebView. Usa `HttpURLConnection` con cookies de sesión
(`RouterClient.java`):

- **Login**: descarga `login_inter.html`, lee la acción del formulario y envía
  `user_name` / `loginpp` (los mismos campos que usaba la app original).
- **Clientes**: descubre la página de clientes WiFi siguiendo los enlaces/iframes
  de la página principal y lee la tabla (bandas `2.4G WIFI CLIENTS LIST` /
  `5G WIFI CLIENTS LIST`, MAC, IP, velocidad), igual que hacía el código original.
- **Filtro MAC**: descarga `mac_filter_inter.html`, lee la tabla `mac_filter_List`
  y envía los mismos campos que usaba el código original (`mac_address`,
  `mac_start_hour/min`, `mac_end_hour/min`, `mac_enable`).
- **Control parental**: usa los mismos métodos y datos que usaba el código
  original (`set_parental_control_template`, `set_parental_control_time_info`,
  `set_parental_mac_template_info`, `set_parental_control_info`, con
  `parental_control_info` y `mac_template_data`).

## ⚠️ NO VERIFICADO — hay que probarlo en tu red

**No pude probar la app contra el router real** (desde aquí no se llega a
`192.168.100.1`). Lo que el código original probaba era el comportamiento a
través del WebView; la ruta HTTP exacta que hay detrás de algunas acciones no
quedó escrita en ese código, así que la app la **descubre en tiempo de
ejecución** leyendo las páginas del router (acción del formulario, funciones
`doSave`/`doDelete`, punto de entrada XHR del control parental). Si no la puede
descubrir, la app lo dice claramente en vez de inventar que funcionó.

En concreto, sin verificar contra el router real:

- La URL/formulario exacto del login y de la sesión (la app lo descubre del
  formulario de `login_inter.html`).
- La petición exacta que hay detrás de `doSave()` / `doDelete()` del filtro MAC.
- La URL exacta de la lista de clientes WiFi.
- La URL exacta del `XHR.post` del control parental y el método de lectura de
  su estado.

**Primer uso**: conéctate al WiFi de tu casa, abre la app, pon tus datos del
router y usa **⋮ → Probar conexión**. Si algo falla, el diagnóstico te dice
qué página o formulario no se pudo descubrir; con eso se corrige la ruta en
`RouterClient.java`.

## Privacidad

- No hay ninguna contraseña, clave WiFi, MAC, número de serie ni keystore en
  este repositorio.
- La contraseña del router solo vive en tu celular.

## Compilar

El proyecto se compila con GitHub Actions (`.github/workflows/build.yml`):
Java 17, Gradle 8.7, `gradle assembleDebug`, y sube el APK de depuración como
artefacto `router-nativo`. No usa ningún keystore.

En local, con Android Studio / SDK instalado: abrir el proyecto y
`Run > Run 'app'`.
