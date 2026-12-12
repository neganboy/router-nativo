package com.example.routerapp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Se dispara con la alarma exacta al vencer un bloqueo temporal. Hace el
 * desbloqueo en un hilo aparte (login + HTTP a la LAN) y, si falla, deja el
 * reintento en manos de UnblockWorker (WorkManager).
 */
public class TimerReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(final Context ctx, Intent intent) {
        final PendingResult pending = goAsync();
        ExecutorService ex = Executors.newSingleThreadExecutor();
        ex.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean ok = TimerScheduler.reconcileExpired(ctx.getApplicationContext());
                    if (!ok) {
                        enqueueRetry(ctx.getApplicationContext());
                    }
                    TimerScheduler.armNext(ctx.getApplicationContext());
                } catch (Exception e) {
                    try {
                        enqueueRetry(ctx.getApplicationContext());
                    } catch (Exception ignored) {
                        // nada
                    }
                } finally {
                    pending.finish();
                }
            }
        });
        ex.shutdown();
    }

    static void enqueueRetry(Context ctx) {
        try {
            Constraints c = new Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build();
            OneTimeWorkRequest w = new OneTimeWorkRequest.Builder(UnblockWorker.class)
                    .setConstraints(c)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build();
            WorkManager.getInstance(ctx).enqueue(w);
        } catch (Exception e) {
            // nada
        }
    }
}
