package at.esoren.vystormantixray;

import java.util.List;

record MenuPage<T>(List<T> items, int index, int count) {
    static <T> MenuPage<T> of(List<T> items, int size, int requested) {
        int count = Math.max(1, Math.ceilDiv(items.size(), size));
        int index = Math.clamp(requested, 0, count - 1);
        int start = index * size;
        return new MenuPage<>(items.subList(start, Math.min(start + size, items.size())), index, count);
    }

    String label() { return (index + 1) + " / " + count; }
}
