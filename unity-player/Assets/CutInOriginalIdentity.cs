using System;
using System.Collections.Generic;
using System.IO;

namespace Kivotos
{
    // File ownership comes from the installed Addressables catalog. Paths
    // from unrelated dependencies cannot win based on traversal order.
    internal sealed class CutInOriginalIdentity<TBundle> where TBundle : class
    {
        readonly string actorOwner, timelineOwner, actorSuffix, timelineAddress;
        TBundle actor, timeline;
        string actorPath, timelinePath;
        int actors, timelines;

        internal CutInOriginalIdentity(string key, string selectedTimeline, string actorOwner, string timelineOwner)
        {
            if (string.IsNullOrWhiteSpace(key) || key.Contains('/') || key.Contains('\\') ||
                key == "." || key == ".." || string.IsNullOrWhiteSpace(actorOwner) || string.IsNullOrWhiteSpace(timelineOwner) ||
                (timelineAddress = Address(selectedTimeline)) == null ||
                !timelineAddress.EndsWith(".playable", StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException("缺少本机原角色或时间轴的准确地址。");
            actorSuffix = key + "/" + key + ".prefab";
            this.actorOwner = actorOwner;
            this.timelineOwner = timelineOwner;
        }

        static string Address(string path)
        {
            if (string.IsNullOrWhiteSpace(path) || path.Contains('\\')) return null;
            if (path[0] == '/') path = path.Substring(1);
            foreach (var part in path.Split('/'))
                if (part.Length == 0 || part == "." || part == "..") return null;
            return path;
        }

        internal void Offer(string owner, TBundle bundle, string rawPath)
        {
            // Full paths are the catalog/reader's actual IDs (Android files
            // are case-sensitive), unlike Unity's normalized asset addresses.
            bool inActor = StringComparer.Ordinal.Equals(owner, actorOwner);
            bool inTimeline = StringComparer.Ordinal.Equals(owner, timelineOwner);
            if (bundle == null || (!inActor && !inTimeline)) return;
            string path = Address(rawPath);
            if (path == null) return;
            if (inActor && (StringComparer.OrdinalIgnoreCase.Equals(actorSuffix, path) ||
                path.EndsWith("/" + actorSuffix, StringComparison.OrdinalIgnoreCase)))
            {
                if (++actors == 1) { actor = bundle; actorPath = rawPath; }
            }
            if (inTimeline && StringComparer.OrdinalIgnoreCase.Equals(path, timelineAddress))
            {
                if (++timelines == 1) { timeline = bundle; timelinePath = rawPath; }
            }
        }

        internal (TBundle actor, string actorPath, TBundle timeline, string timelinePath) Resolve()
        {
            if (actors != 1 || timelines != 1)
                throw new InvalidDataException("找不到唯一的本机原角色预制体或原 EX 时间轴。");
            return (actor, actorPath, timeline, timelinePath);
        }

        // Native callers compare actual Unity assets, not a label or a number
        // masquerading as the serialized CAB/path ID (not exposed at runtime).
        internal static TDirector SelectDirector<TDirector>(IEnumerable<TDirector> directors,
            Func<TDirector, bool> sameNativeAsset, Func<TDirector, string> name) where TDirector : class
        {
            int exactCount = 0, rootCount = 0;
            TDirector exact = null, root = null;
            foreach (var d in directors)
            {
                if (d == null) continue;
                if (sameNativeAsset(d)) { exact = d; exactCount++; }
                if ("Ex_Root".Equals(name(d)?.Trim(), StringComparison.OrdinalIgnoreCase)) { root = d; rootCount++; }
            }
            if (exactCount == 1) return exact;
            if (exactCount == 0 && rootCount == 1) return root; // the established EX host for a separately named cut
            throw new InvalidDataException("找不到唯一的原 EX 导演节点。");
        }
    }
}
