package com.example.routerapp;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Datos guardados solo en el celular (SharedPreferences "router_nativo").
 * Nunca se sube nada de aquí al repositorio.
 *
 * Claves (iguales que la app original donde tenía sentido):
 * user / pass: datos del router. devs_v1: lista de dispositivos.
 * timers_v1: bloqueos temporales (MAC -> fin en ms). known_v1: MACs ya vistos.
 * sch_v1: horarios por MAC. safe_mac: MAC del celular del usuario, elegida por
 * él en la lista de conectados; nunca viene escrita en el código.
 */
public class DeviceStore {

    private final SharedPreferences prefs;

    public DeviceStore(Context ctx) {
        prefs = ctx.getSharedPreferences("router_nativo", Context.MODE_PRIVATE);
    }

    public String getUser() {
        return prefs.getString("user", "");
    }

    public String getPass() {
        return prefs.getString("pass", "");
    }

    public void setCredentials(String user, String pass) {
        prefs.edit().putString("user", user).putString("pass", pass).apply();
    }

    public void clearPass() {
        prefs.edit().remove("pass").apply();
    }

    public List<Models.Device> loadDevs() {
        return Models.devicesFromJson(prefs.getString("devs_v1", "[]"));
    }

    public void saveDevs(List<Models.Device> devs) {
        prefs.edit().putString("devs_v1", Models.devicesToJson(devs)).apply();
    }

    public void addDev(String name, String mac) {
        List<Models.Device> devs = loadDevs();
        for (Models.Device d : devs) {
            if (d.mac.equalsIgnoreCase(mac)) {
                d.name = name;
                saveDevs(devs);
                return;
            }
        }
        devs.add(new Models.Device(name, mac));
        saveDevs(devs);
    }

    public void removeDev(int index) {
        List<Models.Device> devs = loadDevs();
        if (index >= 0 && index < devs.size()) {
            devs.remove(index);
            saveDevs(devs);
        }
    }

    public String nameOf(String mac) {
        for (Models.Device d : loadDevs()) {
            if (d.mac.equalsIgnoreCase(mac)) return d.name;
        }
        return mac;
    }

    public JSONObject loadTimers() {
        try {
            return new JSONObject(prefs.getString("timers_v1", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    public long timerEnd(String mac) {
        return loadTimers().optLong(mac.toUpperCase(), 0);
    }

    public void setTimer(String mac, long endMs) {
        try {
            JSONObject o = loadTimers();
            if (endMs <= 0) o.remove(mac.toUpperCase());
            else o.put(mac.toUpperCase(), endMs);
            prefs.edit().putString("timers_v1", o.toString()).apply();
        } catch (Exception e) {
            // nada
        }
    }

    public JSONObject loadKnown() {
        try {
            return new JSONObject(prefs.getString("known_v1", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    public boolean hasKnown() {
        return prefs.contains("known_v1");
    }

    public void saveKnown(JSONObject known) {
        prefs.edit().putString("known_v1", known.toString()).apply();
    }

    public JSONObject loadSchedules() {
        try {
            return new JSONObject(prefs.getString("sch_v1", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    public Models.Schedule scheduleOf(String mac) {
        return Models.Schedule.fromJson(loadSchedules().optJSONObject(mac.toUpperCase()));
    }

    public void saveSchedule(String mac, Models.Schedule s) {
        try {
            JSONObject all = loadSchedules();
            if (s == null) all.remove(mac.toUpperCase());
            else all.put(mac.toUpperCase(), s.toJson());
            prefs.edit().putString("sch_v1", all.toString()).apply();
        } catch (Exception e) {
            // nada
        }
    }

    public String getSafeMac() {
        return prefs.getString("safe_mac", "");
    }

    public void setSafeMac(String mac) {
        prefs.edit().putString("safe_mac", mac == null ? "" : mac.toUpperCase()).apply();
    }

    public boolean isSafeMac(String mac) {
        String safe = getSafeMac();
        return safe.length() > 0 && safe.equalsIgnoreCase(mac);
    }

    /** MACs ya vistos, para detectar dispositivos nuevos (igual que la app original). */
    public List<String> checkNewClients(List<Models.ClientDevice> clients) {
        List<String> news = new ArrayList<String>();
        boolean first = !hasKnown();
        JSONObject known = loadKnown();
        for (Models.ClientDevice c : clients) {
            String mac = c.mac.toUpperCase();
            if (mac.length() == 0 || known.has(mac)) continue;
            String oldMac = null;
            if (c.name.length() > 0 && !c.name.equalsIgnoreCase("unknown")) {
                Iterator<String> it = known.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (c.name.equalsIgnoreCase(known.optString(k))) {
                        oldMac = k;
                        break;
                    }
                }
            }
            try {
                known.put(mac, c.name);
            } catch (Exception e) {
                // nada
            }
            if (first) continue;
            if (oldMac != null) {
                news.add(c.name + " volvió con otro MAC: " + mac + " (antes " + oldMac + "). Puede ser MAC aleatorio.");
            } else {
                news.add("Dispositivo nuevo conectado: " + c.name + " - " + mac + " - " + c.band);
            }
        }
        saveKnown(known);
        return news;
    }
}
