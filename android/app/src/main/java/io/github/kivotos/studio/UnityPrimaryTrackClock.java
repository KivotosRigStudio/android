package io.github.kivotos.studio;

/** Narrow locator qualification. Its clock is from decoded, authored parts,
 * not from clip display labels or a guessed camera. */
final class UnityPrimaryTrackClock {
    static boolean ownsBody(int knownPositiveJoints,int territories) {
        // Head and core, at least one arm and at least one leg.
        return knownPositiveJoints>=12 && (territories&3)==3 &&
            (territories&12)!=0 && (territories&48)!=0;
    }
    static boolean orderedParts(double[][] layout) {
        if(layout==null || layout.length<1 || layout.length>64)return false;
        double end=Double.NEGATIVE_INFINITY;
        for(double[] current:layout) {
            if(current==null || current.length!=4)return false;
            double start=current[0],duration=current[1],in=current[2],scale=current[3];
            if(!Double.isFinite(start) || !Double.isFinite(duration) ||
                !Double.isFinite(in) || !Double.isFinite(scale) ||
                start<0 || duration<=0 || in<0 || scale<=0 || duration>10000 || start>10000)return false;
            // Unity serialized durations and starts were rounded separately.
            // Keep the representational ULP, not a frame-sized overlap.
            double tolerance=2.0*Math.max(Math.ulp((float)start),Math.ulp((float)end));
            if(end!=Double.NEGATIVE_INFINITY && start+tolerance<end)return false;
            end=start+duration;
        }
        return true;
    }
    private UnityPrimaryTrackClock() {}
}
