package com.example.routerapp;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cliente HTTP directo al módem Huawei HG8145V5V3 (Telmex, 192.168.1.254).
 * Puerto de la v1.0 (FiberHome HG6145F de Totalplay) al Huawei; la API
 * pública no cambia, así que la UI no se toca.
 *
 * Protocolo tomado de los scripts del módulo MaxG Router (lib.sh, ctl.sh,
 * ext.sh) y de sus parsers en Kotlin (RouterState.kt). Sin root, sin WebView,
 * sin librerías nuevas: HttpURLConnection directo.
 *
 * - Sesión: GET /index.asp con la cookie inicial
 *   "Cookie=body:Language:spanish:id=-1"; luego POST /asp/GetRandCount.asp
 *   para el token (texto plano, primer [A-Za-z0-9]{8,}); luego POST
 *   /login.cgi con UserName en claro, PassWord en base64, Language=spanish
 *   y x.X_HW_Token. El módem devuelve la sesión en Set-Cookie: sid=...;
 *   se guarda en memoria y se manda en cada petición.
 * - Sin sesión válida el módem devuelve la página "Waiting"
 *   (top.location.replace + &lt;title&gt;Waiting) o la pantalla de login.
 *   fetchPage() vuelve a entrar sola una vez con las credenciales
 *   guardadas en memoria (como fetchp() de ctl.sh).
 * - Escritura: cada POST lleva un token nuevo (POST /asp/GetRandCount.asp)
 *   y el cuerpo termina en &amp;x.X_HW_Token=&lt;token&gt;. Rutas set.cgi /
 *   add.cgi / del.cgi con x=&lt;dominio&gt; y RequestFile=&lt;página .asp&gt;.
 * - Clientes: /html/bbsp/common/GetLanUserDevInfo.asp, constructores
 *   new USERDevice(...) (17 argumentos: dominio, IP, MAC, puerto, tipo IP,
 *   tipo de equipo, estado, pt, tiempo, host, v4, v6, ..., alias, ...,
 *   lease, última vez) y new stWifiWorkingMode(...) para la banda.
 *   El módem devuelve el arreglo duplicado: se deduplica por MAC y solo
 *   se muestran los equipos en línea (la pestaña es "Conectados").
 * - Filtro MAC: /html/bbsp/macfilter/macfilter.asp, constructores
 *   new stMacFilter(dominio, MAC, alias); enableFilter '1'/'0' y
 *   Mode '0' = lista negra, '1' = lista blanca. Bloquear: primero
 *   set.cgi MacFilterRight=1 y luego add.cgi con SourceMACAddress y
 *   DeviceAlias. Desbloquear: del.cgi con el dominio completo de la regla.
 *   La app supone lista negra (Mode 0, el valor por defecto del módem);
 *   si el filtro está en lista blanca, blockMac() se niega y lo dice.
 * - Control parental: /html/bbsp/common/parentalctrlinfo.asp, arreglos
 *   ChildListArray y TemplatesListArray. Plantillas en
 *   InternetGatewayDevice.X_HW_Security.ParentalCtrl.Templates.N, con
 *   UrlFilter, Duration y MAC hijos. Las ventanas de internet permitido
 *   de la app se escriben como Duration con DurationPolicy=1
 *   ("Solo internet"); RepeatDay del Huawei es UN dígito por fila
 *   (0=Todos, 1=Lun ... 7=Dom), así que una ventana de varios días se
 *   escribe como una fila por día y al leer se agrupan por
 *   (inicio, fin, política). El Huawei no tiene interruptor global de
 *   control parental en el protocolo documentado: el control se activa
 *   al vincular una plantilla con un MAC, así que set_parental_control_info
 *   se acepta sin hacer nada.
 *
 * SIN VERIFICAR todavía contra el módem real: todo el protocolo viene de
 * los scripts del módulo MaxG Router (que sí se probaron en el módem), pero
 * esta app aún no se ha probado en la red de Alejandro. El diagnóstico
 * (⋮ → Probar conexión) dice qué páginas responden y qué no.
 */
public class RouterClient {

    public static final String BASE = "http://192.168.1.254";

    private static final String INDEX_PAGE = "index.asp";
    private static final String TOKEN_PAGE = "asp/GetRandCount.asp";
    private static final String LOGIN_CGI = "login.cgi";
    private static final String DEVICES_PAGE = "html/bbsp/common/GetLanUserDevInfo.asp";
    private static final String MAC_PAGE = "html/bbsp/macfilter/macfilter.asp";
    private static final String PC_INFO_PAGE = "html/bbsp/common/parentalctrlinfo.asp";
    private static final String WLAN_PAGE = "html/amp/wlanbasic/WlanTelmex.asp";
    private static final String WLAN_MF_PAGE = "html/bbsp/wlanmacfilter/wlanmacfilter.asp";

    private static final String PC = "InternetGatewayDevice.X_HW_Security.ParentalCtrl";
    private static final String RF_TEMPLATE = "html/bbsp/parentalctrl/parentalctrltemplate.asp";
    private static final String RF_URL = "html/bbsp/parentalctrl/parentalctrlurl.asp";
    private static final String RF_TIME = "html/bbsp/parentalctrl/parentalctrltime.asp";
    private static final String RF_MAC = "html/bbsp/parentalctrl/parentalctrlmac.asp";
    private static final String MF_X = "InternetGatewayDevice.X_HW_Security";
    private static final String MF_LIST_X = "InternetGatewayDevice.X_HW_Security.MacFilter";

    private static final String INITIAL_COOKIE = "Cookie=body:Language:spanish:id=-1";

    private static final Pattern MAC_RE =
            Pattern.compile("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}");
    private static final Pattern TOKEN_RE = Pattern.compile("[A-Za-z0-9]{8,}");
    private static final Pattern LOGIN_MARKERS = Pattern.compile(
            "txt_Username|name=\"?UserName\"?|id=\"?loginbutton", Pattern.CASE_INSENSITIVE);
    private static final int TIMEOUT_MS = 15000;

    private String cookie = null;   // valor del encabezado Cookie en cada petición
    private String lastUser = null; // solo en memoria, para renovar la sesión
    private String lastPass = null;

    public RouterClient() {
    }

    // ------------------------------------------------------------------ tipos

    public static class Result<T> {
        public final boolean ok;
        public final T data;
        public final String error;
        public final String note;

        private Result(boolean ok, T data, String error, String note) {
            this.ok = ok;
            this.data = data;
            this.error = error;
            this.note = note;
        }

        public static <T> Result<T> ok(T data) {
            return new Result<T>(true, data, null, null);
        }

        public static <T> Result<T> ok(T data, String note) {
            return new Result<T>(true, data, null, note);
        }

        public static <T> Result<T> fail(String error) {
            return new Result<T>(false, null, error, null);
        }
    }

    public static class PcState {
        public boolean ready = false;
        public boolean enabled = false;
        public JSONArray templates = new JSONArray();
        public JSONArray binds = new JSONArray();
        public String note = "";
    }

    private static class Resp {
        int code;
        String body;
        String location;
        String setCookie;
    }

    // ------------------------------------------------------------------ HTTP

    private Resp request(String pathOrUrl, String method, String body, String contentType) {
        Resp r = new Resp();
        HttpURLConnection c = null;
        try {
            String urlStr = pathOrUrl.startsWith("http") ? pathOrUrl : BASE + "/" + pathOrUrl;
            URL url = new URL(urlStr);
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            // NO seguir redirecciones: igual que curl/wget/nc en lib.sh de
            // MaxG Router. Si login.cgi responde 302 con Set-Cookie: sid=...,
            // seguirla pierde la cookie de la respuesta intermedia y la
            // página final (login, sin sesión) hace creer que el módem
            // rechazó las credenciales.
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod(method);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) RouterNativo/1.1");
            c.setRequestProperty("Accept", "text/html,application/json,*/*");
            c.setRequestProperty("Referer", BASE + "/");
            c.setRequestProperty("Accept-Language", "es-MX,es;q=0.9,en;q=0.8");
            if (cookie != null) c.setRequestProperty("Cookie", cookie);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", contentType);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                c.setRequestProperty("Content-Length", Integer.toString(bytes.length));
                OutputStream os = c.getOutputStream();
                os.write(bytes);
                os.flush();
                os.close();
            }
            r.code = c.getResponseCode();
            r.location = c.getHeaderField("Location");
            r.setCookie = c.getHeaderField("Set-Cookie");
            captureSid(c);
            InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            r.body = in == null ? "" : readAll(in);
        } catch (Exception e) {
            r.code = -1;
            r.body = "";
            r.location = null;
            r.setCookie = null;
        } finally {
            if (c != null) c.disconnect();
        }
        return r;
    }

    /** Si la respuesta trae Set-Cookie: sid=..., esa pasa a ser la cookie de sesión. */
    private void captureSid(HttpURLConnection c) {
        try {
            Map<String, List<String>> headers = c.getHeaderFields();
            if (headers == null) return;
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() == null || !e.getKey().equalsIgnoreCase("Set-Cookie")) continue;
                for (String v : e.getValue()) {
                    if (v == null) continue;
                    String t = v.trim();
                    if (t.regionMatches(true, 0, "sid=", 0, 4)) {
                        int sc = t.indexOf(';');
                        cookie = sc > 0 ? t.substring(0, sc) : t;
                        return;
                    }
                }
            }
        } catch (Exception e) {
            // nada
        }
    }

    private String readAll(InputStream in) {
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String enc(String s) {
        if (s == null) return "";
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** Primeros n caracteres del cuerpo, en una sola línea (para el diagnóstico). */
    private static String preview(String body, int n) {
        if (body == null) return "(vacío)";
        String t = body.replaceAll("\\s+", " ").trim();
        if (t.length() == 0) return "(vacío)";
        return t.length() <= n ? t : t.substring(0, n) + "…";
    }

    /** Solo el nombre de la cookie (antes del '='), sin exponer su valor. */
    private static String cookieName(String setCookie) {
        if (setCookie == null || setCookie.length() == 0) return "ninguna";
        int eq = setCookie.indexOf('=');
        return eq > 0 ? setCookie.substring(0, eq) : setCookie;
    }

    private static String codeText(Resp r) {
        return r.code == -1 ? "sin respuesta" : "HTTP " + r.code;
    }

    /** Última línea del cuerpo que contiene needle, o "" si no hay ninguna. */
    private static String lastLineWith(String body, String needle) {
        if (body == null) return "";
        String found = "";
        for (String line : body.split("\n")) {
            if (line.contains(needle)) found = line;
        }
        return found;
    }

    // ------------------------------------------------- parseo de constructores
    // Igual que ctorArgs() de RouterState.kt: extrae los argumentos de cada
    // `new Nombre("..","..",...)` de una línea, respetando las comillas y
    // desescapando \xHH (p. ej. \x3a = ':') y \c.

    private static List<List<String>> ctorArgs(String line, String name) {
        List<List<String>> out = new ArrayList<List<String>>();
        if (line == null) return out;
        String needle = "new " + name + "(";
        int idx = line.indexOf(needle);
        while (idx >= 0) {
            int i = idx + needle.length();
            List<String> args = new ArrayList<String>();
            boolean closed = false;
            while (i < line.length()) {
                char c = line.charAt(i);
                if (c == ' ' || c == '\t' || c == ',') { i++; continue; }
                if (c == ')') { i++; closed = true; break; }
                if (c == '"') {
                    StringBuilder sb = new StringBuilder();
                    i++;
                    while (i < line.length()) {
                        char ch = line.charAt(i);
                        if (ch == '\\' && i + 1 < line.length()) {
                            char n = line.charAt(i + 1);
                            if (n == 'x' && i + 3 < line.length()) {
                                Integer v = null;
                                try {
                                    v = Integer.parseInt(line.substring(i + 2, i + 4), 16);
                                } catch (Exception e) {
                                    v = null;
                                }
                                if (v != null) {
                                    sb.append((char) v.intValue());
                                    i += 4;
                                    continue;
                                }
                            }
                            sb.append(n);
                            i += 2;
                            continue;
                        }
                        if (ch == '"') { i++; break; }
                        sb.append(ch);
                        i++;
                    }
                    args.add(sb.toString());
                    continue;
                }
                break;
            }
            if (closed && !args.isEmpty()) out.add(args);
            idx = line.indexOf(needle, idx + 1);
        }
        return out;
    }

    /** La página "Waiting" que el módem manda cuando la sesión no es válida. */
    private static boolean isStub(String body) {
        if (body == null) return false;
        String low = body.toLowerCase();
        return low.contains("top.location.replace") && low.contains("<title>waiting");
    }

    /** ¿Es la pantalla de login? (marcas de lib.sh: logged_in). */
    private static boolean isLoginPage(String body) {
        if (body == null) return true;
        return LOGIN_MARKERS.matcher(body).find();
    }

    /** ¿El cuerpo es una página interna con sesión válida? */
    private static boolean loggedIn(String body) {
        if (body == null || body.length() == 0) return false;
        return !isStub(body) && !isLoginPage(body);
    }

    // ------------------------------------------------------- token y escritura

    /** Token nuevo: POST /asp/GetRandCount.asp (igual que gettok() en ctl.sh). */
    private Result<String> getToken() {
        Resp r = request(TOKEN_PAGE, "POST", "", "application/x-www-form-urlencoded");
        if (r.code == -1) return Result.fail("Sin respuesta del módem al pedir token.");
        if (r.code != 200) return Result.fail("El módem contestó HTTP " + r.code + " al pedir token.");
        if (r.body == null) return Result.fail("El módem no devolvió token.");
        String t = r.body.replace("\uFEFF", "").replace("\r", "").replace("\n", "").replace(" ", "");
        Matcher m = TOKEN_RE.matcher(t);
        if (!m.find()) {
            return Result.fail("El módem no devolvió token (respuesta: " + preview(r.body, 120) + ").");
        }
        return Result.ok(m.group());
    }

    /** GET con renovación de sesión: si sale la página "Waiting" y hay
     * credenciales guardadas en memoria, vuelve a entrar una vez y reintenta. */
    private Resp fetchPage(String path) {
        Resp r = request(path, "GET", null, null);
        if (r.code == 200 && r.body != null && isStub(r.body)
                && lastUser != null && lastPass != null) {
            if (login(lastUser, lastPass).ok) r = request(path, "GET", null, null);
        }
        return r;
    }

    /** POST con token nuevo (igual que write() en ctl.sh/ext.sh).
     * true si el módem respondió y no devolvió la página "Waiting". */
    private boolean write(String cgiPath, String data) {
        for (int attempt = 0; attempt < 2; attempt++) {
            Result<String> tok = getToken();
            if (!tok.ok) return false;
            String body = (data == null || data.length() == 0 ? "" : data + "&")
                    + "x.X_HW_Token=" + tok.data;
            Resp r = request(cgiPath, "POST", body, "application/x-www-form-urlencoded");
            if (r.code == -1) return false;
            if (r.body != null && isStub(r.body)) {
                if (attempt == 0 && lastUser != null && lastPass != null
                        && login(lastUser, lastPass).ok) continue;
                return false;
            }
            return true;
        }
        return false;
    }

    /** "2:45" -> "2 h 45 min" (tiempo conectado, igual que la WebUI). */
    private static String fmtTime(String t) {
        if (t == null) return "";
        Matcher m = Pattern.compile("^(\\d+):(\\d+)$").matcher(t.trim());
        if (!m.matches()) return t;
        int h;
        try {
            h = Integer.parseInt(m.group(1));
        } catch (Exception e) {
            return t;
        }
        return (h > 0 ? h + " h " : "") + m.group(2) + " min";
    }

    // ------------------------------------------------------------------ login

    /**
     * Inicio de sesión del Huawei (igual que router_login() en lib.sh):
     * GET /index.asp con la cookie inicial, POST /asp/GetRandCount.asp
     * para el token, POST /login.cgi con UserName en claro y PassWord en
     * base64. La sesión (sid=...) llega en Set-Cookie y se verifica
     * pidiendo /index.asp.
     */
    public Result<Boolean> login(String user, String pass) {
        lastUser = user;
        lastPass = pass;
        cookie = INITIAL_COOKIE;
        Resp idx = request(INDEX_PAGE, "GET", null, null);
        if (idx.code == -1) {
            return Result.fail("Sin respuesta del módem (¿estás en su Wi-Fi? " + BASE + ").");
        }
        Result<String> tok = getToken();
        if (!tok.ok) return Result.fail("No se pudo pedir el token al módem: " + tok.error);
        // El base64 va codificado como formulario: puede traer '+' y '/',
        // y un '+' sin codificar el módem lo lee como espacio.
        String body = "UserName=" + enc(user)
                + "&PassWord=" + enc(Base64.encodeToString(
                        pass.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP))
                + "&Language=spanish&x.X_HW_Token=" + enc(tok.data);
        Resp r = request(LOGIN_CGI, "POST", body, "application/x-www-form-urlencoded");
        if (r.code == -1) return Result.fail("Sin respuesta del módem al entrar (login.cgi).");
        if (cookie == null || !cookie.toLowerCase().startsWith("sid=")) {
            return Result.fail("El módem no entregó sesión (HTTP " + r.code
                    + (r.location != null ? ", redirige a " + r.location : "")
                    + "). Respuesta: " + preview(r.body, 200));
        }
        Resp check = request(INDEX_PAGE, "GET", null, null);
        if (check.code != -1 && loggedIn(check.body)) return Result.ok(true);
        return Result.fail("El módem no aceptó el login (usuario o contraseña).");
    }

    /** ¿Hay sesión válida? GET /index.asp y ver que no sea login ni "Waiting". */
    public boolean hasValidSession() {
        Resp r = request(INDEX_PAGE, "GET", null, null);
        return r.code == 200 && loggedIn(r.body);
    }

    public boolean looksLoggedIn() {
        return hasValidSession();
    }

    // ------------------------------------------------------------- filtro MAC

    /** MACs bloqueados: mapa MAC -> dominio completo de la regla
     * (InternetGatewayDevice.X_HW_Security.MacFilter.N), que es lo que
     * necesita unblockMac() para borrarla. */
    public Result<Map<String, String>> getBlockedMacsWithIndex() {
        Resp r = fetchPage(MAC_PAGE);
        if (r.code == -1) return Result.fail("Sin respuesta del módem al leer el filtro MAC.");
        if (r.body == null || isStub(r.body)) {
            return Result.fail("El módem no entregó el filtro MAC (sin sesión). Inicia sesión primero.");
        }
        Map<String, String> out = new LinkedHashMap<String, String>();
        String line = lastLineWith(r.body, "var MacFilter");
        for (List<String> a : ctorArgs(line, "stMacFilter")) {
            if (a.size() < 3) continue;
            String mac = a.get(1).toUpperCase();
            if (MAC_RE.matcher(mac).matches()) out.put(mac, a.get(0));
        }
        return Result.ok(out);
    }

    public Result<List<String>> getBlockedMacs() {
        Result<Map<String, String>> r = getBlockedMacsWithIndex();
        if (!r.ok) return Result.fail(r.error);
        return Result.ok(new ArrayList<String>(r.data.keySet()));
    }

    /** Modo actual del filtro MAC: "black" (lista negra, Mode 0) o
     * "white" (lista blanca, Mode 1); "" si no se pudo leer. */
    public String getMacFilterMode() {
        Resp r = fetchPage(MAC_PAGE);
        if (r.code == -1 || r.body == null) return "";
        Matcher m = Pattern.compile("\\bMode\\s*=\\s*'(\\d)'").matcher(r.body);
        if (!m.find()) return "";
        return "1".equals(m.group(1)) ? "white" : "black";
    }

    /**
     * Bloquea un MAC, igual que mfblock() en ctl.sh: primero activa el
     * filtro (set.cgi MacFilterRight=1) y luego agrega la regla con
     * SourceMACAddress y DeviceAlias. Se verifica releyendo la lista.
     * En modo lista blanca no se bloquea: agregar un MAC ahí lo permitiría.
     */
    public Result<Boolean> blockMac(String mac) {
        String m = mac.toUpperCase();
        if (!MAC_RE.matcher(m).matches()) return Result.fail("MAC no válido: " + mac);
        String mode = getMacFilterMode();
        if ("white".equals(mode)) {
            return Result.fail("El filtro MAC está en modo lista blanca: agregar un MAC "
                    + "lo permitiría, no lo bloquearía. Cambia el modo a lista negra en el módem.");
        }
        if (!write("set.cgi?x=" + MF_X + "&RequestFile=" + MAC_PAGE, "x.MacFilterRight=1")) {
            return Result.fail("El módem no respondió al activar el filtro MAC.");
        }
        if (!write("add.cgi?x=" + MF_LIST_X + "&RequestFile=" + MAC_PAGE,
                "x.SourceMACAddress=" + enc(m) + "&x.DeviceAlias=dispositivo")) {
            return Result.fail("El módem no respondió al bloquear.");
        }
        Result<Map<String, String>> list = getBlockedMacsWithIndex();
        if (list.ok && list.data.containsKey(m)) return Result.ok(true);
        return Result.fail("El módem respondió, pero el MAC no aparece bloqueado. "
                + "Revisa el Diagnóstico.");
    }

    /**
     * Desbloquea un MAC borrando su regla, igual que mfunblock() en ctl.sh:
     * del.cgi con el dominio completo de la regla.
     */
    public Result<Boolean> unblockMac(String mac) {
        String m = mac.toUpperCase();
        Result<Map<String, String>> list = getBlockedMacsWithIndex();
        if (!list.ok) return Result.fail(list.error);
        String dn = list.data.get(m);
        if (dn == null || dn.length() == 0) {
            return Result.fail("Ese MAC no aparece como bloqueado en el router.");
        }
        if (!write("del.cgi?x=" + MF_LIST_X + "&RequestFile=" + MAC_PAGE, dn + "=")) {
            return Result.fail("El módem no respondió al desbloquear.");
        }
        Result<Map<String, String>> after = getBlockedMacsWithIndex();
        if (after.ok && !after.data.containsKey(m)) return Result.ok(true);
        return Result.fail("El módem respondió, pero el MAC sigue bloqueado.");
    }

    // -------------------------------------------------------------- clientes

    /**
     * Lista de equipos conectados con
     * /html/bbsp/common/GetLanUserDevInfo.asp: constructores USERDevice
     * (17 argumentos) y stWifiWorkingMode para la banda. Solo los que
     * están en línea; el módem devuelve el arreglo duplicado y se
     * deduplica por MAC.
     */
    public Result<List<Models.ClientDevice>> getClients() {
        Resp r = fetchPage(DEVICES_PAGE);
        if (r.code == -1) return Result.fail("Sin respuesta del módem al pedir la lista de clientes.");
        if (r.body == null || isStub(r.body)) {
            return Result.fail("El módem no entregó la lista de clientes (sin sesión). "
                    + "Inicia sesión primero.");
        }
        List<Models.ClientDevice> clients = parseDevices(r.body);
        if (clients.isEmpty()) {
            return Result.ok(new ArrayList<Models.ClientDevice>(),
                    "El módem no devolvió equipos conectados en GetLanUserDevInfo.asp.");
        }
        return Result.ok(clients);
    }

    private List<Models.ClientDevice> parseDevices(String body) {
        Map<String, String> wm = new LinkedHashMap<String, String>();
        String wifiLine = lastLineWith(body, "var WifiWorkingModes");
        for (List<String> a : ctorArgs(wifiLine, "stWifiWorkingMode")) {
            if (a.size() > 3) wm.put(a.get(3).toUpperCase(), a.get(1));
        }
        Map<String, Models.ClientDevice> byMac = new LinkedHashMap<String, Models.ClientDevice>();
        String devLine = lastLineWith(body, "var UserDevinfo");
        for (List<String> a : ctorArgs(devLine, "USERDevice")) {
            if (a.size() < 17) continue;
            String ip = a.get(1);
            String mac = a.get(2).toUpperCase();
            String status = a.get(6);
            String pt = a.get(7);
            String time = a.get(8);
            String host = a.get(9);
            String v4 = a.get(10);
            String alias = a.get(13);
            if ("0".equals(v4)) continue;
            if (!"online".equalsIgnoreCase(status)) continue;
            String mode = wm.get(mac);
            String band;
            if (mode != null && mode.contains("5")) band = "5G";
            else if (mode != null && mode.contains("2.4")) band = "2.4G";
            else if ("WIFI".equalsIgnoreCase(pt)) band = "WiFi";
            else band = "LAN";
            String name = alias != null && alias.length() > 0 ? alias : host;
            byMac.put(mac, new Models.ClientDevice(band, name, mac, ip, fmtTime(time)));
        }
        return new ArrayList<Models.ClientDevice>(byMac.values());
    }

    // ------------------------------------------------------- control parental

    /**
     * Traduce las llamadas de control parental de la app (mismos nombres y
     * datos que usaba la v1.0 de FiberHome) al protocolo CGI del Huawei.
     * ScheduleManager no cambia: sigue mandando "set_parental_control_*"
     * con action add/edit/delete y los mismos campos.
     */
    public Result<JSONObject> pcPost(String method, JSONObject data) {
        try {
            if ("set_parental_control_template".equals(method)) return pcTemplate(data);
            if ("set_parental_control_time_info".equals(method)) return pcTimeInfo(data);
            if ("set_parental_mac_template_info".equals(method)) return pcMacTemplate(data);
            if ("set_parental_control_info".equals(method)) {
                // El Huawei no tiene interruptor global de control parental
                // en el protocolo documentado: el control se activa al
                // vincular una plantilla con un MAC. Se acepta sin hacer nada.
                return Result.ok(new JSONObject());
            }
            return Result.fail("Método de control parental no soportado en Huawei: " + method);
        } catch (Exception e) {
            return Result.fail("Error en control parental (" + method + "): " + e.getMessage());
        }
    }

    /** Plantilla: add.cgi con x.Name y fechas; delete con del.cgi. */
    private Result<JSONObject> pcTemplate(JSONObject d) {
        String action = d.optString("action", "add");
        if ("delete".equals(action)) {
            String tidx = d.optString("parental_control_index", "");
            if (tidx.length() == 0) return Result.fail("Falta el índice de la plantilla.");
            String dn = PC + ".Templates." + tidx;
            if (!write("del.cgi?x=" + PC + ".Templates&RequestFile=" + RF_TEMPLATE, dn + "=")) {
                return Result.fail("El módem no respondió al borrar la plantilla.");
            }
            return Result.ok(new JSONObject());
        }
        if ("edit".equals(action)) {
            // El Huawei no edita plantillas: se borra la vieja y se crea de nuevo.
            String tidx = d.optString("parental_control_index", d.optString("template_index", ""));
            if (tidx.length() > 0) {
                write("del.cgi?x=" + PC + ".Templates&RequestFile=" + RF_TEMPLATE,
                        PC + ".Templates." + tidx + "=");
            }
        }
        String name = d.optString("Name", "");
        if (name.length() == 0) return Result.fail("Falta el nombre de la plantilla.");
        if (!write("add.cgi?x=" + PC + ".Templates&RequestFile=" + RF_TEMPLATE,
                "x.Name=" + enc(name) + "&x.StartDate=2026-01-01&x.EndDate=2030-01-01")) {
            return Result.fail("El módem no respondió al crear la plantilla.");
        }
        // Sin filtro de URLs: solo horarios (como en la v1.0, UrlFilterRight=0).
        Result<PcState> st = getPcState();
        if (st.ok && st.data != null) {
            for (int i = 0; i < st.data.templates.length(); i++) {
                JSONObject t = st.data.templates.optJSONObject(i);
                if (t != null && name.equals(t.optString("Name"))) {
                    write("set.cgi?x=" + PC + ".Templates." + t.optString("template_index")
                            + "&RequestFile=" + RF_TEMPLATE, "x.UrlFilterRight=0");
                    break;
                }
            }
        }
        return Result.ok(new JSONObject());
    }

    /**
     * Horario de una plantilla: las ventanas de internet permitido de la
     * app se escriben como Duration con DurationPolicy=1 ("Solo internet").
     * RepeatDay del Huawei es un dígito por fila (0=Todos, 1=Lun ... 7=Dom),
     * así que una ventana de varios días se escribe como una fila por día.
     * Edit = borrar las filas viejas del grupo y crear las nuevas.
     */
    private Result<JSONObject> pcTimeInfo(JSONObject d) {
        String action = d.optString("action", "add");
        String tidx = d.optString("template_index", "");
        if (tidx.length() == 0) return Result.fail("Falta el índice de la plantilla.");
        if ("delete".equals(action)) {
            if (!pcDeleteDurations(d)) {
                return Result.fail("El módem no respondió al borrar el horario.");
            }
            return Result.ok(new JSONObject());
        }
        if ("edit".equals(action)) {
            if (!pcDeleteDurations(d)) {
                return Result.fail("El módem no respondió al borrar el horario anterior.");
            }
        }
        String start = d.optString("StartTime", "");
        String end = d.optString("EndTime", "");
        if (start.length() == 0 || end.length() == 0) {
            return Result.fail("Falta la hora del horario.");
        }
        List<String> digits = repeatDayToDigits(d.optString("RepeatDay", ""));
        for (String dg : digits) {
            String body = "x.DurationPolicy=1"
                    + "&x.StartTime=" + enc(start)
                    + "&x.EndTime=" + enc(end)
                    + "&x.RepeatDay=" + dg;
            if (!write("add.cgi?x=" + PC + ".Templates." + tidx + ".Duration&RequestFile=" + RF_TIME, body)) {
                return Result.fail("El módem no respondió al guardar el horario (día " + dg + ").");
            }
        }
        return Result.ok(new JSONObject());
    }

    /** Borra las filas Duration de un grupo (time_indices si viene, si no time_index). */
    private boolean pcDeleteDurations(JSONObject d) {
        JSONArray arr = d.optJSONArray("time_indices");
        if (arr != null && arr.length() > 0) {
            for (int i = 0; i < arr.length(); i++) {
                String dn = arr.optString(i);
                if (dn.length() == 0) continue;
                String parent = dn.contains(".")
                        ? dn.substring(0, dn.lastIndexOf('.')) : PC + ".Templates";
                if (!write("del.cgi?x=" + parent + "&RequestFile=" + RF_TIME, dn + "=")) return false;
            }
            return true;
        }
        String dn = d.optString("time_index", "");
        if (dn.length() == 0) return true;
        String parent = dn.contains(".")
                ? dn.substring(0, dn.lastIndexOf('.')) : PC + ".Templates";
        return write("del.cgi?x=" + parent + "&RequestFile=" + RF_TIME, dn + "=");
    }

    /** Vincular un MAC con una plantilla: add.cgi con MACAddress,
     * Description y TemplateInst; delete con del.cgi. */
    private Result<JSONObject> pcMacTemplate(JSONObject d) {
        String action = d.optString("action", "add");
        if ("delete".equals(action)) {
            String idx = d.optString("mac_template_index", "");
            if (idx.length() == 0) return Result.fail("Falta el índice del vínculo.");
            if (!write("del.cgi?x=" + PC + ".MAC&RequestFile=" + RF_MAC, idx + "=")) {
                return Result.fail("El módem no respondió al quitar el vínculo.");
            }
            return Result.ok(new JSONObject());
        }
        if ("edit".equals(action)) {
            String idx = d.optString("mac_template_index", "");
            if (idx.length() > 0) {
                write("del.cgi?x=" + PC + ".MAC&RequestFile=" + RF_MAC, idx + "=");
            }
        }
        String mac = d.optString("MACAddress", "").toUpperCase();
        String desc = d.optString("Description", "rp");
        String tid = d.optString("TemplateInst", "");
        if (mac.length() == 0 || tid.length() == 0) {
            return Result.fail("Falta el MAC o la plantilla para vincular.");
        }
        if (!write("add.cgi?x=" + PC + ".MAC&RequestFile=" + RF_MAC,
                "x.MACAddress=" + enc(mac) + "&x.Description=" + enc(desc)
                        + "&x.TemplateInst=" + enc(tid))) {
            return Result.fail("El módem no respondió al vincular el equipo.");
        }
        return Result.ok(new JSONObject());
    }

    /** "Mon,Tue" -> ["1","2"]; vacío o desconocido -> ["0"] (Todos). */
    private static List<String> repeatDayToDigits(String days) {
        List<String> out = new ArrayList<String>();
        if (days != null) {
            for (String p : days.split(",")) {
                String t = p.trim();
                String dg = null;
                if ("Mon".equalsIgnoreCase(t)) dg = "1";
                else if ("Tue".equalsIgnoreCase(t)) dg = "2";
                else if ("Wed".equalsIgnoreCase(t)) dg = "3";
                else if ("Thu".equalsIgnoreCase(t)) dg = "4";
                else if ("Fri".equalsIgnoreCase(t)) dg = "5";
                else if ("Sat".equalsIgnoreCase(t)) dg = "6";
                else if ("Sun".equalsIgnoreCase(t)) dg = "7";
                else if ("0".equals(t) || "Todos".equalsIgnoreCase(t)) dg = "0";
                if (dg != null && !out.contains(dg)) out.add(dg);
            }
        }
        if (out.isEmpty()) out.add("0");
        if (out.contains("0")) {
            out.clear();
            out.add("0");
        }
        return out;
    }

    private static String dayDigitToName(String dg) {
        if ("1".equals(dg)) return "Mon";
        if ("2".equals(dg)) return "Tue";
        if ("3".equals(dg)) return "Wed";
        if ("4".equals(dg)) return "Thu";
        if ("5".equals(dg)) return "Fri";
        if ("6".equals(dg)) return "Sat";
        if ("7".equals(dg)) return "Sun";
        return "";
    }

    /** Estado del control parental. Lee parentalctrlinfo.asp y arma las
     * plantillas (con "Name", "template_index" y "time") y los vínculos
     * (con "MACAddress", "mac_template_index" y "TemplateInst") en el
     * mismo formato que usaba la v1.0, para que ScheduleManager no cambie. */
    public Result<PcState> getPcState() {
        PcState st = new PcState();
        Resp r = fetchPage(PC_INFO_PAGE);
        if (r.code == -1) {
            st.note = "Sin respuesta del módem al leer el control parental.";
            return Result.ok(st);
        }
        if (r.body == null || isStub(r.body)) {
            st.note = "El módem no entregó el control parental (sin sesión). Inicia sesión primero.";
            return Result.ok(st);
        }
        if (!r.body.contains("ChildListArray") && !r.body.contains("TemplatesListArray")) {
            st.note = "La página de control parental no trae ChildListArray ni "
                    + "TemplatesListArray (otro formato de firmware).";
            return Result.ok(st);
        }
        parseParental(r.body, st);
        st.ready = true;
        st.enabled = true;
        if (st.templates.length() == 0 && st.binds.length() == 0) {
            st.note = "Control parental leído: no hay plantillas ni equipos vinculados.";
        }
        return Result.ok(st);
    }

    /** Parsea parentalctrlinfo.asp (igual que parseParental() en
     * RouterState.kt): identifica constructores por el dominio
     * (Templates.N, UrlFilter, Duration, MAC.N). */
    private void parseParental(String body, PcState st) {
        List<JSONObject> tmpls = new ArrayList<JSONObject>();
        List<JSONObject> durs = new ArrayList<JSONObject>();
        List<JSONObject> kids = new ArrayList<JSONObject>();
        Pattern macPat = Pattern.compile("^([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}$");
        Pattern timePat = Pattern.compile("^\\d{1,2}:\\d{2}$");
        Pattern digitPat = Pattern.compile("^\\d+$");
        Pattern dayPat = Pattern.compile("^[0-7]$");
        if (body == null) return;
        for (String line : body.split("\n")) {
            if (!line.contains("ChildListArray") && !line.contains("TemplatesListArray")) continue;
            Matcher nm = Pattern.compile("new ([A-Za-z0-9_]+)\\(").matcher(line);
            List<String> names = new ArrayList<String>();
            while (nm.find()) {
                if (!names.contains(nm.group(1))) names.add(nm.group(1));
            }
            for (String name : names) {
                for (List<String> a : ctorArgs(line, name)) {
                    if (a.isEmpty()) continue;
                    String dom = a.get(0);
                    List<String> rest = a.subList(1, a.size());
                    try {
                        if (dom.contains("ParentalCtrl.Templates.")
                                && !dom.contains(".UrlFilter") && !dom.contains(".Duration")) {
                            String id = dom.substring(dom.lastIndexOf('.') + 1);
                            String tname = "";
                            for (String s : rest) {
                                if (s.trim().length() > 0 && !digitPat.matcher(s).matches()
                                        && !s.contains("InternetGatewayDevice")) { tname = s; break; }
                            }
                            if (tname.length() == 0) tname = "Plantilla " + id;
                            List<String> flags = new ArrayList<String>();
                            for (String s : rest) if ("0".equals(s) || "1".equals(s)) flags.add(s);
                            JSONObject t = new JSONObject();
                            t.put("domain", dom);
                            t.put("id", id);
                            t.put("name", tname);
                            t.put("urlFilterRight", flags.size() > 0 ? flags.get(0) : JSONObject.NULL);
                            t.put("urlFilterPolicy", flags.size() > 1 ? flags.get(1) : JSONObject.NULL);
                            t.put("durationRight", flags.size() > 2 ? flags.get(2) : JSONObject.NULL);
                            t.put("durationPolicy", flags.size() > 3 ? flags.get(3) : JSONObject.NULL);
                            tmpls.add(t);
                        } else if (dom.contains(".UrlFilter.")) {
                            // Se lee pero no se usa: la app solo maneja horarios.
                        } else if (dom.contains(".Duration.")) {
                            List<String> times = new ArrayList<String>();
                            for (String s : rest) if (timePat.matcher(s).matches()) times.add(s);
                            String day = "";
                            for (String s : rest) if (dayPat.matcher(s).matches()) { day = s; break; }
                            String policy = rest.isEmpty() ? "" : rest.get(rest.size() - 1);
                            JSONObject du = new JSONObject();
                            du.put("domain", dom);
                            du.put("start", times.size() > 0 ? times.get(0) : "");
                            du.put("end", times.size() > 1 ? times.get(1) : "");
                            du.put("day", day);
                            du.put("policy", policy);
                            durs.add(du);
                        } else if (dom.contains("ParentalCtrl.MAC.")) {
                            String mac = "";
                            for (String s : rest) if (macPat.matcher(s).matches()) { mac = s; break; }
                            String desc = "";
                            for (String s : rest) {
                                if (s.trim().length() > 0 && !s.equals(mac)
                                        && !s.contains("InternetGatewayDevice")
                                        && !digitPat.matcher(s).matches()) { desc = s; break; }
                            }
                            String tid = "";
                            for (int i = rest.size() - 1; i >= 0; i--) {
                                if (digitPat.matcher(rest.get(i)).matches()) { tid = rest.get(i); break; }
                            }
                            JSONObject k = new JSONObject();
                            k.put("domain", dom);
                            k.put("mac", mac);
                            k.put("desc", desc);
                            k.put("templateId", tid);
                            kids.add(k);
                        }
                    } catch (Exception e) {
                        // nada
                    }
                }
            }
        }
        try {
            for (JSONObject t : tmpls) {
                JSONObject tj = new JSONObject();
                tj.put("Name", t.optString("name"));
                tj.put("template_index", t.optString("id"));
                String tdom = t.optString("domain");
                JSONArray time = new JSONArray();
                Map<String, JSONObject> groups = new LinkedHashMap<String, JSONObject>();
                Map<String, List<String>> groupDays = new LinkedHashMap<String, List<String>>();
                for (JSONObject du : durs) {
                    if (!du.optString("domain").startsWith(tdom + ".Duration")) continue;
                    String key = du.optString("start") + "|" + du.optString("end")
                            + "|" + du.optString("policy");
                    JSONObject g = groups.get(key);
                    if (g == null) {
                        g = new JSONObject();
                        g.put("time_index", du.optString("domain"));
                        g.put("time_indices", new JSONArray());
                        g.put("StartTime", du.optString("start"));
                        g.put("EndTime", du.optString("end"));
                        g.put("DurationPolicy", du.optString("policy"));
                        groups.put(key, g);
                        groupDays.put(key, new ArrayList<String>());
                    }
                    ((JSONArray) g.get("time_indices")).put(du.optString("domain"));
                    String dg = du.optString("day");
                    List<String> dl = groupDays.get(key);
                    if (dg.length() > 0 && !dl.contains(dg)) dl.add(dg);
                }
                for (Map.Entry<String, JSONObject> e : groups.entrySet()) {
                    JSONObject g = e.getValue();
                    g.put("RepeatDay", daysToNames(groupDays.get(e.getKey())));
                    time.put(g);
                }
                tj.put("time", time);
                st.templates.put(tj);
            }
            for (JSONObject k : kids) {
                JSONObject b = new JSONObject();
                b.put("MACAddress", k.optString("mac"));
                b.put("mac_template_index", k.optString("domain"));
                b.put("TemplateInst", k.optString("templateId"));
                b.put("Description", k.optString("desc"));
                st.binds.put(b);
            }
        } catch (Exception e) {
            st.note = "Error al leer el control parental: " + e.getMessage();
        }
    }

    /** ["1","2"] -> "Mon,Tue"; ["0"] -> todos los días. */
    private static String daysToNames(List<String> digits) {
        if (digits == null || digits.isEmpty()) return "";
        if (digits.contains("0")) return "Mon,Tue,Wed,Thu,Fri,Sat,Sun";
        String[] order = {"1", "2", "3", "4", "5", "6", "7"};
        StringBuilder sb = new StringBuilder();
        for (String o : order) {
            if (digits.contains(o)) {
                if (sb.length() > 0) sb.append(',');
                sb.append(dayDigitToName(o));
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ diagnóstico

    /** Prueba la conexión y dice qué páginas del Huawei responden.
     * Sin sesión, casi todas devuelven la página "Waiting": primero hay
     * que iniciar sesión en la app. No cambia nada. */
    public Result<String> diagnose() {
        StringBuilder sb = new StringBuilder();
        sb.append("Router: ").append(BASE).append(" (Huawei HG8145V5V3, Telmex)\n\n");
        Resp root = request("", "GET", null, null);
        sb.append("1. Página principal (/): ").append(codeText(root)).append("\n");
        sb.append("   texto: ").append(preview(root.body, 200)).append("\n");
        sb.append("   cookie: ").append(cookieName(root.setCookie)).append("\n");
        Resp idx = request(INDEX_PAGE, "GET", null, null);
        sb.append("2. Login (").append(INDEX_PAGE).append("): ").append(codeText(idx));
        if (idx.body != null) {
            sb.append(" | parece pantalla de login: ").append(isLoginPage(idx.body) ? "sí" : "no");
            sb.append(" | página 'Waiting' (sin sesión): ").append(isStub(idx.body) ? "sí" : "no");
        }
        sb.append("\n");
        Result<String> tok = getToken();
        sb.append("   token (POST ").append(TOKEN_PAGE).append("): ")
                .append(tok.ok ? "sí, " + tok.data.length() + " caracteres" : "NO: " + tok.error)
                .append("\n");
        Resp dev = fetchPage(DEVICES_PAGE);
        sb.append("3. Clientes WiFi (").append(DEVICES_PAGE).append("): ").append(codeText(dev));
        if (dev.body != null) {
            sb.append(" | 'Waiting': ").append(isStub(dev.body) ? "sí" : "no");
            List<Models.ClientDevice> cl = parseDevices(dev.body);
            sb.append(" | equipos USERDevice en línea: ").append(cl.size());
            sb.append(" | WifiWorkingModes: ").append(dev.body.contains("WifiWorkingModes") ? "sí" : "no");
        }
        sb.append("\n");
        Resp mf = fetchPage(MAC_PAGE);
        sb.append("4. Filtro MAC (").append(MAC_PAGE).append("): ").append(codeText(mf));
        if (mf.body != null) {
            sb.append(" | 'Waiting': ").append(isStub(mf.body) ? "sí" : "no");
            String line = lastLineWith(mf.body, "var MacFilter");
            sb.append(" | reglas stMacFilter: ").append(ctorArgs(line, "stMacFilter").size());
            Matcher en = Pattern.compile("enableFilter\\s*=\\s*'(\\d)'").matcher(mf.body);
            if (en.find()) sb.append(" | enableFilter: ").append(en.group(1));
            Matcher mo = Pattern.compile("\\bMode\\s*=\\s*'(\\d)'").matcher(mf.body);
            if (mo.find()) {
                sb.append(" | Mode: ").append(mo.group(1))
                        .append(" (0=lista negra, 1=lista blanca)");
            }
        }
        sb.append("\n");
        Resp pc = fetchPage(PC_INFO_PAGE);
        sb.append("5. Control parental (").append(PC_INFO_PAGE).append("): ").append(codeText(pc));
        if (pc.body != null) {
            sb.append(" | 'Waiting': ").append(isStub(pc.body) ? "sí" : "no");
            sb.append(" | ChildListArray: ").append(pc.body.contains("ChildListArray") ? "sí" : "no");
            sb.append(" | TemplatesListArray: ").append(pc.body.contains("TemplatesListArray") ? "sí" : "no");
            PcState st = new PcState();
            parseParental(pc.body, st);
            sb.append(" | plantillas: ").append(st.templates.length());
            sb.append(" | equipos vinculados: ").append(st.binds.length());
        }
        sb.append("\n");
        sb.append("6. Páginas del panel (sin sesión devuelven 'Waiting'):\n");
        String[] pages = {RF_TEMPLATE, RF_TIME, RF_MAC, RF_URL, WLAN_PAGE, WLAN_MF_PAGE};
        for (String pg : pages) {
            Resp p = fetchPage(pg);
            sb.append("   - ").append(pg).append(": ").append(codeText(p));
            if (p.body != null && isStub(p.body)) sb.append(" (Waiting)");
            sb.append("\n");
        }
        sb.append("7. Sesión ahora: ")
                .append(hasValidSession() ? "válida" : "no válida (inicia sesión primero)")
                .append("\n");
        sb.append("\nSin sesión, el módem devuelve la página 'Waiting' en casi todo: ")
                .append("primero inicia sesión en la app y vuelve a probar. Si alguna ")
                .append("página dice 'sin respuesta' o 'no se encontró', esa ruta hay que ")
                .append("confirmarla en la red de tu casa y corregirla en RouterClient.java.");
        return Result.ok(sb.toString());
    }
}
