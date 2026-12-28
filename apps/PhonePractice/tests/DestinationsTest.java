package org.jesusos.phonepractice;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

public final class DestinationsTest {
    public static void main(String[] args) {
        Random random = new Random(1);
        Set<Integer> rows = new HashSet<>();
        Set<String> orders = new HashSet<>();
        for (int i = 0; i < 2_000; i++) {
            String target = Integer.toString(10_000 + random.nextInt(90_000));
            Destinations list = new Destinations(target, random);
            checkList(list);
            int row = list.codes.indexOf(target);
            require(row >= Destinations.FIRST_TARGET_ROW);
            rows.add(row);
            orders.add(list.names.toString());
            boolean decoy = false;
            for (String code : list.codes.subList(0, Destinations.FIRST_TARGET_ROW)) {
                decoy |= code.startsWith(target.substring(0, 4));
            }
            require(decoy);
            checkList(new Destinations(null, random));
        }
        require(rows.size() == 20 - Destinations.FIRST_TARGET_ROW);
        require(orders.size() > 1_990);
        for (String bad : new String[] {"", "1234", "012345", "01234", "12a45", "123456"}) {
            try {
                new Destinations(bad, random);
            } catch (IllegalArgumentException expected) {
                continue;
            }
            throw new AssertionError();
        }
        System.out.println("Destination list checks passed");
    }

    private static void checkList(Destinations list) {
        require(list.names.size() == 20 && new HashSet<>(list.names).size() == 20);
        require(list.codes.size() == 20 && new HashSet<>(list.codes).size() == 20);
        for (String code : list.codes) require(Destinations.isCode(code));
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
