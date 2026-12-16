using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEngine;
using UnityEngine.Playables;
using UnityEngine.Timeline;

namespace Kivotos
{
    // The donor is the live scene. The replacement is only a visual rig built from proven actor-owned
    // renderer leaves, not an instantiated performer prefab with its own directors, props and effects.
    public sealed partial class CutInPlayer
    {
        sealed class LiveRenderLane
        {
            public Renderer[] source, visual;
            public bool[] sourceOriginallyForced, visualOriginallyEnabled;
            public bool[] shown;
            public int[][] visibilitySources;
            public LiveHaloPose haloPose;

            public bool Active(int i) => source[i] && !sourceOriginallyForced[i] &&
                source[i].enabled && source[i].gameObject.activeInHierarchy;

            public void Present(Func<Renderer, bool> usesEyeProxy)
            {
                haloPose?.Present();
                for (int i = 0; i < visual.Length; i++)
                {
                    bool visible = false;
                    foreach (int slot in visibilitySources[i])
                        if (Active(slot)) { visible = true; break; }
                    shown[i] = visible && visualOriginallyEnabled[i];
                    visual[i].forceRenderingOff = !shown[i] || usesEyeProxy(visual[i]);
                }
                foreach (var item in source)
                    if (item) item.forceRenderingOff = true;
            }

            public void Restore()
            {
                for (int i = 0; i < source.Length; i++)
                    if (source[i]) source[i].forceRenderingOff = sourceOriginallyForced[i];
                if (shown != null) Array.Clear(shown, 0, shown.Length);
                foreach (var item in visual)
                    if (item) item.forceRenderingOff = true;
                haloPose?.Restore();
            }
        }

        // Vertex-weight region masks originate in physicalBody(), not in
        // names or hierarchy guesses. Separate partial skins; alternate copies
        // of the same region can legitimately swap visibility during a cut.
        static int[][] VisibilitySources(int sourceCount, int targetCount, int[] from = null, int[] to = null)
        {
            var all = Enumerable.Range(0, sourceCount).ToArray();
            if (from == null && to == null) return Enumerable.Repeat(all, targetCount).ToArray();
            if (from?.Length != sourceCount || to?.Length != targetCount ||
                from.Any(mask => mask <= 0 || mask > 31) || to.Any(mask => mask <= 0 || mask > 31))
                throw new InvalidDataException("换演身体部位与蒙皮表不一致");
            return to.Select(mask =>
            {
                var same = all.Where(i => from[i] == mask).ToArray();
                if (same.Length != 0) return same;
                var covering = all.Where(i => (from[i] & mask) == mask).ToArray();
                if (covering.Length != 0) return covering;
                // A fused receiver cannot hide geometry within one renderer.
                // It may only be driven by a region that actually contributes.
                return all.Where(i => (from[i] & mask) != 0).ToArray();
            }).ToArray();
        }

        // Unity has already evaluated the final graph, including overridden
        // blend curves. Transfer exact named channels in native percent units
        // after body retargeting; no extra frame packet or mesh-index guessing.
        sealed class LiveMorph
        {
            public SkinnedMeshRenderer target;
            public int channel;
            public (int slot, int index)[] candidates;
            public void Present(LiveRenderLane lane)
            {
                int selected = -1;
                for (int i = 0; i < candidates.Length; i++)
                {
                    if (!lane.Active(candidates[i].slot)) continue;
                    if (selected != -1) return; // ambiguous, retain retargeted A value
                    selected = i;
                }
                if (selected < 0) return;
                var (slot, index) = candidates[selected];
                var donor = (SkinnedMeshRenderer)lane.source[slot];
                var value = donor.GetBlendShapeWeight(index);
                if (Finite(value)) target.SetBlendShapeWeight(channel, value);
            }
        }

        static LiveMorph[] MatchLiveMorphs(LiveRenderLane lane)
        {
            var mapped = new List<LiveMorph>();
            for (int visual = 0; visual < lane.visual.Length; visual++)
            {
                if (lane.visual[visual] is not SkinnedMeshRenderer target || !target.sharedMesh) continue;
                var mesh = target.sharedMesh;
                for (int i = 0; i < mesh.blendShapeCount; i++)
                {
                    string name = mesh.GetBlendShapeName(i);
                    if (string.IsNullOrEmpty(name)) continue;
                    var hits = new List<(int, int)>();
                    foreach (int slot in lane.visibilitySources[visual])
                    {
                        if (lane.source[slot] is not SkinnedMeshRenderer source || !source.sharedMesh) continue;
                        int index = source.sharedMesh.GetBlendShapeIndex(name);
                        if (index >= 0 && source.sharedMesh.GetBlendShapeName(index) == name) hits.Add((slot, index));
                    }
                    if (hits.Count > 0) mapped.Add(new LiveMorph { target = target, channel = i, candidates = hits.ToArray() });
                }
            }
            return mapped.ToArray();
        }

        sealed class LiveCast
        {
            public bool nestedSource;
            public LiveCast nextShot;
            public Transform followRoot, followHead;
            public HaloBinding follow;
            public GameObject root;
            public Transform[] readBones, writeBones;
            public Transform sourceAnchor, receiverAnchor;
            public LiveHaloPose personalHaloPose;
            public string haloNotice;
            public float[] readPose;
            public int[] needed;
            public int poseSize;
            public LiveMorph[] liveMorphs = Array.Empty<LiveMorph>();
            public LiveRenderLane[] lanes;
            public (SkinnedMeshRenderer mesh, int offset, int count)[] morphs;
            public IEnumerable<Renderer> Visuals
            {
                get
                {
                    for (var shot = this; shot != null; shot = shot.nextShot)
                        foreach (var lane in shot.lanes)
                            foreach (var item in lane.visual) yield return item;
                }
            }
        }

        bool liveLinkRequested;
        LiveCast liveCast;
        string liveFailure;

        static Transform UniqueRelative(Transform root, string path)
        {
            if (!root || path == null) return null;
            if (path.Length == 0) return root;
            foreach (var part in path.Split('/'))
            {
                if (part.Length == 0 || part is "." or "..") return null;
                Transform next = null;
                for (int i = 0; i < root.childCount; i++)
                {
                    var child = root.GetChild(i);
                    if (!string.Equals(child.name, part, StringComparison.Ordinal)) continue;
                    if (next) return null; // Transform.Find would silently choose one.
                    next = child;
                }
                if (!next) return null;
                root = next;
            }
            return root;
        }

        // ActorReader normalizes a serialized follower to its verified head. Only the one explicitly
        // proved HaloRoot is allowed to use this path translation; do not search by leaf name.
        static Transform FollowRelative(Transform root, string path, string headPath)
        {
            var direct = UniqueRelative(root, path);
            if (direct || string.IsNullOrEmpty(path) || string.IsNullOrEmpty(headPath)) return direct;
            string prefix = headPath + "/HaloRoot";
            if (path != prefix && !path.StartsWith(prefix + "/", StringComparison.Ordinal)) return null;
            return UniqueRelative(root, "HaloRoot" + path.Substring(prefix.Length));
        }

        static Renderer MeshAt(Transform node)
        {
            if (!node) return null;
            var meshes = node.GetComponents<Renderer>().Where(r =>
                r is SkinnedMeshRenderer skin && skin.sharedMesh ||
                r is MeshRenderer && node.TryGetComponent<MeshFilter>(out var filter) && filter.sharedMesh).ToArray();
            if (meshes.Length > 1) throw new InvalidDataException("演员挂点存在多个网格组件");
            return meshes.FirstOrDefault();
        }

        static bool Contains(Transform root, Transform node) => node && (node == root || node.IsChildOf(root));

        static Renderer[] ReadOwnedRenderers(string[] paths, Func<string, Transform> find)
        {
            if (paths == null || paths.Length == 0) return Array.Empty<Renderer>();
            if (paths.Length > 128 || paths.Any(string.IsNullOrEmpty) ||
                paths.Distinct(StringComparer.Ordinal).Count() != paths.Length)
                throw new InvalidDataException("角色演出网格路径无唯一身份");
            var found = paths.Select(p => MeshAt(find(p))).ToArray();
            if (found.Any(r => !r) || found.Distinct().Count() != found.Length)
                throw new InvalidDataException("角色演出网格没有命中唯一原生组件");
            return found;
        }

        static bool NativeDefaultVisible(Renderer renderer, Transform root)
        {
            if (!renderer.enabled || renderer.forceRenderingOff) return false;
            for (var node = renderer.transform; node && node != root; node = node.parent)
                if (!node.gameObject.activeSelf) return false;
            return true;
        }

        // Capture the original shader/material/mesh and renderer settings, but never clone the source
        // component's game object (which could carry arbitrary scene behaviours).
        static Renderer CopyVisual(Renderer original, GameObject node, Func<Transform, Transform> clone)
        {
            Renderer result;
            if (original is SkinnedMeshRenderer from)
            {
                var to = node.AddComponent<SkinnedMeshRenderer>();
                to.sharedMesh = from.sharedMesh;
                to.rootBone = from.rootBone ? clone(from.rootBone) : null;
                var bones = from.bones;
                if (bones.Any(b => !b)) throw new InvalidDataException("换入演员的蒙皮骨列表包含空路径");
                to.bones = bones.Select(clone).ToArray();
                to.quality = from.quality;
                to.updateWhenOffscreen = from.updateWhenOffscreen;
                to.skinnedMotionVectors = from.skinnedMotionVectors;
                to.localBounds = from.localBounds;
                for (int i = 0; i < from.sharedMesh.blendShapeCount; i++)
                    to.SetBlendShapeWeight(i, from.GetBlendShapeWeight(i));
                result = to;
            }
            else if (original is MeshRenderer rigid)
            {
                node.AddComponent<MeshFilter>().sharedMesh = rigid.GetComponent<MeshFilter>().sharedMesh;
                var to = node.AddComponent<MeshRenderer>();
                to.additionalVertexStreams = rigid.additionalVertexStreams;
                result = to;
            }
            else throw new InvalidDataException("换入演员组件不是可验证的身体网格");
            result.sharedMaterials = original.sharedMaterials;
            result.shadowCastingMode = original.shadowCastingMode;
            result.receiveShadows = original.receiveShadows;
            result.renderingLayerMask = original.renderingLayerMask;
            result.motionVectorGenerationMode = original.motionVectorGenerationMode;
            result.reflectionProbeUsage = original.reflectionProbeUsage;
            result.lightProbeUsage = original.lightProbeUsage;
            result.probeAnchor = original.probeAnchor ? clone(original.probeAnchor) : null;
            result.allowOcclusionWhenDynamic = original.allowOcclusionWhenDynamic;
            result.sortingLayerID = original.sortingLayerID;
            result.sortingOrder = original.sortingOrder;
            result.enabled = original.enabled;
            result.forceRenderingOff = true;
            return result;
        }

        static bool IsCanonicalRecipientPrefabAddress(string path, string key)
        {
            if (string.IsNullOrEmpty(path) || string.IsNullOrEmpty(key) || key.Contains('/') || key.Contains('\\'))
                return false;
            string exact = key + "/" + key + ".prefab";
            return path.Equals(exact, StringComparison.OrdinalIgnoreCase) ||
                path.EndsWith("/" + exact, StringComparison.OrdinalIgnoreCase);
        }

        static bool RecipientRootMatches(Transform candidate, string[] paths, string[] bodyPaths)
        {
            var exactBones = new HashSet<Transform>();
            foreach (var path in paths)
            {
                var node = UniqueRelative(candidate, path);
                if (node && !exactBones.Add(node)) return false;
            }
            foreach (var path in bodyPaths)
            {
                var node = UniqueRelative(candidate, path);
                if (!node) return false;
                var skins = node.GetComponents<SkinnedMeshRenderer>();
                if (skins.Length != 1 || !skins[0].sharedMesh) return false;
                var skin = skins[0];
                var palette = skin.bones;
                // These are actual references from the selected prefab's native primary body,
                // not strings that happen to resemble an FBX label or a rig leaf.
                if (palette.Length < 1 || palette.Length != skin.sharedMesh.bindposes.Length ||
                    !palette.Any(b => b && b != candidate) ||
                    palette.Any(b => !b || !exactBones.Contains(b) || !Contains(candidate, b)) ||
                    (skin.rootBone && (!Contains(candidate, skin.rootBone) || !exactBones.Contains(skin.rootBone))))
                    return false;
            }
            return true;
        }

        static Transform ResolveRecipientRoot(GameObject prefab, string[] paths, string[] bodyPaths)
        {
            if (!prefab || bodyPaths == null || bodyPaths.Length == 0 || bodyPaths.Length > 128 ||
                bodyPaths.Any(string.IsNullOrEmpty) || bodyPaths.Distinct(StringComparer.Ordinal).Count() != bodyPaths.Length ||
                bodyPaths.Any(p => !paths.Contains(p)) || prefab.transform.childCount > 256)
                throw new InvalidDataException("换入演员缺少身体挂点证明");
            // Older verified Unity-linked playback starts at the prefab root even when the exported
            // FBX calls that same rig something else. Also allow exactly one direct wrapper whose
            // structure proves the same complete binding; never search arbitrary descendants.
            Transform selected = null;
            for (int i = -1; i < prefab.transform.childCount; i++)
            {
                var candidate = i < 0 ? prefab.transform : prefab.transform.GetChild(i);
                if (!RecipientRootMatches(candidate, paths, bodyPaths)) continue;
                if (selected) throw new InvalidDataException("有多个换入演员根匹配原骨骼和身体");
                selected = candidate;
            }
            return selected ? selected : throw new InvalidDataException("换入演员身体无法绑定到已证原骨骼");
        }

        LiveCast BuildLiveCast(TimelineAsset timeline, GameObject prefab, GameObject donorPrefab)
        {
            const int role = 0; // one selected, proven authored primary role; unrelated original roles are untouched
            var json = host.CallStatic<string>("sourcePrimaryTrackProof");
            var proof = string.IsNullOrEmpty(json) ? null : JsonUtility.FromJson<PrimarySourceProof>(json);
            if (!string.IsNullOrEmpty(json) && proof == null)
                throw new InvalidDataException("本机原演员证明无法读取");
            livePreparationStage = "paired-personal-halo-evidence";
            string haloJson;
            try { haloJson = host.CallStatic<string>("liveHaloEvidenceV2", role); }
            catch (AndroidJavaException)
            {
                throw new InvalidDataException("工作室未提供新版个人光环证据，请更新后再换人");
            }
            var haloEvidence = JsonUtility.FromJson<LiveHaloEvidence>(haloJson);
            RequireHaloV2(haloEvidence?.source);
            RequireHaloV2(haloEvidence?.receiver);
            return BuildLiveCast(timeline, prefab,
                host.CallStatic<string>("replacementSourceMountPath", role),
                host.CallStatic<string[]>("sourceBonePaths"),
                host.CallStatic<string[]>("bonePaths"), host.CallStatic<int[]>("sourceRequiredBones"),
                host.CallStatic<int[]>("replacementMorphCounts"), host.CallStatic<string[]>("sourceActorRendererPaths", role),
                host.CallStatic<string[]>("replacementRendererPaths", role), haloEvidence.source.Paths(),
                haloEvidence.receiver.Paths(), renderer =>
                {
                    if (renderer.sharedMaterials.Length == 0)
                        throw new InvalidDataException("换入演员网格没有原生材质");
                    CheckMaterials(renderer);
                }, proof, host.CallStatic<string>("characterKey"), host.CallStatic<string>("timelineName"),
                donorPrefab, haloEvidence);
        }

        LiveCast BuildLiveCast(TimelineAsset timeline, GameObject prefab, string sourceMount,
            string[] sourcePaths, string[] targetPaths, int[] needed, int[] shapeCounts,
            string[] sourceBody, string[] targetBody, string[] sourceHalo, string[] targetHalo, Action<Renderer> validateMaterial,
            PrimarySourceProof proof = null, string actorKey = null, string cutKey = null,
            GameObject donorPrefab = null, LiveHaloEvidence haloEvidence = null)
        {
            livePreparationStage = "receiver-pose-contract";
            if (!prefab) throw new InvalidDataException("缺少换入演员已证预制体");
            if (!ValidPosePaths(sourcePaths) || !ValidPosePaths(targetPaths) || needed == null || needed.Length == 0 ||
                needed.Distinct().Count() != needed.Length || needed.Any(i => i < 0 || i >= sourcePaths.Length) ||
                shapeCounts == null || shapeCounts.Length != targetPaths.Length || shapeCounts.Any(n => n < 0 || n > 2048) ||
                shapeCounts.Sum() > 65536)
                throw new InvalidDataException("原生演员姿势合同不完整");
            livePreparationStage = "receiver-body-palette";
            var model = ResolveRecipientRoot(prefab, targetPaths, targetBody).gameObject;
            var aBody = ReadOwnedRenderers(targetBody, p => UniqueRelative(model.transform, p));
            // Gather the next receiver gates even if the donor fails. This is a read-only check;
            // throwing/normalizing actual prefab materials below remains exclusive to the visual clone.
            int morphMismatches = aBody.OfType<SkinnedMeshRenderer>().Count(r =>
                targetPaths.Select((p, i) => (p, i)).Any(entry =>
                    UniqueRelative(model.transform, entry.p) == r.transform && shapeCounts[entry.i] != r.sharedMesh.blendShapeCount));
            liveReceiverTrace = $"receiverBodies={aBody.Length};receiverMatSlots={aBody.Sum(r => r.sharedMaterials.Length)};" +
                $"receiverBadMats={aBody.SelectMany(r => r.sharedMaterials).Count(m => !m || !m.shader || !m.shader.isSupported)};" +
                $"receiverMorphMismatches={morphMismatches}";
            livePreparationStage = "native-source-assignment";
            var shots = new List<Transform>();
            var first = ProveLiveSource(timeline, proof, actorKey, cutKey, sourceMount, sourcePaths, needed, sourceBody, shots);
            LiveCast Build(Transform source) => BuildLiveShot(timeline, source, model, aBody, sourcePaths, targetPaths,
                needed, shapeCounts, sourceBody, sourceHalo, targetHalo, validateMaterial, proof, donorPrefab, haloEvidence);
            var cast = Build(first);
            var last = cast;
            try
            {
                foreach (var source in shots)
                {
                    last = last.nextShot = Build(source);
                    cast.haloNotice ??= last.haloNotice;
                }
                return cast;
            }
            catch
            {
                DisposeShots(cast);
                throw;
            }
        }

        LiveCast BuildLiveShot(TimelineAsset timeline, Transform sourceRoot, GameObject model, Renderer[] aBody,
            string[] sourcePaths, string[] targetPaths, int[] needed, int[] shapeCounts, string[] sourceBody,
            string[] sourceHalo, string[] targetHalo, Action<Renderer> validateMaterial, PrimarySourceProof proof,
            GameObject donorPrefab, LiveHaloEvidence haloEvidence)
        {
            livePreparationStage = "native-role-halo-and-bones";
            // A synthetic Kotlin follow path may not be present in the real hierarchy.
            var sourceBones = sourcePaths.Select(p => UniqueRelative(sourceRoot, p)).ToArray();
            if (needed.Any(i => !sourceBones[i]) || sourceBones.Where(t => t).Distinct().Count() != sourceBones.Count(t => t))
                throw new InvalidDataException("动作原骨骼路径缺失或不唯一");

            var bBody = ReadOwnedRenderers(sourceBody, p => UniqueRelative(sourceRoot, p));
            if (!bBody.OfType<SkinnedMeshRenderer>().Any() || !aBody.OfType<SkinnedMeshRenderer>().Any() ||
                aBody.All(r => !NativeDefaultVisible(r, model.transform)))
                throw new InvalidDataException("原角色或换入角色没有验证的身体部件");

            livePreparationStage = "personal-halo-source";
            // No B renderer is hidden without both serialized and actual runtime ownership. An
            // unproved B could still draw a different student's halo, so honest body-only isn't possible.
            var bProof = haloEvidence?.source;
            if (bProof == null || bProof.State == HaloState.Unproven)
                throw new InvalidDataException("原演员个人光环未能核实，无法安全换人");
            var rings = SourceRings(sourceRoot, bBody, sourcePaths, bProof, sourceHalo, out var bSocket);
            var bRing = rings.FirstOrDefault();
            bool nested = sourceRoot != performer.transform && proof?.nestedControls == true;
            var followRoot = bProof.direct ? null : haloRoot;
            var followHead = haloHead;
            var follow = halo;
            if (bRing && nested)
            {
                var shot = sourceRoot.GetComponentInParent<PlayableDirector>(true).playableAsset;
                var reference = timeline.GetOutputTracks().OfType<ControlTrack>()
                    .SelectMany(t => t.GetClips()).Select(c => c.asset).OfType<ControlPlayableAsset>()
                    .Where(c => c.prefabGameObject && c.updateDirector &&
                        c.prefabGameObject.GetComponent<PlayableDirector>()?.playableAsset == shot)
                    .SelectMany(c => c.prefabGameObject.GetComponentsInChildren<Animator>(true))
                    .Select(a => a.transform).Distinct()
                    .SingleOrDefault(t => SourceModelCandidate(t, sourcePaths, needed, sourceBody, out _, out _, out _));
                if (!reference) throw new InvalidDataException("子时间轴缺少原演员光环基准");
                donorPrefab = reference.gameObject;
                if (bSocket)
                {
                    var p = proof.followPosition;
                    var q = proof.followRotation;
                    if (p == null || p.Length != 3 || q == null || q.Length != 4)
                        throw new InvalidDataException("子时间轴光环跟随数据不完整");
                    followRoot = bSocket;
                    followHead = UniqueRelative(sourceRoot, bProof.head);
                    follow = new HaloBinding { head = bProof.head, position = new Vector3(p[0], p[1], p[2]),
                        rotation = new Quaternion(q[0], q[1], q[2], q[3]) };
                }
            }
            if (bRing && bSocket && ((!nested && sourceRoot != performer.transform) || followRoot != bSocket || follow?.head != bProof.head ||
                followHead != UniqueRelative(sourceRoot, bProof.head) || bBody.Contains(bRing)))
                throw new InvalidDataException("原演员个人光环没有精确的实时跟随约束");

            livePreparationStage = "personal-halo-receiver";
            var aProof = haloEvidence?.receiver;
            HaloState aState = aProof?.State ?? HaloState.Unproven;
            MeshRenderer[] aRings = Array.Empty<MeshRenderer>();
            Transform aSocket = null;
            if (aState != HaloState.Unproven)
            {
                try
                {
                    aRings = SourceRings(model.transform, aBody, targetPaths, aProof, targetHalo, out aSocket);
                    if (aRings.Any(r => !NativeDefaultVisible(r, model.transform) || aBody.Contains(r)))
                        throw new InvalidDataException("换入个人光环不是独立可见组件");
                }
                catch (InvalidDataException)
                {
                    // The owned B mesh can be removed without guessing. The body remains usable
                    // as explicitly marked preview, never offered as a complete scene/export.
                    aState = HaloState.Unproven;
                    aRings = Array.Empty<MeshRenderer>();
                }
            }
            string haloNotice = aState == HaloState.Unproven ? "仅身体预览 · 换入演员光环未能核实，暂不导出" : null;
            // At least one source body skin must physically reference the very transforms the authored
            // primary Animator will supply. Merely mounting a loose prop under a branch can't pass this.
            var required = needed.Select(i => sourceBones[i]).Where(t => t != sourceRoot).ToHashSet();
            if (!bBody.OfType<SkinnedMeshRenderer>().Any(r => r.bones.Any(required.Contains)))
                throw new InvalidDataException("身体蒙皮未绑定至已证原演员骨架");

            Transform sourceAnchor = null, targetAnchor = null;
            if (proof != null && (!string.IsNullOrEmpty(proof.sourceAnchorPath) || !string.IsNullOrEmpty(proof.targetAnchorPath)))
            {
                livePreparationStage = "paired-physical-anchors";
                if (string.IsNullOrEmpty(proof.sourceAnchorPath) || string.IsNullOrEmpty(proof.targetAnchorPath) ||
                    !sourcePaths.Contains(proof.sourceAnchorPath) || !targetPaths.Contains(proof.targetAnchorPath))
                    throw new InvalidDataException("原角色没有一对受证身体挂点");
                sourceAnchor = UniqueRelative(sourceRoot, proof.sourceAnchorPath);
                targetAnchor = UniqueRelative(model.transform, proof.targetAnchorPath);
                if (!SkinOwnsAnchor(bBody, sourceAnchor) || !SkinOwnsAnchor(aBody, targetAnchor))
                    throw new InvalidDataException("原角色身体挂点不是实际蒙皮的父节点");
            }
            livePreparationStage = "native-role-layers-materials-morphs";
            var donorParent = sourceRoot.parent;
            var root = new GameObject(model.name);
            root.SetActive(false);
            root.transform.SetParent(donorParent, false); // sibling; never apply the evaluated source root twice
            try
            {
                var copied = new Dictionary<Transform, Transform> { [model.transform] = root.transform };
                Transform Copy(Transform from)
                {
                    if (!from || !Contains(model.transform, from))
                        throw new InvalidDataException("换入演员网格引用模型之外的节点");
                    if (copied.TryGetValue(from, out var existing)) return existing;
                    var parent = Copy(from.parent);
                    var to = new GameObject(from.name).transform;
                    to.SetParent(parent, false);
                    to.SetLocalPositionAndRotation(from.localPosition, from.localRotation);
                    to.localScale = from.localScale;
                    copied.Add(from, to);
                    return to;
                }

                LiveRenderLane MakeLane(Renderer[] donor, Renderer[] recipient, LiveHaloPose followedHalo = null)
                {
                    int[] layers = donor.Select(r => r.gameObject.layer).Distinct().ToArray();
                    if (layers.Length != 1) throw new InvalidDataException("原演员网格渲染层未唯一归属");
                    var visual = recipient.Select(r =>
                    {
                        var node = (followedHalo == null ? Copy(r.transform) : followedHalo.receiver).gameObject;
                        node.layer = layers[0]; // original camera excludes/includes the same layer as before
                        var renderer = CopyVisual(r, node, Copy);
                        validateMaterial(renderer);
                        return renderer;
                    }).ToArray();
                    return new LiveRenderLane
                    {
                        source = donor, haloPose = followedHalo,
                        sourceOriginallyForced = donor.Select(r => r.forceRenderingOff).ToArray(),
                        visual = visual, shown = new bool[visual.Length],
                        visibilitySources = VisibilitySources(donor.Length, visual.Length),
                        visualOriginallyEnabled = recipient.Select(r => NativeDefaultVisible(r, model.transform)).ToArray()
                    };
                }

                var bodyLane = MakeLane(bBody, aBody);
                bodyLane.visibilitySources = VisibilitySources(bBody.Length, aBody.Length,
                    haloEvidence.sourceRegions, haloEvidence.receiverRegions);
                var lanes = new List<LiveRenderLane> { bodyLane };
                LiveHaloPose haloPose = null;
                // The linked path preserves the exact authored affine delta when
                // both actors have one physical follower. Otherwise each A leaf
                // keeps its own authored branch, even when B has no ring at all.
                bool paired = rings.Length == 1 && aRings.Length == 1 && bSocket && aSocket;
                if (aRings.Length > 0)
                {
                    try
                    {
                        var head = UniqueRelative(model.transform, aProof.head);
                        var offset = haloEvidence.receiverOffset;
                        if (!paired && aSocket && (offset?.Valid != true || offset.head != aProof.head))
                            throw new InvalidDataException("换入演员缺少光环跟随位置");
                        foreach (var ring in aRings)
                        {
                            LiveHaloPose linked;
                            if (paired)
                            {
                                if (!donorPrefab) throw new InvalidDataException("原光环缺少基准预制体");
                                var rest = FollowRelative(donorPrefab.transform, sourceHalo[0], bProof.head);
                                var socket = UniqueRelative(donorPrefab.transform, "HaloRoot");
                                if (!rest || !socket) throw new InvalidDataException("原光环缺少基准姿态");
                                linked = MakeLiveHaloPose(root.transform, bRing, ring, rest, socket, aSocket);
                            }
                            else linked = MakeOwnHaloPose(root.transform, ring, head, Copy(head), aSocket, offset);
                            Renderer[] control = bRing ? rings : bBody;
                            if (rings.Length > 1 && aProof.direct && bProof.direct)
                            {
                                string suffix = targetHalo[Array.IndexOf(aRings, ring)].Substring(aProof.head.Length);
                                int index = Array.IndexOf(sourceHalo, bProof.head + suffix);
                                if (index >= 0) control = new Renderer[] { rings[index] };
                            }
                            lanes.Add(MakeLane(control, new Renderer[] { ring }, linked));
                            haloPose ??= linked;
                        }
                    }
                    catch (InvalidDataException)
                    {
                        foreach (var lane in lanes.Skip(1)) foreach (var r in lane.visual) r.forceRenderingOff = true;
                        lanes.RemoveRange(1, lanes.Count - 1);
                        haloPose = null;
                        haloNotice = "仅身体预览 · 个人光环绑定或材质未能核实，暂不导出";
                    }
                }
                foreach (var slot in rings)
                    if (!lanes.Skip(1).Any(lane => lane.source.Contains(slot)))
                        lanes.Add(MakeLane(new Renderer[] { slot }, Array.Empty<Renderer>()));
                liveReceiverTrace += ";personalHalo=" + (haloNotice != null ? "preview-only" :
                    haloPose != null ? (paired ? "paired-rigid" : "receiver-head") :
                    bRing ? "receiver-absent" : "both-absent");
                // Only physical cloned body bones are writable through Kotlin.
                var targetBones = targetPaths.Select(p => UniqueRelative(model.transform, p))
                    .Select(t => t && copied.TryGetValue(t, out var node) ? node : null).ToArray();
                if (!targetBones[0] || targetBones.Where(t => t).Distinct().Count() != targetBones.Count(t => t))
                    throw new InvalidDataException("换入演员骨架没有唯一根路径");
                var packedCount = targetPaths.Length * 10;
                var morphs = new List<(SkinnedMeshRenderer mesh, int offset, int count)>();
                for (int i = 0; i < shapeCounts.Length; i++)
                {
                    int count = shapeCounts[i];
                    if (count == 0) continue;
                    var node = targetBones[i];
                    if (node && node.TryGetComponent<SkinnedMeshRenderer>(out var r))
                    {
                        if (r.sharedMesh.blendShapeCount != count)
                            throw new InvalidDataException("换入演员表情数据与原生网格不匹配");
                        morphs.Add((r, packedCount, count));
                    }
                    packedCount += count;
                }
                return new LiveCast
                {
                    root = root, readBones = sourceBones, writeBones = targetBones, needed = needed,
                    sourceAnchor = sourceAnchor, receiverAnchor = targetAnchor ? Copy(targetAnchor) : null,
                    readPose = new float[sourceBones.Length * 10], lanes = lanes.ToArray(),
                    personalHaloPose = haloPose, haloNotice = haloNotice, nestedSource = nested,
                    followRoot = followRoot, followHead = followHead, follow = follow,
                    poseSize = packedCount, morphs = morphs.ToArray(),
                    liveMorphs = haloEvidence.syncExpressions ? MatchLiveMorphs(bodyLane) : Array.Empty<LiveMorph>()
                };
            }
            catch
            {
                Destroy(root);
                throw;
            }
        }

        static bool ValidPosePaths(string[] paths) => paths != null && paths.Length > 1 && paths.Length <= 8192 &&
            paths[0] == "" && paths.All(p => p != null);

        static bool Finite(float value) => !float.IsNaN(value) && !float.IsInfinity(value);

        // No mutation to the original Transform graph. Native Unity has already evaluated its
        // PlayableDirector when called; this is a snapshot including real hierarchy/root offsets.
        static void ReadLivePose(LiveCast rig)
        {
            Array.Fill(rig.readPose, float.NaN);
            for (int i = 0; i < rig.readBones.Length; i++)
            {
                var node = rig.readBones[i];
                if (!node) continue;
                var p = node.localPosition;
                var q = node.localRotation;
                var s = node.localScale;
                int k = i * 10;
                rig.readPose[k] = p.x; rig.readPose[k + 1] = p.y; rig.readPose[k + 2] = p.z;
                rig.readPose[k + 3] = q.x; rig.readPose[k + 4] = q.y; rig.readPose[k + 5] = q.z; rig.readPose[k + 6] = q.w;
                rig.readPose[k + 7] = s.x; rig.readPose[k + 8] = s.y; rig.readPose[k + 9] = s.z;
            }
            foreach (int i in rig.needed)
            {
                if (!rig.readBones[i]) throw new InvalidDataException("原演员骨骼已离开原演出");
                for (int k = i * 10; k < i * 10 + 10; k++)
                    if (!Finite(rig.readPose[k])) throw new InvalidDataException("原演员姿势包含不可用数值");
            }
        }

        void UpdateLiveCast(bool present)
        {
            var rig = liveCast;
            if (rig == null) throw new InvalidDataException("原生换演未就绪");
            if (posedAt == director.time) return;
            for (; rig != null; rig = rig.nextShot)
            {
                if (rig.nestedSource && !rig.readBones[0].gameObject.activeInHierarchy)
                {
                    rig.root.SetActive(false);
                    foreach (var lane in rig.lanes) lane.Restore();
                    continue;
                }
                ReadLivePose(rig);
                var pose = host.CallStatic<float[]>("replacementPoseFromUnity", (float)director.time, 0, (object)rig.readPose);
                ApplyLivePose(rig, pose, present);
            }
        }

        void ApplyLivePose(LiveCast rig, float[] pose, bool present)
        {
            if (pose == null || pose.Length != rig.poseSize || pose.Any(f => !Finite(f)))
                throw new InvalidDataException("换入演员没有返回同刻的完整姿势");
            for (int i = 0; i < rig.writeBones.Length; i++)
            {
                if (!rig.writeBones[i]) continue;
                int k = i * 10 + 3;
                float norm = pose[k] * pose[k] + pose[k + 1] * pose[k + 1] +
                    pose[k + 2] * pose[k + 2] + pose[k + 3] * pose[k + 3];
                if (!Finite(norm) || norm < .000001f)
                    throw new InvalidDataException("换入演员旋转没有有效四元数");
            }
            ApplyPose(rig.writeBones, pose);
            if (rig.sourceAnchor || rig.receiverAnchor)
            {
                var residual = AlignNativeAnchor(rig.root.transform, rig.sourceAnchor, rig.receiverAnchor);
                liveAnchorTrace = FormattableString.Invariant(
                    $"world-anchor-error={residual.before:G6}>{residual.after:G6}");
            }
            foreach (var (mesh, offset, count) in rig.morphs)
                for (int i = 0; i < count; i++) mesh.SetBlendShapeWeight(i, pose[offset + i]);
            foreach (var morph in rig.liveMorphs) morph.Present(rig.lanes[0]);
            if (present) PresentLiveCast(rig);
            posedAt = director.time;
        }

        void PresentLiveCast(LiveCast rig)
        {
            // Seek, capture and preview all follow the exact same evaluated frame, before visibility commits.
            if (rig.personalHaloPose != null && rig.followRoot)
            {
                if (!rig.followHead || rig.follow == null)
                    throw new InvalidDataException("原生光环挂点失效");
                rig.followRoot.SetPositionAndRotation(rig.followHead.TransformPoint(rig.follow.position),
                    rig.followHead.rotation * rig.follow.rotation);
            }
            rig.root.SetActive(true);
            foreach (var lane in rig.lanes) lane.Present(r => splitEyes.Any(e => e.source == r));
        }

        static bool IsLiveVisualShown(LiveCast rig, Renderer item)
        {
            for (; rig != null; rig = rig.nextShot)
            foreach (var lane in rig.lanes)
            {
                int i = Array.IndexOf(lane.visual, item);
                if (i >= 0) return lane.shown[i];
            }
            return false;
        }

        static void DisposeLiveObject(UnityEngine.Object item)
        {
            if (!item) return;
#if UNITY_EDITOR
            if (!Application.isPlaying) { DestroyImmediate(item); return; }
#endif
            Destroy(item);
        }

        static void DisposeShots(LiveCast shot)
        {
            for (; shot != null; shot = shot.nextShot)
            {
                foreach (var lane in shot.lanes) lane.Restore();
                if (shot.root) shot.root.SetActive(false);
                DisposeLiveObject(shot.root);
            }
        }

        void ReleaseLiveCast()
        {
            var retired = liveCast;
            if (retired == null) return;
            liveCast = null;
            replacement = null;
            posedAt = -1;
            splitEyes.Clear();
            mouthAtlases.Clear();
            mouthEvents.Clear();
            mouthIndex = -2;
            DisposeShots(retired);
            foreach (var resource in faceResources) DisposeLiveObject(resource);
            faceResources.Clear();
        }

        void RejectLiveCast(Exception issue)
        {
            // Unity main thread: close every entry point before any teardown/callback.
            if (liveFailure != null) return;
            liveFailure = "无法换人，请用原角色播放 · " + issue.GetBaseException().Message;
            ready = false;
            resumePreview = false;
            // Close the JVM publication gate before releasing the rig, even while encoding.
            try { Report("Unity 演出加载失败 · " + liveFailure); }
            finally
            {
                if (director && director.state == UnityEngine.Playables.PlayState.Playing) director.Pause();
                EndCapture(""); // In-flight camera targets belong to CaptureFrame's finally.
                ReleaseLiveCast();
                FinishLivePreflight("rejected");
            }
            Debug.LogWarning(liveFailure);
        }
    }
}
