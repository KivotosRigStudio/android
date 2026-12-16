#if UNITY_EDITOR
using System;
using System.IO;
using System.Linq;
using UnityEngine;
using UnityEngine.Playables;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using UnityEngine.Timeline;

namespace Kivotos
{
    public sealed partial class CutInPlayer
    {
        static void StickerAssert(bool ok, string detail)
        {
            if (!ok) throw new InvalidOperationException("Sticker fixture: " + detail);
        }

        // Synthetic source-independent Editor contract. No assets, app, JNI, login or server.
        public static void RunActorStickerChecks()
        {
            static void Reject(Action operation)
            {
                try { operation(); }
                catch (InvalidDataException) { return; }
                throw new InvalidOperationException("Sticker accepted ambiguous ownership");
            }
            var scene = new GameObject("Sticker proof fixture");
            var owner = new GameObject("Owner");
            var timeline = ScriptableObject.CreateInstance<TimelineAsset>();
            var clip = new AnimationClip { name = "Finite original" };
            var mesh = new Mesh
            {
                vertices = new[] { Vector3.zero, Vector3.up, Vector3.right },
                triangles = new[] { 0, 1, 2 }, bindposes = new[] { Matrix4x4.identity },
                boneWeights = Enumerable.Repeat(new BoneWeight { boneIndex0 = 0, weight0 = 1 }, 3).ToArray()
            };
            var mat = new Material(Shader.Find("Hidden/InternalErrorShader")) { name = "Proof_Halo" };
            var player = owner.AddComponent<CutInPlayer>();
            GameObject Child(string name, Transform parent = null)
            {
                var node = new GameObject(name) { layer = 6 };
                node.transform.SetParent(parent ? parent : scene.transform, false);
                return node;
            }
            MeshRenderer Rigid(string name, Transform parent = null)
            {
                var leaf = Child(name, parent);
                leaf.AddComponent<MeshFilter>().sharedMesh = mesh;
                var renderer = leaf.AddComponent<MeshRenderer>();
                renderer.sharedMaterial = mat;
                return renderer;
            }
            try
            {
                var performer = Child("Primary");
                var animator = performer.AddComponent<Animator>();
                var director = performer.AddComponent<PlayableDirector>();
                director.playOnAwake = false;
                var track = timeline.CreateTrack<AnimationTrack>(null, "Physical");
                var window = track.CreateClip(clip);
                window.duration = 1;
                director.playableAsset = timeline;
                director.SetGenericBinding(track, animator);
                var head = Child("Head", performer.transform).transform;
                var body = Child("Body", performer.transform).AddComponent<SkinnedMeshRenderer>();
                body.sharedMesh = mesh;
                body.rootBone = head;
                body.bones = new[] { head };
                var socket = Child("HaloRoot", performer.transform).transform;
                var ring = Rigid("Ring", socket);
                var other = Rigid("Mounted stage prop", head);
                var lens = Child("Camera").AddComponent<Camera>();
                lens.cullingMask = 1 << 6;
                lens.layerCullDistances = Enumerable.Repeat(15f, 32).ToArray();
                lens.clearFlags = CameraClearFlags.Skybox;
                var post = lens.gameObject.AddComponent<UniversalAdditionalCameraData>();
                post.renderPostProcessing = true;
                var light = Child("Only original layer").AddComponent<Light>();
                light.cullingMask = 1 << 6;
                uint originalRendering = body.renderingLayerMask;
                int originalLight = light.cullingMask;
                player.performer = performer;
                player.director = director;
                var cameraFixture = Child("Capture cameras", performer.transform);
                try
                {
                    var overlay = Child("Overlay", cameraFixture.transform).AddComponent<Camera>();
                    overlay.gameObject.AddComponent<UniversalAdditionalCameraData>().renderType = CameraRenderType.Overlay;
                    overlay.depth = 10;
                    var wide = Child("Wide", cameraFixture.transform).AddComponent<Camera>();
                    var close = Child("Close", cameraFixture.transform).AddComponent<Camera>();
                    wide.depth = 0;
                    close.depth = 1;
                    StickerAssert(player.SceneExportLens() == close, "must capture the visible base camera");
                    close.enabled = false;
                    StickerAssert(player.SceneExportLens() == wide, "must follow an active camera cut");
                    wide.enabled = false;
                    Reject(() => player.SceneExportLens());
                    var recorder = cameraFixture.AddComponent<ActorStickerCamera>();
                    recorder.SubmitVerified(() => recorder.sawIsolatedPass = true);
                    Reject(() => recorder.SubmitVerified(() => { })); // stale receipt from prior pass
                    Reject(() => recorder.SubmitVerified(() => { })); // black pass omitted
                    recorder.SubmitVerified(() => recorder.sawIsolatedPass = true);
                    Reject(() => recorder.SubmitVerified(() => { })); // white pass omitted
                }
                finally { DestroyImmediate(cameraFixture); }
                player.halo = new HaloBinding { head = "Head" };
                player.haloHead = head;
                player.haloRoot = socket;
                var proof = new OriginalStickerProof {
                    actor = "Exact", cut = "One", body = new[] { "Body" },
                    paths = new[] { "", "Body", "Head", "Head/HaloRoot", "Head/HaloRoot/Ring" },
                    halo = new PersonalHaloEvidence {
                        version = 2, state = "VerifiedPresent", head = "Head", leaves = new[] {
                            new PersonalHaloLeaf { path = "Head/HaloRoot/Ring", material = "Proof_Halo", vertices = 3 }
                        }
                    }
                };
                StickerSubject Resolve() => player.OriginalSubject(timeline, proof, "Exact", "One");
                Reject(() => Resolve()); // even today's GetGenericBinding is not proof of authorship
                player.frozenNativeBindings[track] = animator;
                var original = Resolve();
                StickerAssert(original.leaves.SequenceEqual(new Renderer[] { body, ring }), "primary identity");
                proof.halo.state = "Unproven";
                Reject(() => Resolve());
                proof.halo.state = "VerifiedPresent";
                proof.cut = "Different";
                Reject(() => Resolve());
                proof.cut = "One";
                var second = timeline.CreateTrack<AnimationTrack>(null, "Ambiguous");
                second.CreateClip(clip).duration = 1;
                director.SetGenericBinding(second, animator);
                Reject(() => Resolve());
                var receiver = Child("Receiver");
                var replacementBody = Child("Chosen skin", receiver.transform).AddComponent<SkinnedMeshRenderer>();
                var detached = Rigid("Detached follower");
                var haloPose = new LiveHaloPose { owner = receiver.transform, receiver = detached.transform };
                player.liveLinkRequested = true;
                player.replacement = receiver;
                player.liveCast = new LiveCast {
                    root = receiver, personalHaloPose = haloPose, lanes = new[] {
                        new LiveRenderLane { visual = new Renderer[] { replacementBody } },
                        new LiveRenderLane { visual = new Renderer[] { detached }, haloPose = haloPose }
                    }
                };
                var recast = player.RecastSubject();
                StickerAssert(recast.leaves.SequenceEqual(new Renderer[] { replacementBody, detached }), "actual recast incl detached halo");
                var hair = Child("Hair", receiver.transform).AddComponent<SkinnedMeshRenderer>();
                var cutaway = Child("Close-up");
                var closeBody = Child("Close-up skin", cutaway.transform).AddComponent<SkinnedMeshRenderer>();
                player.liveCast.lanes[0].visual = new Renderer[] { replacementBody, hair };
                player.liveCast.nextShot = new LiveCast {
                    root = cutaway, lanes = new[] { new LiveRenderLane { visual = new Renderer[] { closeBody } } }
                };
                StickerAssert(player.RecastSubject().leaves.SequenceEqual(
                    new Renderer[] { replacementBody, hair, detached, closeBody }), "split costume and subsequent shot");
                player.liveCast.haloNotice = "preview only";
                Reject(() => player.RecastSubject());
                player.liveCast.haloNotice = null;
                player.liveCast.lanes[1].visual[0] = other;
                Reject(() => player.RecastSubject());
                var leaves = new Renderer[] { body, ring };
                void Restored()
                {
                    StickerAssert(body.gameObject.layer == 6 && ring.gameObject.layer == 6 &&
                        body.renderingLayerMask == originalRendering && light.cullingMask == originalLight &&
                        lens.cullingMask == 1 << 6 && post.renderPostProcessing && lens.clearFlags == CameraClearFlags.Skybox &&
                        !body.forceRenderingOff && body.enabled && !other.forceRenderingOff && other.gameObject.layer == 6,
                        "layer / light / lens / authored visibility restore");
                }
                void During(int mask, float[] distances)
                {
                    int layer = body.gameObject.layer;
                    StickerAssert(mask == 1 << layer && ring.gameObject.layer == layer && layer >= 8 && layer <= 30 &&
                        (light.cullingMask & mask) == mask && (light.cullingMask & originalLight) == originalLight &&
                        body.renderingLayerMask == originalRendering && distances[layer] == 15f &&
                        (mask & (1 << other.gameObject.layer)) == 0 && !body.forceRenderingOff, "positive draw list");
                }
                ActorStickerCamera.Isolate(lens, leaves, During);
                Restored();
                bool thrown = false;
                try
                {
                    ActorStickerCamera.Isolate(lens, leaves, (m, d) => { During(m, d); throw new IOException(); });
                }
                catch (IOException) { thrown = true; }
                StickerAssert(thrown, "injected render rejection");
                Restored();
                body.forceRenderingOff = true;
                ring.enabled = false;
                ActorStickerCamera.Isolate(lens, leaves, (m, d) => StickerAssert(m == 0, "authored hidden frame"));
                StickerAssert(body.forceRenderingOff && !ring.enabled, "never force-enable actors");
                Debug.Log("KIVOTOS_STICKER_EDITOR_CONTRACT_OK");
            }
            finally
            {
                player.liveCast = null;
                player.performer = null;
                player.director = null;
                player.replacement = null;
                DestroyImmediate(owner);
                DestroyImmediate(scene);
                DestroyImmediate(clip);
                DestroyImmediate(timeline);
                DestroyImmediate(mat);
                DestroyImmediate(mesh);
            }
        }

        // Explicitly selected, graphics-enabled synthetic fixture; no game resources.
        // The foreground material is fully opaque. Any partial alpha is coverage only.
        public static void RunActorStickerCoverageGraphicsChecks()
        {
            StickerAssert(SystemInfo.graphicsDeviceType != GraphicsDeviceType.Null &&
                QualitySettings.activeColorSpace == ColorSpace.Linear, "linear graphics required");
            const int bw = 65, bh = 49, width = 54, height = 42; // odd center crop in both axes
            var resolveShader = Resources.Load<Shader>("ActorStickerResolve");
            var subjectShader = Shader.Find("Universal Render Pipeline/Unlit");
            StickerAssert(resolveShader && resolveShader.isSupported && !UnityEditor.ShaderUtil.ShaderHasError(resolveShader)
                && subjectShader && subjectShader.isSupported, "fixture shaders");
            var scene = new GameObject("Sticker coverage synthetic lab");
            var buffers = scene.AddComponent<CutInPlayer>();
            var matte = new Material(subjectShader);
            var resolve = new Material(resolveShader);
            var mesh = new Mesh();
            var saved = RenderTexture.active;
            bool srgb = GL.sRGBWrite;
            var previousAsync = UnityEditor.ShaderUtil.allowAsyncCompilation;
            ActorStickerCamera isolated = null;
            GameObject Part(string name)
            {
                var go = new GameObject(name) { layer = 6 };
                go.transform.SetParent(scene.transform, false);
                return go;
            }
            try
            {
                UnityEditor.ShaderUtil.allowAsyncCompilation = false;
                StickerAssert(ActorStickerArea.Fits(bw, bh, SystemInfo.maxTextureSize) &&
                    buffers.EnsureCaptureTargets(bw, bh, width, height, true), "cannot allocate bounded 2x");
                var src = buffers.exportTarget;
                var dst = buffers.exportDisplay;
                var bytes = buffers.exportPixels;
                StickerAssert(src.width == bw * 2 && src.height == bh * 2 && src.antiAliasing == 1 &&
                    src.filterMode == FilterMode.Point && buffers.exportArea &&
                    dst.width == width && dst.height == height && bytes.width == width && bytes.height == height &&
                    buffers.EnsureCaptureTargets(bw, bh, width, height, true) &&
                    buffers.exportTarget == src && buffers.exportDisplay == dst && buffers.exportPixels == bytes,
                    "2x spatial footprint, same PNG dimensions or target reuse");
                matte.SetColor("_BaseColor", Color.green);
                // Slanted and asymmetric. Double-sided indices make API culling conventions irrelevant.
                mesh.vertices = new[] { new Vector3(-.51f, -.31f, 0), new Vector3(.46f, -.43f, 0),
                    new Vector3(.30f, .36f, 0) };
                mesh.triangles = new[] { 0, 1, 2, 0, 2, 1 };
                mesh.RecalculateBounds();
                var leaf = Part("Opaque slanted silhouette");
                leaf.AddComponent<MeshFilter>().sharedMesh = mesh;
                var marking = leaf.AddComponent<MeshRenderer>();
                marking.sharedMaterial = matte;
                var lens = Part("Untouched preview lens").AddComponent<Camera>();
                lens.transform.localPosition = Vector3.back * 3;
                lens.orthographic = true;
                lens.orthographicSize = 1;
                lens.aspect = (float)bw / bh;
                lens.clearFlags = CameraClearFlags.SolidColor;
                lens.backgroundColor = Color.magenta;
                lens.cullingMask = 1 << 6;
                var post = lens.gameObject.AddComponent<UniversalAdditionalCameraData>();
                post.renderPostProcessing = true;
                try { lens.targetTexture = src; lens.Render(); }
                finally { lens.targetTexture = null; RenderTexture.active = saved; GL.sRGBWrite = srgb; }
                isolated = ActorStickerCamera.Create();
                int[] Shot()
                {
                    var white = RenderTexture.GetTemporary(src.descriptor);
                    white.filterMode = src.filterMode;
                    try
                    {
                        isolated.Render(lens, src, new Renderer[] { marking }, white);
                        ResolveStickerArea(src, white, dst, resolve, bw, bh, width, height);
                    }
                    finally { RenderTexture.ReleaseTemporary(white); }
                    StickerAssert(GL.sRGBWrite == srgb && lens.enabled && lens.backgroundColor == Color.magenta &&
                        lens.cullingMask == 1 << 6 && post.renderPostProcessing && !lens.targetTexture && leaf.layer == 6,
                        "preview lens, sRGB and layers restore");
                    RenderTexture.active = dst;
                    bytes.ReadPixels(new Rect(0, 0, width, height), 0, 0, false);
                    RenderTexture.active = saved;
                    var rgba = bytes.GetRawTextureData<Color32>();
                    var packed = new int[rgba.Length];
                    int empty = 0, soft = 0, inside = 0;
                    double mass = 0, momentX = 0, momentY = 0;
                    for (int i = 0; i < rgba.Length; i++)
                    {
                        Color32 v = rgba[i];
                        packed[i] = (v.a << 24) | (v.r << 16) | (v.g << 8) | v.b;
                        if (v.a == 0)
                        {
                            empty++;
                            StickerAssert(v.r < 2 && v.g < 2 && v.b < 2, "uncovered pixel contaminated");
                        }
                        else
                        {
                            mass += v.a;
                            momentX += v.a * (i % width + .5);
                            momentY += v.a * (i / width + .5);
                            StickerAssert(v.g > 244 && v.r < 3 && v.b < 3, "edge color darkened");
                            if (v.a == 255) inside++;
                            else
                            {
                                soft++;
                                StickerAssert(Math.Abs(v.a - 64) <= 1 || Math.Abs(v.a - 128) <= 1 ||
                                    Math.Abs(v.a - 191) <= 1, "non-area coverage on opaque triangle");
                            }
                        }
                    }
                    StickerAssert(empty > 800 && inside > 80 && soft > 12, "missing transparent, opaque or subpixel coverage");
                    StickerAssert(rgba[0].a == 0 && rgba[width * (height - 1) + width - 1].a == 0,
                        "center crop is off");
                    var center = (mesh.vertices[0] + mesh.vertices[1] + mesh.vertices[2]) / 3;
                    StickerAssert(Math.Abs(momentX / mass - (width * .5 + center.x * bh / 2)) < 1 &&
                        Math.Abs(momentY / mass - (height * .5 + center.y * bh / 2)) < 1, "crop orientation/mount changed");
                    Debug.Log($"KIVOTOS_STICKER_AREA_SYNTHETIC clear={empty} soft={soft} solid={inside}");
                    return packed;
                }
                StickerAssert(Shot().SequenceEqual(Shot()), "repeated resolved render differs");
                // Force the same fallback allocation used after a size/format/budget
                // rejection, without provoking a large allocation or a GPU failure.
                StickerAssert(!ActorStickerArea.Fits(1920, 1080, SystemInfo.maxTextureSize) &&
                    buffers.EnsureCaptureTargets(bw, bh, width, height, false), "could not select 1x fallback");
                var original = buffers.exportTarget;
                var originalDisplay = buffers.exportDisplay;
                var originalBytes = buffers.exportPixels;
                StickerAssert(!src && !dst && !bytes && original && original.width == bw && original.height == bh &&
                    original.antiAliasing == 1 && !buffers.exportArea &&
                    originalDisplay.width == width && originalDisplay.height == height &&
                    originalBytes.width == width && originalBytes.height == height, "switch to 1x released 2x without resizing PNG");
                // The 1x production fallback still uses the two-matte shader.
                var fallbackWhite = RenderTexture.GetTemporary(original.descriptor);
                fallbackWhite.filterMode = original.filterMode;
                try
                {
                    isolated.Render(lens, original, new Renderer[] { marking }, fallbackWhite);
                    ResolveStickerArea(original, fallbackWhite, originalDisplay, resolve, bw, bh, width, height);
                }
                finally
                {
                    resolve.SetTexture("_StickerWhite", null);
                    RenderTexture.ReleaseTemporary(fallbackWhite);
                }
                RenderTexture.active = originalDisplay;
                originalBytes.ReadPixels(new Rect(0, 0, width, height), 0, 0, false);
                RenderTexture.active = saved;
                var baseline = originalBytes.GetRawTextureData<Color32>();
                int clean = 0, covered = 0;
                for (int i = 0; i < baseline.Length; i++)
                {
                    var v = baseline[i];
                    if (v.a == 0 && v.r < 2 && v.g < 2 && v.b < 2) clean++;
                    if (v.a == 255 && v.g > 244) covered++;
                }
                StickerAssert(clean > 800 && covered > 80, "fallback lost clean backdrop or opaque actor color");
                buffers.ReleaseCapture();
                StickerAssert(!original && !originalDisplay && !originalBytes && !buffers.exportTarget &&
                    !buffers.exportDisplay && !buffers.exportPixels && !buffers.exportArea, "final release");
                Debug.Log("KIVOTOS_STICKER_AREA_ACCEPTANCE_OK 2x=soft+clean+color 1x=unchanged dimensions=preserved resources=released");
            }
            finally
            {
                RenderTexture.active = saved;
                GL.sRGBWrite = srgb;
                UnityEditor.ShaderUtil.allowAsyncCompilation = previousAsync;
                if (isolated) DestroyImmediate(isolated.gameObject);
                buffers.ReleaseCapture();
                DestroyImmediate(scene);
                DestroyImmediate(mesh);
                DestroyImmediate(matte);
                DestroyImmediate(resolve);
            }
        }

        // Separately selected graphics-enabled Editor fixture after the C4 Studio URP is
        // initialized. Never run as an implicit build hook or as a -nographics test.
        public static void RunActorStickerGraphicsChecks()
        {
            StickerAssert(SystemInfo.graphicsDeviceType != GraphicsDeviceType.Null &&
                GraphicsSettings.currentRenderPipeline is UniversalRenderPipelineAsset, "Studio URP graphics required");
            var world = new GameObject("Synthetic sticker lab");
            var mesh = new Mesh
            {
                vertices = new[] { new Vector3(-.4f,-.4f), new Vector3(.4f,-.4f),
                    new Vector3(.4f,.4f), new Vector3(-.4f,.4f) },
                triangles = new[] { 0, 2, 1, 0, 3, 2 }, normals = Enumerable.Repeat(Vector3.back, 4).ToArray(),
                bindposes = new[] { Matrix4x4.identity },
                boneWeights = Enumerable.Repeat(new BoneWeight { boneIndex0 = 0, weight0 = 1 }, 4).ToArray()
            };
            var target = new RenderTexture(64, 64, 24, RenderTextureFormat.ARGBHalf, RenderTextureReadWrite.Linear);
            var capture = new Texture2D(64, 64, TextureFormat.RGBAHalf, false, true);
            var display = new RenderTexture(64, 64, 0, RenderTextureFormat.ARGB32, RenderTextureReadWrite.sRGB);
            var pixels = new Texture2D(64, 64, TextureFormat.RGBA32, false);
            var half = new Material(Shader.Find("Universal Render Pipeline/Unlit"));
            var previousAsync = UnityEditor.ShaderUtil.allowAsyncCompilation;
            var lit = new Material(Shader.Find("Universal Render Pipeline/Lit"));
            var flat = new Material(Shader.Find("Universal Render Pipeline/Unlit"));
            var active = RenderTexture.active;
            ActorStickerCamera isolated = null;
            GameObject Part(string name)
            {
                var go = new GameObject(name) { layer = 6 };
                go.transform.SetParent(world.transform, false);
                return go;
            }
            MeshRenderer Panel(string name, Vector3 position, Vector3 scale)
            {
                var go = Part(name);
                go.transform.localPosition = position;
                go.transform.localScale = scale;
                go.AddComponent<MeshFilter>().sharedMesh = mesh;
                var marker = go.AddComponent<MeshRenderer>();
                marker.sharedMaterial = flat;
                return marker;
            }
            try
            {
                UnityEditor.ShaderUtil.allowAsyncCompilation = false;
                StickerAssert(QualitySettings.activeColorSpace == ColorSpace.Linear &&
                    lit.shader.isSupported && flat.shader.isSupported && !RenderSettings.fog, "linear un-fogged fixture scene");
                // Use URP's actual source-over variant, not premultiplied test texels or
                // synthetic CPU alpha. This tests a transfer, not the blend of every game shader.
                half.SetOverrideTag("RenderType", "Transparent");
                half.EnableKeyword("_SURFACE_TYPE_TRANSPARENT");
                half.SetFloat("_Surface", 1f);
                half.SetFloat("_Blend", 0f);
                half.SetFloat("_SrcBlend", (float)BlendMode.SrcAlpha);
                half.SetFloat("_DstBlend", (float)BlendMode.OneMinusSrcAlpha);
                half.SetFloat("_SrcBlendAlpha", (float)BlendMode.One);
                half.SetFloat("_DstBlendAlpha", (float)BlendMode.OneMinusSrcAlpha);
                half.SetFloat("_ZWrite", 0f);
                half.SetColor("_BaseColor", new Color(0f, 0f, 1f, .5f));
                half.renderQueue = (int)RenderQueue.Transparent;
                lit.SetColor("_BaseColor", Color.white);
                lit.SetFloat("_Smoothness", 0f);
                flat.SetColor("_BaseColor", Color.green);
                var actor = Part("Synthetic selected skin").AddComponent<SkinnedMeshRenderer>();
                actor.sharedMesh = mesh;
                actor.bones = new[] { world.transform };
                actor.rootBone = world.transform;
                actor.localBounds = new Bounds(Vector3.zero, Vector3.one);
                actor.updateWhenOffscreen = true;
                actor.sharedMaterial = lit;
                var halo = Panel("Proven accent", new Vector3(0, .75f, 0), new Vector3(.6f, .18f, 1));
                halo.sharedMaterial = half;
                // In front of the actor and on the exact same original layer. A layer-only
                // source lens, post leakage or stale target would cover the actor and all corners.
                var stage = Panel("Independent opaque geometry", Vector3.back, Vector3.one * 4);
                var lamp = Part("Masked key").AddComponent<Light>();
                lamp.type = LightType.Directional;
                lamp.cullingMask = 1 << 6;
                lamp.color = Color.red;
                lamp.intensity = 4f;
                var lens = Part("Real frame").AddComponent<Camera>();
                lens.transform.localPosition = Vector3.back * 3;
                lens.orthographic = true;
                lens.orthographicSize = 1f;
                lens.aspect = 1;
                lens.clearFlags = CameraClearFlags.SolidColor;
                lens.backgroundColor = Color.magenta;
                lens.cullingMask = 1 << 6;
                var post = lens.gameObject.AddComponent<UniversalAdditionalCameraData>();
                post.renderPostProcessing = true;
                // A batch Editor can enter before any camera has initialized the SRP.
                // The fixture owns this camera; no application camera is ever used for warmup.
                try
                {
                    lens.targetTexture = target;
                    lens.Render();
                }
                finally { lens.targetTexture = null; RenderTexture.active = active; }
                StickerAssert(RenderPipelineManager.currentPipeline is UniversalRenderPipeline, "URP not initialized");
                isolated = ActorStickerCamera.Create();
                void Shoot(params Renderer[] list)
                {
                    isolated.Render(lens, target, list);
                    StickerAssert(RenderTexture.active == active && !lens.targetTexture && lens.enabled &&
                        lens.cullingMask == 1 << 6 && lens.backgroundColor == Color.magenta &&
                        post.renderPostProcessing && actor.gameObject.layer == 6 && halo.gameObject.layer == 6 &&
                        stage.gameObject.layer == 6 && actor.sharedMaterial == lit && actor.enabled && !actor.forceRenderingOff &&
                        lamp.cullingMask == 1 << 6, "graphics transaction restore");
                    RenderTexture.active = target;
                    capture.ReadPixels(new Rect(0, 0, 64, 64), 0, 0, false);
                    RenderTexture.active = active;
                }
                Color Center() => capture.GetPixel(32, 32);
                Shoot(stage); // positive control: same-layer scene really can cover this offscreen lens
                StickerAssert(capture.GetPixel(2, 2).a > .99f && Center().g > .9f, "foreground control");
                bool aborted = false;
                try
                {
                    ActorStickerCamera.Isolate(lens, new Renderer[] { actor, halo }, (mask, _) =>
                    {
                        StickerAssert((lamp.cullingMask & mask) == mask && actor.gameObject.layer != 6 &&
                            halo.gameObject.layer == actor.gameObject.layer, "pre-abort layer isolation");
                        throw new IOException("Injected draw interruption");
                    });
                }
                catch (IOException) { aborted = true; }
                StickerAssert(aborted && actor.gameObject.layer == 6 && halo.gameObject.layer == 6 &&
                    lamp.cullingMask == 1 << 6 && !actor.forceRenderingOff && !halo.forceRenderingOff &&
                    post.renderPostProcessing && lens.enabled && lens.cullingMask == 1 << 6, "rollback after abort");
                // A successful real camera request immediately follows the injected abort.
                Shoot(actor, halo);
                var red = Center();
                int row = capture.GetPixel(32, 56).a > capture.GetPixel(32, 7).a ? 56 : 7;
                var partial = capture.GetPixel(32, row);
                StickerAssert(red.a > .99f && capture.GetPixel(2, 2).a < .001f &&
                    capture.GetPixel(62, 62).a < .001f && red.r > red.g + .2f &&
                    Mathf.Abs(partial.a - .5f) < .002f && Mathf.Abs(partial.b - .5f) < .025f &&
                    partial.r < .01f && partial.g < .01f, "opaque skin, half halo and empty alpha");
                // Exercise the exact C4 center-crop transfer on an equal-size frame.
                Graphics.Blit(target, display, Vector2.one, Vector2.zero);
                RenderTexture.active = display;
                pixels.ReadPixels(new Rect(0, 0, 64, 64), 0, 0, false);
                RenderTexture.active = active;
                var rgba = pixels.GetRawTextureData<Color32>();
                Color32 Read(int x, int y) => rgba[(63 - y) * 64 + x];
                var ring = Read(32, 7).a > Read(32, 56).a ? Read(32, 7) : Read(32, 56);
                var clear = Read(2, 2);
                var solid = Read(32, 32);
                StickerAssert(clear.a == 0 && clear.r < 3 && clear.g < 3 && clear.b < 3 &&
                    solid.a == 255 && Math.Abs(ring.a - 127.5f) < 1f &&
                    Math.Abs(Mathf.GammaToLinearSpace(ring.b / 255f) - .5f) < .025f &&
                    ring.r < 3 && ring.g < 3, "ARGBHalf to ARGB32 sRGB to RGBA32");
                Debug.Log($"KIVOTOS_STICKER_EDITOR_SAMPLES alpha={clear.a}/{ring.a}/{solid.a}" +
                    $" blue={ring.b} rollback=ok lightRed={red.r:F3}");
                lamp.enabled = false;
                Shoot(actor);
                StickerAssert(Center().r + .2f < red.r && capture.GetPixel(32, 56).a < .001f &&
                    capture.GetPixel(32, 7).a < .001f, "masked key light reached skin and halo omitted on request");
                Shoot();
                StickerAssert(capture.GetPixels().All(c => c.a < .001f), "empty frame must not contain stale target");
                Debug.Log("KIVOTOS_STICKER_EDITOR_GRAPHICS_OK");
            }
            finally
            {
                RenderTexture.active = active;
                UnityEditor.ShaderUtil.allowAsyncCompilation = previousAsync;
                if (isolated) DestroyImmediate(isolated.gameObject);
                DestroyImmediate(world);
                target.Release();
                DestroyImmediate(target);
                DestroyImmediate(capture);
                display.Release();
                DestroyImmediate(display);
                DestroyImmediate(pixels);
                DestroyImmediate(half);
                DestroyImmediate(lit);
                DestroyImmediate(flat);
                DestroyImmediate(mesh);
            }
        }
    }
}
#endif
