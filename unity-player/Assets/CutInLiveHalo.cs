using System;
using System.IO;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Kivotos
{
    public sealed partial class CutInPlayer
    {
        enum HaloState { Unproven, VerifiedPresent, VerifiedAbsent }

        const int PersonalHaloWireVersion = 2;

        [Serializable]
        sealed class PersonalHaloLeaf
        {
            public string path, material;
            public int vertices;
        }

        [Serializable]
        sealed class PersonalHaloEvidence
        {
            public string state, head;
            public bool direct;
            public int version, emptyBranchSize;
            public PersonalHaloLeaf[] leaves;

            public string[] Paths() => leaves?.Select(leaf => leaf?.path).ToArray() ?? Array.Empty<string>();

            public HaloState State => state switch
            {
                "VerifiedPresent" => HaloState.VerifiedPresent,
                "VerifiedAbsent" => HaloState.VerifiedAbsent,
                _ => HaloState.Unproven
            };
        }

        [Serializable]
        sealed class LiveHaloEvidence
        {
            public PersonalHaloEvidence source, receiver;
            public FollowOffset receiverOffset;
            public int[] sourceRegions, receiverRegions;
            public bool syncExpressions;
        }

        [Serializable]
        sealed class FollowOffset
        {
            public string head;
            public float[] position, rotation;
            public bool Valid => !string.IsNullOrEmpty(head) && position is { Length: 3 } &&
                rotation is { Length: 4 } && position.All(Finite) && rotation.All(Finite) &&
                Mathf.Abs(rotation.Sum(v => v * v) - 1f) < .02f;
            public Vector3 Position => new(position[0], position[1], position[2]);
            public Quaternion Rotation => new(rotation[0], rotation[1], rotation[2], rotation[3]);
        }

        // Preview must not wait for PNG-sticker qualification. Resolve the
        // original follower from this shot's actual Animator and native bones.
        void PrepareNestedFollowers(string actor)
        {
            nestedHalos.Clear();
            if (nestedHalo?.Valid != true) return;
            try
            {
                foreach (var root in NestedActorRoots(actor).Distinct()) AddNestedFollower(root, nestedHalo);
            }
            catch (InvalidDataException e) { notes.Add("子演出光环跟随未确认 · " + e.Message); }
        }

        void AddNestedFollower(Transform root, FollowOffset offset)
        {
            if (offset?.Valid != true || !root) return;
            var socket = UniqueRelative(root, "HaloRoot");
            var head = UniqueRelative(root, offset.head);
            var owner = root.GetComponent<Animator>();
            if (!owner || !socket || !head || Contains(socket, head) ||
                head.GetComponentInParent<Animator>(true) != owner ||
                socket.GetComponentInParent<Animator>(true) != owner) return;
            if (!root.GetComponentsInChildren<SkinnedMeshRenderer>(true).Any(s =>
                s.GetComponentInParent<Animator>(true) == owner && s.bones.Any(b => b == head ||
                    b && b.name == "Bip001 Head" && Contains(b, head)))) return;
            nestedHalos.Add((socket, head, offset.Position, offset.Rotation));
        }

        Transform originalModel;

        static void RequireHaloV2(PersonalHaloEvidence proof)
        {
            if (proof?.version != PersonalHaloWireVersion)
                throw new InvalidDataException("本机光环证据版本不匹配，请更新工作室");
        }

        MeshRenderer[] SourceRings(Transform actor, Renderer[] body, string[] bones,
            PersonalHaloEvidence proof, string[] paths, out Transform socket)
        {
            RequireHaloV2(proof);
            socket = null;
            if (proof.State == HaloState.Unproven || string.IsNullOrEmpty(proof.head) || proof.leaves == null ||
                proof.leaves.Length > 128 || paths == null || !paths.SequenceEqual(proof.Paths(), StringComparer.Ordinal) ||
                paths.Distinct(StringComparer.Ordinal).Count() != paths.Length || proof.leaves.Any(leaf =>
                    leaf == null || string.IsNullOrEmpty(leaf.path) || leaf.vertices < 3 ||
                    string.IsNullOrEmpty(leaf.material) || !leaf.material.EndsWith("_halo", StringComparison.OrdinalIgnoreCase) ||
                    leaf.material.StartsWith("fx_", StringComparison.OrdinalIgnoreCase)))
                throw new InvalidDataException("个人光环路径或网格证据无效");

            var head = UniqueRelative(actor, proof.head);
            var owner = actor.GetComponentInParent<Animator>(true);
            bool SameRig(Transform node) => node && node.GetComponentInParent<Animator>(true) == owner;
            if (!head || head == actor || !SameRig(head) || bones.Count(p => p == proof.head) != 1 ||
                !body.OfType<SkinnedMeshRenderer>().Any(r => SameRig(r.transform) && r.bones.Any(b => b == head ||
                    b && b.name == "Bip001 Head" && SameRig(b) && Contains(b, head))))
                throw new InvalidDataException("个人光环没有唯一且属于原生身体的头部挂点");

            var prefab = performer && actor == performer.transform ? originalModel : null;
            if (proof.direct)
            {
                // A direct branch must agree with the physical head, including inactive
                // geometry. Candidate material names can reject an undeclared renderer,
                // but cannot grant ownership, a path, or a visibility lane.
                if (proof.emptyBranchSize != 0 || actor.GetComponentsInChildren<Transform>(true)
                    .Any(t => t.name.Equals("HaloRoot", StringComparison.OrdinalIgnoreCase) && SameRig(t)))
                    throw new InvalidDataException("头部直挂光环与独立跟随挂点不一致");
                var candidates = head.GetComponentsInChildren<Renderer>(true)
                    .Where(r => SameRig(r.transform) && r.sharedMaterials.Any(m => m && HaloMaterialName(m.name))).ToArray();
                if (proof.State == HaloState.VerifiedAbsent && paths.Length == 0 && candidates.Length == 0)
                    return Array.Empty<MeshRenderer>();
                if (proof.State != HaloState.VerifiedPresent || paths.Length == 0 ||
                    paths.Any(p => !p.StartsWith(proof.head + "/", StringComparison.Ordinal) || bones.Count(b => b == p) != 1))
                    throw new InvalidDataException("缺少唯一头部直挂光环路径");

                var rings = new MeshRenderer[paths.Length];
                for (int i = 0; i < paths.Length; i++)
                {
                    var ring = ExactHaloRenderer(UniqueRelative(actor, paths[i]));
                    var reference = prefab ? UniqueRelative(prefab, paths[i]) : null;
                    if (!ring || !Contains(head, ring.transform) || !SameRig(ring.transform) || body.Contains(ring) ||
                        !MatchesHalo(ring, proof.leaves[i], reference, prefab, false))
                        throw new InvalidDataException($"头部光环网格与本机模型不一致 · {paths[i]}");
                    rings[i] = ring;
                }
                if (rings.Distinct().Count() != rings.Length || candidates.Length != rings.Length ||
                    candidates.Any(r => !rings.Contains(r)))
                    throw new InvalidDataException("头部光环有未声明或重复组件");
                return rings;
            }

            string synthetic = proof.head + "/HaloRoot";
            socket = UniqueRelative(actor, "HaloRoot");
            if (!socket || socket.parent != actor || !SameRig(socket) || Contains(socket, head) ||
                bones.Count(p => p == synthetic) != 1)
                throw new InvalidDataException("个人光环没有已证独立跟随挂点");
            if (proof.State == HaloState.VerifiedAbsent)
            {
                var followed = socket;
                var branch = socket.GetComponentsInChildren<Transform>(true);
                // Kotlin verified all raw PPtrs, ownership and the only FxFollower script.
                // Re-check the actual loaded prefab, including inactive children and missing game scripts.
                if (paths.Length != 0 || proof.emptyBranchSize < 1 || proof.emptyBranchSize > 128 ||
                    branch.Length != proof.emptyBranchSize || branch.Any(t =>
                    {
                        var c = t.GetComponents<Component>();
                        return t.GetType() != typeof(Transform) || c.Count(x => x == t) != 1 ||
                            (t == followed ? c.Length != 2 || c.Any(x => x && x != t && !(x is MonoBehaviour))
                                           : c.Length != 1);
                    }))
                    throw new InvalidDataException("个人光环空挂点与已读原预制体不一致");
                return Array.Empty<MeshRenderer>();
            }
            if (paths.Length != 1 || !paths[0].StartsWith(synthetic + "/", StringComparison.Ordinal) ||
                bones.Count(p => p == paths[0]) != 1 || proof.emptyBranchSize != 0)
                throw new InvalidDataException("个人光环没有唯一已证原生网格路径");
            var item = ExactHaloRenderer(FollowRelative(actor, paths[0], proof.head));
            if (!item || !Contains(socket, item.transform))
                throw new InvalidDataException($"个人光环网格路径不匹配 · {paths[0]}");
            if (socket.GetComponentsInChildren<Renderer>(true).Count(r => r is MeshRenderer or SkinnedMeshRenderer &&
                    MeshAt(r.transform) == r) != 1)
                throw new InvalidDataException("个人光环挂点下有额外网格");
            var authored = prefab ? FollowRelative(prefab, paths[0], proof.head) : null;
            if (!MatchesHalo(item, proof.leaves[0], authored, prefab, true))
                throw new InvalidDataException($"光环网格或材质不匹配 · {paths[0]}");
            // A rigid halo can have its own Animator inside the verified follower.
            // Require the same controller node on the authored prefab.
            if (!SameRig(item.transform))
            {
                var driver = item.GetComponentInParent<Animator>(true);
                var reference = authored ? authored.GetComponentInParent<Animator>(true) : null;
                if (!driver || !reference || !Contains(socket, driver.transform) ||
                    driver.transform.parent != socket || reference.transform.parent != UniqueRelative(prefab, "HaloRoot") ||
                    driver.name != reference.name)
                    throw new InvalidDataException($"个人光环动画挂点不匹配 · {driver?.name} / {reference?.name}");
            }
            return new[] { item };
        }

        static bool HaloMaterialName(string name) =>
            name.EndsWith("_halo", StringComparison.OrdinalIgnoreCase) ||
            name.EndsWith("_halo_Cutin", StringComparison.OrdinalIgnoreCase);

        static MeshRenderer ExactHaloRenderer(Transform node)
        {
            if (!node || node.GetType() != typeof(Transform)) return null;
            var components = node.GetComponents<Renderer>();
            return components.Length == 1 && components[0] is MeshRenderer rigid &&
                node.GetComponents<MeshFilter>() is { Length: 1 } filters && filters[0].sharedMesh ? rigid : null;
        }

        static bool MatchesHalo(MeshRenderer item, PersonalHaloLeaf leaf, Transform authored, bool requireReference,
            bool allowFollowedTimelineMaterial)
        {
            bool MeshMatches(MeshRenderer renderer)
            {
                if (!renderer || !renderer.TryGetComponent<MeshFilter>(out var filter) || !filter.sharedMesh ||
                    filter.sharedMesh.vertexCount != leaf.vertices) return false;
                var materials = renderer.sharedMaterials;
                return materials.Length == filter.sharedMesh.subMeshCount && materials.Length != 0 && materials.All(m => m);
            }
            bool MaterialsMatch(MeshRenderer renderer) => renderer.sharedMaterials.All(m =>
                m.name.Equals(leaf.material, StringComparison.OrdinalIgnoreCase) ||
                m.name.Equals(leaf.material + "_Cutin", StringComparison.OrdinalIgnoreCase));
            if (!MeshMatches(item)) return false;
            if (!requireReference) return MaterialsMatch(item);
            var original = ExactHaloRenderer(authored);
            // Only an exact, independently validated authored leaf can attest a live
            // mesh. Keep the single native FollowTarget case's render-queue override;
            // direct leaves must still match their own declared material.
            return MeshMatches(original) && MaterialsMatch(original) &&
                original.GetComponent<MeshFilter>().sharedMesh == item.GetComponent<MeshFilter>().sharedMesh &&
                (allowFollowedTimelineMaterial || MaterialsMatch(item));
        }

        // A parallel transform chain, never a new child of the original actor. Copy all three local TRS
        // values instead of decomposing a sheared world matrix. The original clip owns all animated deltas:
        // B_actor_world * B_socket(t) * B_leaf(t) * inverse(B_leaf_rest) * A_leaf_rest.
        // Neither Kotlin's synthetic HaloRoot nor the receiver's body alignment can write this branch.
        sealed class LiveHaloPose
        {
            public Transform owner, receiver;
            public Transform[] original, shadow;
            public Transform ownHead, ownSocket;
            public FollowOffset offset;

            public void Present()
            {
                if (original == null)
                {
                    if (!ownHead || !receiver || !Contains(owner, receiver))
                        throw new InvalidDataException("换入演员光环已脱离头部");
                    if (ownSocket)
                        ownSocket.SetPositionAndRotation(ownHead.TransformPoint(offset.Position),
                            ownHead.rotation * offset.Rotation);
                }
                else PresentLinked();
                var basis = receiver.localToWorldMatrix;
                for (int i = 0; i < 16; i++)
                    if (!Finite(basis[i])) throw new InvalidDataException("个人光环姿势无效");
            }

            void PresentLinked()
            {
                var parent = original[0].parent;
                if (shadow[0].parent != parent) shadow[0].SetParent(parent, false);
                for (int i = 0; i < original.Length; i++)
                {
                    var node = original[i];
                    if (!node || (i > 0 && node.parent != original[i - 1]))
                        throw new InvalidDataException("个人光环已脱离原角色挂点");
                    shadow[i].SetLocalPositionAndRotation(node.localPosition, node.localRotation);
                    shadow[i].localScale = node.localScale;
                }
            }

            public void Restore()
            {
                if (shadow != null && shadow[0]) shadow[0].SetParent(owner, false); // destroyed with this isolated cast
            }
        }

        // B may have no halo or a different number of physical leaves. Rebuild
        // only A's authored branch under A's retargeted head. Never multiply A
        // by the number of B leaves, and never drive it from a guessed socket.
        static LiveHaloPose MakeOwnHaloPose(Transform owner, MeshRenderer ring, Transform authoredHead,
            Transform clonedHead, Transform socket, FollowOffset offset)
        {
            var start = socket ? socket : authoredHead;
            if (!start || !clonedHead || !Contains(start, ring.transform) || ring.transform == start ||
                socket && offset?.Valid != true)
                throw new InvalidDataException("缺少换入演员的个人光环跟随证据");
            Transform Child(Transform parent, Transform authored)
            {
                var t = new GameObject(authored.name).transform;
                t.SetParent(parent, false);
                t.SetLocalPositionAndRotation(authored.localPosition, authored.localRotation);
                t.localScale = authored.localScale;
                return t;
            }
            var ownSocket = socket ? Child(owner, socket) : null;
            var leaf = ownSocket ? ownSocket : clonedHead;
            var chain = new Stack<Transform>();
            for (var t = ring.transform; t != start; t = t.parent) chain.Push(t);
            foreach (var authored in chain) leaf = Child(leaf, authored);
            return new LiveHaloPose { owner = owner, receiver = leaf, ownHead = clonedHead,
                ownSocket = ownSocket, offset = offset };
        }

        static LiveHaloPose MakeLiveHaloPose(Transform owner, MeshRenderer original, MeshRenderer receiver,
            Transform reference, Transform sourceSocket, Transform receiverSocket)
        {
            var leaf = original.transform;
            var rest = MeshAt(reference) as MeshRenderer;
            // Timeline can swap the halo material during the cut. Its rest pose belongs to the same mesh.
            if (!rest || rest.GetComponent<MeshFilter>().sharedMesh != original.GetComponent<MeshFilter>().sharedMesh)
                throw new InvalidDataException("个人光环缺少已证原始姿态");
            Transform Child(Transform parent, string name)
            {
                var node = new GameObject(name).transform;
                node.SetParent(parent, false);
                return node;
            }
            var actor = Child(owner, "Live halo carrier");
            var socket = Child(actor, "Follower");
            var animated = Child(socket, "Animated");
            var visual = animated;
            // Authored halos can have additional model nodes between socket and renderer.
            // Cancel the full rest chain before applying the receiver's local offsets.
            for (var node = reference; node && node != sourceSocket; node = node.parent)
            {
                var size = node.localScale;
                if (!Finite(size.x) || !Finite(size.y) || !Finite(size.z) ||
                    Mathf.Min(Mathf.Abs(size.x), Mathf.Abs(size.y), Mathf.Abs(size.z)) < .000001f)
                    throw new InvalidDataException("个人光环原始尺度不可逆");
                var inverseScale = Child(visual, "Rest inverse scale");
                inverseScale.localScale = new Vector3(1f / size.x, 1f / size.y, 1f / size.z);
                visual = Child(inverseScale, "Rest inverse TR");
                var inverse = Quaternion.Inverse(node.localRotation);
                visual.SetLocalPositionAndRotation(inverse * -node.localPosition, inverse);
            }
            var chain = new Stack<Transform>();
            for (var node = receiver.transform; node && node != receiverSocket; node = node.parent) chain.Push(node);
            foreach (var authored in chain)
            {
                visual = Child(visual, authored.name);
                visual.SetLocalPositionAndRotation(authored.localPosition, authored.localRotation);
                visual.localScale = authored.localScale;
            }
            return new LiveHaloPose
            {
                owner = owner, receiver = visual,
                original = new[] { leaf.parent.parent, leaf.parent, leaf },
                shadow = new[] { actor, socket, animated }
            };
        }
    }
}
