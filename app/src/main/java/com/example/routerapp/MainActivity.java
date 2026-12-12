package com.example.routerapp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.animation.ValueAnimator;
import android.graphics.drawable.GradientDrawable;
import android.view.animation.OvershootInterpolator;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Router Nativo: control nativo del Huawei HG8145V5V3 por HTTP, sin WebView.
 * Pestañas: Dispositivos, Conectados, Horarios.
 */
public class MainActivity extends AppCompatActivity {

    private static final String CHANNEL = "router_avisos";
    private static final long BUSY_MS = 8000;
    private static final long SCAN_EVERY_MS = 60000;

    private DeviceStore store;
    private RouterClient client;
    private ScheduleManager schedules;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Handler handler = new Handler(Looper.getMainLooper());

    private TextView statusView;
    private TextView summaryView;
    private TextView emptyView;
    private TextView clientsHint;
    private RecyclerView devicesList;
    private RecyclerView clientsList;
    private RecyclerView schedulesList;
    private SwipeRefreshLayout swipeDevices;
    private SwipeRefreshLayout swipeClients;
    private SwipeRefreshLayout swipeSchedules;
    private boolean manualRefresh = false;
    private TextView greeting;
    private TextView statOnline;
    private TextView statBlocked;
    private BarChartView barChart;
    private View statusDot;
    private View dock;
    private AppBarLayout appBar;
    private int dotState = -1;
    private final FrameLayout[] chipBg = new FrameLayout[3];
    private final ImageView[] chipIcon = new ImageView[3];
    private final TextView[] chipLabel = new TextView[3];
    private final float[] chipP = new float[3];
    private final ValueAnimator[] chipAnim = new ValueAnimator[3];

    private DeviceAdapter deviceAdapter;
    private ClientAdapter clientAdapter;
    private ScheduleAdapter scheduleAdapter;

    private int tab = 0;
    private boolean ready = false;
    private boolean loggedIn = false;
    private int loginAttempts = 0;
    private long busyUntil = 0;
    private final Set<String> blocked = new HashSet<String>();
    private final LinkedList<String[]> queue = new LinkedList<String[]>();
    private long lastScan = 0;
    private int notifId = 100;

    private List<Models.Device> devs = new ArrayList<Models.Device>();
    private List<Models.ClientDevice> clients = new ArrayList<Models.ClientDevice>();
    private RouterClient.PcState pcState = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root),
                new androidx.core.view.OnApplyWindowInsetsListener() {
                    @Override
                    public WindowInsetsCompat onApplyWindowInsets(View v, WindowInsetsCompat insets) {
                        Insets b = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                                | WindowInsetsCompat.Type.displayCutout());
                        v.setPadding(b.left, b.top, b.right, b.bottom);
                        return WindowInsetsCompat.CONSUMED;
                    }
                });

        store = new DeviceStore(this);
        client = new RouterClient();
        schedules = new ScheduleManager(client);

        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
            }
        }
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Avisos del router",
                    NotificationManager.IMPORTANCE_HIGH);
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE))
                    .createNotificationChannel(ch);
        }
        try {
            startForegroundService(new Intent(this, KeepAliveService.class));
        } catch (Exception e) {
            // si falla, la app sigue normal
        }
        // Re-arme de la alarma del bloqueo temporal (por si se perdió al
        // reiniciar el teléfono o al cerrar la app).
        TimerScheduler.armNext(this);

        statusView = findViewById(R.id.statusView);
        summaryView = findViewById(R.id.summaryView);
        emptyView = findViewById(R.id.emptyView);
        clientsHint = findViewById(R.id.clientsHint);
        devicesList = findViewById(R.id.devicesList);
        clientsList = findViewById(R.id.clientsList);
        schedulesList = findViewById(R.id.schedulesList);
        swipeDevices = findViewById(R.id.swipeDevices);
        swipeClients = findViewById(R.id.swipeClients);
        swipeSchedules = findViewById(R.id.swipeSchedules);
        greeting = findViewById(R.id.greeting);
        statOnline = findViewById(R.id.statOnline);
        statBlocked = findViewById(R.id.statBlocked);
        barChart = findViewById(R.id.barChart);
        statusDot = findViewById(R.id.statusDot);
        dock = findViewById(R.id.dock);
        appBar = findViewById(R.id.appBar);
        setupChips();
        updateGreeting();
        playEntrance();

        RecyclerView[] allLists = {devicesList, clientsList, schedulesList};
        for (RecyclerView rv : allLists) {
            rv.setLayoutManager(new LinearLayoutManager(this));
            androidx.recyclerview.widget.DefaultItemAnimator ia =
                    new androidx.recyclerview.widget.DefaultItemAnimator();
            ia.setSupportsChangeAnimations(false);
            ia.setAddDuration(380);
            ia.setRemoveDuration(260);
            ia.setMoveDuration(380);
            rv.setItemAnimator(ia);
        }

        // Deslizar hacia abajo para actualizar: vuelve a pedir los datos.
        SwipeRefreshLayout.OnRefreshListener refreshListener =
                new SwipeRefreshLayout.OnRefreshListener() {
                    @Override
                    public void onRefresh() {
                        refreshNow();
                    }
                };
        swipeDevices.setOnRefreshListener(refreshListener);
        swipeClients.setOnRefreshListener(refreshListener);
        swipeSchedules.setOnRefreshListener(refreshListener);
        swipeDevices.setColorSchemeResources(R.color.primary);
        swipeClients.setColorSchemeResources(R.color.primary);
        swipeSchedules.setColorSchemeResources(R.color.primary);
        swipeDevices.setProgressBackgroundColorSchemeResource(R.color.surface);
        swipeClients.setProgressBackgroundColorSchemeResource(R.color.surface);
        swipeSchedules.setProgressBackgroundColorSchemeResource(R.color.surface);

        deviceAdapter = new DeviceAdapter(devs, new DeviceAdapter.Listener() {
            @Override
            public void onBlock(String mac) {
                store.setTimer(mac, 0);
                queue.add(new String[]{"block", mac});
                refreshUi();
            }

            @Override
            public void onUnblock(String mac) {
                store.setTimer(mac, 0);
                queue.add(new String[]{"unblock", mac});
                refreshUi();
            }

            @Override
            public void onTemp(String mac) {
                askTemporary(mac);
            }

            @Override
            public void onRemove(int index) {
                store.removeDev(index);
                refreshUi();
            }
        });
        devicesList.setAdapter(deviceAdapter);

        clientAdapter = new ClientAdapter(clients, new ClientAdapter.Listener() {
            @Override
            public void onCopy(String mac) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("MAC", mac));
                Toast.makeText(MainActivity.this, "MAC copiado", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onAdd(String name, String mac) {
                askDevice(name, mac);
            }

            @Override
            public void onMine(String mac) {
                store.setSafeMac(mac);
                Toast.makeText(MainActivity.this,
                        "Este es tu celular: no se bloqueará ni se le pondrán horarios.",
                        Toast.LENGTH_LONG).show();
                refreshUi();
            }
        });
        clientsList.setAdapter(clientAdapter);

        scheduleAdapter = new ScheduleAdapter(new ArrayList<ScheduleAdapter.Row>(),
                new ScheduleAdapter.Listener() {
                    @Override
                    public void onEdit(Models.Device device, Models.Schedule current) {
                        showScheduleEditor(device, current);
                    }

                    @Override
                    public void onRemove(Models.Device device) {
                        confirmRemoveSchedule(device);
                    }
                });
        schedulesList.setAdapter(scheduleAdapter);

        View dockAdd = findViewById(R.id.dockAdd);
        View dockBlock = findViewById(R.id.dockBlock);
        View dockUnblock = findViewById(R.id.dockUnblock);
        Anim.pressable(dockAdd, 0.88f);
        Anim.pressable(dockBlock, 0.9f);
        Anim.pressable(dockUnblock, 0.9f);
        dockAdd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                findViewById(R.id.dockAddIcon).animate().rotationBy(90f).setDuration(450)
                        .setInterpolator(Anim.EMPH).start();
                askDevice("", "");
            }
        });
        dockBlock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmAll(true);
            }
        });
        dockUnblock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmAll(false);
            }
        });
        final View btnMenu = findViewById(R.id.btnMenu);
        Anim.pressable(btnMenu, 0.9f);
        btnMenu.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PopupMenu pm = new PopupMenu(MainActivity.this, btnMenu);
                pm.getMenuInflater().inflate(R.menu.main_menu, pm.getMenu());
                pm.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
                    @Override
                    public boolean onMenuItemClick(MenuItem item) {
                        return handleMenu(item.getItemId());
                    }
                });
                pm.show();
            }
        });

        devs = store.loadDevs();
        refreshUi();
        if (store.getPass().length() == 0) {
            askCredentials();
        } else {
            doLogin();
        }
        handler.postDelayed(poller, 2000);
    }

    private boolean handleMenu(int id) {
        if (id == R.id.menu_diagnose) {
            runDiagnose();
            return true;
        } else if (id == R.id.menu_credentials) {
            askCredentials();
            return true;
        } else if (id == R.id.menu_about) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.app_name)
                    .setMessage(R.string.about_text)
                    .setPositiveButton("OK", null)
                    .show();
            return true;
        }
        return false;
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(poller);
        Anim.stopPulse(statusDot);
        bg.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ tabs

    private void setTab(int t) {
        if (t == tab) return;
        int old = tab;
        tab = t;
        int dir = t > old ? 1 : -1;
        final View[] swipes = {swipeDevices, swipeClients, swipeSchedules};
        RecyclerView[] lists = {devicesList, clientsList, schedulesList};
        for (int i = 0; i < 3; i++) {
            final View v = swipes[i];
            final int idx = i;
            if (i == t) {
                Anim.slideIn(v, dir);
                lists[i].scheduleLayoutAnimation();
            } else if (i == old) {
                Anim.slideOut(v, -dir, new Runnable() {
                    @Override
                    public void run() {
                        if (tab != idx) v.setVisibility(View.GONE);
                    }
                });
            } else {
                v.setVisibility(View.GONE);
            }
        }
        Anim.fadeVisible(clientsHint, t == 1);
        showDock(t == 0);
        selectChip(t, true);
        appBar.setExpanded(true, true);
        if (t == 1) fetchClients(true);
        if (t == 2) fetchPcState();
        refreshUi();
    }

    private void showDock(boolean show) {
        dock.animate().cancel();
        if (show) {
            dock.setVisibility(View.VISIBLE);
            dock.animate().translationY(0f).alpha(1f).setStartDelay(120).setDuration(480)
                    .setInterpolator(Anim.EMPH_DECEL).start();
        } else {
            dock.animate().translationY(Anim.dp(dock, 110)).alpha(0f).setStartDelay(0)
                    .setDuration(260).setInterpolator(Anim.EMPH)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            if (tab != 0) dock.setVisibility(View.GONE);
                        }
                    }).start();
        }
    }

    // ------------------------------------------------------------ diseño / animación

    private void setupChips() {
        int[] ids = {R.id.chip0, R.id.chip1, R.id.chip2};
        int[] bgs = {R.id.chip0Bg, R.id.chip1Bg, R.id.chip2Bg};
        int[] icons = {R.id.chip0Icon, R.id.chip1Icon, R.id.chip2Icon};
        int[] labels = {R.id.chip0Label, R.id.chip1Label, R.id.chip2Label};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            chipBg[i] = findViewById(bgs[i]);
            chipIcon[i] = findViewById(icons[i]);
            chipLabel[i] = findViewById(labels[i]);
            View c = findViewById(ids[i]);
            Anim.pressable(c, 0.92f);
            c.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setTab(idx);
                }
            });
        }
        selectChip(0, false);
    }

    /** Anima el chip elegido: fondo turquesa, icono blanco y un pequeño rebote. */
    private void selectChip(int sel, boolean animate) {
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            final float target = i == sel ? 1f : 0f;
            if (chipAnim[i] != null) chipAnim[i].cancel();
            if (!animate) {
                chipP[i] = target;
                applyChip(i);
                chipBg[i].setScaleX(1f + 0.06f * target);
                chipBg[i].setScaleY(1f + 0.06f * target);
                continue;
            }
            ValueAnimator a = ValueAnimator.ofFloat(chipP[i], target);
            a.setDuration(380);
            a.setInterpolator(Anim.EMPH);
            a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    chipP[idx] = (Float) va.getAnimatedValue();
                    applyChip(idx);
                }
            });
            chipAnim[i] = a;
            a.start();
            float sc = 1f + 0.06f * target;
            chipBg[i].animate().scaleX(sc).scaleY(sc).setDuration(target == 1f ? 520 : 260)
                    .setInterpolator(target == 1f ? new OvershootInterpolator(3f) : Anim.EMPH)
                    .start();
        }
    }

    private void applyChip(int i) {
        float p = chipP[i];
        ((GradientDrawable) chipBg[i].getBackground().mutate()).setColor(
                Anim.lerpColor(ContextCompat.getColor(this, R.color.chip_off),
                        ContextCompat.getColor(this, R.color.cyan), p));
        chipIcon[i].setColorFilter(Anim.lerpColor(ContextCompat.getColor(this, R.color.icon_dark),
                0xFFFFFFFF, p), android.graphics.PorterDuff.Mode.SRC_IN);
        chipLabel[i].setTextColor(Anim.lerpColor(ContextCompat.getColor(this, R.color.text_secondary),
                ContextCompat.getColor(this, R.color.text_primary), p));
    }

    private void playEntrance() {
        Anim.enter(findViewById(R.id.header), 0, 18);
        Anim.enter(findViewById(R.id.statusPill), 60, 18);
        Anim.enter(findViewById(R.id.hero), 120, 34);
        Anim.enter(findViewById(R.id.chips), 200, 28);
        Anim.enter(findViewById(R.id.listContainer), 280, 40);
        Anim.enter(dock, 420, 60);
    }

    private void updateGreeting() {
        String u = store.getUser();
        if (u == null) u = "";
        u = u.trim();
        if (u.length() > 0) u = u.substring(0, 1).toUpperCase() + u.substring(1);
        greeting.setText(u.length() > 0 ? "Hola, " + u : "Hola");
    }

    /** 0 = conectado, 1 = aplicando, 2 = conectando, 3 = sin conexión. */
    private void setDotState(int st) {
        if (st == dotState) return;
        dotState = st;
        int[] colors = {R.color.green, R.color.accent, R.color.amber, R.color.red};
        final int to = ContextCompat.getColor(this, colors[st]);
        statusDot.getBackground().mutate().setTint(to);
        if (st == 1 || st == 2) Anim.startPulse(statusDot);
        else Anim.stopPulse(statusDot);
    }

    // ------------------------------------------------------------------ login

    private void doLogin() {
        final String user = store.getUser();
        final String pass = store.getPass();
        if (pass.length() == 0) {
            askCredentials();
            return;
        }
        bg.execute(new Runnable() {
            @Override
            public void run() {
                RouterClient.Result<Boolean> r = client.login(user, pass);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (r.ok) {
                            loggedIn = true;
                            loginAttempts = 0;
                            refreshUi();
                        } else {
                            loggedIn = false;
                            ready = false;
                            loginAttempts++;
                            if (loginAttempts >= 2) {
                                loginAttempts = 0;
                                store.clearPass();
                                Toast.makeText(MainActivity.this, r.error, Toast.LENGTH_LONG).show();
                                askCredentials();
                            } else {
                                statusView.setText(r.error);
                                Toast.makeText(MainActivity.this, r.error, Toast.LENGTH_LONG).show();
                            }
                            refreshUi();
                        }
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ datos

    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            if (loggedIn) {
                checkTimers();
                runNextInQueue();
                long now = System.currentTimeMillis();
                if (tab == 1) {
                    fetchClients(false);
                } else if (tab == 0) {
                    fetchBlocked();
                    if (ready && queue.isEmpty() && now - lastScan > SCAN_EVERY_MS) {
                        lastScan = now;
                        fetchClients(false);
                    }
                }
            }
            handler.postDelayed(this, 2000);
        }
    };

    private void fetchBlocked() {
        bg.execute(new Runnable() {
            @Override
            public void run() {
                final RouterClient.Result<List<String>> r = client.getBlockedMacs();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (r.ok) {
                            ready = true;
                            blocked.clear();
                            for (String m : r.data) blocked.add(m.toUpperCase());
                        } else {
                            ready = false;
                        }
                        refreshUi();
                    }
                });
            }
        });
    }

    private void fetchClients(final boolean force) {
        bg.execute(new Runnable() {
            @Override
            public void run() {
                final RouterClient.Result<List<Models.ClientDevice>> r = client.getClients();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (r.ok) {
                            clients = r.data;
                            List<String> news = store.checkNewClients(clients);
                            for (String n : news) notifyUser("Router", n);
                            boolean wasEmpty = clientAdapter.getItemCount() == 0;
                            clientAdapter.update(clients, store.getSafeMac());
                            if (wasEmpty && clientAdapter.getItemCount() > 0) {
                                clientsList.scheduleLayoutAnimation();
                            }
                            if (tab == 1 && r.note != null && clients.isEmpty()) {
                                Toast.makeText(MainActivity.this, r.note, Toast.LENGTH_LONG).show();
                            }
                        } else if (force) {
                            Toast.makeText(MainActivity.this, r.error, Toast.LENGTH_LONG).show();
                        }
                        refreshUi();
                    }
                });
            }
        });
    }

    private void fetchPcState() {
        bg.execute(new Runnable() {
            @Override
            public void run() {
                final RouterClient.Result<RouterClient.PcState> r = client.getPcState();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (r.ok) pcState = r.data;
                        refreshSchedules();
                    }
                });
            }
        });
    }

    private void refreshSchedules() {
        List<ScheduleAdapter.Row> rows = new ArrayList<ScheduleAdapter.Row>();
        for (Models.Device d : store.loadDevs()) {
            Models.Schedule s = store.scheduleOf(d.mac);
            boolean inR = pcState != null && schedules.routerHas(d.mac, pcState);
            rows.add(new ScheduleAdapter.Row(d, s, inR, store.isSafeMac(d.mac)));
        }
        scheduleAdapter.update(rows);
        if (pcState != null && !pcState.ready && pcState.note != null && tab == 2) {
            statusView.setText("Horarios: " + pcState.note);
        }
        refreshUi();
    }

    private void runNextInQueue() {
        if (!ready || queue.isEmpty()) return;
        if (System.currentTimeMillis() < busyUntil) return;
        final String[] job = queue.removeFirst();
        busyUntil = System.currentTimeMillis() + BUSY_MS;
        refreshUi();
        bg.execute(new Runnable() {
            @Override
            public void run() {
                RouterClient.Result<Boolean> r = "block".equals(job[0])
                        ? client.blockMac(job[1]) : client.unblockMac(job[1]);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!r.ok) {
                            busyUntil = 0;
                            Toast.makeText(MainActivity.this, r.error, Toast.LENGTH_LONG).show();
                        }
                        fetchBlocked();
                    }
                });
            }
        });
    }

    private void checkTimers() {
        try {
            JSONObject t = store.loadTimers();
            long now = System.currentTimeMillis();
            List<String> expired = new ArrayList<String>();
            java.util.Iterator<String> it = t.keys();
            while (it.hasNext()) {
                String mac = it.next();
                if (t.optLong(mac, 0) <= now) expired.add(mac);
            }
            for (String mac : expired) {
                String up = mac.toUpperCase();
                store.setTimer(mac, 0);
                if (blocked.contains(up)) {
                    queue.add(new String[]{"unblock", mac});
                } else {
                    notifyUser("Terminó el bloqueo",
                            store.nameOf(mac) + " ya tiene internet otra vez.");
                }
            }
        } catch (Exception e) {
            // nada
        }
    }

    // ------------------------------------------------------------------ UI

    /** Deslizar hacia abajo: vuelve a pedir los datos del router ahora mismo. */
    private void refreshNow() {
        lastScan = 0;
        if (!loggedIn) {
            stopRefresh();
            doLogin();
            return;
        }
        manualRefresh = true;
        if (tab == 1) fetchClients(true);
        else if (tab == 2) fetchPcState();
        else {
            fetchBlocked();
            fetchClients(false);
        }
    }

    private void stopRefresh() {
        if (swipeDevices != null) swipeDevices.setRefreshing(false);
        if (swipeClients != null) swipeClients.setRefreshing(false);
        if (swipeSchedules != null) swipeSchedules.setRefreshing(false);
    }

    private void refreshUi() {
        if (manualRefresh) {
            manualRefresh = false;
            stopRefresh();
        }
        boolean busy = System.currentTimeMillis() < busyUntil;
        devs = store.loadDevs();
        if (busy || !queue.isEmpty()) {
            statusView.setText(getString(R.string.status_applying)
                    + " (" + queue.size() + " pendientes)");
        } else if (tab == 1) {
            statusView.setText("Conectados: " + clients.size());
        } else if (tab == 2) {
            statusView.setText(pcState != null && pcState.ready
                    ? "Horarios listos" : "Horarios");
        } else if (ready) {
            statusView.setText(R.string.status_connected);
        } else if (loggedIn) {
            statusView.setText(R.string.status_connecting);
        } else {
            statusView.setText(R.string.status_offline);
        }
        int nBlocked = 0;
        java.util.Set<String> schedBlocked = new java.util.HashSet<String>();
        for (Models.Device d : devs) {
            String up = d.mac.toUpperCase();
            if (ScheduleManager.isNoInternetNow(store.scheduleOf(d.mac))) {
                schedBlocked.add(up);
            }
            if (blocked.contains(up) || schedBlocked.contains(up)) nBlocked++;
        }
        summaryView.setText(devs.size() + " dispositivos  ·  " + nBlocked + " bloqueados");
        setDotState((busy || !queue.isEmpty()) ? 1 : ready ? 0 : loggedIn ? 2 : 3);
        Anim.countTo(statOnline, devs.size() - nBlocked);
        Anim.countTo(statBlocked, nBlocked);
        List<String> chartNames = new ArrayList<String>();
        List<Boolean> chartOn = new ArrayList<Boolean>();
        for (Models.Device d : devs) {
            String up = d.mac.toUpperCase();
            chartNames.add(d.name);
            chartOn.add(!(blocked.contains(up) || schedBlocked.contains(up)));
        }
        barChart.setData(chartNames, chartOn);
        deviceAdapter.update(devs, blocked, schedBlocked, store.loadTimers(), ready, busy);
        int count = tab == 0 ? devs.size() : tab == 1 ? clients.size()
                : scheduleAdapter.getItemCount();
        if (count == 0) {
            if (emptyView.getVisibility() != View.VISIBLE) {
                emptyView.setVisibility(View.VISIBLE);
                emptyView.setAlpha(0f);
                emptyView.animate().alpha(1f).setDuration(450).setInterpolator(Anim.EMPH_DECEL).start();
            }
        } else {
            emptyView.animate().cancel();
            emptyView.setVisibility(View.GONE);
        }
        if (tab == 0) emptyView.setText(R.string.no_devices);
        else if (tab == 1) emptyView.setText(R.string.searching_clients);
        else emptyView.setText("No hay dispositivos.\nAgrégalos primero en la pestaña Dispositivos.");
    }

    private void notifyUser(String title, String text) {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                b = new Notification.Builder(this, CHANNEL);
            } else {
                b = new Notification.Builder(this);
            }
            b.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            notifId++;
            nm.notify(notifId, b.build());
        } catch (Exception e) {
            // si falla el aviso, la app sigue normal
        }
    }

    // -------------------------------------------------------------- diálogos

    private EditText styledInput() {
        EditText e = new EditText(this);
        e.setBackgroundResource(R.drawable.bg_input);
        int p = (int) Anim.dp(this, 14);
        e.setPadding(p, p, p, p);
        e.setTextSize(15);
        e.setSingleLine(true);
        e.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
        e.setHintTextColor(ContextCompat.getColor(this, R.color.text_secondary));
        return e;
    }

    private LinearLayout.LayoutParams inputLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) Anim.dp(this, 10);
        return lp;
    }

    private void askCredentials() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) Anim.dp(this, 22), (int) Anim.dp(this, 8), (int) Anim.dp(this, 22), 0);
        final EditText user = styledInput();
        user.setHint(R.string.login_user_hint);
        user.setText(store.getUser());
        box.addView(user, inputLp());
        final EditText pass = styledInput();
        pass.setHint(R.string.login_pass_hint);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(pass, inputLp());
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.login_title)
                .setMessage(R.string.login_message)
                .setView(box)
                .setCancelable(false)
                .setPositiveButton(R.string.save, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        store.setCredentials(user.getText().toString().trim(),
                                pass.getText().toString());
                        updateGreeting();
                        loginAttempts = 0;
                        doLogin();
                    }
                })
                .show();
    }

    private void askDevice(String presetName, String presetMac) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) Anim.dp(this, 22), (int) Anim.dp(this, 8), (int) Anim.dp(this, 22), 0);
        final EditText name = styledInput();
        name.setHint("Nombre (ej. Tele)");
        name.setText(presetName);
        box.addView(name, inputLp());
        final EditText mac = styledInput();
        mac.setHint("MAC (AA:BB:CC:DD:EE:FF)");
        mac.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        mac.setText(presetMac);
        box.addView(mac, inputLp());
        new MaterialAlertDialogBuilder(this)
                .setTitle("Agregar dispositivo")
                .setView(box)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String n = name.getText().toString().trim();
                        String m = mac.getText().toString().trim().toUpperCase();
                        if (n.length() == 0) {
                            Toast.makeText(MainActivity.this, "Falta el nombre", Toast.LENGTH_LONG).show();
                            return;
                        }
                        if (!m.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}")) {
                            Toast.makeText(MainActivity.this,
                                    "MAC no válida. Usa AA:BB:CC:DD:EE:FF", Toast.LENGTH_LONG).show();
                            return;
                        }
                        store.addDev(n, m);
                        refreshUi();
                    }
                })
                .show();
    }

    private void askTemporary(final String mac) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) Anim.dp(this, 22), (int) Anim.dp(this, 8), (int) Anim.dp(this, 22), 0);
        final EditText mins = styledInput();
        mins.setHint("Minutos (ej. 20)");
        mins.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(mins, inputLp());
        new MaterialAlertDialogBuilder(this)
                .setTitle("¿Bloquear cuántos minutos?")
                .setView(box)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.block, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        int m = 0;
                        try {
                            m = Integer.parseInt(mins.getText().toString().trim());
                        } catch (Exception e) {
                            m = 0;
                        }
                        if (m < 1 || m > 1440) {
                            Toast.makeText(MainActivity.this,
                                    "Escribe un número entre 1 y 1440", Toast.LENGTH_LONG).show();
                            return;
                        }
                        store.setTimer(mac, System.currentTimeMillis() + m * 60000L);
                        // La alarma exacta hace que se desbloquee solo aunque
                        // se cierre la app; si falta el permiso, se avisa.
                        TimerScheduler.armNext(MainActivity.this);
                        TimerScheduler.ensureExactAlarmPermission(MainActivity.this);
                        if (!blocked.contains(mac.toUpperCase())) {
                            queue.add(new String[]{"block", mac});
                        }
                        Toast.makeText(MainActivity.this,
                                "Se desbloquea solo en " + m + " min.", Toast.LENGTH_LONG).show();
                        refreshUi();
                    }
                })
                .show();
    }

    private void confirmAll(final boolean doBlock) {
        if (!ready) {
            Toast.makeText(this, "Espera a que diga Conectado al router", Toast.LENGTH_LONG).show();
            return;
        }
        String msg = doBlock
                ? "Se bloquearán todos los dispositivos de la lista. No incluyas el celular que usas para controlar el router (márcalo como \"Mi celular\" en Conectados)."
                : "Se desbloquearán todos los dispositivos de la lista.";
        new MaterialAlertDialogBuilder(this)
                .setTitle(doBlock ? "¿Bloquear todos?" : "¿Desbloquear todos?")
                .setMessage(msg)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.yes, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        int count = 0;
                        for (Models.Device dev : store.loadDevs()) {
                            String m = dev.mac.toUpperCase();
                            if (store.isSafeMac(m)) continue;
                            store.setTimer(m, 0);
                            boolean isBlocked = blocked.contains(m);
                            if (doBlock && !isBlocked) {
                                queue.add(new String[]{"block", m});
                                count++;
                            } else if (!doBlock && isBlocked) {
                                queue.add(new String[]{"unblock", m});
                                count++;
                            }
                        }
                        Toast.makeText(MainActivity.this,
                                count == 0 ? "No hay nada que cambiar"
                                        : "Aplicando " + count + " cambios, uno por uno...",
                                Toast.LENGTH_LONG).show();
                        refreshUi();
                    }
                })
                .show();
    }

    private void showScheduleEditor(final Models.Device device, final Models.Schedule cur) {
        if (store.isSafeMac(device.mac)) {
            Toast.makeText(this, R.string.my_phone_protected, Toast.LENGTH_LONG).show();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) Anim.dp(this, 22), (int) Anim.dp(this, 8), (int) Anim.dp(this, 22), 0);
        TextView l1 = new TextView(this);
        l1.setText("Sin internet DESDE (hora de 24 h, ej. 22:00)");
        box.addView(l1);
        final EditText from = styledInput();
        from.setText(cur != null ? cur.from : "22:00");
        box.addView(from, inputLp());
        TextView l2 = new TextView(this);
        l2.setText("HASTA (ej. 06:00)");
        box.addView(l2);
        final EditText to = styledInput();
        to.setText(cur != null ? cur.to : "06:00");
        box.addView(to, inputLp());
        TextView l3 = new TextView(this);
        l3.setText("Días en que EMPIEZA el bloqueo");
        box.addView(l3);
        String curDays = cur != null ? cur.days : "Mon,Tue,Wed,Thu,Fri,Sat,Sun";
        final CheckBox[] cbs = new CheckBox[7];
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 7; i++) {
            CheckBox cb = new MaterialCheckBox(this);
            cb.setText(ScheduleManager.DAYS_ES[i]);
            cb.setChecked(("," + curDays + ",").contains("," + ScheduleManager.DAYS[i] + ","));
            cbs[i] = cb;
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 4) r1.addView(cb, cl);
            else r2.addView(cb, cl);
        }
        box.addView(r1);
        box.addView(r2);
        TextView tip = new TextView(this);
        tip.setText("Ej: 22:00 a 06:00 con Lun marcado bloquea el lunes a las 22:00 hasta el martes a las 06:00.");
        tip.setTextSize(12);
        tip.setPadding(0, 16, 0, 16);
        box.addView(tip);
        ScrollView sc = new ScrollView(this);
        sc.addView(box);
        new MaterialAlertDialogBuilder(this)
                .setTitle("Horario de " + device.name)
                .setView(sc)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        int f = ScheduleManager.parseHm(from.getText().toString());
                        int t = ScheduleManager.parseHm(to.getText().toString());
                        if (f < 0 || t < 0) {
                            Toast.makeText(MainActivity.this,
                                    "Hora no válida. Usa el formato 22:00", Toast.LENGTH_LONG).show();
                            return;
                        }
                        if (f == t) {
                            Toast.makeText(MainActivity.this,
                                    "Desde y Hasta no pueden ser iguales", Toast.LENGTH_LONG).show();
                            return;
                        }
                        boolean[] sel = new boolean[7];
                        StringBuilder csv = new StringBuilder();
                        int cnt = 0;
                        for (int i = 0; i < 7; i++) {
                            sel[i] = cbs[i].isChecked();
                            if (sel[i]) {
                                cnt++;
                                if (csv.length() > 0) csv.append(",");
                                csv.append(ScheduleManager.DAYS[i]);
                            }
                        }
                        if (cnt == 0) {
                            Toast.makeText(MainActivity.this, "Marca al menos un día", Toast.LENGTH_LONG).show();
                            return;
                        }
                        JSONArray wins = ScheduleManager.buildWins(f, t, sel);
                        if (wins == null) {
                            Toast.makeText(MainActivity.this,
                                    "Ese horario necesita más de 8 filas en el router. Marca menos días distintos.",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        final Models.Schedule s = new Models.Schedule(
                                ScheduleManager.hm(f), ScheduleManager.hm(t), csv.toString());
                        final JSONArray winsFinal = wins;
                        statusView.setText("Aplicando en el router... no cierres la app");
                        bg.execute(new Runnable() {
                            @Override
                            public void run() {
                                schedules.apply(device.mac, device.name, winsFinal,
                                        new ScheduleManager.Callback() {
                                            @Override
                                            public void onDone(final boolean ok, final String msg) {
                                                ui.post(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        if (ok) store.saveSchedule(device.mac, s);
                                                        Toast.makeText(MainActivity.this, msg,
                                                                Toast.LENGTH_LONG).show();
                                                        fetchPcState();
                                                    }
                                                });
                                            }
                                        });
                            }
                        });
                    }
                })
                .show();
    }

    private void confirmRemoveSchedule(final Models.Device device) {
        new MaterialAlertDialogBuilder(this)
                .setTitle("¿Quitar horario?")
                .setMessage(device.name + " tendrá internet todo el día otra vez.")
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.remove, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        statusView.setText("Quitando horario del router...");
                        bg.execute(new Runnable() {
                            @Override
                            public void run() {
                                schedules.remove(device.mac, new ScheduleManager.Callback() {
                                    @Override
                                    public void onDone(final boolean ok, final String msg) {
                                        ui.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                if (ok) store.saveSchedule(device.mac, null);
                                                Toast.makeText(MainActivity.this, msg,
                                                        Toast.LENGTH_LONG).show();
                                                fetchPcState();
                                            }
                                        });
                                    }
                                });
                            }
                        });
                    }
                })
                .show();
    }

    private void runDiagnose() {
        statusView.setText("Probando conexión con el router...");
        bg.execute(new Runnable() {
            @Override
            public void run() {
                final RouterClient.Result<String> r = client.diagnose();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        final String text = r.ok ? r.data : r.error;
                        TextView tv = new TextView(MainActivity.this);
                        tv.setText(text);
                        tv.setTextSize(13);
                        tv.setPadding(32, 16, 32, 16);
                        ScrollView sc = new ScrollView(MainActivity.this);
                        sc.addView(tv);
                        new MaterialAlertDialogBuilder(MainActivity.this)
                                .setTitle("Diagnóstico del router")
                                .setView(sc)
                                .setNeutralButton("Copiar", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d, int which) {
                                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                                        cm.setPrimaryClip(ClipData.newPlainText("Diagnóstico del router", text));
                                        Toast.makeText(MainActivity.this, "Diagnóstico copiado, pégalo en el chat", Toast.LENGTH_LONG).show();
                                    }
                                })
                                .setPositiveButton("OK", null)
                                .show();
                        refreshUi();
                    }
                });
            }
        });
    }
}
