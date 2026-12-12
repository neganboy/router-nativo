package com.example.routerapp;

import org.json.JSONArray;
import org.json.JSONObject;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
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
 * Cliente HTTP directo al router FiberHome HG6145F (Totalplay, 192.168.100.1).
 * Sustituye al WebView + panel.js / watcher.js de la app original.
 *
 * CONFIRMADO el 2026-12-10 leyendo js/xhr.js del propio router: toda la API
 * es XHR contra ../cgi-bin/ajax (desde html/ es /cgi-bin/ajax), con
 * ajaxmethod=<nombre> y sessionid pedido con get_refresh_sessionid antes de
 * cada POST. Ver xhrGet()/xhrPost().
 * CONFIRMADO el 2026-12-10 leyendo js/aes.js y js/login_inter.js del router:
 * - Login: XHR.post("do_login") con login_name=fhencrypt(user),
 *   xt_yhm=fhencrypt(user), username=user (en claro) y
 *   loginpd=fhencrypt(pass). fhencrypt cifra con AES/CBC/Pkcs7, clave y IV
 *   iguales a U, donde U es el centro de acsRandom (get_acs_random):
 *   U = acsRandom.substring(6) sin los últimos 7 caracteres; el resultado
 *   es el cifrado en hexadecimal en MAYÚSCULAS. Ver fhencrypt().
 * - Clientes: XHR.get("get_lan_status") (lista DHCP con MACAddress,
 *   HostName y Layer2Interface; "WLANConfiguration" = WiFi) y
 *   XHR.get("get_ipv4_lan_info") en wifi_list_inter.html. get_lan_status
 *   exige sesión (sin login devuelve session_valid 0).
 * - Filtro MAC: lectura XHR.get("get_ipv4_mac_filter_info") (mac_filter_data
 *   con ipv4_mac_filter_index y MAC; mac_filter_mode.MACFMode black/white/
 *   timelimit); guardar/borrar XHR.post("set_ipv4_mac_filter_info") con
 *   action "add"/"edit"/"delete" e ipv4_mac_filter_index.
 * SIN VERIFICAR (UNVERIFIED) todavía: los campos exactos de tiempo/modo al
 * agregar una regla MAC (cola de doSave) y los métodos set_* de control
 * parental; se preguntan en diagnose() y, si no se pueden confirmar, se
 * devuelve un error claro en vez de inventar que funcionó.
 *
 * Datos confirmados en el código original:
 * - Login: página login_inter.html, campos user_name / loginpp, botón login_btn.
 * - Filtro MAC: página mac_filter_inter.html, tabla mac_filter_List, campos
 *   mac_address, mac_start_hour/min, mac_end_hour/min, mac_enable, funciones
 *   doSave() / doDelete(idx). Bloqueo de 00:00 a 23:59.
 * - Clientes: se navega por los textos "Status" > "Wireless Status" >
 *   "WIFI Client List"; la tabla trae banda (2.4G / 5G), nombre, MAC, IP y
 *   velocidad ("Receiving Rate").
 * - Control parental: página parental_control_inter.html, métodos XHR.post
 *   set_parental_control_template, set_parental_control_time_info,
 *   set_parental_mac_template_info y set_parental_control_info, con los datos
 *   parental_control_info y mac_template_data.
 */
public class RouterClient {

    public static final String BASE = "http://192.168.100.1";
    // Las páginas del firmware viven bajo html/ (la página raíz las lista
    // como html/login_inter.html, etc.); pedirlas en la raíz da HTTP 400.
    private static final String LOGIN_PAGE = "html/login_inter.html";
    private static final String MAIN_PAGE = "html/main_inter.html";
    private static final String MAC_PAGE = "html/mac_filter_inter.html";
    private static final String PC_PAGE = "html/parental_control_inter.html";
    // Endpoint XHR del router (js/xhr.js: var ajaxcgi = "../cgi-bin/ajax").
    private static final String CGI = "cgi-bin/ajax";

    private static final Pattern MAC_RE =
            Pattern.compile("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}");
    private static final int TIMEOUT_MS = 15000;

    private static boolean cookieInit = false;
    private String pcEndpoint = null; // descubierto en tiempo de ejecución
    private boolean pcEndpointTried = false;

    public RouterClient() {
        synchronized (RouterClient.class) {
            if (!cookieInit) {
                CookieHandler.setDefault(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
                cookieInit = true;
            }
        }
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
            c.setInstanceFollowRedirects(true);
            c.setRequestMethod(method);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) RouterNativo/1.0");
            c.setRequestProperty("Accept", "text/html,application/json,*/*");
            c.setRequestProperty("Referer", BASE + "/");
            c.setRequestProperty("Accept-Language", "es-MX,es;q=0.9,en;q=0.8");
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

    private String formBody(Map<String, String> fields) {
        StringBuilder sb = new StringBuilder();
        try {
            for (Map.Entry<String, String> e : fields.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8"));
                sb.append('=');
                sb.append(URLEncoder.encode(e.getValue(), "UTF-8"));
            }
        } catch (Exception e) {
            // nada
        }
        return sb.toString();
    }

    private String resolve(String pageUrl, String rel) {
        if (rel == null || rel.length() == 0) return pageUrl;
        if (rel.startsWith("http")) return rel;
        if (rel.startsWith("/")) return BASE + rel;
        int slash = pageUrl.lastIndexOf('/');
        return pageUrl.substring(0, slash + 1) + rel;
    }

    // ------------------------------------------------------- API XHR (cgi-bin/ajax)
    // Protocolo exacto de js/xhr.js del router:
    // - GET:  ajaxcgi?ajaxmethod=<metodo>&...&_=aleatorio
    // - POST: primero GET get_refresh_sessionid, se agrega data.sessionid y se
    //   hace POST url-encoded con Content-type application/x-www-form-urlencoded
    //   y cuerpo ajaxmethod=<metodo>&campo=valor&...&_=aleatorio
    // - la respuesta es JSON; si trae session_valid == 0 hay que volver a entrar.
    // - el cifrado fhencrypt está comentado en xhr.js: no se usa.

    /** Codifica método + campos como lo hace _encode_new() en xhr.js. */
    private String xhrEncode(String method, Map<String, String> fields) {
        Map<String, String> all = new LinkedHashMap<String, String>();
        if (fields != null) all.putAll(fields);
        all.put("ajaxmethod", method);
        all.put("_", Double.toString(Math.random()));
        return formBody(all);
    }

    /** Parsea la respuesta JSON del CGI (con el reemplazo _point_ -> "." de parseData). */
    private Result<JSONObject> parseXhr(Resp r) {
        if (r.code == -1 || r.body == null) return Result.fail("Sin respuesta del router.");
        if (r.code != 200) return Result.fail("El router contestó HTTP " + r.code + ".");
        try {
            String t = r.body.replace("_point_", ".").trim();
            return Result.ok(new JSONObject(t));
        } catch (Exception e) {
            return Result.fail("Respuesta no JSON del router: " + preview(r.body, 120));
        }
    }

    /** XHR.get(metodo, campos): GET a cgi-bin/ajax. */
    public Result<JSONObject> xhrGet(String method, Map<String, String> fields) {
        String q = xhrEncode(method, fields);
        return parseXhr(request(CGI + "?" + q, "GET", null, null));
    }

    /** XHR.post(metodo, campos): pide sessionid y luego POST a cgi-bin/ajax. */
    public Result<JSONObject> xhrPost(String method, Map<String, String> fields) {
        Result<JSONObject> s = xhrGet("get_refresh_sessionid", null);
        if (!s.ok) return Result.fail("No se pudo pedir sessionid: " + s.error);
        String sid = s.data.optString("sessionid", "");
        if (sid.length() == 0) return Result.fail("El router no devolvió sessionid.");
        Map<String, String> all = new LinkedHashMap<String, String>();
        if (fields != null) all.putAll(fields);
        all.put("sessionid", sid);
        String body = xhrEncode(method, all);
        Resp r = request(CGI, "POST", body, "application/x-www-form-urlencoded");
        return parseXhr(r);
    }

    // ------------------------------------------------------- cifrado fhencrypt
    // js/aes.js del router: al cargar la página pide XHR.get("get_acs_random")
    // y guarda acs_random = respuesta.acsRandom. random_acs() es
    // acs_random.substring(6) sin los últimos 7 caracteres; ese valor U se
    // usa como clave Y como IV. encrypt() es CryptoJS.AES.encrypt con
    // Utf8.parse, modo CBC y relleno Pkcs7; devuelve el cifrado en hex y
    // fhencrypt lo pasa a MAYÚSCULAS.

    /** Pide el valor aleatorio del router (get_acs_random). GET seguro, no cambia nada. */
    public Result<String> getAcsRandom() {
        Result<JSONObject> r = xhrGet("get_acs_random", null);
        if (!r.ok) return Result.fail(r.error);
        String v = r.data.optString("acsRandom", "");
        if (v.length() == 0) return Result.fail("El router no devolvió acsRandom.");
        return Result.ok(v);
    }

    /** U = acsRandom sin los primeros 6 caracteres ni los últimos 7. */
    public static String acsKey(String acsRandom) {
        String u = acsRandom.substring(6);
        if (u.length() <= 7) throw new IllegalArgumentException("acsRandom demasiado corto");
        return u.substring(0, u.length() - 7);
    }

    /** fhencrypt(texto): AES/CBC/Pkcs7 con clave=IV=U, salida hex en MAYÚSCULAS. */
    public static String fhencrypt(String plain, String acsRandom) throws Exception {
        String u = acsKey(acsRandom);
        byte[] keyBytes = u.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length != 16 && keyBytes.length != 24 && keyBytes.length != 32) {
            throw new IllegalArgumentException("La clave derivada mide " + keyBytes.length
                    + " bytes; AES necesita 16, 24 o 32.");
        }
        SecretKeySpec key = new SecretKeySpec(keyBytes, "AES");
        IvParameterSpec iv = new IvParameterSpec(keyBytes);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, key, iv);
        byte[] out = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(out.length * 2);
        for (byte b : out) sb.append(String.format("%02X", b & 0xFF));
        return sb.toString();
    }

    /** Prueba el cifrado con el valor real del router, sin usar credenciales:
     *  cifra "test" y describe solo longitudes, sin exponer valores. */
    public Result<String> fhencryptSelfTest() {
        Result<String> acs = getAcsRandom();
        if (!acs.ok) return Result.fail(acs.error);
        try {
            String u = acsKey(acs.data);
            String enc = fhencrypt("test", acs.data);
            return Result.ok("acsRandom=" + acs.data.length() + " caracteres, U=" + u.length()
                    + " caracteres, cifrado de prueba=" + enc.length() + " hex en mayúsculas");
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** ¿Hay sesión válida? get_lan_status exige login: sin sesión da session_valid 0. */
    public boolean hasValidSession() {
        Result<JSONObject> r = xhrGet("get_lan_status", null);
        return r.ok && r.data.optInt("session_valid", 0) == 1;
    }

    // ------------------------------------------------------------- HTML utils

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

    private static String stripTags(String html) {
        if (html == null) return "";
        return html.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
    }

    private static List<String> findMacs(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null) return out;
        Matcher m = MAC_RE.matcher(text);
        while (m.find()) {
            String mac = m.group().toUpperCase();
            if (!out.contains(mac)) out.add(mac);
        }
        return out;
    }

    /** Acción del primer <form> de la página, o null. */
    private static String findFormAction(String html) {
        if (html == null) return null;
        Matcher m = Pattern.compile("(?i)<form[^>]*action\\s*=\\s*\"([^\"]+)\"").matcher(html);
        if (m.find()) return m.group(1);
        m = Pattern.compile("(?i)<form[^>]*action\\s*=\\s*'([^']+)'").matcher(html);
        if (m.find()) return m.group(1);
        return null;
    }

    private static List<String> findHrefs(String html) {
        List<String> out = new ArrayList<String>();
        if (html == null) return out;
        Matcher m = Pattern.compile("(?i)(?:src|href)\\s*=\\s*\"([^\"]+\\.html?[^\"]*)\"").matcher(html);
        while (m.find()) {
            if (!out.contains(m.group(1))) out.add(m.group(1));
        }
        return out;
    }

    /** Todos los recursos .js/.html/.cgi mencionados entre comillas en el HTML/JS. */
    private static List<String> findResources(String html) {
        List<String> out = new ArrayList<String>();
        if (html == null) return out;
        Matcher m = Pattern.compile("[\"']([^\"'\\s]+?\\.(?:js|html?|cgi|asp|php))(?:\\?[^\"'\\s]*)?[\"']").matcher(html);
        while (m.find()) {
            String u = m.group(1);
            if (!out.contains(u)) out.add(u);
        }
        return out;
    }

    /** Primeras líneas de un JS que mencionan alguna palabra clave (máx. 12). */
    private static List<String> scanJs(String js, String[] keys) {
        return scanJsN(js, keys, 12);
    }

    /** Primeras líneas de un JS que mencionan alguna palabra clave (máx. n). */
    private static List<String> scanJsN(String js, String[] keys, int max) {
        List<String> out = new ArrayList<String>();
        if (js == null) return out;
        String[] lines = js.split("\n");
        for (String line : lines) {
            String low = line.toLowerCase();
            boolean hit = false;
            for (String k : keys) {
                if (low.contains(k)) { hit = true; break; }
            }
            if (hit) {
                String t = line.replaceAll("\\s+", " ").trim();
                if (t.length() > 160) t = t.substring(0, 160) + "…";
                if (!out.contains(t)) out.add(t);
                if (out.size() >= max) break;
            }
        }
        return out;
    }

    /** Busca en el HTML/JS una URL que parezca el punto de entrada de una función. */
    private static String findJsUrl(String html, String funcName) {
        if (html == null) return null;
        int i = html.indexOf(funcName);
        if (i < 0) return null;
        String chunk = html.substring(i, Math.min(html.length(), i + 4000));
        Matcher m = Pattern.compile("[\"']([^\"']*(?:cgi|action|\\.php|\\.asp)[^\"']*)[\"']").matcher(chunk);
        if (m.find()) return m.group(1);
        return null;
    }

    // ------------------------------------------------------------------ login

    /**
     * Inicia sesión. UNVERIFIED: la URL exacta del POST se descubre del
     * formulario de login_inter.html; los campos son los del código original.
     */
    /**
     * Login real del router (js/login_inter.js doLoginRequest):
     * XHR.post("do_login") con login_name y xt_yhm cifrados con fhencrypt,
     * username en claro y loginpd cifrada. El éxito se comprueba pidiendo
     * get_lan_status: con sesión válida devuelve session_valid 1.
     */
    public Result<Boolean> login(String user, String pass) {
        Result<String> acs = getAcsRandom();
        if (!acs.ok) {
            return Result.fail("No se pudo pedir la clave aleatoria al router (get_acs_random): "
                    + acs.error);
        }
        String encUser;
        String encPass;
        try {
            encUser = fhencrypt(user, acs.data);
            encPass = fhencrypt(pass, acs.data);
        } catch (Exception e) {
            return Result.fail("No se pudo cifrar el usuario/clave: " + e.getMessage());
        }
        Map<String, String> f = new LinkedHashMap<String, String>();
        f.put("login_name", encUser);
        f.put("xt_yhm", encUser);
        f.put("username", user);
        f.put("loginpd", encPass);
        Result<JSONObject> r = xhrPost("do_login", f);
        if (!r.ok) {
            return Result.fail("El router no respondió al login (do_login): " + r.error);
        }
        if (hasValidSession()) return Result.ok(true);
        return Result.fail("El router no aceptó el login. Respuesta: "
                + preview(r.data.toString(), 200));
    }

    public boolean looksLoggedIn() {
        if (hasValidSession()) return true;
        Resp main = request(MAIN_PAGE, "GET", null, null);
        String b = main.body == null ? "" : main.body;
        return main.code == 200 && !b.contains("login_inter") && !b.contains("user_name");
    }

    // ------------------------------------------------------------- filtro MAC

    private Resp fetchMacPage() {
        return request(MAC_PAGE, "GET", null, null);
    }

    /** MACs bloqueados según XHR.get("get_ipv4_mac_filter_info"): mapa MAC -> índice de regla.
     * La respuesta anida todo bajo "ipv4_mac_filter_info" (MACFEnable,
     * MACFMode y mac_filter_data); leerlo en el nivel superior daba vacío. */
    public Result<Map<String, String>> getBlockedMacsWithIndex() {
        Result<JSONObject> r = xhrGet("get_ipv4_mac_filter_info", null);
        if (!r.ok) return Result.fail("No se pudo leer el filtro MAC del router: " + r.error);
        Map<String, String> out = new LinkedHashMap<String, String>();
        JSONObject info = r.data.optJSONObject("ipv4_mac_filter_info");
        JSONArray arr = info == null ? null : info.optJSONArray("mac_filter_data");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.optJSONObject(i);
                if (e == null) continue;
                String mac = e.optString("MAC", "");
                if (mac.length() == 0) continue;
                out.put(mac.toUpperCase(), e.optString("ipv4_mac_filter_index", ""));
            }
        }
        return Result.ok(out);
    }

    public Result<List<String>> getBlockedMacs() {
        Result<Map<String, String>> r = getBlockedMacsWithIndex();
        if (!r.ok) return Result.fail(r.error);
        return Result.ok(new ArrayList<String>(r.data.keySet()));
    }

    /** Modo actual del filtro MAC (black/white/timelimit), o "" si no se pudo leer. */
    public String getMacFilterMode() {
        Result<JSONObject> r = xhrGet("get_ipv4_mac_filter_info", null);
        if (!r.ok) return "";
        JSONObject info = r.data.optJSONObject("ipv4_mac_filter_info");
        return info == null ? "" : info.optString("MACFMode", "");
    }

    /**
     * Bloquea un MAC con XHR.post("set_ipv4_mac_filter_info"), exactamente
     * como doSave() de mac_filter_inter.js para MEX_TP (no IDN_IMI): action
     * "add" + MAC en mayúsculas + TimeStart/TimeStop del formulario
     * (bloqueo completo 00:00-23:59) + Enable "1" (opción Enable del
     * selector mac_enable). Para este operador doSave NO manda MACFmode ni
     * TimeLimit. El error anterior era de lectura, no del bloqueo: la app
     * buscaba mac_filter_data en el nivel superior y la respuesta la anida
     * bajo ipv4_mac_filter_info, así que siempre veía la lista vacía.
     */
    public Result<Boolean> blockMac(String mac) {
        Map<String, String> f = new LinkedHashMap<String, String>();
        f.put("action", "add");
        f.put("MAC", mac.toUpperCase());
        f.put("TimeStart", "00:00");
        f.put("TimeStop", "23:59");
        f.put("Enable", "1");
        Result<JSONObject> r = xhrPost("set_ipv4_mac_filter_info", f);
        if (!r.ok) return Result.fail("El router no respondió al bloquear: " + r.error);
        Result<Map<String, String>> list = getBlockedMacsWithIndex();
        if (list.ok && list.data.containsKey(mac.toUpperCase())) return Result.ok(true);
        return Result.fail("El router respondió, pero el MAC no aparece bloqueado. Respuesta: "
                + preview(r.data.toString(), 400));
    }

    /**
     * Desbloquea un MAC borrando su regla, como doDelete(index) de
     * mac_filter_inter.js: XHR.post("set_ipv4_mac_filter_info") con
     * action "delete" + ipv4_mac_filter_index.
     */
    public Result<Boolean> unblockMac(String mac) {
        Result<Map<String, String>> list = getBlockedMacsWithIndex();
        if (!list.ok) return Result.fail(list.error);
        String idx = list.data.get(mac.toUpperCase());
        if (idx == null || idx.length() == 0) {
            return Result.fail("Ese MAC no aparece como bloqueado en el router.");
        }
        Map<String, String> f = new LinkedHashMap<String, String>();
        f.put("action", "delete");
        f.put("ipv4_mac_filter_index", idx);
        Result<JSONObject> r = xhrPost("set_ipv4_mac_filter_info", f);
        if (!r.ok) return Result.fail("El router no respondió al desbloquear: " + r.error);
        Result<Map<String, String>> after = getBlockedMacsWithIndex();
        if (after.ok && !after.data.containsKey(mac.toUpperCase())) return Result.ok(true);
        return Result.fail("El router respondió, pero el MAC sigue bloqueado. Respuesta: "
                + preview(r.data.toString(), 200));
    }

    // -------------------------------------------------------------- clientes

    /**
     * Lista de clientes con XHR.get("get_lan_status") (dhcp_user_list_inter.js
     * la sondea con XHR.poll): cada equipo trae MACAddress, HostName,
     * Layer2Interface ("WLANConfiguration" = WiFi) e IP. Exige sesión: sin
     * login el router devuelve session_valid 0 y la lista sale vacía.
     * Si get_lan_status falla, se intenta get_ipv4_lan_info (wifi_list).
     */
    public Result<List<Models.ClientDevice>> getClients() {
        Result<JSONObject> r = xhrGet("get_lan_status", null);
        if (!r.ok) return Result.fail("No se pudo pedir la lista de clientes: " + r.error);
        if (r.data.optInt("session_valid", 0) == 0 && !r.data.has("lan_status")) {
            return Result.ok(new ArrayList<Models.ClientDevice>(),
                    "Sin sesión en el router (session_valid 0). Inicia sesión primero.");
        }
        List<Models.ClientDevice> clients = parseLanUsers(r.data);
        if (!clients.isEmpty()) return Result.ok(clients);
        Result<JSONObject> r2 = xhrGet("get_ipv4_lan_info", null);
        if (r2.ok) {
            List<Models.ClientDevice> c2 = parseLanUsers(r2.data);
            if (!c2.isEmpty()) return Result.ok(c2);
        }
        return Result.ok(new ArrayList<Models.ClientDevice>(),
                "El router no devolvió equipos en get_lan_status ni get_ipv4_lan_info.");
    }

    /** Busca equipos (objetos con MACAddress) en cualquier arreglo del JSON. */
    private List<Models.ClientDevice> parseLanUsers(JSONObject data) {
        List<Models.ClientDevice> out = new ArrayList<Models.ClientDevice>();
        collectLanUsers(data, out);
        return out;
    }

    private void collectLanUsers(JSONObject obj, List<Models.ClientDevice> out) {
        if (obj == null) return;
        java.util.Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object v = obj.opt(k);
            if (v instanceof JSONArray) {
                JSONArray arr = (JSONArray) v;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i);
                    if (e == null) continue;
                    String mac = e.optString("MACAddress", "");
                    if (mac.length() == 0) continue;
                    String iface = e.optString("Layer2Interface", "");
                    String band = iface.contains("WLAN") ? "WiFi" : "LAN";
                    out.add(new Models.ClientDevice(band,
                            e.optString("HostName", ""),
                            mac,
                            e.optString("IPAddress", e.optString("IP", "")),
                            ""));
                }
            } else if (v instanceof JSONObject) {
                collectLanUsers((JSONObject) v, out);
            }
        }
    }

    /** Parsea la tabla de clientes igual que watcher.js __rpClients. */
    private List<Models.ClientDevice> parseClients(String html) {
        List<Models.ClientDevice> out = new ArrayList<Models.ClientDevice>();
        String band = "2.4G";
        Matcher row = Pattern.compile("(?is)<tr[^>]*>(.*?)</tr>").matcher(html);
        while (row.find()) {
            String rowHtml = row.group(1);
            if (rowHtml.toLowerCase().contains("<tr")) continue;
            String text = stripTags(rowHtml).toUpperCase();
            if (text.contains("5G WIFI CLIENTS LIST")) {
                band = "5G";
                continue;
            }
            if (text.contains("2.4G WIFI CLIENTS LIST")) {
                band = "2.4G";
                continue;
            }
            List<String> cells = new ArrayList<String>();
            Matcher td = Pattern.compile("(?is)<t[dh][^>]*>(.*?)</t[dh]>").matcher(rowHtml);
            while (td.find()) cells.add(stripTags(td.group(1)));
            int idx = -1;
            for (int i = 0; i < cells.size(); i++) {
                if (MAC_RE.matcher(cells.get(i).trim()).matches()) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) continue;
            String name = idx > 0 ? cells.get(idx - 1) : "";
            String ip = idx + 1 < cells.size() ? cells.get(idx + 1) : "";
            String rate = idx + 2 < cells.size() ? cells.get(idx + 2) : "";
            out.add(new Models.ClientDevice(band, name, cells.get(idx).toUpperCase(), ip, rate));
        }
        return out;
    }

    // ------------------------------------------------------- control parental

    /**
     * Llama a un método de control parental por el mismo protocolo XHR que el
     * login y el filtro MAC (POST a /cgi-bin/ajax, ajaxmethod=<método>). Antes
     * intentaba adivinar una URL y mandar JSON, y el router nunca contestaba:
     * por eso los horarios no se podían leer ni aplicar.
     */
    public Result<JSONObject> pcPost(String method, JSONObject data) {
        try {
            Map<String, String> fields = new LinkedHashMap<>();
            java.util.Iterator<String> keys = data.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                fields.put(k, data.optString(k));
            }
            return xhrPost(method, fields);
        } catch (Exception e) {
            return Result.fail("Error en control parental (" + method + "): " + e.getMessage());
        }
    }

    /** Estado del control parental. Lee las plantillas con el método CGI que las devuelva. */
    public Result<PcState> getPcState() {
        PcState st = new PcState();
        Resp p = request(PC_PAGE, "GET", null, null);
        if (p.code == -1 || p.body == null) {
            st.note = "No se pudo abrir la página de control parental.";
            return Result.ok(st);
        }
        st.enabled = p.body.contains("parent_control_enable")
                && p.body.contains("checked");
        String[] candidates = {"get_parental_control_info", "get_lan_mac_info",
                "get_parental_mac_template_info"};
        for (String m : candidates) {
            Result<JSONObject> r = xhrGet(m, null);
            if (r.ok && r.data != null && (r.data.has("parental_control_info")
                    || r.data.has("parental_control_mac_template_info")
                    || r.data.has("mac_template_data"))) {
                st.ready = true;
                st.templates = r.data.optJSONArray("parental_control_info");
                if (st.templates == null) st.templates = new JSONArray();
                st.binds = r.data.optJSONArray("parental_control_mac_template_info");
                if (st.binds == null) st.binds = r.data.optJSONArray("mac_template_data");
                if (st.binds == null) st.binds = new JSONArray();
                return Result.ok(st);
            }
        }
        st.note = "No se pudo leer el estado del control parental del router "
                + "(ningún método de lectura devolvió plantillas). Los horarios se guardan en el celular "
                + "y se intentan aplicar igual.";
        return Result.ok(st);
    }

    // ------------------------------------------------------------ diagnóstico

    /** Prueba la conexión y dice qué se pudo descubrir del router. No cambia nada. */
    public Result<String> diagnose() {
        StringBuilder sb = new StringBuilder();
        sb.append("Router: ").append(BASE).append("\n\n");
        Resp root = request("", "GET", null, null);
        sb.append("1. Página principal: ").append(root.code == -1 ? "sin respuesta" : "HTTP " + root.code).append("\n");
        sb.append("   texto: ").append(preview(root.body, 300)).append("\n");
        sb.append("   cookie: ").append(cookieName(root.setCookie)).append("\n");
        List<String> res = findResources(root.body);
        sb.append("   recursos en la página principal (").append(res.size()).append("):\n");
        for (int i = 0; i < Math.min(res.size(), 20); i++) {
            sb.append("   - ").append(res.get(i)).append("\n");
        }
        Resp login = request(LOGIN_PAGE, "GET", null, null);
        sb.append("2. Login (").append(LOGIN_PAGE).append("): ")
                .append(login.code == -1 ? "sin respuesta" : "HTTP " + login.code);
        if (login.body != null) {
            String action = findFormAction(login.body);
            sb.append(" | formulario: ").append(action == null ? "no se encontró" : action);
            sb.append(" | campos user_name/loginpp: ")
                    .append(login.body.contains("user_name") && login.body.contains("loginpp") ? "sí" : "no");
            sb.append(" | cookie: ").append(cookieName(login.setCookie));
        }
        sb.append("\n");
        sb.append("   texto login: ").append(preview(login.body, 300)).append("\n");
        List<String> loginRes = findResources(login.body);
        sb.append("   recursos en la página de login (").append(loginRes.size()).append("):\n");
        for (int i = 0; i < Math.min(loginRes.size(), 10); i++) {
            sb.append("   - ").append(loginRes.get(i)).append("\n");
        }
        sb.append("   JS del login (manejador del botón de entrar):\n");
        int lscanned = 0;
        for (String r : loginRes) {
            if (lscanned >= 5) break;
            if (!r.toLowerCase().endsWith(".js")) continue;
            if (r.toLowerCase().contains("jquery")) continue;
            lscanned++;
            Resp js = request(resolve(BASE + "/" + LOGIN_PAGE, r), "GET", null, null);
            String low = r.toLowerCase();
            if (low.contains("login_inter.js")) {
                // solo el manejador del login; xhr.js ya se leyó completo
                sb.append("   - ").append(r).append(": HTTP ").append(js.code).append("\n");
                if (js.body != null && js.body.length() > 0) {
                    List<String> hits = scanJsN(js.body, new String[]{"login_btn", "click",
                            "xhr.post", "ajaxmethod", "user_name", "loginpp", "sessionid",
                            "function login", "dologin", "submit", "get_refresh"}, 40);
                    for (String h : hits) sb.append("       ").append(h).append("\n");
                    if (hits.isEmpty()) sb.append("       (sin menciones de login)\n");
                }
            } else if (low.contains("xhr.js")) {
                sb.append("   - ").append(r).append(": HTTP ").append(js.code)
                        .append(" (ya leído completo: endpoint ../cgi-bin/ajax)\n");
            } else if (js.body != null && js.body.length() > 0) {
                sb.append("   - ").append(r).append(": HTTP ").append(js.code).append("\n");
                List<String> hits = scanJs(js.body, new String[]{"login", "user_name", "loginpp",
                        "post", "action", ".cgi", "session", "password", "aes", "encrypt",
                        "sessionid", "url", "open("});
                for (String h : hits) sb.append("       ").append(h).append("\n");
                if (hits.isEmpty()) sb.append("       (sin menciones de login)\n");
            }
        }
        if (lscanned == 0) sb.append("   (no se encontraron archivos .js propios del login)\n");
        Resp mac = request(MAC_PAGE, "GET", null, null);
        sb.append("3. Filtro MAC (").append(MAC_PAGE).append("): ")
                .append(mac.code == -1 ? "sin respuesta" : "HTTP " + mac.code);
        if (mac.body != null) {
            sb.append(" | tabla mac_filter_List: ").append(mac.body.contains("mac_filter_List") ? "sí" : "no");
            sb.append(" | doSave: ").append(mac.body.contains("doSave") ? "sí" : "no");
            sb.append(" | doDelete: ").append(mac.body.contains("doDelete") ? "sí" : "no");
            String u = findJsUrl(mac.body, "doSave");
            if (u != null) sb.append(" | URL doSave: ").append(u);
        }
        sb.append("\n");
        Result<List<Models.ClientDevice>> cl = getClients();
        sb.append("4. Clientes WiFi: ").append(cl.ok ? cl.data.size() + " encontrados" : cl.error).append("\n");
        Resp pc = request(PC_PAGE, "GET", null, null);
        sb.append("5. Control parental (").append(PC_PAGE).append("): ")
                .append(pc.code == -1 ? "sin respuesta" : "HTTP " + pc.code);
        sb.append(" | ruta XHR: /cgi-bin/ajax (igual que login y filtro MAC)");
        sb.append("\n");
        // La página principal carga su lógica desde archivos .js del propio
        // router: ahí deben estar el POST de login y la ruta de clientes.
        sb.append("\n6. Archivos JS del router (qué dicen sobre login/clientes):\n");
        int scanned = 0;
        for (String r : res) {
            if (scanned >= 6) break;
            if (!r.toLowerCase().endsWith(".js")) continue;
            scanned++;
            Resp js = request(resolve(BASE + "/", r), "GET", null, null);
            sb.append("   - ").append(r).append(": HTTP ").append(js.code).append("\n");
            if (js.body != null && js.body.length() > 0) {
                List<String> hits = scanJs(js.body, new String[]{"login", "user_name", "loginpp",
                        "doSave", "doDelete", "mac_filter", "parental", "client", "wlan",
                        "inter.html", ".cgi", "action"});
                for (String h : hits) sb.append("       ").append(h).append("\n");
                if (hits.isEmpty()) sb.append("       (sin menciones de login/clientes)\n");
            }
        }
        if (scanned == 0) sb.append("   (no se encontraron archivos .js)\n");
        // ¿Qué devuelve la página principal? Sin sesión el router suele
        // devolver la página de login en su lugar.
        Resp mainPg = request(MAIN_PAGE, "GET", null, null);
        sb.append("\n7. Página principal del router (").append(MAIN_PAGE).append("): HTTP ")
                .append(mainPg.code).append("\n");
        if (mainPg.body != null) {
            sb.append("   texto: ").append(preview(mainPg.body, 300)).append("\n");
            sb.append("   parece login: ").append(mainPg.body.contains("login_inter")
                    || mainPg.body.contains("user_name") ? "sí" : "no");
            sb.append(" | frames: ").append(mainPg.body.toLowerCase().contains("<frame") ? "sí" : "no");
            sb.append(" | enlaces .html: ").append(findHrefs(mainPg.body).size()).append("\n");
        }
        // Recursos y JS de la página principal: ahí vive la lista de clientes.
        Resp mainRes = request(MAIN_PAGE, "GET", null, null);
        List<String> mainJs = findResources(mainRes.body);
        sb.append("\n8. Recursos en main_inter.html (").append(mainJs.size()).append("):\n");
        for (int i = 0; i < Math.min(mainJs.size(), 12); i++) {
            sb.append("   - ").append(mainJs.get(i)).append("\n");
        }
        int mscanned = 0;
        for (String r : mainJs) {
            if (mscanned >= 4) break;
            if (!r.toLowerCase().endsWith(".js")) continue;
            if (r.toLowerCase().contains("jquery")) continue;
            mscanned++;
            Resp js = request(resolve(BASE + "/" + MAIN_PAGE, r), "GET", null, null);
            sb.append("   - ").append(r).append(": HTTP ").append(js.code).append("\n");
            if (js.body != null && js.body.length() > 0) {
                List<String> hits = scanJsN(js.body, new String[]{"client", "wlan", "station",
                        "assoc", "get_", "xhr", "post", "cgi", "url", "session", "mac"}, 20);
                for (String h : hits) sb.append("       ").append(h).append("\n");
                if (hits.isEmpty()) sb.append("       (sin menciones de clientes)\n");
            }
        }
        if (mscanned == 0) sb.append("   (no se encontraron archivos .js propios en main)\n");
        // Recursos y JS del filtro MAC: ahí vive doSave/doDelete.
        Resp macRes = request(MAC_PAGE, "GET", null, null);
        List<String> macJs = findResources(macRes.body);
        sb.append("\n9. Recursos en mac_filter_inter.html (").append(macJs.size()).append("):\n");
        for (int i = 0; i < Math.min(macJs.size(), 12); i++) {
            sb.append("   - ").append(macJs.get(i)).append("\n");
        }
        int cscanned = 0;
        for (String r : macJs) {
            if (cscanned >= 4) break;
            if (!r.toLowerCase().endsWith(".js")) continue;
            if (r.toLowerCase().contains("jquery")) continue;
            cscanned++;
            Resp js = request(resolve(BASE + "/" + MAC_PAGE, r), "GET", null, null);
            sb.append("   - ").append(r).append(": HTTP ").append(js.code).append("\n");
            if (js.body != null && js.body.length() > 0) {
                List<String> hits = scanJsN(js.body, new String[]{"dosave", "dodelete", "mac_filter",
                        "xhr", "post", "get_", "cgi", "url", "session", "set_", "delete",
                        "set_ipv4", "add", "del", "save", "remove"}, 40);
                for (String h : hits) sb.append("       ").append(h).append("\n");
                if (hits.isEmpty()) sb.append("       (sin menciones de filtro MAC)\n");
            }
        }
        if (cscanned == 0) sb.append("   (no se encontraron archivos .js propios en filtro MAC)\n");
        // Operador, modelo y sessionid: GETs seguros al CGI (no cambian nada).
        sb.append("\n10. Datos del router por CGI (cgi-bin/ajax):\n");
        Result<JSONObject> op = xhrGet("get_operator", null);
        sb.append("   - get_operator: ").append(op.ok ? preview(op.data.toString(), 200) : op.error).append("\n");
        Result<JSONObject> dn = xhrGet("get_device_name", null);
        sb.append("   - get_device_name: ").append(dn.ok ? preview(dn.data.toString(), 200) : dn.error).append("\n");
        Result<JSONObject> sid = xhrGet("get_refresh_sessionid", null);
        sb.append("   - get_refresh_sessionid: ").append(sid.ok
                ? (sid.data.has("sessionid") ? "sí, devolvió sessionid" : preview(sid.data.toString(), 200))
                : sid.error).append("\n");
        // aes.js: cómo se genera la clave aleatoria y cómo cifra encrypt().
        sb.append("\n11. aes.js (cómo cifra fhencrypt):\n");
        Resp aes = request(resolve(BASE + "/" + LOGIN_PAGE, "../js/aes.js"), "GET", null, null);
        sb.append("   - ../js/aes.js: HTTP ").append(aes.code);
        if (aes.body != null) {
            sb.append(" (").append(aes.body.length()).append(" caracteres)\n");
            sb.append("   --- acs_random ---\n").append(window(aes.body, "acs_random", 300, 2500)).append("\n");
            sb.append("   --- get_acs_random ---\n").append(window(aes.body, "get_acs_random", 300, 2000)).append("\n");
            sb.append("   --- function encrypt ---\n").append(window(aes.body, "function encrypt", 300, 2000)).append("\n");
            sb.append("   --- AES.encrypt ---\n").append(window(aes.body, "AES.encrypt", 300, 1500)).append("\n");
        } else {
            sb.append("\n");
        }
        // Páginas de clientes WiFi: wifi_list_inter.html y dhcp_user_list_inter.html.
        sb.append("\n12. Páginas de clientes WiFi:\n");
        String[] clientPages = {"html/wifi_list_inter.html", "html/dhcp_user_list_inter.html"};
        for (String pg : clientPages) {
            Resp p = request(pg, "GET", null, null);
            sb.append("   - ").append(pg).append(": HTTP ").append(p.code).append("\n");
            List<String> cres = findResources(p.body);
            for (int i = 0; i < Math.min(cres.size(), 8); i++) sb.append("       ").append(cres.get(i)).append("\n");
            int csc = 0;
            for (String r : cres) {
                if (csc >= 3) break;
                if (!r.toLowerCase().endsWith(".js")) continue;
                if (r.toLowerCase().contains("jquery")) continue;
                csc++;
                Resp js = request(resolve(BASE + "/" + pg, r), "GET", null, null);
                sb.append("       * ").append(r).append(": HTTP ").append(js.code).append("\n");
                if (js.body != null && js.body.length() > 0) {
                    List<String> hits = scanJsN(js.body, new String[]{"get_", "client", "wlan", "wifi",
                            "station", "assoc", "mac", "xhr", "post", "list", "host"}, 12);
                    for (String h : hits) sb.append("         ").append(h).append("\n");
                    if (hits.isEmpty()) sb.append("         (sin menciones de clientes)\n");
                }
            }
        }
        // JS del control parental: métodos set_/get_parental_*.
        sb.append("\n13. JS de control parental:\n");
        Resp pcRes = request(PC_PAGE, "GET", null, null);
        List<String> pcJs = findResources(pcRes.body);
        for (int i = 0; i < Math.min(pcJs.size(), 8); i++) sb.append("   - ").append(pcJs.get(i)).append("\n");
        int psc = 0;
        for (String r : pcJs) {
            if (psc >= 3) break;
            if (!r.toLowerCase().endsWith(".js")) continue;
            if (r.toLowerCase().contains("jquery")) continue;
            psc++;
            Resp js = request(resolve(BASE + "/" + PC_PAGE, r), "GET", null, null);
            sb.append("   * ").append(r).append(": HTTP ").append(js.code).append("\n");
            if (js.body != null && js.body.length() > 0) {
                List<String> hits = scanJsN(js.body, new String[]{"parental", "set_", "get_", "xhr",
                        "post", "template", "mac"}, 12);
                for (String h : hits) sb.append("       ").append(h).append("\n");
                if (hits.isEmpty()) sb.append("       (sin menciones de parental)\n");
            }
        }
        sb.append("\n14. mac_filter_inter.js (ventana alrededor de doSave/set_ipv4):\n");
        Resp mfJs = request(resolve(BASE + "/" + MAC_PAGE, "../js/mac_filter_inter.js"), "GET", null, null);
        sb.append("   - ../js/mac_filter_inter.js: HTTP ").append(mfJs.code);
        if (mfJs.body != null) {
            sb.append(" (").append(mfJs.body.length()).append(" caracteres)\n");
            sb.append("   --- doSave ---\n").append(window(mfJs.body, "doSave", 200, 1800)).append("\n");
            sb.append("   --- set_ipv4 ---\n").append(window(mfJs.body, "set_ipv4", 200, 1800)).append("\n");
            sb.append("   --- doDelete ---\n").append(window(mfJs.body, "doDelete", 200, 1200)).append("\n");
        } else {
            sb.append("\n");
        }
        sb.append("\n15. Clientes por CGI (forma de los datos):\n");
        Result<JSONObject> ls = xhrGet("get_lan_status", null);
        sb.append("   - get_lan_status: ").append(ls.ok ? preview(ls.data.toString(), 600) : ls.error).append("\n");
        Result<JSONObject> li = xhrGet("get_ipv4_lan_info", null);
        sb.append("   - get_ipv4_lan_info: ").append(li.ok ? preview(li.data.toString(), 600) : li.error).append("\n");
        sb.append("\n16. parental_control_inter.js (ventana set_parental/doSave):\n");
        Resp pcJs2 = request(resolve(BASE + "/" + PC_PAGE, "../js/parental_control_inter.js"), "GET", null, null);
        sb.append("   - ../js/parental_control_inter.js: HTTP ").append(pcJs2.code);
        if (pcJs2.body != null) {
            sb.append(" (").append(pcJs2.body.length()).append(" caracteres)\n");
            sb.append("   --- set_parental ---\n").append(window(pcJs2.body, "set_parental", 200, 2000)).append("\n");
            sb.append("   --- doSave ---\n").append(window(pcJs2.body, "doSave", 200, 1500)).append("\n");
        } else {
            sb.append("\n");
        }
        sb.append("\n17. Prueba de cifrado y cola de doSave:\n");
        Result<String> tst = fhencryptSelfTest();
        sb.append("   - fhencrypt('test'): ").append(tst.ok ? tst.data : tst.error).append("\n");
        Resp mfJs2 = request(resolve(BASE + "/" + MAC_PAGE, "../js/mac_filter_inter.js"), "GET", null, null);
        sb.append("   --- TimeLimit (cola de doSave) ---\n");
        sb.append(mfJs2.body == null ? "   (sin respuesta)"
                : window(mfJs2.body, "TimeLimit", 200, 2000)).append("\n");
        sb.append("\n18. Estado del filtro MAC y campos exactos de doSave:\n");
        Result<JSONObject> mf = xhrGet("get_ipv4_mac_filter_info", null);
        sb.append("   - get_ipv4_mac_filter_info: ")
                .append(mf.ok ? preview(mf.data.toString(), 500) : mf.error).append("\n");
        sb.append("   --- postdata.TimeStart (campos de doSave) ---\n");
        sb.append(mfJs2.body == null ? "   (sin respuesta)"
                : window(mfJs2.body, "postdata.TimeStart", 200, 2000)).append("\n");
        sb.append("   --- mac_enable (opciones del selector en la página) ---\n");
        Resp macPg = request(MAC_PAGE, "GET", null, null);
        sb.append(macPg.body == null ? "   (sin respuesta)"
                : window(macPg.body, "mac_enable", 100, 800)).append("\n");
        sb.append("\n19. Control parental por CGI (métodos de lectura):\n");
        for (String m : new String[]{"get_parental_control_info", "get_lan_mac_info",
                "get_parental_mac_template_info"}) {
            Result<JSONObject> pr = xhrGet(m, null);
            sb.append("   - ").append(m).append(": ")
                    .append(pr.ok ? preview(pr.data.toString(), 300) : pr.error).append("\n");
        }
        sb.append("\nSi algo dice 'no se encontró' o 'sin respuesta', esa ruta hay que "
                + "confirmarla en la red de tu casa y corregirla en RouterClient.java.");
        // Diagnóstico corto para la sonda de control parental: solo el resumen
        // y las secciones 13 (JS parental), 16 (set_parental/doSave) y 19
        // (lecturas por CGI), para que quepa en un solo pegado.
        String full = sb.toString();
        int i13 = full.indexOf("\n13. ");
        int i16 = full.indexOf("\n16. ");
        int i19 = full.indexOf("\n19. ");
        if (i13 < 0 || i16 < 0 || i19 < 0) return Result.ok(full);
        String head = "Router: " + BASE + "\n";
        int i3 = full.indexOf("3. Filtro MAC");
        if (i3 >= 0) head += full.substring(i3, full.indexOf("\n", i3) + 1);
        int i4 = full.indexOf("4. Clientes WiFi");
        if (i4 >= 0) head += full.substring(i4, full.indexOf("\n", i4) + 1);
        int i5 = full.indexOf("5. Control parental");
        if (i5 >= 0) head += full.substring(i5, full.indexOf("\n", i5) + 1);
        String s13 = full.substring(i13, full.indexOf("\n14. ", i13));
        String s16 = full.substring(i16, full.indexOf("\n17. ", i16));
        String s19 = full.substring(i19, full.indexOf("\nSi algo dice", i19));
        return Result.ok(head + s13 + s16 + s19);
    }

    /** Ventana de texto alrededor de la primera aparición de needle, o aviso si no aparece. */
    private static String window(String body, String needle, int before, int after) {
        int i = body.indexOf(needle);
        if (i < 0) return "   (no aparece '" + needle + "')";
        int s = Math.max(0, i - before);
        int e = Math.min(body.length(), i + needle.length() + after);
        return (s > 0 ? "..." : "") + body.substring(s, e) + (e < body.length() ? "..." : "");
    }
}
