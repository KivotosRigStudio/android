#if UNITY_EDITOR
using System;
using System.IO;
using System.Linq;
using UnityEngine;

namespace Kivotos
{
    public sealed partial class CutInPlayer
    {
        // Structural Editor fixture. Neither native bundles nor a graphics device are required.
        public static void RunPersonalHaloLeafChecks()
        {
            const string head = "Bip001_Head";
            string[] leaves = { head + "/Halo_Position/halo", head + "/Halo_Position_2/halo" };
            string[] bones = { "", head, "body", head + "/Halo_Position", leaves[0], head + "/Halo_Position_2", leaves[1] };
            void Need(bool ok, string check)
            {
                if (!ok) throw new InvalidOperationException("U04 distinct personal halos: " + check);
            }
            void Reject(Action read, string check)
            {
                try { read(); }
                catch (InvalidDataException) { return; }
                throw new InvalidOperationException("U04 incorrectly accepted " + check);
            }
            PersonalHaloEvidence Packet(params PersonalHaloLeaf[] list) => new PersonalHaloEvidence {
                version = 2, direct = true, state = list.Length == 0 ? "VerifiedAbsent" : "VerifiedPresent",
                head = head, leaves = list
            };
            PersonalHaloLeaf Inner(string path) => new PersonalHaloLeaf { path = path, material = "actor_halo", vertices = 6 };
            PersonalHaloLeaf Outer(string path) => new PersonalHaloLeaf { path = path, material = "outer_halo", vertices = 4 };
            var proof = Packet(Inner(leaves[0]), Outer(leaves[1]));
            string packetFile = Environment.GetEnvironmentVariable("KIVOTOS_U04_KOTLIN_FIXTURE");
            if (!string.IsNullOrEmpty(packetFile))
            {
                var wire = JsonUtility.FromJson<OriginalStickerProof>(File.ReadAllText(packetFile));
                proof = wire.halo;
                bones = wire.paths;
                Need(wire.actor == "actor" && wire.cut == "cut" && wire.body.SequenceEqual(new[] { "body" }) &&
                    proof?.version == 2 && proof.Paths().SequenceEqual(leaves) &&
                    proof.leaves[0].vertices == 6 && proof.leaves[1].vertices == 4, "actual Kotlin-produced wire fields");
            }

            var scene = new GameObject("U04 fixture");
            Transform Node(Transform parent, string name)
            {
                var t = new GameObject(name).transform;
                t.SetParent(parent, false);
                return t;
            }
            Mesh MakeMesh(int count) => new Mesh {
                vertices = Enumerable.Range(0, count).Select(i => new Vector3(i % 2, i / 2, 0)).ToArray(),
                triangles = new[] { 0, 1, 2 }
            };
            var inner = MakeMesh(6);
            var outer = MakeMesh(4);
            var alternate = MakeMesh(6);
            var innerMat = new Material(Shader.Find("Hidden/InternalErrorShader")) { name = "actor_halo" };
            var outerMat = new Material(Shader.Find("Hidden/InternalErrorShader")) { name = "outer_halo" };
            var cutinMat = new Material(innerMat) { name = "actor_halo_Cutin" };
            var irrelevantMat = new Material(innerMat) { name = "hat_material" };

            MeshRenderer Rigid(Transform parent, string name, Mesh mesh, Material material)
            {
                var node = Node(parent, name).gameObject;
                node.AddComponent<MeshFilter>().sharedMesh = mesh;
                var r = node.AddComponent<MeshRenderer>();
                r.sharedMaterial = material;
                return r;
            }
            (Transform root, Transform skull, SkinnedMeshRenderer body, MeshRenderer a, MeshRenderer b) Build(string name)
            {
                var root = Node(scene.transform, name);
                root.gameObject.AddComponent<Animator>();
                var skull = Node(root, head);
                var body = Node(root, "body").gameObject.AddComponent<SkinnedMeshRenderer>();
                body.sharedMesh = inner; body.rootBone = skull; body.bones = new[] { skull };
                var a = Rigid(Node(skull, "Halo_Position"), "halo", inner, innerMat);
                var b = Rigid(Node(skull, "Halo_Position_2"), "halo", outer, outerMat);
                return (root, skull, body, a, b);
            }
            try
            {
                var player = scene.AddComponent<CutInPlayer>();
                var actor = Build("Live");
                var reference = Build("Authored");
                player.performer = actor.root.gameObject;
                player.originalModel = reference.root;
                MeshRenderer[] Read(PersonalHaloEvidence packet, string[] paths = null, string[] suppliedBones = null) =>
                    player.SourceRings(actor.root, new Renderer[] { actor.body }, suppliedBones ?? bones,
                        packet, paths ?? packet.Paths(), out _);
                var aFilter = actor.a.GetComponent<MeshFilter>();
                var bFilter = actor.b.GetComponent<MeshFilter>();
                Need(Read(proof).SequenceEqual(new[] { actor.a, actor.b }), "distinct materials and sizes are not flattened");
                actor.b.gameObject.SetActive(false);
                Need(Read(proof)[1] == actor.b, "inactive renderer retains its identity");
                actor.b.gameObject.SetActive(true);
                actor.a.sharedMaterial = cutinMat;
                Need(Read(proof)[0] == actor.a, "same authored material's exact Cutin variant");
                actor.a.sharedMaterial = innerMat;
                Need(Read(Packet(Outer(leaves[1]), Inner(leaves[0]))).SequenceEqual(new[] { actor.b, actor.a }),
                    "relative path, not list position, identifies each mesh");
                Reject(() => Read(Packet(Outer(leaves[0]), Inner(leaves[1]))), "swapped declared shape and material");
                Reject(() => Read(Packet(Inner(leaves[0]), Outer(leaves[0]))), "duplicate proof path");
                Reject(() => Read(proof, new[] { leaves[1], leaves[0] }), "different legacy array cannot override leaf identity");
                Reject(() => Read(Packet(Inner(leaves[0]))), "unlisted second actual renderer");
                Reject(() => Read(Packet()), "forged positive empty claim");
                Reject(() => Read(proof, suppliedBones: bones.Concat(new[] { leaves[0] }).ToArray()), "duplicate bone-path binding");
                Reject(() => Read(proof, suppliedBones: bones.Where(b => b != leaves[1]).ToArray()), "missing declared physical path");
                var emptyChip = Packet();
                emptyChip.version = 1;
                Reject(() => Read(emptyChip), "incompatible host version");
                proof.version = 0; // no old or unspecified rows can silently downgrade a V2 grant
                Reject(() => Read(proof), "unversioned positive packet");
                proof.version = 2;

                actor.a.sharedMaterial = outerMat;
                actor.b.sharedMaterial = innerMat;
                Reject(() => Read(proof), "swapped runtime materials despite same-prefab meshes");
                actor.a.sharedMaterial = innerMat;
                actor.b.sharedMaterial = outerMat;
                aFilter.sharedMesh = outer; bFilter.sharedMesh = inner;
                Reject(() => Read(proof), "swapped runtime geometry");
                aFilter.sharedMesh = alternate; bFilter.sharedMesh = outer;
                Reject(() => Read(proof), "same dimensions but replacement mesh is not the authored object");
                aFilter.sharedMesh = inner;
                reference.a.sharedMaterial = outerMat;
                Reject(() => Read(proof), "wrong authored material at the validated path");
                reference.a.sharedMaterial = innerMat;

                var duplicate = Rigid(actor.a.transform.parent, "halo", inner, innerMat);
                Reject(() => Read(proof), "same-name sibling");
                DestroyImmediate(duplicate.gameObject);
                var hidden = Rigid(Node(actor.skull, "Extra"), "halo", outer, outerMat);
                hidden.gameObject.SetActive(false);
                Reject(() => Read(proof), "unlisted inactive halo in a recursive branch");
                DestroyImmediate(hidden.transform.parent.gameObject);
                var prop = Rigid(Node(actor.skull, "Other prop"), "hat", outer, irrelevantMat);
                Need(Read(proof).Length == 2 && !prop.forceRenderingOff, "non-halo prop is not claimed");
                actor.b.name = "different";
                Reject(() => Read(proof), "missing exact renderer path");
                actor.b.name = "halo";
                actor.body.bones = new[] { reference.skull };
                Reject(() => Read(proof), "same-name head outside the verified body palette");
                actor.body.bones = new[] { actor.skull };
                var slot = actor.b.transform.parent;
                slot.gameObject.AddComponent<Animator>();
                Reject(() => Read(proof), "renderer belongs to a different animator");
                DestroyImmediate(slot.GetComponent<Animator>());
                var wrongComponent = slot.gameObject.AddComponent<SkinnedMeshRenderer>();
                wrongComponent.sharedMesh = outer;
                wrongComponent.sharedMaterial = outerMat;
                Reject(() => Read(proof), "undeclared nested skinned halo is not a rigid leaf");
                DestroyImmediate(wrongComponent);
                proof.direct = false;
                Reject(() => Read(proof), "direct path cannot be relabeled as FollowTarget");
                proof.direct = true;
                Need(Read(proof).Length == 2, "restoring only the real components restores the original proof");
                if (!string.IsNullOrEmpty(packetFile)) Debug.Log("KIVOTOS_U04_KOTLIN_JSON_OK");
                Debug.Log("KIVOTOS_U04_DISTINCT_HALO_CHECKS_OK");
            }
            finally
            {
                DestroyImmediate(scene);
                DestroyImmediate(inner); DestroyImmediate(outer); DestroyImmediate(alternate);
                DestroyImmediate(innerMat); DestroyImmediate(outerMat); DestroyImmediate(cutinMat); DestroyImmediate(irrelevantMat);
            }
        }
    }
}
#endif
