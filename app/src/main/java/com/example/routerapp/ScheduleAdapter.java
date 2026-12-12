package com.example.routerapp;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;

public class ScheduleAdapter extends RecyclerView.Adapter<ScheduleAdapter.Holder> {

    public static class Row implements ListDiff.Item {
        public Models.Device device;
        public Models.Schedule schedule; // null = sin horario
        public boolean inRouter;
        public boolean isSafe;

        public Row(Models.Device device, Models.Schedule schedule, boolean inRouter, boolean isSafe) {
            this.device = device;
            this.schedule = schedule;
            this.inRouter = inRouter;
            this.isSafe = isSafe;
        }

        @Override
        public String id() {
            return device.mac;
        }

        @Override
        public String key() {
            return device.name + "|" + device.mac + "|" + inRouter + "|" + isSafe + "|"
                    + (schedule == null ? "-" : schedule.from + schedule.to + schedule.days);
        }
    }

    public interface Listener {
        void onEdit(Models.Device device, Models.Schedule current);
        void onRemove(Models.Device device);
    }

    private List<Row> rows;
    private final Listener listener;

    public ScheduleAdapter(List<Row> rows, Listener listener) {
        this.rows = rows;
        this.listener = listener;
    }

    public void update(List<Row> rows) {
        List<Row> prev = this.rows;
        this.rows = rows;
        ListDiff.dispatch(this, prev, rows);
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_schedule, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        final Row row = rows.get(position);
        h.name.setText(row.device.name);
        h.mac.setText(row.device.mac);
        if (row.isSafe) {
            h.scheduleText.setText(h.itemView.getContext().getString(R.string.my_phone_protected));
            h.btnEdit.setVisibility(View.GONE);
            h.btnRemove.setVisibility(View.GONE);
            return;
        }
        h.btnEdit.setVisibility(View.VISIBLE);
        if (row.schedule != null) {
            String st = row.inRouter ? "Activo en el router"
                    : "Guardado: toca Editar y Guardar para aplicarlo";
            h.scheduleText.setText("Sin internet de " + row.schedule.from + " a " + row.schedule.to
                    + " (" + ScheduleManager.daysText(row.schedule.days) + ")\n" + st);
            h.btnEdit.setText(R.string.edit);
            h.btnRemove.setVisibility(View.VISIBLE);
        } else if (row.inRouter) {
            h.scheduleText.setText("Tiene un horario en el router (hecho fuera de la app)");
            h.btnEdit.setText(R.string.edit);
            h.btnRemove.setVisibility(View.VISIBLE);
        } else {
            h.scheduleText.setText("Sin horario");
            h.btnEdit.setText("Poner horario");
            h.btnRemove.setVisibility(View.GONE);
        }
        h.btnEdit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                listener.onEdit(row.device, row.schedule);
            }
        });
        h.btnRemove.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                listener.onRemove(row.device);
            }
        });
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        TextView name, mac, scheduleText;
        TextView btnEdit, btnRemove;

        Holder(View v) {
            super(v);
            name = v.findViewById(R.id.name);
            mac = v.findViewById(R.id.mac);
            scheduleText = v.findViewById(R.id.scheduleText);
            btnEdit = v.findViewById(R.id.btnEdit);
            btnRemove = v.findViewById(R.id.btnRemove);
            Anim.pressable(btnEdit, 0.94f);
            Anim.pressable(btnRemove, 0.94f);
        }
    }
}
