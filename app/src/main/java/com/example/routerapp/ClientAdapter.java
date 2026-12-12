package com.example.routerapp;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

public class ClientAdapter extends RecyclerView.Adapter<ClientAdapter.Holder> {

    public interface Listener {
        void onCopy(String mac);
        void onAdd(String name, String mac);
        void onMine(String mac);
    }

    static class Row implements ListDiff.Item {
        final Models.ClientDevice c;
        final boolean mine;
        final String key;

        Row(Models.ClientDevice c, boolean mine) {
            this.c = c;
            this.mine = mine;
            this.key = c.band + "|" + c.name + "|" + c.mac + "|" + c.ip + "|" + c.rate + "|" + mine;
        }

        @Override
        public String id() {
            return c.band + c.mac;
        }

        @Override
        public String key() {
            return key;
        }
    }

    private List<Row> rows = new ArrayList<Row>();
    private final Listener listener;

    public ClientAdapter(List<Models.ClientDevice> clients, Listener listener) {
        this.listener = listener;
    }

    public void update(List<Models.ClientDevice> clients, String safeMac) {
        String safe = safeMac == null ? "" : safeMac;
        List<Row> next = new ArrayList<Row>();
        for (Models.ClientDevice c : clients) {
            next.add(new Row(c, safe.equalsIgnoreCase(c.mac)));
        }
        List<Row> prev = rows;
        rows = next;
        ListDiff.dispatch(this, prev, next);
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_client, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        final Models.ClientDevice c = rows.get(position).c;
        boolean mine = rows.get(position).mine;
        int color = AvatarColors.colorFor(c.name);
        h.avatar.setText(c.name.length() > 0 ? c.name.substring(0, 1).toUpperCase() : "?");
        h.avatar.getBackground().mutate().setTint((color & 0x00FFFFFF) | 0x2E000000);
        h.avatar.setTextColor(color);
        h.name.setText(c.name);
        boolean random = c.isRandomMac();
        h.mac.setText(c.mac + (random ? "  (aleatorio)" : ""));
        h.mac.setTextColor(ContextCompat.getColor(h.itemView.getContext(),
                random ? R.color.amber : R.color.text_secondary));
        h.bandChip.setText(c.band);
        h.detail.setText(c.band + "  ·  " + c.ip + "  ·  " + c.rate);
        h.btnMine.setText(mine ? "✓ Mi celular"
                : h.itemView.getContext().getString(R.string.this_is_my_phone));
        h.btnMine.setEnabled(!mine);
        h.btnMine.setAlpha(mine ? 0.6f : 1f);
        h.btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                listener.onCopy(c.mac);
            }
        });
        h.btnAdd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                listener.onAdd(c.name, c.mac);
            }
        });
        h.btnMine.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                listener.onMine(c.mac);
            }
        });
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        TextView avatar, name, mac, bandChip, detail, btnCopy, btnAdd, btnMine;

        Holder(View v) {
            super(v);
            avatar = v.findViewById(R.id.avatar);
            name = v.findViewById(R.id.name);
            mac = v.findViewById(R.id.mac);
            bandChip = v.findViewById(R.id.bandChip);
            detail = v.findViewById(R.id.detail);
            btnCopy = v.findViewById(R.id.btnCopy);
            btnAdd = v.findViewById(R.id.btnAdd);
            btnMine = v.findViewById(R.id.btnMine);
            Anim.pressable(btnCopy, 0.94f);
            Anim.pressable(btnAdd, 0.94f);
            Anim.pressable(btnMine, 0.94f);
        }
    }
}
