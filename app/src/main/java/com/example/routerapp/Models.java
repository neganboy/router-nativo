package com.example.routerapp;

import org.json.JSONArray;
import org.json.JSONObject;

/** Modelos de datos de la app. */
public class Models {

    public static class Device {
        public String name;
        public String mac;

        public Device(String name, String mac) {
            this.name = name;
            this.mac = mac == null ? "" : mac.toUpperCase();
        }

        public JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("name", name);
                o.put("mac", mac);
                return o;
            } catch (Exception e) {
                return new JSONObject();
            }
        }

        public static Device fromJson(JSONObject o) {
            return new Device(o.optString("name"), o.optString("mac"));
        }
    }

    public static class ClientDevice {
        public String band; // "2.4G" o "5G"
        public String name;
        public String mac;
        public String ip;
        public String rate;

        public ClientDevice(String band, String name, String mac, String ip, String rate) {
            this.band = band;
            this.name = name;
            this.mac = mac == null ? "" : mac.toUpperCase();
            this.ip = ip;
            this.rate = rate;
        }

        /** MAC aleatoria: el bit 2 del primer byte está encendido (igual que la app original). */
        public boolean isRandomMac() {
            if (mac == null || mac.length() < 2) return false;
            try {
                int first = Integer.parseInt(mac.substring(0, 2), 16);
                return (first & 2) != 0;
            } catch (Exception e) {
                return false;
            }
        }
    }

    /** Horario de control parental guardado en el celular. */
    public static class Schedule {
        public String from; // "22:00"
        public String to;   // "06:00"
        public String days; // "Mon,Tue,Wed,Thu,Fri,Sat,Sun"

        public Schedule(String from, String to, String days) {
            this.from = from;
            this.to = to;
            this.days = days;
        }

        public JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("from", from);
                o.put("to", to);
                o.put("days", days);
                return o;
            } catch (Exception e) {
                return new JSONObject();
            }
        }

        public static Schedule fromJson(JSONObject o) {
            if (o == null) return null;
            return new Schedule(o.optString("from"), o.optString("to"), o.optString("days"));
        }
    }

    public static String devicesToJson(java.util.List<Device> devs) {
        JSONArray arr = new JSONArray();
        for (Device d : devs) arr.put(d.toJson());
        return arr.toString();
    }

    public static java.util.List<Device> devicesFromJson(String s) {
        java.util.List<Device> out = new java.util.ArrayList<Device>();
        try {
            JSONArray arr = new JSONArray(s);
            for (int i = 0; i < arr.length(); i++) out.add(Device.fromJson(arr.getJSONObject(i)));
        } catch (Exception e) {
            // lista vacía
        }
        return out;
    }
}
