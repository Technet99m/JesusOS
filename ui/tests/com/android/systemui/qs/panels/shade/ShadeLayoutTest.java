/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.qs.panels.shade;

import com.android.systemui.qs.panels.shade.ShadeLayout.Item;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Tiles and sliders never overlap, never get lost, and gaps stay where the user left them. */
public final class ShadeLayoutTest {
    private static final List<String> TILES = List.of("wifi", "cell", "bt", "dnd", "flashlight",
            "rotation", "airplane", "battery", "dark", "custom(org.a b/.Tile)");

    public static void main(String[] args) {
        ShadeLayout start = ShadeLayout.createDefault(TILES);
        same(start, "wifi", 0, 0);
        same(start, "cell", 2, 0);
        same(start, "bt", 0, 1);
        same(start, "dnd", 2, 1);
        same(start, "rotation", 0, 2);
        same(start, ShadeLayout.BRIGHTNESS, 4, 0);
        check(start.tiles().equals(TILES), "default order");
        check(start.equals(ShadeLayout.parse(start.toString())), "saved and read back");

        // A gap stays, also when a tile is removed or a new one arrives
        ShadeLayout gap = start.move("flashlight", 3, 4);
        check(gap.at(3, 1) == null, "moving leaves a gap");
        check(gap.remove("dnd").at(2, 1) == null, "removing leaves a gap");
        List<String> more = new ArrayList<>(TILES);
        more.add("hotspot");
        ShadeLayout grown = gap.withTiles(more);
        check(grown.at(3, 1) == null, "new tiles do not fill gaps");
        same(grown, "hotspot", 0, 5);
        check(gap.withTiles(List.of("wifi")).items().size() == 3, "gone tiles go");

        // Swapping, and a wide tile that pushes two small ones away
        ShadeLayout swapped = start.move("dnd", 0, 2);
        same(swapped, "dnd", 0, 2);
        same(swapped, "rotation", 2, 1);
        ShadeLayout pushed = start.move("wifi", 2, 1);
        same(pushed, "wifi", 2, 1);
        valid(pushed, TILES.size());

        // Sliders move and change length, within limits
        same(start.move(ShadeLayout.VOLUME, 0, 0), ShadeLayout.VOLUME, 0, 0);
        check(start.resize(ShadeLayout.VOLUME, 99).get(ShadeLayout.VOLUME).height()
                == ShadeLayout.MAX_SLIDER, "longest slider");
        check(start.resize(ShadeLayout.VOLUME, 0).get(ShadeLayout.VOLUME).height()
                == ShadeLayout.MIN_SLIDER, "shortest slider");
        check(start.remove(ShadeLayout.VOLUME).equals(start), "sliders stay");

        check(ShadeLayout.parse(null) == null && ShadeLayout.parse("nonsense") == null, "no layout");
        check(ShadeLayout.parse("0 0 1 dnd\n0 0 1 bt\n9 0 1 dark\nx 0 1 cell").items().size() == 1,
                "broken lines are skipped");

        Random random = new Random(1);
        ShadeLayout layout = start;
        for (int i = 0; i < 20_000; i++) {
            List<Item> items = layout.items();
            String id = items.get(random.nextInt(items.size())).id();
            layout = switch (random.nextInt(4)) {
                case 0 -> layout.resize(ShadeLayout.BRIGHTNESS, random.nextInt(9));
                case 1 -> layout.remove(id).add(id, random.nextInt(7), random.nextInt(8));
                default -> layout.move(id, random.nextInt(8) - 1, random.nextInt(9) - 1);
            };
            valid(layout, TILES.size());
            check(layout.equals(ShadeLayout.parse(layout.toString())), "round trip " + i);
        }
        System.out.println("shade layout: ok");
    }

    private static void valid(ShadeLayout layout, int tiles) {
        List<Item> items = layout.items();
        check(items.size() == tiles + 2, "nothing lost");
        for (Item a : items) {
            check(a.column() >= 0 && a.column() + a.width() <= ShadeLayout.COLUMNS, "inside");
            for (Item b : items) check(a == b || !a.overlaps(b), a + " covers " + b);
        }
    }

    private static void same(ShadeLayout layout, String id, int column, int row) {
        Item i = layout.get(id);
        check(i != null && i.column() == column && i.row() == row, id + " is at " + i);
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
