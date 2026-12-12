package com.example.routerapp;

/**
 * Colores de avatar por nombre, como en Telegram: cada equipo tiene su
 * color fijo según su nombre.
 */
public class AvatarColors {

    private static final int[] PALETTE = {
            0xFFFF516A, // rojo
            0xFFFFA85C, // naranja
            0xFFB18BF5, // morado
            0xFF54CB68, // verde
            0xFF28C9B7, // turquesa
            0xFF2A9EF1, // azul
            0xFFE46ACE  // rosa
    };

    public static int colorFor(String name) {
        if (name == null || name.length() == 0) return PALETTE[5];
        int h = 0;
        for (int i = 0; i < name.length(); i++) {
            h = h * 31 + name.charAt(i);
        }
        return PALETTE[Math.abs(h) % PALETTE.length];
    }
}
