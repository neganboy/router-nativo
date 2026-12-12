package com.example.routerapp;

import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Temporizadores de bloqueo que sobreviven a cerrar la app (v19, con ayuda
 * de Claude): la hora de fin vive en SharedPreferences (timers_v1, la única
 * fuente de verdad) y una alarma exacta de AlarmManager dispara TimerReceiver
 * al vencer. Si la alarma falla, UnblockWorker (WorkManager) reintenta.
 *
 * Nada de esto es 100 % fiable en HyperOS si el usuario fuerza la detención
 * desde Ajustes: ahí solo queda abrir la app, que también reconcilia.
 */
public class TimerScheduler {

    private static final String CHANNEL = "router_avisos";
    private static final int REQ_CODE = 1;

    /** ¿Puede la app programar alarmas exactas? En API 31+ puede estar denegado. */
    public static boolean canScheduleExactAlarms(Context ctx) {
        if (Build.VERSION.SDK_INT < 31) return true;
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            return am != null && am.canScheduleExactAlarms();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Si falta el permiso de alarmas exactas, avisa y ofrece abrir el ajuste.
     * La alarma se arma igual (inexacta) y WorkManager queda de respaldo.
     */
    public static void ensureExactAlarmPermission(final android.app.Activity act) {
        if (canScheduleExactAlarms(act)) return;
        if (Build.VERSION.SDK_INT < 31) return;
        try {
            new AlertDialog.Builder(act)
                    .setTitle("Permiso de alarmas exactas")
                    .setMessage("Para que el bloqueo temporal se quite solo aunque cierres la app, permite las alarmas exactas. Si no, puede tardar varios minutos más.")
                    .setPositiveButton("Permitir", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            try {
                                act.startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM));
                            } catch (Exception e) {
                                // nada
                            }
                        }
                    })
                    .setNegativeButton("Ahora no", null)
                    .show();
        } catch (Exception e) {
            // nada
        }
    }

    /** Arma una sola alarma hacia el vencimiento más próximo que aún no pasó. */
    public static void armNext(Context ctx) {
        try {
            DeviceStore store = new DeviceStore(ctx);
            JSONObject t = store.loadTimers();
            long now = System.currentTimeMillis();
            long next = 0;
            Iterator<String> it = t.keys();
            while (it.hasNext()) {
                String mac = it.next();
                long end = t.optLong(mac, 0);
                if (end > now && (next == 0 || end < next)) next = end;
            }
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = alarmIntent(ctx);
            if (next == 0) {
                am.cancel(pi);
                return;
            }
            if (canScheduleExactAlarms(ctx)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi);
            }
        } catch (Exception e) {
            // nada
        }
    }

    private static PendingIntent alarmIntent(Context ctx) {
        Intent i = new Intent(ctx, TimerReceiver.class);
        return PendingIntent.getBroadcast(ctx, REQ_CODE, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * Desbloquea todos los temporizadores vencidos. Borra el temporizador solo
     * si el router confirma que el MAC ya no está bloqueado (o si ya no estaba
     * en la lista). Devuelve false si quedó algo pendiente (sin credenciales,
     * sin red o el router no respondió), para que el llamador reintente.
     */
    public static boolean reconcileExpired(Context ctx) {
        boolean allOk = true;
        try {
            DeviceStore store = new DeviceStore(ctx);
            JSONObject t = store.loadTimers();
            long now = System.currentTimeMillis();
            List<String> expired = new ArrayList<String>();
            Iterator<String> it = t.keys();
            while (it.hasNext()) {
                String mac = it.next();
                if (t.optLong(mac, 0) <= now) expired.add(mac);
            }
            if (expired.isEmpty()) return true;

            String user = store.getUser();
            String pass = store.getPass();
            if (user.length() == 0 || pass.length() == 0) return false;

            RouterClient client = new RouterClient();
            RouterClient.Result<Boolean> login = client.login(user, pass);
            if (!login.ok) return false;

            for (String mac : expired) {
                String up = mac.toUpperCase();
                RouterClient.Result<Boolean> r = client.unblockMac(mac);
                if (r.ok) {
                    store.setTimer(mac, 0);
                    notify(ctx, "Terminó el bloqueo",
                            store.nameOf(mac) + " ya tiene internet otra vez.");
                } else if (r.error != null && r.error.contains("no aparece como bloqueado")) {
                    // Ya no estaba bloqueado en el router: limpia y avisa igual.
                    store.setTimer(mac, 0);
                    notify(ctx, "Terminó el bloqueo",
                            store.nameOf(mac) + " ya tiene internet otra vez.");
                } else {
                    allOk = false;
                }
            }
        } catch (Exception e) {
            allOk = false;
        }
        return allOk;
    }

    /** Aviso simple, mismo canal que MainActivity. */
    public static void notify(Context ctx, String title, String text) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL,
                        "Avisos del router", NotificationManager.IMPORTANCE_HIGH);
                ((NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE))
                        .createNotificationChannel(ch);
            }
            Intent i = new Intent(ctx, MainActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, 0, i,
                    PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(ctx, CHANNEL);
            else b = new Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            NotificationManager nm =
                    (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify((int) (System.currentTimeMillis() % 100000), b.build());
        } catch (Exception e) {
            // nada
        }
    }
}
