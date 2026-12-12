package com.example.routerapp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Al arrancar el teléfono: desbloquea los temporizadores que vencieron
 * mientras estaba apagado y vuelve a armar la alarma del próximo. No arranca
 * el servicio en primer plano desde aquí (restringido desde Android 12).
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(final Context ctx, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        final PendingResult pending = goAsync();
        ExecutorService ex = Executors.newSingleThreadExecutor();
        ex.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    TimerScheduler.reconcileExpired(ctx.getApplicationContext());
                    TimerScheduler.armNext(ctx.getApplicationContext());
                } catch (Exception e) {
                    // nada
                } finally {
                    pending.finish();
                }
            }
        });
        ex.shutdown();
    }
}
