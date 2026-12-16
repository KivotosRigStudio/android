using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using UnityEngine;
using UnityEngine.Playables;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using UnityEngine.Timeline;

namespace Kivotos
{
    public sealed partial class CutInPlayer : MonoBehaviour
    {
        const string Bridge = "io.github.kivotos.studio.UnityBundleBridge";
        readonly List<AssetBundle> bundles = new();
        readonly List<string> notes = new();
        AndroidJavaClass host;
        GameObject performer;
        bool nestedPerformer;
        PlayableDirector director;
        bool ready;
        bool exiting;
        GameObject replacement;
        [Serializable] sealed class Equipment
        {
            public string key;
            public string[] paths;
            public int target, source;
            public int[] shown;
            public float[] offset;
        }
        [Serializable] sealed class EquipmentSet { public Equipment[] items; }
        sealed class CastRig
        {
            public Transform[] nodes;
            public readonly List<(Transform[] nodes, int source)> equipment = new();
            public readonly List<(SkinnedMeshRenderer mesh, int offset, int count)> shapes = new();
        }
        readonly List<CastRig> cast = new();
        string[] roleClips;
        double posedAt = -1;

        static Transform[] InstantiateRig(GameObject model, string[] paths, Transform parent)
        {
            var instance = Instantiate(model, parent, false);
            // RigPlayback evaluates HaloRoot in its follow target's space.
            var haloPath = paths.FirstOrDefault(p => p.EndsWith("/HaloRoot", StringComparison.Ordinal));
            if (haloPath != null)
            {
                var head = instance.transform.Find(haloPath.Substring(0, haloPath.LastIndexOf('/')));
                instance.transform.Find("HaloRoot").SetParent(head, false);
            }
            var nodes = paths.Select(path => path == "" ? instance.transform : instance.transform.Find(path)).ToArray();
            var mapped = nodes.Where(t => t).ToHashSet();
            foreach (var animator in instance.GetComponentsInChildren<Animator>(true)) animator.enabled = false;
            foreach (var other in instance.GetComponentsInChildren<PlayableDirector>(true)) other.enabled = false;
            foreach (var child in instance.transform.Cast<Transform>())
                if (!mapped.Contains(child)) child.gameObject.SetActive(false);
            return nodes;
        }

        void AttachEquipment(CastRig rig, Equipment item)
        {
            var suffix = "/" + item.key + "/" + item.key + ".prefab";
            GameObject model = null;
            foreach (var bundle in bundles)
            {
                var path = bundle.GetAllAssetNames().FirstOrDefault(p => p.EndsWith(suffix, StringComparison.OrdinalIgnoreCase));
                if (path == null) continue;
                model = bundle.LoadAsset<GameObject>(path);
                break;
            }
            if (!model || !rig.nodes[item.target]) throw new InvalidDataException($"缺少挂载资源或挂点 · {item.key}");
            var mount = new GameObject(item.key).transform;
            mount.SetParent(rig.nodes[item.target], false);
            var p = item.offset;
            mount.SetLocalPositionAndRotation(new Vector3(p[0], p[1], p[2]), Quaternion.Euler(p[3], p[4], p[5]));
            mount.localScale = new Vector3(p[6], p[7], p[8]);
            var nodes = InstantiateRig(model, item.paths, mount);
            var shown = item.shown.Select(i => nodes[i]).Where(n => n).ToHashSet();
            if (shown.Count == 0) throw new InvalidDataException($"缺少挂载网格 · {item.key}");
            foreach (var renderer in nodes[0].GetComponentsInChildren<Renderer>(true))
                renderer.forceRenderingOff = !shown.Contains(renderer.transform);
            rig.equipment.Add((nodes, item.source));
        }

        static void ApplyPose(Transform[] nodes, float[] pose)
        {
            for (int i = 0; i < nodes.Length; i++)
            {
                var node = nodes[i];
                if (!node) continue;
                int k = i * 10;
                node.SetLocalPositionAndRotation(new Vector3(pose[k], pose[k + 1], pose[k + 2]),
                    new Quaternion(pose[k + 3], pose[k + 4], pose[k + 5], pose[k + 6]));
                node.localScale = new Vector3(pose[k + 7], pose[k + 8], pose[k + 9]);
            }
        }

        // All render/seek/export entries must stop in the same tick as a rejected pose.
        bool ApplyVisuals()
        {
            if (singleLens && !singleLens.isActiveAndEnabled) EnableSingleLens();
            if (refreshLights && performer) CollectCurrentLights();
            if (!liveLinkRequested)
            {
                ApplyLegacyReplacement();
                foreach (var (socket, head, position, rotation) in nestedHalos)
                    socket.SetPositionAndRotation(head.TransformPoint(position), head.rotation * rotation);
                UpdateMouth();
                return true;
            }
            if (liveFailure != null) return false;
            try
            {
                UpdateLiveCast(true);
                UpdateMouth();
                return true;
            }
            catch (Exception error)
            {
                RejectLiveCast(error);
                return false;
            }
        }

        void ApplyLegacyReplacement()
        {
            if (!replacement || posedAt == director.time) return;
            for (int role = 0; role < cast.Count; role++)
            {
                var pose = host.CallStatic<float[]>("replacementPose", (float)director.time, role);
                var rig = cast[role];
                if (roleClips.Length > 0) rig.nodes[0].gameObject.SetActive(pose.Length != 0);
                if (pose.Length == 0) continue;
                ApplyPose(rig.nodes, pose);
                for (int i = 0; i < rig.equipment.Count; i++)
                {
                    var (nodes, source) = rig.equipment[i];
                    ApplyPose(nodes, host.CallStatic<float[]>("equipmentPose", (float)director.time, role, i));
                    if (source < 0 || !nodes[source]) continue;
                    // Match StagePose.model: the selected donor anchor sits at the adjusted host socket.
                    var root = nodes[0];
                    var local = nodes[source].worldToLocalMatrix * root.localToWorldMatrix;
                    if (local.determinant == 0) continue;
                    root.SetLocalPositionAndRotation(local.GetPosition(), local.rotation);
                    root.localScale = local.lossyScale;
                }
                foreach (var (mesh, offset, count) in rig.shapes)
                    for (int i = 0; i < count; i++) mesh.SetBlendShapeWeight(i, pose[offset + i]);
            }
            posedAt = director.time;
        }

        [Serializable]
        sealed class FaceSettings
        {
            public string material, mouth, mouthMaterial;
            public bool sync, lift, separate;
            public int ownWidth, ownHeight, eyeWidth, eyeHeight, mouthWidth, mouthHeight, columns, rows;
            public float[] ownIris, eyeIris, mouthST;
        }

        sealed class MouthAtlas
        {
            public Texture texture;
            public Vector2 scale, offset;
            public float cols, rows;
            public string material;

            public bool Contains(int cell) => texture && texture.width > 1 && cell % 100 < cols && cell / 100 < rows &&
                (material != "ch0079_eyemouth" || cell is 100 or 101 or 200 or 201 or 202 or 203 or 300 or 301 or 302 or 303);
        }

        static string MaterialKey(Material m) => m.name.Replace(" (Instance)", "").ToLowerInvariant();
        static MouthAtlas ReadMouth(Material m)
        {
            var scale = m.GetTextureScale("_MouthTileTex");
            float Dimension(string name, float size) => m.HasProperty(name) ? m.GetFloat(name) :
                size == 0 ? 0 : Mathf.Round(4 / Mathf.Abs(size));
            return new MouthAtlas
            {
                material = MaterialKey(m),
                texture = m.GetTexture("_MouthTileTex"),
                scale = scale,
                offset = m.GetTextureOffset("_MouthTileTex"),
                cols = Dimension("_MouthTileCols", scale.x),
                rows = Dimension("_MouthTileRows", scale.y)
            };
        }

        static Material FindFace(SkinnedMeshRenderer[] meshes, string actor)
        {
            var faces = meshes.SelectMany(mesh => mesh.sharedMaterials)
                .Where(m => m && m.HasProperty("_MouthTileTex")).Distinct().ToArray();
            return faces.FirstOrDefault(m => m.name.StartsWith(actor + "_", StringComparison.OrdinalIgnoreCase))
                ?? (faces.Length == 1 ? faces[0] : null);
        }

        readonly List<UnityEngine.Object> faceResources = new();
        readonly List<(double time, int? tile)> mouthEvents = new();
        readonly List<(TimelineClip parent, TimelineClip segment)> nestedMotions = new();
        readonly List<(Material material, MouthAtlas preferred, MouthAtlas fallback)> mouthAtlases = new();
        readonly List<(SkinnedMeshRenderer source, MeshRenderer proxy, Mesh mesh, Vector2[] uv)> splitEyes = new();
        int mouthIndex = -2;

        Texture2D ReadFaceTexture(int index, int width, int height)
        {
            var data = host.CallStatic<byte[]>("facePixels", index);
            var texture = new Texture2D(width, height, TextureFormat.RGBA32, false) { wrapMode = TextureWrapMode.Clamp };
            texture.LoadRawTextureData(data);
            texture.Apply(false, index == 2);
            return texture;
        }

        static Color EyePixel(FaceSettings f, Texture2D own, Texture2D donor, float u, float v, int side)
        {
            var original = own.GetPixelBilinear(u, v);
            if (f.ownIris != null && f.ownIris.Length == 8)
            {
                bool inside = false;
                for (int i = 0; i < 8; i += 4)
                {
                    if (side != 0 && i / 4 + 1 != side) continue;
                    float x = (u - f.ownIris[i]) / (f.ownIris[i + 2] - f.ownIris[i]);
                    float y = (1 - v - f.ownIris[i + 1]) / (f.ownIris[i + 3] - f.ownIris[i + 1]);
                    if (x < -.001f || x > 1.001f || y < -.001f || y > 1.001f) continue;
                    u = Mathf.Lerp(f.eyeIris[i], f.eyeIris[i + 2], x);
                    v = 1 - Mathf.Lerp(f.eyeIris[i + 1], f.eyeIris[i + 3], y);
                    inside = true;
                    break;
                }
                if (!inside) return original;
            }
            var color = donor.GetPixelBilinear(u, v);
            float low = Mathf.Min(color.r, Mathf.Min(color.g, color.b));
            float spread = Mathf.Max(color.r, Mathf.Max(color.g, color.b)) - low;
            float neutral = 1 - Mathf.SmoothStep(0, 1, Mathf.InverseLerp(.012f, .045f, spread));
            float white = Mathf.Min(original.r, Mathf.Min(original.g, original.b));
            float alpha = color.a;
            color = Color.Lerp(color, original, neutral * Mathf.SmoothStep(0, 1, Mathf.InverseLerp(.76f, .9f, white)));
            if (f.lift) color = Color.Lerp(color, Color.white, neutral * Mathf.SmoothStep(0, 1, Mathf.InverseLerp(.015f, .145f, low)));
            color.a = alpha;
            return color;
        }

        Texture2D BorrowEyes(FaceSettings f)
        {
            var own = ReadFaceTexture(0, f.ownWidth, f.ownHeight);
            var donor = ReadFaceTexture(1, f.eyeWidth, f.eyeHeight);
            int width = Math.Max(f.ownWidth, f.eyeWidth), height = Math.Max(f.ownHeight, f.eyeHeight);
            var result = new Texture2D(width * (f.separate ? 3 : 1), height, TextureFormat.RGBA32, false) { wrapMode = TextureWrapMode.Clamp };
            var colors = new Color32[result.width * height];
            for (int side = f.separate ? 1 : 0; side <= (f.separate ? 2 : 0); side++)
                for (int y = 0; y < height; y++)
                    for (int x = 0; x < width; x++)
                        colors[y * result.width + side * width + x] = EyePixel(f, own, donor, (x + .5f) / width, (y + .5f) / height, side);
            result.SetPixels32(colors);
            result.Apply(false, true);
            Destroy(own);
            Destroy(donor);
            faceResources.Add(result);
            return result;
        }

        void SeparateEyes(SkinnedMeshRenderer source)
        {
            // One UV island on the actor can represent both eyes. A two-color donor needs distinct sampling
            // coordinates. BakeMesh retains the current pose even for non-readable Android bundle meshes.
            var sides = host.CallStatic<byte[]>("eyeSides");
            if (source.sharedMesh.vertexCount != sides.Length)
                throw new InvalidDataException($"角色 A 的双眼 UV 与网格不匹配 · {source.name}");
            var mesh = new Mesh { indexFormat = source.sharedMesh.indexFormat };
            mesh.MarkDynamic();
            source.BakeMesh(mesh);
            var uv = mesh.uv;
            for (int i = 0; i < sides.Length; i++)
                if (sides[i] != 0) uv[i].x = (sides[i] + uv[i].x) / 3;
            mesh.uv = uv;
            var child = new GameObject("Eye atlas", typeof(MeshFilter), typeof(MeshRenderer)) { layer = source.gameObject.layer };
            child.transform.SetParent(source.transform, false);
            child.GetComponent<MeshFilter>().sharedMesh = mesh;
            var proxy = child.GetComponent<MeshRenderer>();
            proxy.sharedMaterials = source.sharedMaterials;
            proxy.renderingLayerMask = source.renderingLayerMask;
            proxy.shadowCastingMode = source.shadowCastingMode;
            source.forceRenderingOff = true;
            splitEyes.Add((source, proxy, mesh, uv));
            faceResources.Add(mesh);
        }

        void CollectMouthEvents(TimelineClip segment, TimelineClip parent, AnimationEvent[] events)
        {
            // Clip the visible window in child time first. An outer Control's
            // clipIn can trim a second time, independently of the inner clip.
            double start = segment.start, end = segment.end;
            if (parent != null)
            {
                start = Math.Max(start, parent.clipIn);
                end = Math.Min(end, parent.clipIn + parent.duration * parent.timeScale);
            }
            if (!(end > start)) return;
            double Global(double t) => parent == null ? t : parent.start + (t - parent.clipIn) / parent.timeScale;
            bool prior = false;
            int? previous = null;
            foreach (var evt in events.OrderBy(e => e.time))
            {
                int? tile;
                switch (evt.functionName)
                {
                    case "SetMouthTile": tile = evt.intParameter; break;
                    case "SetHorizontallyFlippedMouthTile": tile = -Math.Abs(evt.intParameter); break;
                    case "SetMouthTileToDefault": tile = null; break;
                    default: continue;
                }
                double at = segment.start + (evt.time - segment.clipIn) / segment.timeScale;
                if (at < start - .000001) { prior = true; previous = tile; continue; }
                if (at > end + .000001) break;
                if (prior) { mouthEvents.Add((Global(start), previous)); prior = false; }
                mouthEvents.Add((Global(Math.Max(start, Math.Min(at, end))), tile));
            }
            if (prior) mouthEvents.Add((Global(start), previous));
        }

        void PrepareMouth(TimelineAsset timeline, SkinnedMeshRenderer[] meshes, SkinnedMeshRenderer[] donorMeshes)
        {
            var settings = JsonUtility.FromJson<FaceSettings>(host.CallStatic<string>("faceSettings"));
            var donor = FindFace(donorMeshes, performer.name);
            var root = performer.GetComponent<Animator>();
            bool IsBody(AnimationTrack track)
            {
                var bound = director.GetGenericBinding(track) as Animator;
                return bound && (bound == root || donorMeshes.Any(r =>
                    r.transform.IsChildOf(bound.transform) && donor && r.sharedMaterials.Contains(donor)));
            }
            void Collect(TimelineClip segment, TimelineClip parent = null)
            {
                var animation = (segment.asset as AnimationPlayableAsset)?.clip;
                if (animation) CollectMouthEvents(segment, parent, animation.events);
            }
            if (settings.sync)
            {
                foreach (var track in timeline.GetOutputTracks().OfType<AnimationTrack>().Where(t => !t.mutedInHierarchy && IsBody(t)))
                    foreach (var segment in track.GetClips()) Collect(segment);
                foreach (var (parent, segment) in nestedMotions) Collect(segment, parent);
            }
            if (mouthEvents.Count == 0 && settings.eyeWidth == 0 && settings.mouthWidth == 0 && settings.mouth != "动作 B") return;
            // At equal times, a key exactly at the trim must follow the prior state.
            var orderedMouth = mouthEvents.OrderBy(e => e.time).ToArray();
            mouthEvents.Clear();
            mouthEvents.AddRange(orderedMouth);
            var motion = donor ? ReadMouth(donor) : null;
            if (settings.mouth == "动作 B" && (motion == null || !motion.texture || motion.texture.width <= 1))
                throw new InvalidDataException($"动作 B 缺少嘴型图集 · {performer.name}");
            MouthAtlas selected = settings.mouth == "动作 B" ? motion : null;
            if (settings.mouthWidth > 0)
            {
                var texture = ReadFaceTexture(2, settings.mouthWidth, settings.mouthHeight);
                faceResources.Add(texture);
                selected = new MouthAtlas
                {
                    texture = texture, material = settings.mouthMaterial, cols = settings.columns, rows = settings.rows,
                    scale = new Vector2(settings.mouthST[0], settings.mouthST[1]),
                    offset = new Vector2(settings.mouthST[2], settings.mouthST[3])
                };
            }
            var eyes = settings.eyeWidth > 0 ? BorrowEyes(settings) : null;
            if (string.IsNullOrEmpty(settings.material))
            {
                var target = replacement ? FindFace(meshes, replacement.name.Replace("(Clone)", "")) : donor;
                if (target) settings.material = MaterialKey(target);
            }
            bool received = false;
            foreach (var mesh in meshes)
            {
                var materials = mesh.sharedMaterials;
                bool changed = false;
                for (int i = 0; i < materials.Length; i++)
                {
                    var original = materials[i];
                    if (!original || !original.HasProperty("_MouthTileTex") || MaterialKey(original) != settings.material) continue;
                    var own = ReadMouth(original);
                    var preferred = selected ?? own;
                    var fallback = settings.mouth == "自动" && replacement ? motion : null;
                    var instance = materials[i] = new Material(original);
                    faceResources.Add(instance);
                    if (eyes) instance.SetTexture("_MainTex", eyes);
                    mouthAtlases.Add((instance, preferred, fallback));
                    received = changed = true;
                }
                if (!changed) continue;
                mesh.sharedMaterials = materials;
                if (settings.separate) SeparateEyes(mesh);
            }
            if (!received && (eyes || selected != null)) throw new InvalidDataException("角色 A 缺少可替换的眼睛或嘴型材质");
        }

        void UpdateMouth()
        {
            foreach (var (source, proxy, mesh, uv) in splitEyes)
            {
                proxy.enabled = source.enabled;
                if (liveLinkRequested && liveCast != null)
                    proxy.forceRenderingOff = !IsLiveVisualShown(liveCast, source);
                if (!source.enabled || !source.gameObject.activeInHierarchy) continue;
                source.BakeMesh(mesh);
                mesh.uv = uv;
            }
            int idx = mouthEvents.FindLastIndex(e => e.time <= director.time + .000001);
            if (idx == mouthIndex) return;
            mouthIndex = idx;
            int? tile = idx >= 0 ? mouthEvents[idx].tile : null;
            foreach (var (material, preferred, fallback) in mouthAtlases)
            {
                int n = Math.Abs(tile ?? 0);
                var atlas = tile.HasValue && !preferred.Contains(n) && fallback != null && fallback.Contains(n) ? fallback : preferred;
                var scale = atlas.scale;
                var offset = atlas.offset;
                if (tile.HasValue && atlas.Contains(n))
                {
                    bool flip = tile.Value < 0;
                    scale.x = (flip ? -1 : 1) * Mathf.Abs(scale.x);
                    offset = new Vector2((n % 100 + (flip ? 1 : 0)) / atlas.cols, (n / 100) / atlas.rows);
                }
                material.SetTexture("_MouthTileTex", atlas.texture);
                material.SetTextureScale("_MouthTileTex", scale);
                material.SetTextureOffset("_MouthTileTex", offset);
            }
        }

        Light[] lights;
        bool refreshLights;
        readonly HashSet<Light> prefabLights = new();
        readonly HashSet<Light> retiredLights = new();

        void RetireControlledLights()
        {
            // Destroy() is deferred until frame end in a Player. A seek can
            // rebuild twice in that frame, while old prefab lights still exist.
            retiredLights.RemoveWhere(lamp => !lamp);
            foreach (var lamp in performer.GetComponentsInChildren<Light>(true))
                if (!prefabLights.Contains(lamp)) retiredLights.Add(lamp);
            refreshLights = true;
        }

        void CollectCurrentLights()
        {
            lights = performer.GetComponentsInChildren<Light>(true)
                .Where(lamp => lamp && !retiredLights.Contains(lamp)).ToArray();
            refreshLights = false;
        }
        Camera singleLens;

        void EnableSingleLens()
        {
            for (var node = singleLens.transform; node && node != performer.transform; node = node.parent)
                if (!node.gameObject.activeSelf) node.gameObject.SetActive(true);
            singleLens.enabled = true;
        }

        float nextProgress;
        int lastPosition = -1;

        void LateUpdate()
        {
            if (!ready || exiting) return;
            if (!ApplyVisuals()) return;
            CutInClock.Seconds = (float)director.time;
            if (haloHead && (!replacement || liveLinkRequested && liveCast?.personalHaloPose == null))
                haloRoot.SetPositionAndRotation(haloHead.TransformPoint(halo.position), haloHead.rotation * halo.rotation);
            UpdateGlitchCamera();
            Light sun = null;
            foreach (var lamp in lights)
                if (lamp && lamp.type == LightType.Directional && lamp.isActiveAndEnabled &&
                    (sun == null || lamp.intensity > sun.intensity)) sun = lamp;
            Color rgb = sun ? sun.color.linear * sun.intensity : Color.white;
            float peak = Mathf.Max(rgb.r, Mathf.Max(rgb.g, rgb.b));
            float low = Mathf.Min(rgb.r, Mathf.Min(rgb.g, rgb.b));
            Color tone = rgb / Mathf.Max(.0001f, peak);
            float saturation = Mathf.Clamp01(.88f * (peak - low) / Mathf.Max(.0001f, peak));
            Shader.SetGlobalColor("_MxCharLightTone", Color.Lerp(Color.white, tone, .75f));
            Shader.SetGlobalColor("_MxCharShadowTone", Color.Lerp(Color.white, tone * .5f, saturation));
            Shader.SetGlobalVector("_MxCharLightDir", sun ? -sun.transform.forward : Vector3.up);
            Shader.SetGlobalVector("_MxCharLightData", new Vector4(.15f + .85f * peak, .5f * (peak + low), 0, 0));
            // Offline samples belong to the encoder, never the preview clock.
            if (exporting || Time.unscaledTime < nextProgress) return;
            nextProgress = Time.unscaledTime + .1f;
            int position = Mathf.RoundToInt((float)director.time * 1000);
            if (position == lastPosition) return;
            lastPosition = position;
            host.CallStatic("position", position);
        }

        [UnityEngine.Scripting.Preserve]
        public void Seek(string milliseconds)
        {
            if (!ready || exiting || !int.TryParse(milliseconds, out int time)) return;
            double target = Math.Min(director.duration, Math.Max(0, time * .001));
            EvaluateCut(target, true);
            if (!ApplyVisuals()) return;
            lastPosition = -1;
        }

        void RewindDirector()
        {
            // Stop destroys Timeline's PrefabControlPlayable instances. A nested cast
            // still owns bones, visibility and halo references inside that graph.
            if (nestedPerformer || liveCast?.nestedSource == true)
            {
                director.Pause();
                foreach (var system in performer.GetComponentsInChildren<ParticleSystem>(true))
                    system.Stop(false, ParticleSystemStopBehavior.StopEmittingAndClear);
            }
            else
            {
                RetireControlledLights();
                director.Stop();
            }
            director.time = 0;
            director.Play();
        }

        void EvaluateCut(double target, bool reset)
        {
            var timeline = (TimelineAsset)director.playableAsset;
            if (reset)
            {
                mouthIndex = -2;
                posedAt = -1;
                // A seek or a new export has no preceding rendered frame for camera motion blur.
                foreach (var camera in performer.GetComponentsInChildren<UniversalAdditionalCameraData>(true))
                    if (camera.renderPostProcessing) camera.resetHistory = true;
                RewindDirector();
            }
            director.Pause();
            // World-space particles need the emitter's animated transform throughout the shot.
            double step = 1.0 / timeline.editorSettings.frameRate;
            int first = reset ? 0 : (int)Math.Floor(director.time / step) + 1;
            for (int frame = first; frame * step < target; frame++)
            {
                director.time = frame * step;
                director.Evaluate();
            }
            director.time = target;
            director.Evaluate();
            foreach (var system in performer.GetComponentsInChildren<ParticleSystem>())
                if (system.isPlaying) system.Pause(false);

        }

        RenderTexture exportTarget;
        RenderTexture exportDisplay;
        Texture2D exportPixels;
        bool exportArea;
        bool exporting;
        bool capturing;
        double previewTime;
        bool resumePreview;

        Camera observedExportLens;
        int observedExportFrame = -1;

        // An enabled overlay or offscreen effects input is not the visible
        // camera. A bound glitch display is the explicit final output.
        Camera SceneExportLens()
        {
            bool Visible(Camera c) => c && c.isActiveAndEnabled && c.cameraType == CameraType.Game &&
                c.targetDisplay == 0 && (!c.targetTexture || c.targetTexture == exportTarget) &&
                (!c.TryGetComponent<UniversalAdditionalCameraData>(out var data) || data.renderType == CameraRenderType.Base);
            if (glitchDisplay && glitchDisplay.isActiveAndEnabled)
            {
                if (!Visible(glitchDisplay)) throw new InvalidDataException("当前演出镜头不可用");
                return glitchDisplay;
            }
            var lens = performer.GetComponentsInChildren<Camera>().Where(Visible)
                .OrderByDescending(c => c.depth).FirstOrDefault();
            if (!lens || !(lens.aspect > 0) || !float.IsFinite(lens.aspect))
                throw new InvalidDataException("当前演出镜头不可用");
            return lens;
        }

        void ObserveExportCamera(ScriptableRenderContext context, Camera lens)
        {
            if (lens && lens == observedExportLens && lens.targetTexture == exportTarget)
                observedExportFrame = Time.frameCount;
        }

        void StopObservingExport()
        {
            RenderPipelineManager.endCameraRendering -= ObserveExportCamera;
            observedExportLens = null;
        }

        static System.Collections.IEnumerator CompleteRenderedFrame(AwaitableCompletionSource frame)
        {
            yield return new WaitForEndOfFrame();
            frame.SetResult();
        }

        [UnityEngine.Scripting.Preserve]
        public async void CaptureFrame(string request)
        {
            var args = request.Split(',');
            int id = int.Parse(args[0]);
            if (!ready || exiting || liveFailure != null)
            {
                host?.CallStatic("captureFailed", id, liveFailure ?? "Unity 演出未就绪");
                return;
            }
            if (liveCast?.haloNotice is string previewOnly)
            {
                host?.CallStatic("captureFailed", id, previewOnly);
                return;
            }
            bool sticker = args.Length > 4 && args[4] == "sticker";
            if (capturing || sticker && (args.Length != 5 || stickerSubject == null || stickerSession <= 0 ||
                ReadStickerSession() != stickerSession))
            {
                host?.CallStatic("captureFailed", id, StickerUnavailable);
                return;
            }
            capturing = true;
            Camera camera = null;
            RenderTexture previous = null;
            CameraClearFlags previousClear = CameraClearFlags.Skybox;
            Color previousColor = Color.clear;
            try
            {
                int w = int.Parse(args[1]), h = int.Parse(args[2]);
                double at = Math.Min(int.Parse(args[3]) / 1000000.0, Math.Max(0, director.duration - .000001));
                if (!exporting)
                {
                    previewTime = director.time;
                    resumePreview = director.state == PlayState.Playing && previewTime < director.duration;
                    stickerAreaLogged = false;
                }
                EvaluateCut(at, !exporting || at <= director.time);
                exporting = true;
                if (!ApplyVisuals()) throw new InvalidDataException(liveFailure);
                if (liveLinkRequested && liveCaptureProofBudget > 0)
                {
                    liveCaptureProofBudget--;
                    Debug.Log(FormattableString.Invariant(
                        $"KIVOTOS_LIVE_NATIVE_CAPTURE_V3 micros={Math.Round(at * 1000000)};") +
                        (liveAnchorTrace ?? "world-anchor=not-proved"));
                }
                CutInClock.Seconds = (float)at;
                double shutter = director.time;
                // No scene camera changes across await in isolated sticker mode.
                if (!sticker) UpdateGlitchCamera();
                var lens = sticker ? StickerLens() : SceneExportLens();
                if (!sticker)
                {
                    camera = lens;
                    previous = camera.targetTexture;
                    previousClear = camera.clearFlags;
                    previousColor = camera.backgroundColor;
                }
                bool transparent = sticker || args[4] == "clear";
                if (!sticker && args[4] != "stage")
                {
                    if (!ColorUtility.TryParseHtmlString("#" + args[4], out var color)) color = Color.clear;
                    camera.clearFlags = CameraClearFlags.SolidColor;
                    camera.backgroundColor = transparent ? Color.clear : color;
                }
                // Preserve the preview camera's field of view and crop its center like the web viewport.
                float aspect = lens.aspect;
                int renderWidth = Math.Max(w, Mathf.RoundToInt(h * aspect));
                int renderHeight = Math.Max(h, Mathf.RoundToInt(w / aspect));
                bool area = sticker && ActorStickerArea.Fits(renderWidth, renderHeight, SystemInfo.maxTextureSize) &&
                    QualitySettings.activeColorSpace == ColorSpace.Linear &&
                    (renderWidth != rejectedStickerWidth || renderHeight != rejectedStickerHeight);
                if (!EnsureCaptureTargets(renderWidth, renderHeight, w, h, area))
                {
                    // The GPU rejected the larger target. Reuse the original
                    // single-sample path at the same requested PNG size.
                    rejectedStickerWidth = renderWidth;
                    rejectedStickerHeight = renderHeight;
                    area = false;
                    EnsureCaptureTargets(renderWidth, renderHeight, w, h, false);
                }
                if (!sticker)
                {
                    camera.targetTexture = exportTarget;
                    UpdateGlitchCamera();
                    observedExportLens = camera;
                    observedExportFrame = -1;
                    RenderPipelineManager.endCameraRendering += ObserveExportCamera;
                }
                // Tie the readback to this player's frame after a Unity unload and re-entry.
                var rendered = new AwaitableCompletionSource();
                StartCoroutine(CompleteRenderedFrame(rendered));
                await rendered.Awaitable;
                // LateUpdate can retire this cast while the readback is suspended.
                if (liveFailure != null) throw new InvalidDataException(liveFailure);
                if (!exporting || exiting) return;
                var active = RenderTexture.active;
                try
                {
                    if (sticker) RenderActorSticker(lens, shutter, renderWidth, renderHeight, w, h);
                    else
                    {
                        if (!camera || camera != SceneExportLens() || camera.targetTexture != exportTarget ||
                            observedExportFrame != Time.frameCount || !exportTarget.IsCreated() || director.time != shutter)
                            throw new InvalidDataException("未取得当前镜头的画面，请重试");
                        var scale = new Vector2((float)w / renderWidth, (float)h / renderHeight);
                        Graphics.Blit(exportTarget, exportDisplay, scale, (Vector2.one - scale) * .5f);
                    }
                    if (sticker && !stickerAreaLogged)
                    {
                        stickerAreaLogged = true;
                        Debug.Log($"KIVOTOS_STICKER_AREA_V1 samples={(area ? 4 : 1)} output={w}x{h}");
                    }
                    RenderTexture.active = exportDisplay;
                    exportPixels.ReadPixels(new Rect(0, 0, w, h), 0, 0, false);
                }
                finally { RenderTexture.active = active; }
                var rgba = exportPixels.GetRawTextureData<Color32>();
                var pixels = new int[w * h];
                for (int y = 0; y < h; y++)
                    for (int x = 0; x < w; x++)
                    {
                        var c = rgba[(h - 1 - y) * w + x];
                        pixels[y * w + x] = ((transparent ? c.a : 255) << 24) | (c.r << 16) | (c.g << 8) | c.b;
                    }
                host.CallStatic("captured", id, pixels);
            }
            catch (OperationCanceledException) when (exiting || !this) { }
            catch (Exception error) { host?.CallStatic("captureFailed", id, sticker ? liveFailure ?? StickerUnavailable : error.Message); }
            finally
            {
                if (!sticker) StopObservingExport();
                if (camera)
                {
                    camera.targetTexture = previous;
                    camera.clearFlags = previousClear;
                    camera.backgroundColor = previousColor;
                }
                capturing = false;
                if (!exporting) FinishCapture();
            }
        }

        bool EnsureCaptureTargets(int renderWidth, int renderHeight, int width, int height, bool area)
        {
            int factor = area ? ActorStickerArea.Scale : 1;
            int targetWidth = renderWidth * factor, targetHeight = renderHeight * factor;
            if (exportTarget && exportDisplay && exportPixels &&
                exportTarget.width == targetWidth && exportTarget.height == targetHeight &&
                exportDisplay.width == width && exportDisplay.height == height && exportArea == area)
                return true;
            ReleaseCapture();
            exportTarget = new RenderTexture(targetWidth, targetHeight, 24, RenderTextureFormat.ARGBHalf, RenderTextureReadWrite.Linear);
            exportDisplay = new RenderTexture(width, height, 0, RenderTextureFormat.ARGB32, RenderTextureReadWrite.sRGB);
            if (area)
            {
                exportTarget.filterMode = FilterMode.Point;
                if (!exportTarget.Create() || !exportDisplay.Create() ||
                    exportTarget.format != RenderTextureFormat.ARGBHalf ||
                    exportTarget.antiAliasing != 1 || exportTarget.sRGB || !exportDisplay.sRGB)
                {
                    ReleaseCapture();
                    return false;
                }
            }
            exportPixels = new Texture2D(width, height, TextureFormat.RGBA32, false);
            exportArea = area;
            return true;
        }

        void ReleaseCapture()
        {
            StopObservingExport();
            ReleaseStickerCamera();
            if (exportTarget) { exportTarget.Release(); CoreUtils.Destroy(exportTarget); }
            if (exportDisplay) { exportDisplay.Release(); CoreUtils.Destroy(exportDisplay); }
            if (exportPixels) CoreUtils.Destroy(exportPixels);
            exportTarget = null;
            exportDisplay = null;
            exportPixels = null;
            exportArea = false;
        }

        [UnityEngine.Scripting.Preserve]
        public void EndCapture(string unused)
        {
            if (!exporting) return;
            exporting = false;
            if (!capturing) FinishCapture();
        }

        void FinishCapture()
        {
            ReleaseCapture();
            if (exiting || !ready) return;
            EvaluateCut(previewTime, true);
            if (!ApplyVisuals()) return;
            if (resumePreview) director.Play();
            lastPosition = -1;
            nextProgress = 0f;
        }

        [UnityEngine.Scripting.Preserve]
        public void Toggle(string unused)
        {
            if (!ready || exiting) return;
            if (director.state == PlayState.Playing && director.time < director.duration) director.Pause();
            else if (director.time >= director.duration) Replay("");
            else director.Play();
        }

        static PlayableDirector SelectOriginalDirector(GameObject instance, TimelineAsset timeline)
        {
            if (!instance || !timeline) throw new InvalidDataException("缺少原 EX 时间轴或预制体。");
            return CutInOriginalIdentity<AssetBundle>.SelectDirector(
                instance.GetComponentsInChildren<PlayableDirector>(true),
                d => d && d.playableAsset == timeline, d => d ? d.name : "");
        }

        async void Start()
        {
            var cancellation = destroyCancellationToken;
            try
            {
                AudioListener.volume = 0f;
                host = new AndroidJavaClass(Bridge);
                var key = host.CallStatic<string>("characterKey");
                stickerSession = ReadStickerSession();
                int originalAddresses = 0, originalCuts = 0;
                var replacementKey = host.CallStatic<string>("replacementKey");
                liveLinkRequested = replacementKey.Length != 0 && host.CallStatic<bool>("unityLiveReplacement");
                AssetBundle replacementBundle = null;
                string replacementPath = null;
                int exactRecipientPrefabs = 0;
                var shotName = host.CallStatic<string>("timelineName");
                var bundleNames = host.CallStatic<string[]>("bundleNames");
                var readBundle = AndroidJNIHelper.GetMethodID(host.GetRawClass(), "readBundle", "(Ljava/lang/String;)[B", true);
                if (bundleNames == null || bundleNames.Length == 0)
                    throw new InvalidDataException("本机演出没有可加载的资源包。");

                var actorSuffix = "/" + key + ".prefab"; // retain the old independent sticker ambiguity guard
                var shotSuffix = host.CallStatic<string>("timelinePath");
                var owners = host.CallStatic<string[]>("originalCutOwners");
                if (owners == null || owners.Length != 2)
                    throw new InvalidDataException("缺少本机原 EX 资源包归属，请重新选择演出。");
                var original = new CutInOriginalIdentity<AssetBundle>(key, shotSuffix, owners[0], owners[1]);
                List<byte[]> batch = null;
                int next = 0;
                for (int i = 0; i < bundleNames.Length; i++)
                {
                    var name = bundleNames[i];
                    if (batch == null || next == batch.Count)
                    {
                        Report($"正在读取本机演出依赖 · {i + 1}/{bundleNames.Length}");
                        // One JNI attachment and one main-thread continuation per group of small files.
                        using var reader = host.CloneReference();
                        batch = await Task.Run(() => ReadBundles(reader, readBundle, bundleNames, i, cancellation), cancellation);
                        cancellation.ThrowIfCancellationRequested();
                        if (exiting) return;
                        next = 0;
                    }
                    var bytes = batch[next];
                    batch[next++] = null;
                    AssetBundle bundle;
                    if (bytes.Length < 1024 * 1024)
                        bundle = AssetBundle.LoadFromMemory(bytes);
                    else
                    {
                        var loading = AssetBundle.LoadFromMemoryAsync(bytes);
                        bytes = null;
                        await loading;
                        bundle = loading.assetBundle;
                    }
                    if (!bundle) throw new InvalidDataException($"Unity 无法加载资源包 · {name}");
                    if (cancellation.IsCancellationRequested || exiting)
                    {
                        bundle.Unload(true);
                        return;
                    }
                    bundles.Add(bundle);
                    var paths = bundle.GetAllAssetNames();
                    foreach (var path in paths)
                    {
                        original.Offer(name, bundle, path);
                        if (path.EndsWith(actorSuffix, StringComparison.OrdinalIgnoreCase)) originalAddresses++;
                        if (path.EndsWith(shotSuffix, StringComparison.OrdinalIgnoreCase)) originalCuts++;
                        if (replacementKey.Length != 0 && !replacementKey.Equals(key, StringComparison.OrdinalIgnoreCase) &&
                            (liveLinkRequested ? IsCanonicalRecipientPrefabAddress(path, replacementKey) :
                                path.EndsWith("/" + replacementKey + ".prefab", StringComparison.OrdinalIgnoreCase)))
                        {
                            if (!liveLinkRequested || ++exactRecipientPrefabs == 1)
                            {
                                replacementBundle = bundle;
                                replacementPath = path;
                            }
                        }
                    }
                }

                Report("正在准备演出镜头");
                var (actorBundle, actorPath, timelineBundle, timelinePath) = original.Resolve();
                // The JP player's GraphicsSettings references globalgamemanagers.assets,
                // which is separate from the Addressables dependencies of the Cut-in.
                if (!(GraphicsSettings.currentRenderPipeline is UniversalRenderPipelineAsset))
                    throw new InvalidOperationException("Unity 播放器的 URP 未启用。");
                notes.Add("使用工作室标准 URP，游戏的全局渲染配置尚未载入");
                var timeline = timelineBundle.LoadAsset<TimelineAsset>(timelinePath);
                var prefab = actorBundle.LoadAsset<GameObject>(actorPath);
                if (!prefab || !timeline)
                    throw new InvalidDataException("Unity 未能反序列化原角色或 TimelineAsset。");

                // Preserve references between objects in the donor, including its ExposedReferences table.
                originalModel = prefab.transform;
                performer = Instantiate(prefab);
                performer.name = prefab.name;
                // Only controllers already in the actor prefab belong to this search.
                // Control clip instances will be created later by their own Timeline graph.
                director = SelectOriginalDirector(performer, timeline);
                director.playOnAwake = false;
                director.Stop();
                director.playableAsset = timeline;
                director.extrapolationMode = DirectorWrapMode.Hold;
                // The live path never alters a nested authored performer or Control prefab.
                roleClips = liveLinkRequested ? Array.Empty<string>() : host.CallStatic<string[]>("replacementRoles");
                nestedPerformer = host.CallStatic<bool>("hasNestedPerformer");
                BindTimeline(timeline);
                // Child directors animate the body. Snapshot the outer skin before controls spawn their actors.
                var outerSkin = nestedPerformer
                    ? performer.GetComponentsInChildren<SkinnedMeshRenderer>(true)
                        .Where(r => r.transform.parent == performer.transform).ToArray()
                    : Array.Empty<SkinnedMeshRenderer>();
                var missing = performer.GetComponentsInChildren<Component>(true).Count(c => c == null);
                if (missing != 0) notes.Add($"{missing} 个原角色组件缺少游戏脚本");
                prefabLights.UnionWith(performer.GetComponentsInChildren<Light>(true));
                director.RebuildGraph();
                director.time = 1.0 / timeline.editorSettings.frameRate;
                director.Evaluate();
                if (!performer.GetComponentsInChildren<Camera>().Any(c => c.enabled))
                {
                    var cameras = performer.GetComponentsInChildren<Camera>(true);
                    if (cameras.Length != 1) throw new InvalidDataException($"原演出首帧无法确定镜头 · 共 {cameras.Length} 个");
                    // Some timelines animate the only lens but leave its activation to the game.
                    singleLens = cameras[0];
                    EnableSingleLens();
                    director.Evaluate();
                    EnableSingleLens();
                }
                var visible = performer.GetComponentsInChildren<SkinnedMeshRenderer>().Where(r => r.enabled && r.sharedMesh).ToArray();
                // Some cuts activate the donor after the opening shot.
                if (visible.Length == 0)
                    visible = performer.GetComponentsInChildren<SkinnedMeshRenderer>(true).Where(r => r.sharedMesh).ToArray();
                if (visible.Length == 0) throw new InvalidDataException("原角色骨骼网格未就绪。");
                var donorMeshes = performer.GetComponentsInChildren<SkinnedMeshRenderer>(true).Where(r => r.sharedMesh).ToArray();
                if (nestedPerformer)
                {
                    if (!performer.GetComponentsInChildren<PlayableDirector>(true).Any(child =>
                        child != director && child.playableAsset is TimelineAsset inner &&
                        inner.GetOutputTracks().OfType<AnimationTrack>().Any(track =>
                            !track.mutedInHierarchy && child.GetGenericBinding(track) is Animator actor &&
                            actor.transform.IsChildOf(child.transform) && actor.transform.Find("bone_root") &&
                            actor.GetComponentInChildren<SkinnedMeshRenderer>(true))))
                        throw new InvalidDataException("子时间轴演员未就绪");
                    foreach (var mesh in outerSkin) mesh.forceRenderingOff = true;
                    var outerHalo = performer.transform.Find("HaloRoot");
                    if (outerHalo)
                        foreach (var mesh in outerHalo.GetComponentsInChildren<Renderer>(true)) mesh.forceRenderingOff = true;
                    donorMeshes = donorMeshes.Except(outerSkin).ToArray();
                }
                var faceMeshes = donorMeshes;
                if (liveLinkRequested)
                {
                    try
                    {
                        var sameActor = replacementKey.Equals(key, StringComparison.OrdinalIgnoreCase);
                        if (!sameActor && exactRecipientPrefabs != 1)
                            throw new InvalidDataException("换入演员的本机预制体地址未唯一匹配");
                        var model = sameActor ? prefab : replacementBundle ? replacementBundle.LoadAsset<GameObject>(replacementPath) : null;
                        liveCast = BuildLiveCast(timeline, model, prefab);
                        replacement = liveCast.root;
                        livePreparationStage = "initial-pose-packet";
                        UpdateLiveCast(false);
                        livePreparationStage = "target-face-material";
                        // Apply optional eyes/mouth only to the positively owned actor and not to any original companion.
                        faceMeshes = liveCast.Visuals.OfType<SkinnedMeshRenderer>().ToArray();
                        PrepareMouth(timeline, faceMeshes, liveCast.lanes[0].source.OfType<SkinnedMeshRenderer>().ToArray());
                    }
                    catch (Exception error)
                    {
                        RejectLiveCast(error);
                        return; // no ready signal and no export of a mislabeled, unchanged donor
                    }
                }
                else if (replacementKey.Length != 0)
                {
                    var sameActor = replacementKey.Equals(key, StringComparison.OrdinalIgnoreCase);
                    if (!sameActor && !replacementBundle) throw new InvalidDataException($"缺少角色 A 原预制体 · {replacementKey}");
                    var model = sameActor ? prefab : replacementBundle.LoadAsset<GameObject>(replacementPath);
                    var paths = host.CallStatic<string[]>("bonePaths");
                    var shapeCounts = host.CallStatic<int[]>("replacementMorphCounts");
                    var hidden = host.CallStatic<string[]>("hiddenPaths", true);
                    void Hide(GameObject root, string[] names)
                    {
                        foreach (var path in names)
                        {
                            if (path.Length == 0) continue;
                            var node = root.transform.Find(path);
                            if (node && node.TryGetComponent<Renderer>(out var mesh)) mesh.forceRenderingOff = true;
                        }
                    }
                    Hide(performer, host.CallStatic<string[]>("hiddenPaths", false));
                    if (haloRoot) haloRoot.gameObject.SetActive(false);
                    var allMeshes = new List<SkinnedMeshRenderer>();
                    var equipment = JsonUtility.FromJson<EquipmentSet>(host.CallStatic<string>("equipmentData"));
                    for (int role = 0; role < Math.Max(1, roleClips.Length); role++)
                    {
                        var rig = new CastRig { nodes = InstantiateRig(model, paths, performer.transform) };
                        var instance = rig.nodes[0].gameObject;
                        if (role == 0) replacement = instance;
                        cast.Add(rig);
                        int shapeOffset = paths.Length * 10;
                        for (int i = 0; i < paths.Length; i++)
                        {
                            int count = shapeCounts[i];
                            if (count == 0) continue;
                            var node = rig.nodes[i];
                            if (node && node.TryGetComponent<SkinnedMeshRenderer>(out var skin) && skin.sharedMesh)
                                rig.shapes.Add((skin, shapeOffset, Math.Min(count, skin.sharedMesh.blendShapeCount)));
                            shapeOffset += count;
                        }
                        var mapped = rig.nodes.Where(t => t).ToHashSet();
                        Hide(instance, hidden);
                        allMeshes.AddRange(instance.GetComponentsInChildren<SkinnedMeshRenderer>(true)
                            .Where(r => r.sharedMesh && mapped.Contains(r.transform)));
                        foreach (var item in equipment.items) AttachEquipment(rig, item);
                    }
                    faceMeshes = allMeshes.ToArray();
                    visible = faceMeshes.Where(r => r.enabled && r.gameObject.activeInHierarchy).ToArray();
                    if (visible.Length == 0) throw new InvalidDataException($"角色 A 的原网格与骨架未绑定 · {replacementKey}");
                    ApplyLegacyReplacement();
                }
                // Some shots open on a control prefab and activate the main actor later.
                int actorLayers = 1 << performer.layer;
                foreach (var mesh in visible)
                {
                    CheckMaterials(mesh);
                    actorLayers |= 1 << mesh.gameObject.layer;
                }
                // The actor prefab puts its animated volumes on the actor layer, outside the game camera's default mask.
                int volumeLayers = 0;
                foreach (var volume in performer.GetComponentsInChildren<Volume>(true))
                    volumeLayers |= 1 << volume.gameObject.layer;
                foreach (var camera in performer.GetComponentsInChildren<Camera>(true))
                {
                    if (camera.enabled) camera.cullingMask |= actorLayers;
                    if (volumeLayers != 0 && camera.TryGetComponent<UniversalAdditionalCameraData>(out var data) && data.renderPostProcessing)
                        data.volumeLayerMask |= volumeLayers;
                }
                if (!liveLinkRequested) PrepareMouth(timeline, faceMeshes, donorMeshes);
                CollectCurrentLights();
                if (nestedPerformer && !replacement && !liveLinkRequested && nestedHalo != null)
                    PrepareNestedFollowers(key);
                director.time = 0;
                director.Play();
                if (liveLinkRequested)
                {
                    // Read native time zero rather than stale rest/preview transforms from the first camera check.
                    posedAt = -1;
                    director.Evaluate();
                }
                if (liveLinkRequested) livePreparationStage = "native-time-zero";
                if (!ApplyVisuals()) return;
                if (liveLinkRequested)
                {
                    livePreparationStage = "ready";
                    var previewOnly = liveCast?.haloNotice;
                    if (previewOnly != null) host.CallStatic("markHaloPreviewOnly", previewOnly);
                    FinishLivePreflight(previewOnly == null ? "ready" : "preview-only");
                }
                PrepareActorSticker(timeline, key, shotName, originalAddresses == 1 && originalCuts == 1 &&
                    IsCanonicalRecipientPrefabAddress(actorPath, key));
                ready = true;
                host.CallStatic("ready", (float)timeline.duration);
                Report(liveCast?.haloNotice ?? $"{shotName} · {timeline.duration:F3} 秒 · {string.Join(" · ", notes)}");
            }
            catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { }
            catch (Exception error)
            {
                if (!this || exiting) return;
                ready = false;
                director?.Stop();
                if (liveLinkRequested)
                {
                    ReleaseLiveCast();
                    FinishLivePreflight("stage-error");
                }
                Debug.LogException(error);
                Report("Unity 演出加载失败 · " + error.GetBaseException().Message);
            }
        }

        static List<byte[]> ReadBundles(AndroidJavaObject bridge, IntPtr method, string[] names, int first, CancellationToken cancellation)
        {
            if (AndroidJNI.AttachCurrentThread() != 0)
                throw new InvalidOperationException("无法连接 Android 资源读取线程。");
            try
            {
                var batch = new List<byte[]>(8);
                int size = 0;
                for (int i = first; i < names.Length && batch.Count < 8 && size < 2 * 1024 * 1024; i++)
                {
                    cancellation.ThrowIfCancellationRequested();
                    var data = bridge.CallStatic<byte[]>(method, names[i]);
                    batch.Add(data);
                    size += data.Length;
                }
                return batch;
            }
            finally { AndroidJNI.DetachCurrentThread(); }
        }

        [Serializable] sealed class Slot { public int index; public string path; public bool animator; }
        [Serializable] sealed class SlotSet { public Slot[] slots; }
        [Serializable] sealed class GlitchBinding { public string source, display, screen; public float scale; }
        [Serializable] sealed class HaloBinding { public string head; public Vector3 position; public Quaternion rotation; }
        [Serializable] sealed class BindingData { public SlotSet[] sets; public GlitchBinding glitch; public HaloBinding halo; public FollowOffset nestedHalo; public string[] unassignedMeshes; }
        FollowOffset nestedHalo;

        HaloBinding halo;
        string[] unassignedMeshes;
        Transform haloRoot, haloHead;

        Camera glitchSource, glitchDisplay;
        Renderer glitchScreen;
        float glitchScale;
        RenderTexture glitchTexture;

        void UpdateGlitchCamera()
        {
            if (!glitchDisplay) return;
            if (!glitchDisplay.isActiveAndEnabled)
            {
                if (glitchTexture && glitchSource.targetTexture == glitchTexture) glitchSource.targetTexture = null;
                return;
            }
            int width = Mathf.RoundToInt(glitchDisplay.pixelWidth * glitchScale);
            int height = Mathf.RoundToInt(glitchDisplay.pixelHeight * glitchScale);
            if (!glitchTexture || glitchTexture.width != width || glitchTexture.height != height)
            {
                if (glitchTexture) { glitchTexture.Release(); Destroy(glitchTexture); }
                glitchTexture = new RenderTexture(width, height, 24, RenderTextureFormat.ARGBHalf, RenderTextureReadWrite.Linear);
                glitchTexture.Create();
                var block = new MaterialPropertyBlock();
                glitchScreen.GetPropertyBlock(block);
                block.SetTexture("_MainTex", glitchTexture);
                glitchScreen.SetPropertyBlock(block);
            }
            glitchSource.targetTexture = glitchTexture;
            glitchSource.enabled = true;
        }

        void BindGameOutputs(TimelineAsset timeline)
        {
            string json = host.CallStatic<string>("bindingData");
            if (string.IsNullOrEmpty(json)) return;
            var outputs = timeline.GetOutputTracks().ToArray();
            var bindable = outputs.Where(t => t is AnimationTrack || t is ActivationTrack).ToArray();
            var indexedMappings = new List<Dictionary<TrackAsset,UnityEngine.Object>>();
            var orderedMappings = new List<Dictionary<TrackAsset,UnityEngine.Object>>();
            var strictMappings = new Dictionary<Dictionary<TrackAsset, UnityEngine.Object>, HashSet<TrackAsset>>();
            var data = JsonUtility.FromJson<BindingData>(json);
            unassignedMeshes = data.unassignedMeshes;
            nestedHalo = data.nestedHalo;
            halo = data.halo;
            if (!string.IsNullOrEmpty(halo?.head))
            {
                haloRoot = performer.transform.Find("HaloRoot");
                haloHead = performer.transform.Find(halo.head);
            }
            var glitch = data.glitch;
            if (!string.IsNullOrEmpty(glitch?.screen))
            {
                glitchSource = performer.transform.Find(glitch.source).GetComponent<Camera>();
                glitchDisplay = performer.transform.Find(glitch.display).GetComponent<Camera>();
                glitchScreen = performer.transform.Find(glitch.screen).GetComponent<Renderer>();
                glitchDisplay.cullingMask = 1 << glitchScreen.gameObject.layer;
                glitchScale = glitch.scale;
            }
            var sets = data.sets;
            foreach (var set in sets)
            {
                bool Fits(Slot s, TrackAsset t) => s.animator ? t is AnimationTrack : t is ActivationTrack;
                bool HasIndex(Slot s) => s.index >= 0 && s.index < outputs.Length && Fits(s, outputs[s.index]);
                bool indexed = set.slots.All(HasIndex);
                bool ordered = !indexed && set.slots.Length == bindable.Length &&
                    set.slots.Select((s,i) => Fits(s,bindable[i])).All(v => v);
                // A single authored set can retain slots for tracks absent from this build.
                if (!indexed && !ordered && sets.Length != 1) continue;
                var mapping = new Dictionary<TrackAsset,UnityEngine.Object>();
                var exactIndex = new HashSet<TrackAsset>();
                for (int i = 0; i < set.slots.Length; i++)
                {
                    var slot = set.slots[i];
                    if (!ordered && !HasIndex(slot)) continue;
                    var node = slot.path.Length == 0 ? performer.transform : performer.transform.Find(slot.path);
                    if (!node) break;
                    UnityEngine.Object value = slot.animator ? node.GetComponent<Animator>() : node.gameObject;
                    if (!value) break;
                    var output = ordered ? bindable[i] : outputs[slot.index];
                    mapping[output] = value;
                    if (indexed && slot.animator && node.GetComponents<Animator>().Length == 1 &&
                        UniqueRelative(performer.transform, slot.path) == node)
                        exactIndex.Add(output);
                }
                if (mapping.Count == set.slots.Length || sets.Length == 1 && mapping.Count > 0)
                {
                    (ordered ? orderedMappings : indexedMappings).Add(mapping);
                    if (indexed && mapping.Count == set.slots.Length) strictMappings[mapping] = exactIndex;
                }
            }
            var candidates = indexedMappings.Count > 0 ? indexedMappings : orderedMappings;
            if (candidates.Count == 0) return;
            var best = candidates.OrderByDescending(c => c.Count).First();
            var equallyComplete = candidates.Where(c => c.Count == best.Count).ToArray();
            foreach (var pair in best)
            {
                if (!equallyComplete.All(c => c.TryGetValue(pair.Key, out var other) && other == pair.Value)) continue;
                var prior = director.GetGenericBinding(pair.Key);
                // A prefab can retain the camera Animator on a body track. The selected cut's
                // complete, indexed Animator table takes precedence over that scene default.
                bool exact = pair.Value is Animator &&
                    equallyComplete.All(c => strictMappings.TryGetValue(c, out var tracks) && tracks.Contains(pair.Key));
                if (prior && (!exact || prior == pair.Value)) continue;
                director.SetGenericBinding(pair.Key, pair.Value);
                if (exact) frozenIndexedBindings[pair.Key] = (Animator)pair.Value;
            }
        }

        void BindTimeline(TimelineAsset timeline)
        {
            if (liveLinkRequested || stickerSession > 0)
            {
                foreach (var output in timeline.GetOutputTracks().OfType<AnimationTrack>())
                {
                    var binding = director.GetGenericBinding(output);
                    if (binding) frozenNativeBindings[output] = binding;
                }
            }
            BindGameOutputs(timeline);
            var rootAnimator = performer.GetComponent<Animator>();
            // The game enables the selected camera and actor visibility bindings when the cut starts.
            foreach (var track in timeline.GetOutputTracks().Where(t => t.muted))
            {
                var target = director.GetGenericBinding(track);
                if (track is AnimationTrack && target is Animator rig && rig != rootAnimator && rig.GetComponentInChildren<Camera>(true) ||
                    track is ActivationTrack && target is GameObject part &&
                        (part.GetComponent<SkinnedMeshRenderer>() || part.GetComponentInChildren<Camera>(true)))
                    track.muted = false;
            }
            var tracks = timeline.GetOutputTracks().Where(t => !t.mutedInHierarchy).ToArray();
            var animators = performer.GetComponentsInChildren<Animator>(true);
            var cameraRigs = new HashSet<GameObject>();
            foreach (var track in tracks)
            {
                foreach (var clip in track.GetClips())
                {
                    if (clip.asset == null)
                    {
                        if (track is AudioTrack || track.name.StartsWith("Voc", StringComparison.OrdinalIgnoreCase) ||
                            track.name.StartsWith("SFX", StringComparison.OrdinalIgnoreCase) ||
                            track.name.StartsWith("BGM", StringComparison.OrdinalIgnoreCase))
                            continue;
                        throw new InvalidDataException($"轨道缺少游戏脚本或片段 · {track.name}/{clip.displayName}");
                    }
                    if (clip.asset is ControlPlayableAsset control && control.prefabGameObject)
                    {
                        // Child directors also drive actors with gameplay controllers (companions and animated props).
                        if (control.updateDirector)
                        {
                            foreach (var child in control.prefabGameObject.GetComponentsInChildren<PlayableDirector>(true))
                            {
                                if (child.playableAsset is not TimelineAsset nested) continue;
                                foreach (var binding in nested.GetOutputTracks().OfType<AnimationTrack>())
                                {
                                    if (binding.mutedInHierarchy || child.GetGenericBinding(binding) is not Animator actor ||
                                        !binding.infiniteClip && !binding.GetClips().Any()) continue;
                                    actor.runtimeAnimatorController = null;
                                    if (!actor.transform.Find("bone_root")) continue;
                                    if (nestedPerformer)
                                    {
                                        foreach (var part in binding.GetClips())
                                            if (part.asset is AnimationPlayableAsset a && a.clip &&
                                                a.clip.name.StartsWith(performer.name + "_Exs_Cutin", StringComparison.OrdinalIgnoreCase))
                                                nestedMotions.Add((clip, part));
                                        continue;
                                    }
                                    if (roleClips.Length == 0 ||
                                        !binding.GetClips().Any(c => roleClips.Contains((c.asset as AnimationPlayableAsset)?.clip?.name))) continue;
                                    foreach (var part in binding.GetClips()) nestedMotions.Add((clip, part));
                                    bool keepProps = host.CallStatic<bool>("keepDriverProps");
                                    foreach (var mesh in actor.GetComponentsInChildren<SkinnedMeshRenderer>(true))
                                        if (!keepProps || !mesh.name.Contains("Weapon", StringComparison.OrdinalIgnoreCase)) mesh.enabled = false;
                                    var ring = actor.transform.Find("HaloRoot");
                                    if (ring) ring.gameObject.SetActive(false);
                                }
                            }
                        }
                        foreach (var renderer in control.prefabGameObject.GetComponentsInChildren<Renderer>(true))
                            CheckMaterials(renderer);
                    }
                }

                if (track is not AnimationTrack animationTrack) continue;
                var clips = animationTrack.GetClips().Select(c => (c.asset as AnimationPlayableAsset)?.clip).ToArray();
                if (clips.Any(c => !c)) throw new InvalidDataException($"原动作片段未解析 · {track.name}");
                if (clips.Length == 0 && animationTrack.infiniteClip) clips = new[] { animationTrack.infiniteClip };
                if (clips.Length == 0) continue;
                var bound = director.GetGenericBinding(track) as Animator;
                if (!bound)
                {
                    // In the game donor the camera Animator has the name of its authored animation.
                    var named = animators.Where(a => clips.Any(c => c.name.Equals(a.name, StringComparison.OrdinalIgnoreCase))).ToArray();
                    if (named.Length == 1) bound = named[0];
                    else if (named.Length == 0 && clips.All(c => c.name.StartsWith(performer.name + "_", StringComparison.OrdinalIgnoreCase)) &&
                             !clips.Any(c => c.name.IndexOf("_Cam", StringComparison.OrdinalIgnoreCase) >= 0)) bound = rootAnimator;
                    if (!bound) throw new InvalidDataException($"找不到原动作轨道的 Animator · {track.name}/{clips[0].name}");
                    director.SetGenericBinding(track, bound);
                }
                // The actor's gameplay controller otherwise overwrites the paused Timeline pose on seek and capture.
                if (bound == rootAnimator) bound.runtimeAnimatorController = null;
                else if (bound.GetComponentInChildren<Camera>(true))
                    cameraRigs.Add(bound.gameObject);
            }
            var activation = tracks.OfType<ActivationTrack>()
                .Where(t => t.GetClips().Any() && !director.GetGenericBinding(t)).ToArray();
            // Only an inactive, unique camera rig needs the implicit activation.
            // A targetless track is inert in Timeline and must not switch off a live lens.
            if (activation.Length == 1 && cameraRigs.Count == 1 && !cameraRigs.Single().activeSelf)
                director.SetGenericBinding(activation[0], cameraRigs.Single());
            else if (activation.Length != 0)
                notes.Add($"{activation.Length} 条显隐轨没有绑定对象");
        }

        void CheckMaterials(Renderer renderer)
        {
            if (!renderer.enabled || renderer is SkinnedMeshRenderer skin && !skin.sharedMesh) return;
            var materials = renderer.sharedMaterials;
            // Control prefabs also contain emitters with no material of their own (CH0230 piano anchors).
            if (renderer is ParticleSystemRenderer && materials.All(m => !m)) return;
            if ((renderer is MeshRenderer || renderer is SkinnedMeshRenderer) && unassignedMeshes != null && materials.All(m => !m))
            {
                string path = renderer.name;
                for (var parent = renderer.transform.parent; parent; parent = parent.parent) path = parent.name + "/" + path;
                if (unassignedMeshes.Contains(path))
                {
                    renderer.enabled = false;
                    return;
                }
            }
            for (int i = 0; i < materials.Length; i++)
            {
                var material = materials[i];
                if (!material && renderer is ParticleSystemRenderer particles)
                {
                    if (i == 0 && particles.renderMode == ParticleSystemRenderMode.None) continue;
                    if (i == 1 && materials[0]) continue;
                }
                if (!material || !material.shader || !material.shader.isSupported || material.shader.name == "Hidden/InternalErrorShader")
                    throw new InvalidDataException($"原材质或图形程序未就绪 · {renderer.name}/{(material ? material.name : "材质缺失")}");
            }
        }

        void Report(string message)
        {
            host?.CallStatic("report", message);
        }

        [UnityEngine.Scripting.Preserve]
        public void Replay(string unused)
        {
            if (!ready || exiting) return;
            posedAt = -1;
            mouthIndex = -2;
            RewindDirector();
            director.Evaluate();
            if (!ApplyVisuals()) return;
        }

        [UnityEngine.Scripting.Preserve]
        public void ExitToStudio(string unused)
        {
            if (exiting) return;
            exiting = true;
            host?.CallStatic("finished");
            Application.Unload();
        }

        void OnDestroy()
        {
            exiting = true;
            ReleaseCapture();
            if (stickerArea) CoreUtils.Destroy(stickerArea);
            if (director) director.Stop();
            if (glitchTexture) { glitchTexture.Release(); Destroy(glitchTexture); }
            ReleaseLiveCast();
            if (performer) Destroy(performer);
            foreach (var resource in faceResources) Destroy(resource);
            for (int i = bundles.Count - 1; i >= 0; i--) bundles[i].Unload(true);
            bundles.Clear();
            host?.Dispose();
        }
    }
}
