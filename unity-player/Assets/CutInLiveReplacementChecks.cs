#if UNITY_EDITOR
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
        // Material-free contract fixture; a future isolated release Editor may
        // run it as a separate entry or alongside existing replacement checks.
        public static void RunOriginalDonorIdentityChecks()
        {
            var owner = new GameObject("Fixture Donor");
            var external = new GameObject("Controlled Prefab (not yet in donor tree)");
            var wanted = ScriptableObject.CreateInstance<TimelineAsset>();
            var decoy = ScriptableObject.CreateInstance<TimelineAsset>();
            wanted.name = decoy.name = "Same label, different serialized timeline";
            PlayableDirector New(Transform parent, string label, TimelineAsset asset)
            {
                var go = new GameObject(label);
                go.transform.SetParent(parent, false);
                var d = go.AddComponent<PlayableDirector>();
                d.playOnAwake = false;
                d.playableAsset = asset;
                return d;
            }
            void Check(bool ok, string test)
            {
                if (!ok) throw new InvalidOperationException("Native cut identity fixture: " + test);
            }
            void Reject(GameObject go, string test)
            {
                try { SelectOriginalDirector(go, wanted); }
                catch (InvalidDataException) { return; }
                throw new InvalidOperationException("Native cut unexpectedly selected " + test);
            }
            try
            {
                // Controls are resolved by Timeline after primary selection.
                New(external.transform, "Ex_Root", wanted);
                var root = New(owner.transform, " Ex_Root ", decoy);
                var real = New(owner.transform, "Exact owned director", wanted);
                real.gameObject.SetActive(false);
                Check(SelectOriginalDirector(owner, wanted) == real, "exact object wins even before camera activation");
                real.transform.SetAsFirstSibling();
                Check(SelectOriginalDirector(owner, wanted) == real, "hierarchy traversal order must not matter");
                var twin = New(owner.transform, "Another director", wanted);
                Reject(owner, "two Directors using the same actual asset");
                twin.playableAsset = decoy;
                real.playableAsset = decoy;
                Check(SelectOriginalDirector(owner, wanted) == root, "normal unique shared cut host stays selectable");
                var fallback = New(owner.transform, "ex_root", null);
                Reject(owner, "two unrelated shared-cut hosts");
                root.name = "NamedLikeTheWrongCut";
                Check(SelectOriginalDirector(owner, wanted).name == "ex_root", "known single external cut host");
                DestroyImmediate(root.gameObject);
                fallback.name = "not a cut host";
                Reject(owner, "unverified nested path with only an unrelated same-named asset");
                UnityEngine.Debug.Log("KIVOTOS_ORIGINAL_CUT_IDENTITY_CHECKS_OK");
            }
            finally
            {
                DestroyImmediate(owner);
                DestroyImmediate(external);
                DestroyImmediate(wanted);
                DestroyImmediate(decoy);
            }
        }

        // Run in a separate Editor clone:
        // Unity -batchmode -nographics -projectPath ... -executeMethod Kivotos.CutInPlayer.RunLiveReplacementChecks -quit
        public static void RunLiveReplacementChecks()
        {
            static void Need(bool success, string what)
            {
                if (!success) throw new InvalidOperationException("Live EX smoke: " + what);
            }
            static Transform Node(Transform parent, string name)
            {
                var go = new GameObject(name);
                go.transform.SetParent(parent, false);
                return go.transform;
            }
            static void Reject(Action action, string what)
            {
                try { action(); }
                catch (InvalidDataException) { return; }
                throw new InvalidOperationException("Live EX accepted an unsafe case: " + what);
            }
            var graph = new GameObject("Isolated Live EX Graph");
            var models = new GameObject("Isolated Receiver Prefab Fixture");
            var owner = new GameObject("Isolated CutInPlayer");
            var timeline = ScriptableObject.CreateInstance<TimelineAsset>();
            var clip = new AnimationClip { name = "Authored original subject", frameRate = 30 };
            var mesh = new Mesh
            {
                vertices = new[] { Vector3.zero, Vector3.up, Vector3.right },
                triangles = new[] { 0, 1, 2 },
                bindposes = new[] { Matrix4x4.identity },
                boneWeights = Enumerable.Repeat(new BoneWeight { boneIndex0 = 0, weight0 = 1 }, 3).ToArray()
            };
            var sourceMat = new Material(Shader.Find("Hidden/InternalErrorShader")) { name = "ActorB_Halo" };
            var receiverMat = new Material(Shader.Find("Hidden/InternalErrorShader")) { name = "IndependentCostume_Halo" };
            CutInPlayer player = null;
            PlayableDirector author = null;
            LiveCast fixtureCast = null;
            void DisposeCast()
            {
                if (fixtureCast == null) return;
                foreach (var lane in fixtureCast.lanes) lane.Restore();
                if (fixtureCast.root) DestroyImmediate(fixtureCast.root);
                fixtureCast = null;
            }
            try
            {
                SkinnedMeshRenderer Skin(Transform parent, string name, Transform attach)
                {
                    var skin = Node(parent, name).gameObject.AddComponent<SkinnedMeshRenderer>();
                    skin.sharedMesh = mesh;
                    skin.bones = new[] { attach };
                    skin.rootBone = attach;
                    return skin;
                }
                MeshRenderer Rigid(Transform parent, string name)
                {
                    var node = Node(parent, name);
                    node.gameObject.AddComponent<MeshFilter>().sharedMesh = mesh;
                    return node.gameObject.AddComponent<MeshRenderer>();
                }
                player = owner.AddComponent<CutInPlayer>();
                player.performer = graph;
                var group = Node(graph.transform, "Real moving parent");
                group.localPosition = new Vector3(17, 5, -1);
                group.localRotation = Quaternion.Euler(3, 55, 0);
                group.localScale = new Vector3(2, 1, 4);
                var original = Node(group, "Original Model");
                var srcRig = Node(original, "Skeleton");
                var srcBip = Node(srcRig, "Root");
                var body = Skin(original, "Proven Body", srcBip);
                var aircraft = Rigid(original, "Scene Aircraft");
                var tablet = Skin(original, "Scene Tablet", srcBip); // a scene prop can share body bones
                var nativeHalo = Rigid(Node(original, "HaloRoot"), "Physical Halo");
                nativeHalo.sharedMaterial = sourceMat;
                nativeHalo.transform.localRotation = Quaternion.Euler(9, 25, 71);
                nativeHalo.transform.localPosition = new Vector3(.06f, -.11f, .42f);
                nativeHalo.transform.localScale = new Vector3(1.1f, .9f, .7f);
                var donorPrefab = Node(models.transform, "Uninstantiated B");
                var rest = Rigid(Node(donorPrefab, "HaloRoot"), nativeHalo.name);
                rest.sharedMaterial = sourceMat;
                rest.transform.SetLocalPositionAndRotation(nativeHalo.transform.localPosition, nativeHalo.transform.localRotation);
                rest.transform.localScale = nativeHalo.transform.localScale;
                player.performer = original.gameObject;
                player.haloRoot = nativeHalo.transform.parent;
                player.haloHead = srcBip;
                player.halo = new HaloBinding { head = "Skeleton/Root", position = Vector3.up, rotation = Quaternion.identity };
                Node(original, "Source Camera").gameObject.AddComponent<Camera>();
                Node(original, "Source Particles").gameObject.AddComponent<ParticleSystem>().Stop();
                var animator = original.gameObject.AddComponent<Animator>();
                author = graph.AddComponent<PlayableDirector>();
                author.playOnAwake = false;
                player.director = author;
                var lane = timeline.CreateTrack<AnimationTrack>(null, "Selected actual animator");
                var timed = lane.CreateClip<AnimationPlayableAsset>();
                timed.start = 0;
                timed.duration = 1;
                clip.SetCurve("Skeleton/Root", typeof(Transform), "localPosition.x", AnimationCurve.Linear(0, 0, 1, 2));
                ((AnimationPlayableAsset)timed.asset).clip = clip;
                author.playableAsset = timeline;
                author.SetGenericBinding(lane, animator);
                player.frozenNativeBindings[lane] = animator;
                author.RebuildGraph();
                author.Play();
                author.Pause();
                author.time = .5;
                author.Evaluate();

                // The real CE1 regression: Unity prefab root and Android/FBX rig root can have
                // different names, and a same-named child is not necessarily the owning model.
                var recipient = Node(models.transform, "Prefab Runtime Shell");
                var dstBip = Node(Node(recipient, "Skeleton"), "Root");
                var targetBody = Skin(recipient, "Actor Body and Hat", dstBip);
                var unwantedDesk = Skin(recipient, "Private Chair", dstBip);
                var unwantedFloat = Rigid(recipient, "Private Fishing Float");
                var targetHalo = Rigid(Node(recipient, "HaloRoot"), "Different Costume");
                targetHalo.sharedMaterial = receiverMat;
                targetHalo.transform.SetLocalPositionAndRotation(new Vector3(.01f, -.21f, .3f), Quaternion.Euler(45, 72, 5));
                targetHalo.transform.localScale = new Vector3(.73f, .73f, .75f);
                const string headPath = "Skeleton/Root";
                var bRingProof = new PersonalHaloEvidence
                {
                    version = 2, state = "VerifiedPresent", head = headPath, leaves = new[] {
                        new PersonalHaloLeaf { path = headPath + "/HaloRoot/Physical Halo", material = sourceMat.name, vertices = mesh.vertexCount }
                    }
                };
                var aRingProof = new PersonalHaloEvidence
                {
                    version = 2, state = "VerifiedPresent", head = headPath, leaves = new[] {
                        new PersonalHaloLeaf { path = headPath + "/HaloRoot/Different Costume", material = receiverMat.name, vertices = mesh.vertexCount }
                    }
                };
                var emptyProof = new PersonalHaloEvidence
                {
                    version = 2, state = "VerifiedAbsent", head = headPath, emptyBranchSize = 1,
                    leaves = Array.Empty<PersonalHaloLeaf>()
                };
                var evidence = new LiveHaloEvidence { source = bRingProof, receiver = aRingProof };
                Node(recipient, "Receiver Camera").gameObject.AddComponent<Camera>();
                Node(recipient, "Receiver Light").gameObject.AddComponent<Light>();
                Node(recipient, "Receiver Animator").gameObject.AddComponent<Animator>();
                Node(recipient, "Receiver Director").gameObject.AddComponent<PlayableDirector>();

                Renderer[] originals = { body, aircraft, tablet, nativeHalo };
                Need(originals.All(r => !r.forceRenderingOff), "unmodified original mode");
                const string follow = "Skeleton/Root/HaloRoot";
                string[] paths = { "", "Skeleton", "Skeleton/Root", follow, "Proven Body", follow + "/Physical Halo" };
                string[] receiverPaths = { "", "Skeleton", "Skeleton/Root", "Actor Body and Hat", follow, follow + "/Different Costume" };
                int[] required = { 0, 2 };
                string[] namesA = { "Actor Body and Hat" }, namesB = { "Proven Body" };
                string[] ownRing = { receiverPaths[5] }, donorRing = { paths[5] }, none = Array.Empty<string>();
                LiveCast Build(string[] aPaths, string[] bPaths, string[] aHalo, string[] bHalo, string mount = "") =>
                    player.BuildLiveCast(timeline, recipient.gameObject, mount, paths, receiverPaths, required,
                        new int[paths.Length], bPaths, aPaths, bHalo, aHalo, _ => { },
                        donorPrefab: donorPrefab.gameObject, haloEvidence: evidence); // no GPU shader checks in this structural test
                Need(IsCanonicalRecipientPrefabAddress("assets/_mx/addressableasset/character/ch0218/ch0218.prefab", "ch0218") &&
                    !IsCanonicalRecipientPrefabAddress("assets/standin/ch0218.prefab", "ch0218") &&
                    !IsCanonicalRecipientPrefabAddress("assets/ch0218/x/ch0218.prefab", "ch0218"), "canonical installed recipient address");
                Need(ResolveRecipientRoot(recipient.gameObject, receiverPaths, namesA) == recipient,
                    "renamed physical prefab root still binds its own native body");
                var misleading = Node(models.transform, recipient.name);
                var e = Node(Node(misleading, "Skeleton"), "Root");
                var wrong = Skin(misleading, "Actor Body and Hat", dstBip); // same visible name, external palette
                Need(ResolveRecipientRoot(models, receiverPaths, namesA) == recipient, "reject distinct actor owned bones, not labels");
                wrong.bones = new[] { e };
                wrong.rootBone = e;
                Reject(() => ResolveRecipientRoot(models, receiverPaths, namesA), "two structurally valid same-name roots");
                DestroyImmediate(misleading.gameObject);
                Reject(() => Build(namesA, namesB, none, none), "unproven source path cannot silently retain original");
                Reject(() => Build(namesA, namesB, ownRing, donorRing, "not the actual original mount"), "unproven mount");
                nativeHalo.sharedMaterial = receiverMat;
                Need(MatchesHalo(nativeHalo, bRingProof.leaves[0], rest.transform, true, true) &&
                    !MatchesHalo(nativeHalo, bRingProof.leaves[0], null, false, true),
                    "a Timeline material swap keeps the original prefab halo mesh");
                nativeHalo.sharedMaterial = sourceMat;
                aRingProof.leaves[0].material = sourceMat.name;
                fixtureCast = Build(namesA, namesB, ownRing, donorRing);
                Need(fixtureCast.haloNotice != null && fixtureCast.personalHaloPose == null &&
                    fixtureCast.Visuals.Count() == 1, "ambiguous A is body-only instead of B's halo or rejection");
                player.PresentLiveCast(fixtureCast);
                Need(nativeHalo.forceRenderingOff && !tablet.forceRenderingOff,
                    "only positively identified B halo masked in preview");
                DisposeCast();
                aRingProof.leaves[0].material = receiverMat.name;
                var extra = Rigid(nativeHalo.transform.parent, "Cut-specific effect");
                Reject(() => Build(namesA, namesB, ownRing, donorRing), "ambiguous additional scene visual");
                Need(!extra.forceRenderingOff && !nativeHalo.forceRenderingOff, "no mutation while rejecting");
                DestroyImmediate(extra.gameObject);
                player.originalModel = donorPrefab;
                var localAnimator = nativeHalo.gameObject.AddComponent<Animator>();
                Reject(() => Build(namesA, namesB, ownRing, donorRing), "unmatched halo Animator");
                var restAnimator = rest.gameObject.AddComponent<Animator>();
                fixtureCast = Build(namesA, namesB, ownRing, donorRing);
                player.PresentLiveCast(fixtureCast);
                Need(nativeHalo.forceRenderingOff && fixtureCast.personalHaloPose != null, "authored halo Animator");
                DisposeCast();
                DestroyImmediate(localAnimator);
                DestroyImmediate(restAnimator);
                player.originalModel = null;
                Reject(() => Build(new[] { "missing renderer" }, namesB, none, none), "unproven body");
                var duplicate = Rigid(original, "Proven Body");
                Reject(() => Build(namesA, namesB, none, none), "duplicate exact path");
                DestroyImmediate(duplicate.gameObject);
                author.ClearGenericBinding(lane);
                Reject(() => Build(namesA, namesB, none, none), "unbound original performer");
                author.SetGenericBinding(lane, animator);
                author.RebuildGraph();
                author.Play();
                author.Pause();
                author.time = .5;
                author.Evaluate();

                fixtureCast = Build(namesA, namesB, ownRing, donorRing);
                Need(fixtureCast.root.transform.parent == original.parent, "single original parent, no doubled rig-root transform");
                Need(fixtureCast.root.GetComponentsInChildren<Renderer>(true).Length == 2, "only actor body plus proved halo");
                Need(!fixtureCast.root.GetComponentsInChildren<Camera>(true).Any() &&
                    !fixtureCast.root.GetComponentsInChildren<Light>(true).Any() &&
                    !fixtureCast.root.GetComponentsInChildren<Animator>(true).Any() &&
                    !fixtureCast.root.GetComponentsInChildren<PlayableDirector>(true).Any(), "no recipient scene behaviours");
                Need(!fixtureCast.root.transform.Find(unwantedDesk.name) && !fixtureCast.root.transform.Find(unwantedFloat.name),
                    "recipient equipment absent, not hidden on original");
                Need(!body.forceRenderingOff && !nativeHalo.forceRenderingOff, "no mutation before first accepted full pose");
                ReadLivePose(fixtureCast);
                Need(Math.Abs(fixtureCast.readPose[20] - srcBip.localPosition.x) < .0001f,
                    "native evaluated Real Animator local translation sampled");
                Need(fixtureCast.readPose.Skip(30).Take(10).All(float.IsNaN), "unbound optional virtual path is never zero/rest dust");
                Need(targetBody.sharedMesh == fixtureCast.Visuals.First().GetComponent<SkinnedMeshRenderer>().sharedMesh,
                    "native receiver mesh, no substitutes");
                var renderedCamera = original.Find("Source Camera").GetComponent<Camera>();
                var matrix = renderedCamera.worldToCameraMatrix;
                player.PresentLiveCast(fixtureCast);
                Need(body.forceRenderingOff && nativeHalo.forceRenderingOff && !aircraft.forceRenderingOff &&
                    !tablet.forceRenderingOff, "only original body and halo replaced");
                var newRing = fixtureCast.lanes[1].visual.Single();
                var inverse = Matrix4x4.TRS(rest.transform.localPosition, rest.transform.localRotation, rest.transform.localScale).inverse;
                var ownLocal = Matrix4x4.TRS(targetHalo.transform.localPosition, targetHalo.transform.localRotation, targetHalo.transform.localScale);
                void CheckRing()
                {
                    var expected = nativeHalo.localToWorldMatrix * inverse * ownLocal;
                    for (int k = 0; k < 16; k++)
                        Need(Mathf.Abs(expected[k] - newRing.localToWorldMatrix[k]) < .0002f, "exact live halo affine");
                    Need(newRing.sharedMaterial == receiverMat && nativeHalo.sharedMaterial == sourceMat &&
                        newRing.GetComponent<MeshFilter>().sharedMesh == targetHalo.GetComponent<MeshFilter>().sharedMesh &&
                        !newRing.transform.IsChildOf(original) && !fixtureCast.writeBones[5], "independent receiver visual");
                }
                CheckRing();
                var start = nativeHalo.transform.localPosition;
                nativeHalo.transform.localPosition = new Vector3(1, -3, 4);
                player.PresentLiveCast(fixtureCast);
                CheckRing();
                nativeHalo.transform.localPosition = start;
                player.PresentLiveCast(fixtureCast);
                CheckRing();
                nativeHalo.enabled = false;
                player.PresentLiveCast(fixtureCast);
                Need(newRing.forceRenderingOff && !fixtureCast.lanes[0].visual[0].forceRenderingOff,
                    "halo-off does not hide the body");
                nativeHalo.enabled = true;
                body.enabled = false;
                player.PresentLiveCast(fixtureCast);
                Need(!IsLiveVisualShown(fixtureCast, fixtureCast.lanes[0].visual[0]) &&
                    IsLiveVisualShown(fixtureCast, fixtureCast.lanes[1].visual[0]), "body-off retains independently authored halo-on");
                body.enabled = true;
                player.PresentLiveCast(fixtureCast);
                Need(IsLiveVisualShown(fixtureCast, fixtureCast.lanes[0].visual[0]) &&
                    matrix == renderedCamera.worldToCameraMatrix, "reverse visibility and shared camera preserved");
                DisposeCast();
                Need(originals.All(r => !r.forceRenderingOff), "rollback leaves original renderer flags unchanged");

                // Verified absence must come from the actual empty followed slot, including inactive objects.
                var savedA = targetHalo.transform.parent;
                var savedB = nativeHalo.transform.parent;
                targetHalo.transform.SetParent(models.transform, false);
                // Stand-in for a loaded missing game MonoBehaviour; its FxFollower identity comes
                // from the synthetic serialized proof on Kotlin, not this stand-in type.
                savedA.gameObject.AddComponent<CutInPlayer>();
                savedB.gameObject.AddComponent<CutInPlayer>();
                evidence.receiver = emptyProof;
                fixtureCast = Build(namesA, namesB, none, donorRing);
                player.PresentLiveCast(fixtureCast);
                Need(fixtureCast.haloNotice == null && fixtureCast.Visuals.Count() == 1 &&
                    nativeHalo.forceRenderingOff && !aircraft.forceRenderingOff,
                    "verified absent A suppresses only B personal halo, complete body swap");
                DisposeCast();
                evidence.source = emptyProof;
                Reject(() => Build(namesA, namesB, none, none), "positive empty claim contradicted by runtime B mesh");
                nativeHalo.transform.SetParent(models.transform, false);
                fixtureCast = Build(namesA, namesB, none, none);
                player.PresentLiveCast(fixtureCast);
                Need(fixtureCast.haloNotice == null && fixtureCast.lanes.Length == 1 && !nativeHalo.forceRenderingOff &&
                    !tablet.forceRenderingOff, "both verified absent leaves whole original scene untouched");
                DisposeCast();
                // A's personal halo must not be fabricated at a never-rendered B anchor, but body preview still works.
                targetHalo.transform.SetParent(savedA, false);
                evidence.receiver = aRingProof;
                fixtureCast = Build(namesA, namesB, ownRing, none);
                player.PresentLiveCast(fixtureCast);
                Need(fixtureCast.haloNotice != null && fixtureCast.lanes.Length == 1 && !nativeHalo.forceRenderingOff,
                    "B verified absent, A present: not exported, no fabricated renderer");
                DisposeCast();
                evidence.source = new PersonalHaloEvidence { version = 2, state = "2", head = headPath,
                    leaves = Array.Empty<PersonalHaloLeaf>() };
                Reject(() => Build(namesA, namesB, ownRing, none), "invalid enum does not grant absent or renderer ownership");
                evidence.source = bRingProof;
                nativeHalo.transform.SetParent(savedB, false);

                // U03/U04: a real head mount is independent of B's optional follower.
                var absentB = new PersonalHaloEvidence { version = 2, direct = true, state = "VerifiedAbsent",
                    head = headPath, leaves = Array.Empty<PersonalHaloLeaf>() };
                savedB.SetParent(models.transform, false);
                savedA.SetParent(models.transform, false);
                var d0 = Rigid(Node(dstBip, "Offset0"), "Ring");
                var d1 = Rigid(Node(dstBip, "Offset1"), "Ring");
                d0.sharedMaterial = d1.sharedMaterial = receiverMat;
                d0.transform.parent.localPosition = Vector3.left;
                d1.transform.parent.localPosition = Vector3.right;
                var directPaths = new[] { headPath + "/Offset0/Ring", headPath + "/Offset1/Ring" };
                var fullTarget = receiverPaths.Concat(directPaths).ToArray();
                evidence.source = absentB;
                evidence.receiver = new PersonalHaloEvidence { version = 2, direct = true, state = "VerifiedPresent",
                    head = headPath, leaves = directPaths.Select(path =>
                        new PersonalHaloLeaf { path = path, material = receiverMat.name, vertices = mesh.vertexCount }).ToArray() };
                LiveCast BuildDirect(string[] leaves) => player.BuildLiveCast(timeline, recipient.gameObject,
                    "", paths, fullTarget, required, new int[fullTarget.Length], namesB, namesA,
                    evidence.source.direct ? none : donorRing, leaves, _ => { }, donorPrefab: donorPrefab.gameObject,
                    haloEvidence: evidence);
                fixtureCast = BuildDirect(directPaths);
                player.PresentLiveCast(fixtureCast);
                Need(fixtureCast.Visuals.Count() == 3 && fixtureCast.haloNotice == null &&
                    fixtureCast.lanes.Skip(1).All(l => !l.visual[0].forceRenderingOff), "B absent, both direct A leaves on");
                var headCopy = fixtureCast.writeBones[2];
                headCopy.localPosition = new Vector3(3, 7, 8);
                player.PresentLiveCast(fixtureCast);
                Need(Vector3.Distance(fixtureCast.lanes[1].visual[0].transform.position,
                    headCopy.TransformPoint(Vector3.left)) < .0001f, "physical A head offset retained");
                DisposeCast();
                fixtureCast = BuildDirect(new[] { directPaths[0], directPaths[0] });
                Need(fixtureCast.haloNotice != null && fixtureCast.Visuals.Count() == 1,
                    "duplicate direct leaf does not throw Single or qualify");
                DisposeCast();
                savedB.SetParent(original, false);
                evidence.source = bRingProof;
                fixtureCast = BuildDirect(directPaths);
                nativeHalo.enabled = false;
                player.PresentLiveCast(fixtureCast);
                Need(fixtureCast.Visuals.Count() == 3 && fixtureCast.lanes.Skip(1).All(l => l.visual[0].forceRenderingOff),
                    "one source ring gates two attached receiver leaves");
                nativeHalo.enabled = true;
                DisposeCast();
                DestroyImmediate(d0.transform.parent.gameObject);
                DestroyImmediate(d1.transform.parent.gameObject);
                savedA.SetParent(recipient, false);
                evidence.receiver = aRingProof;
                // U05: original playback registers its follower before any export qualification.
                player.AddNestedFollower(original, new FollowOffset { head = headPath, position = new[] { 0f, 1f, 0f },
                    rotation = new[] { 0f, 0f, 0f, 1f } });
                Need(player.stickerSession == 0 && player.nestedHalos.Count == 1 && player.ApplyVisuals() &&
                    Vector3.Distance(savedB.position, srcBip.TransformPoint(Vector3.up)) < .001f, "unstickered original follower");
                player.nestedHalos.Clear();
                Reject(() => RequireShotCoverage(new[] { original, recipient }, t => t == original),
                    "incompatible later shot cannot leave B visible");
                Need(RequireShotCoverage(new[] { original, original, recipient }, t => true).Length == 2,
                    "all unique active shot owners retained");

                // U09: renderer groups remain independent, including a second
                // appearance for one region. A hidden proxy must stay hidden.
                var baseSkin = Skin(original, "Body Only", srcBip);
                var faceSkin = Skin(original, "Face Only", srcBip);
                var altSkin = Skin(original, "Face Cut", srcBip);
                var bodyVisual = Skin(recipient, "Receiver Body", dstBip);
                var faceVisual = Skin(recipient, "Receiver Face", dstBip);
                var regions = new LiveRenderLane {
                    source = new Renderer[] { baseSkin, faceSkin, altSkin }, sourceOriginallyForced = new bool[3],
                    visual = new Renderer[] { bodyVisual, faceVisual }, visualOriginallyEnabled = new[] { true, true },
                    shown = new bool[2], visibilitySources = VisibilitySources(3, 2, new[] { 30, 1, 1 }, new[] { 30, 1 }) };
                faceSkin.enabled = altSkin.enabled = false;
                regions.Present(_ => false);
                Need(!bodyVisual.forceRenderingOff && faceVisual.forceRenderingOff, "body on and head off");
                baseSkin.enabled = false; altSkin.enabled = true;
                regions.Present(_ => false);
                Need(bodyVisual.forceRenderingOff && !faceVisual.forceRenderingOff, "body off and alternate head on");

                // U02: a blend-only movement with reversed channel order, no TRS or mouth events.
                var fromMesh = Instantiate(mesh);
                var toMesh = Instantiate(mesh);
                try
                {
                    void Shape(Mesh subject, string name) =>
                        subject.AddBlendShapeFrame(name, 100, new[] { Vector3.up, Vector3.zero, Vector3.zero }, null, null);
                    Shape(fromMesh, "Blink"); Shape(fromMesh, "Smile");
                    Shape(toMesh, "Smile"); Shape(toMesh, "OnlyA"); Shape(toMesh, "Blink");
                    altSkin.sharedMesh = fromMesh;
                    faceVisual.sharedMesh = toMesh;
                    var links = MatchLiveMorphs(regions);
                    Need(links.Length == 2, "only same-named native channels");
                    faceVisual.SetBlendShapeWeight(1, 22f);
                    foreach (float value in new[] { 15f, 90f, 0f, 15f })
                    {
                        altSkin.SetBlendShapeWeight(1, value);
                        foreach (var link in links) link.Present(regions);
                        Need(faceVisual.GetBlendShapeWeight(0) == value && faceVisual.GetBlendShapeWeight(1) == 22f,
                            "mapped blend follows and A-only channel is untouched");
                    }
                }
                finally
                {
                    regions.Restore();
                    DestroyImmediate(fromMesh); DestroyImmediate(toMesh);
                    foreach (var skin in regions.source.Concat(regions.visual)) DestroyImmediate(skin.gameObject);
                }

                // U11: nearest pre-roll key includes reset and flip; an exact key wins.
                timed.clipIn = .5;
                AnimationEvent Tile(float at, string fn, int tile) =>
                    new AnimationEvent { time = at, functionName = fn, intParameter = tile };
                var flipped = Tile(.25f, "SetHorizontallyFlippedMouthTile", 101);
                var reset = Tile(.4f, "SetMouthTileToDefault", 0);
                player.CollectMouthEvents(timed, null, new[] { flipped });
                Need(player.mouthEvents.Single() == (0d, (int?)-101), "pre-roll flip");
                player.mouthEvents.Clear();
                player.CollectMouthEvents(timed, null, new[] { reset, flipped, Tile(.5f, "SetMouthTile", 202) });
                Need(player.mouthEvents.Count == 2 && !player.mouthEvents[0].tile.HasValue &&
                    player.mouthEvents[1].tile == 202 && player.mouthEvents[1].time == 0, "pre-roll reset then exact start");
                player.mouthEvents.Clear();
                timed.clipIn = 0;
                // U14: the stale instance can survive until end-of-frame.
                var permanent = Node(original, "Permanent").gameObject.AddComponent<Light>();
                player.prefabLights.Add(permanent);
                var oldLight = Node(original, "Early").gameObject.AddComponent<Light>();
                player.CollectCurrentLights();
                player.RetireControlledLights();
                var late = Node(original, "Late").gameObject.AddComponent<Light>();
                player.CollectCurrentLights();
                Need(player.lights.Contains(permanent) && player.lights.Contains(late) && !player.lights.Contains(oldLight),
                    "new control lights selected before old graph is destroyed");
                DestroyImmediate(oldLight.gameObject); DestroyImmediate(late.gameObject); DestroyImmediate(permanent.gameObject);
                UnityEngine.Debug.Log("KIVOTOS_U_REPAIRS_OK");

                // A renamed root/shell and an animated intermediate parent are intentional.
                original.name = "Original Serialized Shell (not FBX label)";
                srcRig.localPosition = new Vector3(-2, 4, 1);
                original.localRotation = Quaternion.Euler(41, 10, 7);
                original.localScale = new Vector3(2, 3, .6f);
                dstBip.localPosition = new Vector3(9, -2, 13);
                fixtureCast = Build(namesA, namesB, ownRing, donorRing);
                var dest = fixtureCast.writeBones[2];
                var align = AlignNativeAnchor(fixtureCast.root.transform, srcBip, dest);
                Need(align.before > 1 && align.after < .0002f &&
                    Vector3.Distance(srcBip.position, dest.position) < .0002f, "actual affine world seat exactly once");
                var secondAlign = AlignNativeAnchor(fixtureCast.root.transform, srcBip, dest);
                Need(secondAlign.before < .0002f && secondAlign.after < .0002f, "no additive seat correction");
                // One accepted packet, then a required donor bone disappears while a capture
                // owns the preview. The next tick must stop before BakeMesh or any JNI access.
                player.liveLinkRequested = true;
                player.liveCast = fixtureCast;
                player.replacement = fixtureCast.root;
                fixtureCast.sourceAnchor = srcBip;
                fixtureCast.receiverAnchor = dest;
                var eye = (SkinnedMeshRenderer)fixtureCast.lanes[0].visual[0];
                var proxy = Rigid(eye.transform, "Synthetic split eye");
                var eyeMesh = new Mesh();
                player.faceResources.Add(eyeMesh);
                player.splitEyes.Add((eye, proxy, eyeMesh, new Vector2[3]));
                var packet = new float[fixtureCast.poseSize];
                for (int i = 0; i < fixtureCast.writeBones.Length; i++)
                    for (int k = 6; k < 10; k++) packet[i * 10 + k] = 1;
                ReadLivePose(fixtureCast);
                player.ApplyLivePose(fixtureCast, packet, true);
                player.ready = true;
                Need(player.ApplyVisuals() && body.forceRenderingOff && !proxy.forceRenderingOff &&
                    eyeMesh.vertexCount == 3, "one valid packet and a live split-eye proxy");

                author.Play();
                author.time = .75;
                player.exporting = player.resumePreview = true;
                fixtureCast.readBones[2] = null;
                player.LateUpdate();
                string firstFailure = player.liveFailure;
                Need(firstFailure != null && firstFailure.Contains("原演员骨骼") && !player.ready &&
                    author.state != PlayState.Playing && !player.exporting && !player.resumePreview,
                    "bad pose closes playback and capture in the rejecting tick");
                Need(player.liveCast == null && !player.replacement && !eye && !proxy && !eyeMesh &&
                    player.splitEyes.Count == 0 && player.mouthAtlases.Count == 0 &&
                    player.faceResources.Count == 0 && originals.All(r => !r.forceRenderingOff),
                    "failed cast rolls back the donor and retires all clone references");
                fixtureCast = null;
                double stopped = author.time;
                for (int tick = 0; tick < 4; tick++)
                {
                    player.LateUpdate();
                    player.Toggle("");
                    player.Seek("100");
                    player.Replay("");
                    player.CaptureFrame("1,8,8,100000,stage");
                    player.EndCapture("");
                    player.RejectLiveCast(new InvalidDataException("secondary failure"));
                    Need(player.liveFailure == firstFailure && !player.ready && !player.capturing &&
                        !player.exporting && !player.exportTarget && author.time == stopped &&
                        author.state != PlayState.Playing, "late input cannot resume or recapture a failed scene");
                }
                UnityEngine.Debug.Log("KIVOTOS_LIVE_EX_REJECTION_CHECKS_OK");

                var next = lane.CreateClip<AnimationPlayableAsset>();
                ((AnimationPlayableAsset)next.asset).clip = clip;
                next.start = 1;
                next.duration = 1;
                var tail = lane.CreateClip<AnimationPlayableAsset>();
                ((AnimationPlayableAsset)tail.asset).clip = clip;
                tail.start = 2;
                tail.duration = 1;
                var pin = new PrimarySourceProof
                {
                    origin = "CHINA/73", actor = "fixture-donor", cut = "fixture-cut",
                    parts = Enumerable.Range(0, 3).Select(i => new SourcePart
                        { clip = clip.name, clipStart = i, clipDuration = 1, timeScale = 1 }).ToArray()
                };
                Need(player.ProveLiveSource(timeline, pin, pin.actor, pin.cut, "", paths, required, namesB) == original,
                    "three continuous original clips with a single physically bound actor are valid");
                var fake = timeline.CreateTrack<AnimationTrack>(null, "different stage helper, same clip shape");
                foreach (var part in pin.parts)
                {
                    var clone = fake.CreateClip<AnimationPlayableAsset>();
                    ((AnimationPlayableAsset)clone.asset).clip = clip;
                    clone.start = part.clipStart;
                    clone.duration = part.clipDuration;
                }
                Reject(() => player.ProveLiveSource(timeline, pin, pin.actor, pin.cut, "", paths, required, namesB),
                    "a duplicated authored animation signature is not resolved by a name or first match");
                author.SetGenericBinding(fake, Node(original, "Prop control").gameObject.AddComponent<Animator>());
                Need(player.ProveLiveSource(timeline, pin, pin.actor, pin.cut, "", paths, required, namesB) == original,
                    "an animated prop repeating the clip cannot replace the actor's physical skin");
                var recorded = timeline.CreateTrack<AnimationTrack>(null, "Recorded actor");
                Need(!HasActorMotion(recorded), "empty track has no actor motion");
                recorded.CreateInfiniteClip("Actor recording");
                recorded.infiniteClip.SetCurve("Skeleton/Root", typeof(Transform), "localPosition.x",
                    AnimationCurve.Linear(0, 0, 1, 1));
                Need(HasActorMotion(recorded), "infinite recording on the original Animator");
                recorded.muted = true;
                Need(!HasActorMotion(recorded), "muted recordings stay inactive");
                timeline.DeleteTrack(recorded);
                UnityEngine.Debug.Log("KIVOTOS_LIVE_EX_CHECKS_OK");
            }
            finally
            {
                DisposeCast();
                if (author) author.Stop();
                if (player) { player.performer = null; player.director = null; }
                DestroyImmediate(owner);
                DestroyImmediate(models);
                DestroyImmediate(graph);
                DestroyImmediate(timeline);
                DestroyImmediate(clip);
                DestroyImmediate(mesh);
                DestroyImmediate(sourceMat);
                DestroyImmediate(receiverMat);
            }
        }
    }
}
#endif
