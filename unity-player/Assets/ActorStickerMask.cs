using System;
using System.Collections.Generic;
using System.IO;

namespace Kivotos
{
    // Pure host-testable transaction. A layer is borrowed only when no object in a
    // loaded scene (including inactive, hidden and persistent objects) owns it.
    internal sealed class ActorStickerMask
    {
        readonly int[] previousLayers, previousLights;
        readonly int[] captureLayers, captureLights;
        public readonly int cameraMask;

        public ActorStickerMask(int occupied, int[] layers, int[] lights)
        {
            previousLayers = (int[])layers.Clone();
            previousLights = (int[])lights.Clone();
            captureLayers = new int[layers.Length];
            captureLights = (int[])lights.Clone();
            var assigned = new Dictionary<int, int>();
            for (int i = 0; i < layers.Length; i++)
            {
                int source = layers[i];
                if ((uint)source >= 32 || (occupied & (1 << source)) == 0)
                    throw new InvalidDataException("Unverified source layer");
                if (!assigned.TryGetValue(source, out int destination))
                {
                    // Prefer exact light-mask equivalence to avoid touching any Light.
                    int cost = int.MaxValue;
                    destination = -1;
                    for (int candidate = 30; candidate >= 8; candidate--)
                    {
                        if ((occupied & (1 << candidate)) != 0) continue;
                        int changes = 0;
                        foreach (int mask in lights)
                            if ((((mask >> candidate) ^ (mask >> source)) & 1) != 0) changes++;
                        if (cost <= changes) continue;
                        cost = changes;
                        destination = candidate;
                        if (cost == 0) break;
                    }
                    if (destination < 0) throw new InvalidDataException("No isolated layer");
                    int bit = 1 << destination;
                    occupied |= bit;
                    cameraMask |= bit;
                    assigned.Add(source, destination);
                    for (int j = 0; j < lights.Length; j++)
                    {
                        // Never widen an occupied bit. Keep both inclusions AND exclusions;
                        // the URP rendering layer and shadow masks themselves never change.
                        captureLights[j] = (lights[j] & (1 << source)) != 0
                            ? captureLights[j] | bit : captureLights[j] & ~bit;
                    }
                }
                captureLayers[i] = destination;
            }
        }

        public void Draw(float[] distances, Action<int, int> layer, Action<int, int> light, Action<int> render)
        {
            if (distances.Length != 32) throw new InvalidDataException("Bad culling distances");
            int lights = 0, layers = 0;
            try
            {
                while (lights < previousLights.Length)
                {
                    int i = lights++; // journal before write, even when a setter throws
                    if (captureLights[i] != previousLights[i]) light(i, captureLights[i]);
                }
                while (layers < previousLayers.Length)
                {
                    int i = layers++;
                    distances[captureLayers[i]] = distances[previousLayers[i]];
                    layer(i, captureLayers[i]);
                }
                render(cameraMask);
            }
            finally
            {
                // One failed restoration must not strand unrelated lights or leaves.
                Exception failed = null;
                while (layers > 0)
                {
                    int i = --layers;
                    try { layer(i, previousLayers[i]); }
                    catch (Exception e) { failed ??= e; }
                }
                while (lights > 0)
                {
                    int i = --lights;
                    if (captureLights[i] == previousLights[i]) continue;
                    try { light(i, previousLights[i]); }
                    catch (Exception e) { failed ??= e; }
                }
                if (failed != null) throw new InvalidOperationException("Sticker restore failed", failed);
            }
        }
    }
}
