package com.example.routerapp;

import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;

/** Actualiza listas con animaciones de inserción/movimiento en vez de recargarlas enteras. */
public final class ListDiff {
    private ListDiff() {}

    public interface Item {
        String id();

        String key();
    }

    public static <T extends Item> void dispatch(RecyclerView.Adapter<?> adapter,
                                                 final List<T> prev, final List<T> next) {
        if (prev.isEmpty() || next.isEmpty()) {
            adapter.notifyDataSetChanged();
            return;
        }
        DiffUtil.DiffResult r = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return prev.size();
            }

            @Override
            public int getNewListSize() {
                return next.size();
            }

            @Override
            public boolean areItemsTheSame(int o, int n) {
                return prev.get(o).id().equals(next.get(n).id());
            }

            @Override
            public boolean areContentsTheSame(int o, int n) {
                return prev.get(o).key().equals(next.get(n).key());
            }
        });
        r.dispatchUpdatesTo(adapter);
    }
}
