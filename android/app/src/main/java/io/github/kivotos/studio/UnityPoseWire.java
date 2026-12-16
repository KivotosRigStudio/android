package io.github.kivotos.studio;

/** Exact layout exchanged once per finalized Unity sample. A completely
 * absent row is distinguishable from an invalid partly decoded transform. */
final class UnityPoseWire {
    static final int STRIDE = 10;
    static final int MAX_NODES = 4096;

    static boolean valid(float[] values, int count, int[] required) {
        if (count < 1 || count > MAX_NODES || values == null || values.length != count * STRIDE ||
            required == null || required.length == 0 || required.length > count) return false;
        boolean[] must = new boolean[count];
        for (int i : required) {
            if (i < 0 || i >= count || must[i]) return false;
            must[i] = true;
        }
        for (int node=0; node<count; node++) {
            int start=node*STRIDE;
            boolean anyMissing=false, allMissing=true;
            for (int i=0;i<STRIDE;i++) {
                float value=values[start+i];
                if (Float.isInfinite(value)) return false;
                anyMissing |= Float.isNaN(value);
                allMissing &= Float.isNaN(value);
            }
            if (allMissing) {
                if (must[node]) return false;
                continue;
            }
            if (anyMissing) return false;
            double norm=0;
            for (int j=3;j<=6;j++) {
                double q=values[start+j];
                norm+=q*q;
            }
            if (norm<.98 || norm>1.02) return false;
        }
        return true;
    }

    private UnityPoseWire() {}
}
