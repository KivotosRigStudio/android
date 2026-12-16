using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEngine;
using UnityEngine.Playables;
using UnityEngine.Timeline;

namespace Kivotos
{
    public sealed partial class CutInPlayer
    {
        [Serializable]
        sealed class SourcePart
        {
            public string clip;
            public float clipStart, clipDuration, clipIn, timeScale;
        }

        [Serializable]
        sealed class PrimarySourceProof
        {
            public string origin, actor, cut, clip, sourceAnchorPath, targetAnchorPath;
            public float clipStart, clipDuration, clipIn, timeScale;
            public SourcePart[] parts;
            public bool nestedControls;
            public float[] followPosition, followRotation;
            public SourcePart[] OrderedParts() => parts is { Length: > 0 } ? parts :
                string.IsNullOrEmpty(clip) ? Array.Empty<SourcePart>() : new[] { new SourcePart
                { clip = clip, clipStart = clipStart, clipDuration = clipDuration, clipIn = clipIn, timeScale = timeScale } };
        }

        enum ActorBindOrigin { None, Native, AuthoredIndex, ExactPhysicalRootFallback, LegacyOther }
        readonly Dictionary<TrackAsset, UnityEngine.Object> frozenNativeBindings = new();
        readonly Dictionary<TrackAsset, Animator> frozenIndexedBindings = new();
        string liveDonorTrace;
        string liveReceiverTrace;
        string liveAnchorTrace;
        int liveCaptureProofBudget = 6;
        string livePreparationStage = "recipient-address";

        static bool SourceClock(double actual, float expected)
        {
            float value = (float)actual;
            return value >= 0 && expected >= 0 && Finite(value) && Finite(expected) &&
                Math.Abs((long)BitConverter.SingleToInt32Bits(value) - BitConverter.SingleToInt32Bits(expected)) <= 2;
        }

        static bool HasActorMotion(AnimationTrack track)
        {
            if (track.mutedInHierarchy) return false;
            // A recorded track can keep its infinite clip after conversion to clips.
            // Timeline plays the windows first, and binds override layers to the same Animator.
            var clips = track.GetClips().ToArray();
            if (clips.Length != 0)
                return clips.All(c => c.asset is AnimationPlayableAsset motion && motion.clip &&
                    Finite((float)c.start) && c.start >= 0 && Finite((float)c.duration) && c.duration > 0 &&
                    Finite((float)c.timeScale) && c.timeScale > 0);
            return track.infiniteClip || track.GetChildTracks().OfType<AnimationTrack>().Any(HasActorMotion);
        }

        static bool SourceOutputMatches(AnimationTrack track, SourcePart[] parts)
        {
            if (track.mutedInHierarchy || track.isSubTrack || parts.Length == 0) return false;
            var clips = track.GetClips().OrderBy(c => c.start).ToArray();
            if (clips.Length != parts.Length) return false;
            for (int i = 0; i < clips.Length; i++)
            {
                var window = clips[i];
                var part = parts[i];
                if (part == null || string.IsNullOrEmpty(part.clip) || !(part.clipDuration > 0) || !(part.timeScale > 0) ||
                    window.asset is not AnimationPlayableAsset animation || !animation.clip ||
                    !animation.clip.name.Equals(part.clip, StringComparison.Ordinal) ||
                    !SourceClock(window.start, part.clipStart) || !SourceClock(window.duration, part.clipDuration) ||
                    !SourceClock(window.clipIn, part.clipIn) || !SourceClock(window.timeScale, part.timeScale) ||
                    (i != 0 && window.start < clips[i - 1].end && !SourceClock(window.start, (float)clips[i - 1].end)))
                    return false;
            }
            return true;
        }

        static string BindingClass(UnityEngine.Object value)
        {
            if (!value) return "none";
            if (value is Animator) return "animator";
            if (value is GameObject) return "object";
            if (value is Light) return "light";
            if (value is Camera) return "camera";
            return "other";
        }

        ActorBindOrigin ObservedSourceOrigin(TrackAsset track, UnityEngine.Object current)
        {
            if (!current) return ActorBindOrigin.None;
            if (frozenNativeBindings.TryGetValue(track, out var native) && native == current)
                return ActorBindOrigin.Native;
            if (frozenIndexedBindings.TryGetValue(track, out var indexed) && indexed == current)
                return ActorBindOrigin.AuthoredIndex;
            if ((liveLinkRequested || stickerSession > 0) && current is Animator bound &&
                bound.transform == performer.transform && performer.GetComponents<Animator>().Length == 1)
                return ActorBindOrigin.ExactPhysicalRootFallback;
            return ActorBindOrigin.LegacyOther;
        }

        static bool SourceModelCandidate(Transform candidate, string[] paths, int[] needed, string[] renderers,
            out int missing, out int nativeBodies, out int linkedBones)
        {
            var nodes = paths.Select(p => UniqueRelative(candidate, p)).ToArray();
            missing = needed.Count(i => !nodes[i]);
            var expected = nodes.Where(t => t).ToHashSet();
            var required = needed.Select(i => nodes[i]).Where(t => t && t != candidate).ToHashSet();
            var linked = new HashSet<Transform>();
            nativeBodies = 0;
            bool valid = missing == 0 && expected.Count == nodes.Count(t => t);
            foreach (string path in renderers)
            {
                var node = UniqueRelative(candidate, path);
                if (!node) { valid = false; continue; }
                var components = node.GetComponents<SkinnedMeshRenderer>();
                if (components.Length != 1 || !components[0].sharedMesh) { valid = false; continue; }
                var body = components[0];
                var palette = body.bones;
                if (palette.Length < 1 || palette.Length != body.sharedMesh.bindposes.Length ||
                    palette.Any(b => !b || !Contains(candidate, b) || !expected.Contains(b)) ||
                    (body.rootBone && (!Contains(candidate, body.rootBone) || !expected.Contains(body.rootBone))))
                { valid = false; continue; }
                nativeBodies++;
                foreach (var bone in palette)
                    if (required.Contains(bone)) linked.Add(bone);
            }
            linkedBones = linked.Count;
            return valid && nativeBodies == renderers.Length && required.Count > 0 &&
                linkedBones >= Math.Min(4, required.Count);
        }

        IEnumerable<Transform> NestedActorRoots(string actorKey)
        {
            var graph = director.playableGraph;
            if (!graph.IsValid()) throw new InvalidDataException("原演出图尚未就绪");
            var instances = new HashSet<GameObject>();
            var children = new HashSet<PlayableDirector>();
            var visited = new HashSet<Playable>();
            var pending = new Stack<Playable>();
            for (int i = 0; i < graph.GetRootPlayableCount(); i++) pending.Push(graph.GetRootPlayable(i));
            while (pending.Count > 0)
            {
                var node = pending.Pop();
                if (!node.IsValid() || !visited.Add(node)) continue;
                if (node.GetPlayableType() == typeof(PrefabControlPlayable))
                    instances.Add(((ScriptPlayable<PrefabControlPlayable>)node).GetBehaviour().prefabInstance);
                if (node.GetPlayableType() == typeof(DirectorControlPlayable))
                    children.Add(((ScriptPlayable<DirectorControlPlayable>)node).GetBehaviour().director);
                for (int i = 0; i < node.GetInputCount(); i++) pending.Push(node.GetInput(i));
            }
            foreach (var child in children)
            {
                if (!child || !instances.Any(go => go && Contains(go.transform, child.transform)) ||
                    !Contains(performer.transform, child.transform) || child.playableAsset is not TimelineAsset inner) continue;
                foreach (var track in inner.GetOutputTracks().OfType<AnimationTrack>())
                {
                    if (track.mutedInHierarchy || track.isSubTrack ||
                        !track.GetClips().Any(c => c.asset is AnimationPlayableAsset a && a.clip &&
                            a.clip.name.StartsWith(actorKey + "_Exs_Cutin", StringComparison.OrdinalIgnoreCase))) continue;
                    if (child.GetGenericBinding(track) is not Animator bound || !bound ||
                        !Contains(child.transform, bound.transform))
                        throw new InvalidDataException("子镜头缺少主演员绑定 · " + inner.name);
                    yield return bound.transform;
                }
            }
        }

        static Transform[] RequireShotCoverage(IEnumerable<Transform> candidates, Func<Transform, bool> compatible)
        {
            var actors = candidates.Distinct().ToArray();
            if (actors.Length == 0) throw new InvalidDataException("子时间轴未绑定原演员身体");
            foreach (var actor in actors)
                if (!actor || !compatible(actor))
                    throw new InvalidDataException("部分子镜头的主演员骨架不匹配，无法完整换人 · " +
                        (actor ? actor.name : "空绑定"));
            return actors;
        }

        Transform ProveLiveSource(TimelineAsset timeline, PrimarySourceProof proof, string actorKey, string cutKey,
            string mountPath, string[] paths, int[] needed, string[] renderers, List<Transform> shots = null)
        {
            var parts = proof?.OrderedParts() ?? Array.Empty<SourcePart>();
            bool pinned = parts.Length > 0;
            if ((proof != null && (string.IsNullOrWhiteSpace(proof.origin) || proof.actor != actorKey || proof.cut != cutKey)) ||
                parts.Length > 128 ||
                renderers == null || renderers.Length == 0 || renderers.Length > 128 ||
                renderers.Any(string.IsNullOrEmpty) || renderers.Distinct(StringComparer.Ordinal).Count() != renderers.Length ||
                renderers.Any(p => !paths.Contains(p)))
                throw new InvalidDataException("本机原演员没有精确的动作和身体证据");
            // A top-level camera Animator can have an indexed binding too. The selected
            // child director owns the body even when that camera has an animation clip.
            if (proof?.nestedControls == true && !pinned && string.IsNullOrEmpty(mountPath))
            {
                var actors = RequireShotCoverage(NestedActorRoots(actorKey),
                    t => SourceModelCandidate(t, paths, needed, renderers, out _, out _, out _));
                shots?.AddRange(actors.Skip(1));
                return actors[0];
            }
            var outputs = timeline.GetOutputTracks().ToArray();
            var trace = new List<string>();
            var matching = new List<(AnimationTrack track, ActorBindOrigin origin, Animator bound)>();
            var observedTop = new List<(AnimationTrack track, ActorBindOrigin origin, Animator bound)>();
            for (int i = 0; i < outputs.Length; i++)
            {
                if (outputs[i] is not AnimationTrack track) continue;
                var observed = director.GetGenericBinding(track);
                var origin = ObservedSourceOrigin(track, observed);
                bool signature = pinned ? SourceOutputMatches(track, parts) :
                    !track.isSubTrack && HasActorMotion(track) &&
                    (origin is ActorBindOrigin.Native or ActorBindOrigin.AuthoredIndex or ActorBindOrigin.ExactPhysicalRootFallback);
                frozenNativeBindings.TryGetValue(track, out var native);
                if (trace.Count < 32)
                    trace.Add($"{i}:{(signature ? "match" : "skip")}:{(track.isSubTrack ? "child" : "top")}:" +
                        $"{(track.mutedInHierarchy ? "muted" : "on")}:" +
                        $"{BindingClass(native)}>" +
                        $"{(frozenIndexedBindings.ContainsKey(track) ? "index" : "-")}>" +
                        $"{BindingClass(observed)}:{origin}");
                if (signature) matching.Add((track, origin, observed as Animator));
                if (!track.mutedInHierarchy && !track.isSubTrack && observed is Animator candidate)
                    observedTop.Add((track, origin, candidate));
            }
            liveDonorTrace = $"outputs={outputs.Length};pinned={(pinned ? 1 : 0)};signature={matching.Count};bind=[{string.Join(",", trace)}]";
            // A prop may repeat the actor's clip. Resolve bound copies by their actual skin and bones.
            bool selectorRejects = matching.Count == 0 || pinned && matching.Count > 1 && matching.Any(m => !m.bound);
            var explicitMount = string.IsNullOrEmpty(mountPath) ? null : UniqueRelative(performer.transform, mountPath);
            if (!string.IsNullOrEmpty(mountPath) && !explicitMount)
                throw new InvalidDataException("已证原演员挂点无法解析");
            var roots = new HashSet<Transform>();
            var geometry = new List<string>();
            var considered = new HashSet<Animator>();
            int budget = 512;
            // Inspection alone never promotes an unmatched/unproven output. Continue downstream
            // physical measurements so one scoped QA run can diagnose the actual next gate as well.
            var audit = selectorRejects ? observedTop : matching;
            foreach (var match in audit)
            {
                bool authorizes = !selectorRejects && match.origin is not (ActorBindOrigin.None or ActorBindOrigin.LegacyOther);
                if (!match.bound || !Contains(performer.transform, match.bound.transform) || !considered.Add(match.bound))
                    continue;
                var owner = match.bound.transform;
                if (owner.childCount > 256) throw new InvalidDataException("原演员挂点候选过多");
                for (int i = -1; i < owner.childCount; i++)
                {
                    var candidate = i < 0 ? owner : owner.GetChild(i);
                    if (explicitMount && candidate != explicitMount) continue;
                    if (--budget < 0) throw new InvalidDataException("原演员层级超过可验证范围");
                    bool valid = SourceModelCandidate(candidate, paths, needed, renderers, out int miss, out int bodies, out int links);
                    if (geometry.Count < 32 || valid)
                        geometry.Add($"{considered.Count}.{i}:{(authorizes ? "auth" : "audit")}:" +
                            $"{miss}/{needed.Length}:{bodies}/{renderers.Length}:{links}");
                    if (valid && authorizes) roots.Add(candidate);
                }
            }
            liveDonorTrace += $";boundActors={considered.Count};roots={roots.Count};geometry=[{string.Join(",", geometry.Take(40))}]";
            if (selectorRejects)
                throw new InvalidDataException(matching.Count == 0 ? "找不到原角色的动作轨道" : "多条轨道使用了相同的角色动作");
            if (roots.Count != 1)
                throw new InvalidDataException(roots.Count == 0 ? "原动作没有绑定到角色骨架" : "多个模型匹配同一套角色骨架");
            return roots.Single();
        }

        static bool SkinOwnsAnchor(Renderer[] bodies, Transform anchor) => anchor &&
            bodies.OfType<SkinnedMeshRenderer>().Any(s => s.bones.Any(b => b && Contains(anchor, b)));

        static bool FiniteVector(Vector3 value) => Finite(value.x) && Finite(value.y) && Finite(value.z);

        // Apply one residual horizontally/vertically in the actual original affine parent frame.
        // Authored nonuniform scale and rotation may not be decomposed into guessed position/axis math.
        static (float before, float after) AlignNativeAnchor(Transform visualRoot, Transform native, Transform receiver)
        {
            if (!visualRoot || !native || !receiver || !Contains(visualRoot, receiver))
                throw new InvalidDataException("原角色受证根挂点未就绪");
            var target = native.position;
            var old = target - receiver.position;
            if (!FiniteVector(target) || !FiniteVector(old))
                throw new InvalidDataException("原角色世界挂点包含不可用数值");
            var parent = visualRoot.parent;
            if (parent && (!Finite(parent.localToWorldMatrix.determinant) ||
                Math.Abs(parent.localToWorldMatrix.determinant) < 1e-10f))
                throw new InvalidDataException("原角色外层父变换不可逆");
            var correction = parent ? parent.worldToLocalMatrix.MultiplyVector(old) : old;
            if (!FiniteVector(correction)) throw new InvalidDataException("原角色世界挂点无法换算");
            visualRoot.localPosition += correction;
            var remaining = target - receiver.position;
            if (!FiniteVector(remaining) || remaining.magnitude > .00002f * (1 + target.magnitude))
                throw new InvalidDataException("原角色世界挂点未精确对齐");
            return (old.magnitude, remaining.magnitude);
        }

        void FinishLivePreflight(string outcome)
        {
            // One small record, no paths, character/branch names, PPtr contents or resource bytes.
            // Only the local Studio process emits this and only for attempted linked playback.
            if (!liveLinkRequested) return;
            Debug.Log($"KIVOTOS_LIVE_NATIVE_PROOF_V3 status={outcome} stage={livePreparationStage};" +
                (liveDonorTrace ?? "donor=not-examined") + ";" + (liveReceiverTrace ?? "receiver=not-examined") +
                ";" + (liveAnchorTrace ?? "world-anchor=not-proved"));
        }
    }
}
