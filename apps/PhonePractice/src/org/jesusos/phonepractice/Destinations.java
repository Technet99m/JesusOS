package org.jesusos.phonepractice;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** A new list of made-up places, each with its own five-digit code. */
final class Destinations {
    /** A seeded target is never above this row, so it starts offscreen on a phone. */
    static final int FIRST_TARGET_ROW = 14;

    private static final String[] NAMES = {
        "Cedar Room", "Harbor Parcel", "Juniper Desk", "Lantern Locker", "Maple Studio",
        "North Gate", "Orchard Bay", "Pebble Lounge", "Quartz Office", "River Shelf",
        "Saffron Hall", "Tidal Parcel", "Umber Locker", "Velvet Room", "Willow Dock",
        "Yarrow Desk", "Amber Garage", "Birch Library", "Copper Kiosk", "Dune Workshop"
    };

    final ArrayList<String> names = new ArrayList<>(List.of(NAMES));
    final ArrayList<String> codes = new ArrayList<>();

    /** Without a target, every code is random. */
    Destinations(String target, Random random) {
        Collections.shuffle(names, random);
        Set<String> unique = new LinkedHashSet<>();
        if (target != null) {
            if (!isCode(target)) throw new IllegalArgumentException();
            // A decoy that differs only in the last digit. Matching part of a code is not enough.
            int last = target.charAt(4) - '0';
            unique.add(target.substring(0, 4) + (last + 1 + random.nextInt(9)) % 10);
        }
        while (unique.size() < NAMES.length - (target == null ? 0 : 1)) {
            String code = Integer.toString(10_000 + random.nextInt(90_000));
            if (!code.equals(target)) unique.add(code);
        }
        codes.addAll(unique);
        if (target == null) {
            Collections.shuffle(codes, random);
            return;
        }
        // The decoy stays above the target wherever the target lands.
        Collections.shuffle(codes.subList(1, codes.size()), random);
        Collections.swap(codes, 0, random.nextInt(FIRST_TARGET_ROW));
        codes.add(FIRST_TARGET_ROW + random.nextInt(NAMES.length - FIRST_TARGET_ROW), target);
    }

    static boolean isCode(String value) {
        return value != null && value.matches("[1-9][0-9]{4}");
    }
}
