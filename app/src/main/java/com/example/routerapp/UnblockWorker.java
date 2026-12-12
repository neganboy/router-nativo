package com.example.routerapp;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * Respaldo de TimerReceiver: WorkManager reintenta el desbloqueo de los
 * temporizadores vencidos con backoff, y sobrevive a reinicios. No es exacto
 * (Doze puede diferirlo minutos), por eso es respaldo, no reloj principal.
 */
public class UnblockWorker extends Worker {

    public UnblockWorker(@NonNull Context ctx, @NonNull WorkerParameters params) {
        super(ctx, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        try {
            boolean ok = TimerScheduler.reconcileExpired(getApplicationContext());
            if (ok) {
                TimerScheduler.armNext(getApplicationContext());
                return Result.success();
            }
            return Result.retry();
        } catch (Exception e) {
            return Result.retry();
        }
    }
}
