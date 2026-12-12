package com.example.routerapp;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Horarios / control parental, portado de Schedules.java + watcher.js.
 *
 * La idea es la misma que en la app original: el horario se guarda en el
 * celular (from/to/días) y se convierte en "ventanas" de internet permitido
 * para el router. La plantilla del router se llama "rp" + MAC sin dos puntos,
 * igual que antes.
 *
 * HUAWEI (v1.1): las llamadas usan RouterClient.pcPost, que traduce los
 * métodos de la v1.0 (FiberHome) al CGI del Huawei: las ventanas de internet
 * permitido se escriben como Duration con DurationPolicy=1 ("Solo internet")
 * y una fila por día (RepeatDay es un dígito: 0=Todos, 1=Lun ... 7=Dom); al
 * leer, las filas se agrupan por (inicio, fin, política) para que coincidan
 * con las ventanas. SIN VERIFICAR todavía contra el módem real: la prueba
 * de la v1.0 (Omar, horario 00:05-00:08 a la TV) era contra el FiberHome.
 */
public class ScheduleManager {

    public static final String[] DAYS = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    public static final String[] DAYS_ES = {"Lun", "Mar", "Mie", "Jue", "Vie", "Sab", "Dom"};

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    private final RouterClient client;

    public ScheduleManager(RouterClient client) {
        this.client = client;
    }

    public static String daysText(String csv) {
        if (csv == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < DAYS.length; i++) {
            if (("," + csv + ",").contains("," + DAYS[i] + ",")) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(DAYS_ES[i]);
            }
        }
        return sb.toString();
    }

    public static String hm(int mins) {
        return String.format("%02d:%02d", mins / 60, mins % 60);
    }

    public static int parseHm(String s) {
        if (s == null) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(\\d{1,2}):(\\d{2})$").matcher(s.trim());
        if (!m.matches()) return -1;
        int h = Integer.parseInt(m.group(1));
        int mi = Integer.parseInt(m.group(2));
        if (h > 23 || mi > 59) return -1;
        return h * 60 + mi;
    }

    /**
     * Convierte "sin internet de F a T en los días" en ventanas de internet
     * permitido (complemento), agrupadas por horario. Máximo 8 filas en el
     * router. Portado tal cual de Schedules.java (buildWins).
     */
    public static JSONArray buildWins(int f, int t, boolean[] sel) {
        List<List<int[]>> blk = new ArrayList<List<int[]>>();
        for (int d = 0; d < 7; d++) blk.add(new ArrayList<int[]>());
        for (int d = 0; d < 7; d++) {
            if (!sel[d]) continue;
            if (f < t) {
                blk.get(d).add(new int[]{f, t});
            } else {
                blk.get(d).add(new int[]{f, 1440});
                if (t > 0) blk.get((d + 1) % 7).add(new int[]{0, t});
            }
        }
        Map<String, String> rows = new LinkedHashMap<String, String>();
        for (int d = 0; d < 7; d++) {
            List<int[]> bl = blk.get(d);
            java.util.Collections.sort(bl, new java.util.Comparator<int[]>() {
                @Override
                public int compare(int[] a, int[] b) {
                    return a[0] - b[0];
                }
            });
            int cur = 0;
            List<int[]> al = new ArrayList<int[]>();
            for (int[] b : bl) {
                if (b[0] > cur) al.add(new int[]{cur, b[0]});
                if (b[1] > cur) cur = b[1];
            }
            if (cur < 1440) al.add(new int[]{cur, 1440});
            for (int[] a : al) {
                String key = hm(a[0]) + "|" + hm(a[1] - 1);
                String days = rows.get(key);
                rows.put(key, days == null ? DAYS[d] : days + "," + DAYS[d]);
            }
        }
        if (rows.size() == 0 || rows.size() > 8) return null;
        JSONArray out = new JSONArray();
        try {
            for (Map.Entry<String, String> e : rows.entrySet()) {
                String[] p = e.getKey().split("\\|");
                JSONObject o = new JSONObject();
                o.put("days", e.getValue());
                o.put("start", p[0]);
                o.put("end", p[1]);
                out.put(o);
            }
        } catch (Exception e) {
            return null;
        }
        return out;
    }

    /** ¿Está este horario quitando el internet AHORA (según la hora del celular)? */
    public static boolean isNoInternetNow(Models.Schedule s) {
        if (s == null) return false;
        int f = parseHm(s.from);
        int t = parseHm(s.to);
        if (f < 0 || t < 0 || s.days == null) return false;
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int dayIdx = (cal.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7; // Lun=0..Dom=6
        int now = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60
                + cal.get(java.util.Calendar.MINUTE);
        String days = "," + s.days + ",";
        if (f < t) {
            return days.contains("," + DAYS[dayIdx] + ",") && now >= f && now < t;
        }
        // Ventana que cruza medianoche: empieza hoy a las f, o sigue de ayer.
        boolean tonight = days.contains("," + DAYS[dayIdx] + ",") && now >= f;
        boolean early = days.contains("," + DAYS[(dayIdx + 6) % 7] + ",") && now < t;
        return tonight || early;
    }

    public static String templateName(String mac) {
        return "rp" + mac.toUpperCase().replace(":", "");
    }

    private JSONObject findTemplate(JSONArray templates, String name) {
        if (templates == null) return null;
        for (int i = 0; i < templates.length(); i++) {
            JSONObject t = templates.optJSONObject(i);
            if (t != null && name.equals(t.optString("Name"))) return t;
        }
        return null;
    }

    /** Lee el estado del control parental y dice si un MAC ya tiene plantilla en el router. */
    public boolean routerHas(String mac, RouterClient.PcState state) {
        if (state == null || !state.ready) return false;
        return findTemplate(state.templates, templateName(mac)) != null;
    }

    /** Aplica un horario. Llamar desde un hilo en segundo plano. */
    public void apply(String mac, String desc, JSONArray wins, Callback cb) {
        String name = templateName(mac);
        try {
            RouterClient.Result<RouterClient.PcState> st = client.getPcState();
            if (!st.ok || st.data == null || !st.data.ready) {
                cb.onDone(false, "No se pudo leer el control parental del router. "
                        + "Revisa el Diagnóstico. (UNVERIFIED)");
                return;
            }
            RouterClient.PcState state = st.data;
            JSONObject template = findTemplate(state.templates, name);
            if (template == null) {
                JSONObject first = wins.getJSONObject(0);
                JSONObject d = new JSONObject();
                d.put("action", "add");
                d.put("Name", name);
                d.put("RepeatDay", first.getString("days"));
                d.put("StartTime", first.getString("start"));
                d.put("EndTime", first.getString("end"));
                d.put("UrlFilterRight", "0");
                d.put("UrlFilterPolicy", "1");
                d.put("UrlAddress", "example.com");
                RouterClient.Result<JSONObject> r = client.pcPost("set_parental_control_template", d);
                if (!r.ok) {
                    cb.onDone(false, r.error);
                    return;
                }
                state = client.getPcState().data;
                template = findTemplate(state.templates, name);
                if (template == null) {
                    cb.onDone(false, "No se creó la plantilla en el router.");
                    return;
                }
            }
            String tidx = template.optString("template_index");
            // Ventanas de tiempo: crear/editar/borrar hasta igualar las pedidas.
            JSONArray rows = template.optJSONArray("time");
            if (rows == null) rows = new JSONArray();
            for (int j = 0; j < wins.length(); j++) {
                JSONObject w = wins.getJSONObject(j);
                JSONObject d = new JSONObject();
                d.put("template_index", tidx);
                d.put("RepeatDay", w.getString("days"));
                d.put("StartTime", w.getString("start"));
                d.put("EndTime", w.getString("end"));
                if (j < rows.length()) {
                    d.put("action", "edit");
                    d.put("time_index", rows.getJSONObject(j).optString("time_index"));
                } else {
                    d.put("action", "add");
                }
                RouterClient.Result<JSONObject> r = client.pcPost("set_parental_control_time_info", d);
                if (!r.ok) {
                    cb.onDone(false, r.error);
                    return;
                }
            }
            for (int j = rows.length() - 1; j >= wins.length(); j--) {
                JSONObject d = new JSONObject();
                d.put("action", "delete");
                d.put("template_index", tidx);
                d.put("time_index", rows.getJSONObject(j).optString("time_index"));
                RouterClient.Result<JSONObject> r = client.pcPost("set_parental_control_time_info", d);
                if (!r.ok) {
                    cb.onDone(false, r.error);
                    return;
                }
            }
            // Vincular el MAC con la plantilla.
            JSONObject cur = null;
            String curIndex = null;
            if (state.binds != null) {
                for (int i = 0; i < state.binds.length(); i++) {
                    JSONObject b = state.binds.optJSONObject(i);
                    if (b != null && mac.equalsIgnoreCase(b.optString("MACAddress"))) {
                        cur = b;
                        curIndex = b.optString("mac_template_index");
                    }
                }
            }
            if (cur == null || !tidx.equals(cur.optString("TemplateInst"))) {
                JSONObject d = new JSONObject();
                d.put("MACAddress", mac.toUpperCase());
                String cleanDesc = desc.replaceAll("[^A-Za-z0-9_]", "");
                d.put("Description", cleanDesc.length() == 0 ? "rp" : cleanDesc.substring(0, Math.min(16, cleanDesc.length())));
                d.put("TemplateInst", tidx);
                if (cur != null) {
                    d.put("action", "edit");
                    d.put("mac_template_index", curIndex);
                } else {
                    d.put("action", "add");
                }
                RouterClient.Result<JSONObject> r = client.pcPost("set_parental_mac_template_info", d);
                if (!r.ok) {
                    cb.onDone(false, r.error);
                    return;
                }
            }
            JSONObject en = new JSONObject();
            en.put("action", "enable");
            en.put("parent_control_enable", "1");
            RouterClient.Result<JSONObject> r = client.pcPost("set_parental_control_info", en);
            if (!r.ok) {
                cb.onDone(false, r.error);
                return;
            }
            cb.onDone(true, "Horario guardado y activo en el router");
        } catch (Exception e) {
            cb.onDone(false, "Error al aplicar el horario: " + e.getMessage());
        }
    }

    /** Quita el horario de un MAC. Llamar desde un hilo en segundo plano. */
    public void remove(String mac, Callback cb) {
        String name = templateName(mac);
        try {
            RouterClient.Result<RouterClient.PcState> st = client.getPcState();
            if (!st.ok || st.data == null || !st.data.ready) {
                cb.onDone(false, "No se pudo leer el control parental del router.");
                return;
            }
            RouterClient.PcState state = st.data;
            JSONObject template = findTemplate(state.templates, name);
            if (template == null) {
                cb.onDone(true, "No había horario en el router");
                return;
            }
            String tidx = template.optString("template_index");
            if (state.binds != null) {
                for (int i = 0; i < state.binds.length(); i++) {
                    JSONObject b = state.binds.optJSONObject(i);
                    if (b != null && mac.equalsIgnoreCase(b.optString("MACAddress"))
                            && tidx.equals(b.optString("TemplateInst"))) {
                        JSONObject d = new JSONObject();
                        d.put("action", "delete");
                        d.put("mac_template_index", b.optString("mac_template_index"));
                        RouterClient.Result<JSONObject> r =
                                client.pcPost("set_parental_mac_template_info", d);
                        if (!r.ok) {
                            cb.onDone(false, r.error);
                            return;
                        }
                    }
                }
            }
            JSONObject d = new JSONObject();
            d.put("action", "delete");
            d.put("parental_control_index", tidx);
            RouterClient.Result<JSONObject> r = client.pcPost("set_parental_control_template", d);
            if (!r.ok) {
                cb.onDone(false, r.error);
                return;
            }
            cb.onDone(true, "Horario quitado");
        } catch (Exception e) {
            cb.onDone(false, "Error al quitar el horario: " + e.getMessage());
        }
    }
}
