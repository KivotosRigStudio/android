package io.github.kivotos.studio;

/** Standalone cut-ins use Unity. A skill sequence shares one editable stage clock. */
final class UnityExRoute {
    enum Mode { ORIGINAL, WORKBENCH, PLAYER_MISSING, ORIGIN_ENTRY_MISSING, EMPTY }

    static Mode resolve(boolean cut, boolean battle, boolean playerPresent, boolean originEntryPresent) {
        if (battle) return Mode.WORKBENCH;
        if (!cut) return Mode.EMPTY;
        if (!playerPresent) return Mode.PLAYER_MISSING;
        if (!originEntryPresent) return Mode.ORIGIN_ENTRY_MISSING;
        return Mode.ORIGINAL;
    }

    static boolean isRecastCut(String id) {
        return id.startsWith("ex/");
    }

    private UnityExRoute() {}
}
