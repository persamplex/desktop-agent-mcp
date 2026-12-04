package io.persamplex.agent;

final class OverlayPosition {
    private OverlayPosition() {}

    static int origin(int anchor, int idleSize, int windowSize, int availableSize) {
        int base = clamp(anchor, availableSize - idleSize);
        return clamp(base + (idleSize - windowSize) / 2, availableSize - windowSize);
    }

    private static int clamp(int value, int max) {
        return Math.max(0, Math.min(value, max));
    }
}
