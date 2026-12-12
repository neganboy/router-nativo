package com.example.routerapp;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class DeviceAdapter extends RecyclerView.Adapter<DeviceAdapter.Holder> {

    public interface Listener {
        void onBlock(String mac);
        void onUnblock(String mac);
        void onTemp(String mac);
        void onRemove(int index);
    }

    private static final long PENDING_MS = 15000;

    static class Row implements ListDiff.Item {
        final int index;
        final String name, mac, timerText, key;
        final boolean toggleOn, chipOnline, canClick, canTemp, hideTemp;

        Row(int index, String name, String mac, String timerText, boolean toggleOn,
            boolean chipOnline, boolean canClick, boolean canTemp, boolean hideTemp) {
            this.index = index;
            this.name = name;
            this.mac = mac;
            this.timerText = timerText;
            this.toggleOn = toggleOn;
            this.chipOnline = chipOnline;
            this.canClick = canClick;
            this.canTemp = canTemp;
            this.hideTemp = hideTemp;
            this.key = index + "|" + name + "|" + mac + "|" + timerText + "|" + toggleOn + "|"
                    + chipOnline + "|" + canClick + "|" + canTemp + "|" + hideTemp;
        }

        @Override
        public String id() {
            return mac;
        }

        @Override
        public String key() {
            return key;
        }
    }

    private List<Row> rows = new ArrayList<Row>();
    private final Listener listener;
    // Estado deseado tras tocar el interruptor, hasta que el router lo confirme.
    private final Map<String, Boolean> pendingOn = new HashMap<String, Boolean>();
    private final Map<String, Long> pendingAt = new HashMap<String, Long>();

    public DeviceAdapter(List<Models.Device> devs, Listener listener) {
        this.listener = listener;
    }

    public void update(List<Models.Device> devs, Set<String> blocked, Set<String> schedBlocked,
                       JSONObject timers, boolean ready, boolean busy) {
        if (schedBlocked == null) schedBlocked = new HashSet<String>();
        long now = System.currentTimeMillis();
        boolean canClick = ready && !busy;
        List<Row> next = new ArrayList<Row>();
        for (int i = 0; i < devs.size(); i++) {
            Models.Device d = devs.get(i);
            String up = d.mac.toUpperCase();
            boolean isBlocked = blocked.contains(up);
            boolean sched = schedBlocked.contains(up);
            Boolean want = pendingOn.get(up);
            if (want != null) {
                Long at = pendingAt.get(up);
                boolean expired = at == null || now - at > PENDING_MS;
                if (expired || want.booleanValue() == !isBlocked) {
                    pendingOn.remove(up);
                    pendingAt.remove(up);
                    want = null;
                }
            }
            boolean toggleOn = want != null ? want.booleanValue() : !isBlocked;
            boolean noNet = (want != null ? !want.booleanValue() : isBlocked) || sched;
            String timerText = null;
            long end = timers.optLong(up, 0);
            if (end > 0) {
                long mins = Math.max(0, (end - now + 59999) / 60000);
                timerText = mins >= 60
                        ? "Se desbloquea en " + (mins / 60) + " h " + (mins % 60) + " min"
                        : "Se desbloquea en " + mins + " min";
            }
            next.add(new Row(i, d.name, d.mac, timerText, toggleOn, !noNet, canClick,
                    canClick && !isBlocked, isBlocked));
        }
        List<Row> prev = rows;
        rows = next;
        ListDiff.dispatch(this, prev, next);
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_device, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull final Holder h, int position) {
        final Row row = rows.get(position);
        boolean same = row.mac.equals(h.boundMac);
        boolean chipChanged = same && h.boundChip != row.chipOnline;
        h.boundMac = row.mac;
        h.boundChip = row.chipOnline;

        int color = AvatarColors.colorFor(row.name);
        h.avatar.setText(row.name.length() > 0 ? row.name.substring(0, 1).toUpperCase() : "?");
        h.avatar.getBackground().mutate().setTint((color & 0x00FFFFFF) | 0x2E000000);
        h.avatar.setTextColor(color);
        h.name.setText(row.name);
        h.mac.setText(row.mac);

        h.statusChip.setText(row.chipOnline ? R.string.online : R.string.offline);
        h.statusChip.setBackgroundResource(row.chipOnline
                ? R.drawable.bg_chip_green : R.drawable.bg_chip_red);
        h.statusChip.setTextColor(ContextCompat.getColor(h.itemView.getContext(),
                row.chipOnline ? R.color.green_text : R.color.red_text));
        if (chipChanged) {
            h.statusChip.setScaleX(0.8f);
            h.statusChip.setScaleY(0.8f);
            h.statusChip.animate().scaleX(1f).scaleY(1f).setDuration(420)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(3f)).start();
        }

        if (row.timerText != null) {
            h.timer.setText(row.timerText);
            h.timer.setVisibility(View.VISIBLE);
        } else {
            h.timer.setVisibility(View.GONE);
        }

        h.toggle.setOnToggleListener(null);
        h.toggle.setChecked(row.toggleOn, same);
        h.toggle.setEnabled(row.canClick);
        h.toggle.setAlpha(row.canClick ? 1f : 0.45f);
        h.toggle.setOnToggleListener(new ToggleSwitchView.OnToggleListener() {
            @Override
            public void onToggle(boolean checked) {
                int pos = h.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) return;
                Row r = rows.get(pos);
                String up = r.mac.toUpperCase();
                pendingOn.put(up, checked);
                pendingAt.put(up, System.currentTimeMillis());
                if (checked) listener.onUnblock(r.mac);
                else listener.onBlock(r.mac);
            }
        });

        h.btnTemp.setVisibility(row.hideTemp ? View.GONE : View.VISIBLE);
        h.btnTemp.setEnabled(row.canTemp);
        h.btnTemp.setAlpha(row.canTemp ? 1f : 0.4f);
        h.btnTemp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int pos = h.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) listener.onTemp(rows.get(pos).mac);
            }
        });
        h.btnRemove.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int pos = h.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) listener.onRemove(rows.get(pos).index);
            }
        });
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        TextView avatar, name, mac, statusChip, timer, btnTemp, btnRemove;
        ToggleSwitchView toggle;
        String boundMac;
        boolean boundChip;

        Holder(View v) {
            super(v);
            avatar = v.findViewById(R.id.avatar);
            name = v.findViewById(R.id.name);
            mac = v.findViewById(R.id.mac);
            statusChip = v.findViewById(R.id.statusChip);
            timer = v.findViewById(R.id.timer);
            toggle = v.findViewById(R.id.toggle);
            btnTemp = v.findViewById(R.id.btnTemp);
            btnRemove = v.findViewById(R.id.btnRemove);
            Anim.pressable(btnTemp, 0.94f);
            Anim.pressable(btnRemove, 0.94f);
        }
    }
}
