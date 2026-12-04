package com.ghost.publishing.util;

import java.util.List;

public record Page<T>(List<T> items, long total, int page, int size) {
    public int pages() {
        return (int) Math.max(1, (total + size - 1) / size);
    }
}
