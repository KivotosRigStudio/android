using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEngine;
using UnityEngine.Rendering.Universal;
using UnityEngine.Timeline;

namespace Kivotos
{
    public sealed partial class CutInPlayer
    {
        const string StickerUnavailable = "当前镜头无法单独导出角色，请改用原场景导出。";

        [Serializable]
        sealed class OriginalStickerProof
        {
            public string actor, cut;
            public string[] paths, body;
            public PersonalHaloEvidence halo;
            public float[] followPosition, followRotation;
        }

        sealed class StickerSubject
        {
            public LiveCast recast;
            public Animator author;
            public AnimationTrack track;
            public Renderer[] leaves;
            public Mesh[] meshes;
            public Transform[] owners;
        }

        readonly List<(Transform socket, Transform head, Vector3 position, Quaternion rotation)> nestedHalos = new();
        int stickerSession;
        StickerSubject stickerSubject;
        ActorStickerCamera stickerCamera;
        Material stickerArea;
        bool stickerAreaLogged;
        int rejectedStickerWidth, rejectedStickerHeight;

        static void ResolveStickerArea(RenderTexture source, RenderTexture white, RenderTexture target, Material material,
            int renderWidth, int renderHeight, int width, int height)
        {
            int scale = source.width / renderWidth;
            material.SetTexture("_StickerWhite", white);
            material.SetFloat("_StickerScale", scale);
            material.SetVector("_StickerCrop", new Vector4((float)width / renderWidth, (float)height / renderHeight,
                (renderWidth - width) * .5f / renderWidth, (renderHeight - height) * .5f / renderHeight));
            // Match the existing linear-to-sRGB transfer, without leaving the GL
            // color-space toggle changed for the normal scene's next camera.
            bool previousSrgb = GL.sRGBWrite;
            try
            {
                GL.sRGBWrite = true;
                Graphics.Blit(source, target, material, 0);
            }
            finally { GL.sRGBWrite = previousSrgb; }
        }

        static void RequireSticker(bool valid)
        {
            if (!valid) throw new InvalidDataException(StickerUnavailable);
        }

        int ReadStickerSession()
        {
            // Optional capability: the old preview and original-set exports never depend on it.
            try { return host.CallStatic<int>("actorStickerSession"); }
            catch (AndroidJavaException) { return 0; }
        }

        StickerSubject OriginalSubject(TimelineAsset timeline, OriginalStickerProof wire, string actor, string cut)
        {
            RequireSticker(!replacement && !liveLinkRequested && wire != null &&
                wire.actor == actor && wire.cut == cut && ValidPosePaths(wire.paths) &&
                wire.body is { Length: > 0 } && wire.body.All(wire.paths.Contains));
            RequireHaloV2(wire.halo);
            var subject = new StickerSubject();
            if (nestedPerformer)
            {
                subject.owners = RequireShotCoverage(NestedActorRoots(actor),
                    root => RecipientRootMatches(root, wire.paths, wire.body));
            }
            else
            {
                RequireSticker(RecipientRootMatches(performer.transform, wire.paths, wire.body));
                var roots = performer.GetComponents<Animator>();
                RequireSticker(roots.Length == 1);
                var tracks = timeline.GetOutputTracks().OfType<AnimationTrack>().Where(t =>
                    !t.mutedInHierarchy && !t.isSubTrack && director.GetGenericBinding(t) == roots[0]).ToArray();
                RequireSticker(tracks.Length == 1);
                var track = tracks[0];
                RequireSticker((ObservedSourceOrigin(track, roots[0]) is ActorBindOrigin.Native or
                    ActorBindOrigin.AuthoredIndex or ActorBindOrigin.ExactPhysicalRootFallback)
                    && HasActorMotion(track));
                subject.owners = new[] { performer.transform };
                subject.author = roots[0];
                subject.track = track;
            }
            var leaves = new List<Renderer>();
            foreach (var owner in subject.owners)
            {
                var body = ReadOwnedRenderers(wire.body, path => UniqueRelative(owner, path));
                var animator = owner.GetComponent<Animator>();
                RequireSticker(body.All(r => r is SkinnedMeshRenderer skin && skin.GetComponentInParent<Animator>(true) == animator &&
                    skin.bones.All(b => b && b.GetComponentInParent<Animator>(true) == animator)));
                var rings = SourceRings(owner, body, wire.paths, wire.halo, wire.halo.Paths(), out var socket);
                if (socket && rings.Length > 0)
                {
                    var head = UniqueRelative(owner, wire.halo.head);
                    if (nestedPerformer)
                        RequireSticker(nestedHalos.Any(f => f.socket == socket && f.head == head));
                    else RequireSticker(haloRoot == socket && halo?.head == wire.halo.head && haloHead == head);
                }
                leaves.AddRange(body);
                leaves.AddRange(rings);
            }
            subject.leaves = leaves.ToArray();
            return subject;
        }

        StickerSubject RecastSubject()
        {
            RequireSticker(liveLinkRequested && liveCast != null && liveCast.root && liveCast.root == replacement);
            var leaves = new List<Renderer>();
            // Every shot belongs to the same actor. The camera filters inactive shots at capture time.
            for (var rig = liveCast; rig != null; rig = rig.nextShot)
            {
                RequireSticker(rig.root && rig.haloNotice == null && rig.lanes.Length > 0);
                var body = rig.lanes[0].visual;
                RequireSticker(body.Length > 0 && body.All(r => r is SkinnedMeshRenderer &&
                    Contains(rig.root.transform, r.transform)));
                leaves.AddRange(body);
                foreach (var lane in rig.lanes.Skip(1))
                {
                    if (lane.visual.Length == 0) continue;
                    RequireSticker(lane.haloPose != null && lane.visual.Length == 1 &&
                        lane.visual[0] is MeshRenderer && lane.visual[0].transform == lane.haloPose.receiver);
                    leaves.Add(lane.visual[0]);
                }
            }
            return new StickerSubject { recast = liveCast, leaves = leaves.ToArray() };
        }

        static Mesh StickerMesh(Renderer item) => item is SkinnedMeshRenderer skin
            ? skin.sharedMesh : item.GetComponent<MeshFilter>().sharedMesh;

        void PrepareActorSticker(TimelineAsset timeline, string actor, string cut, bool uniqueOriginal)
        {
            if (stickerSession <= 0 || liveFailure != null || liveCast?.haloNotice != null) return;
            try
            {
                RequireSticker(ReadStickerSession() == stickerSession);
                StickerSubject subject;
                if (liveLinkRequested) subject = RecastSubject();
                else
                {
                    if (!uniqueOriginal || replacement) return;
                    var json = host.CallStatic<string>("originalActorStickerProofV2");
                    if (string.IsNullOrEmpty(json)) return;
                    subject = OriginalSubject(timeline, JsonUtility.FromJson<OriginalStickerProof>(json), actor, cut);
                }
                subject.meshes = subject.leaves.Select(StickerMesh).ToArray();
                StickerLeaves(subject);
                StickerLens();
                stickerSubject = subject;
                host.CallStatic("markActorStickerAvailable", stickerSession);
            }
            catch (Exception e)
            {
                stickerSubject = null;
                Debug.Log("KIVOTOS_ACTOR_STICKER unavailable=" + e.Message);
            }
        }

        Renderer[] StickerLeaves(StickerSubject subject)
        {
            RequireSticker(subject != null && performer && director && liveFailure == null && liveCast == subject.recast);
            if (subject.recast != null)
                RequireSticker(RecastSubject().leaves.SequenceEqual(subject.leaves));
            else if (!nestedPerformer)
                RequireSticker(!replacement && !liveLinkRequested && subject.track && subject.author &&
                    subject.author.transform == performer.transform && !subject.track.mutedInHierarchy &&
                    director.GetGenericBinding(subject.track) == subject.author);

            var leaves = new Renderer[subject.leaves.Length];
            for (int i = 0; i < leaves.Length; i++)
            {
                var leaf = subject.leaves[i];
                RequireSticker(leaf && subject.meshes[i] && StickerMesh(leaf) == subject.meshes[i]);
                if (subject.recast == null) RequireSticker(subject.owners.Any(owner => Contains(owner, leaf.transform)));
                leaves[i] = leaf;
                if (leaf is SkinnedMeshRenderer skin)
                {
                    var eye = splitEyes.SingleOrDefault(x => x.source == skin);
                    if (!eye.source) continue;
                    RequireSticker(eye.proxy && eye.mesh && skin.forceRenderingOff &&
                        eye.proxy.transform.parent == skin.transform &&
                        eye.proxy.GetComponent<MeshFilter>().sharedMesh == eye.mesh);
                    leaves[i] = eye.proxy;
                }
            }
            foreach (var item in leaves)
            {
                ActorStickerCamera.RequireLeaf(item);
                var materials = item.sharedMaterials;
                RequireSticker(materials.Length != 0 && materials.All(m => m && m.shader && m.shader.isSupported &&
                    m.shader.name != "Hidden/InternalErrorShader"));
            }
            return leaves;
        }

        Camera StickerLens()
        {
            RequireSticker(!glitchDisplay || !glitchDisplay.isActiveAndEnabled);
            // Match the live scene capture. Auxiliary cameras can render a separate effects layer.
            var lens = performer.GetComponentsInChildren<Camera>().FirstOrDefault(c => c.isActiveAndEnabled &&
                (!c.TryGetComponent<UniversalAdditionalCameraData>(out var data) || data.renderType == CameraRenderType.Base));
            ActorStickerCamera.RequireLens(lens);
            return lens;
        }

        void RenderActorSticker(Camera lens, double at, int renderWidth, int renderHeight, int width, int height)
        {
            RequireSticker(ready && !exiting && exporting && stickerSession > 0 &&
                ReadStickerSession() == stickerSession && lens && StickerLens() == lens && director.time == at);
            var leaves = StickerLeaves(stickerSubject);
            if (!stickerCamera) stickerCamera = ActorStickerCamera.Create();
            if (!stickerArea)
            {
                var shader = Resources.Load<Shader>("ActorStickerResolve");
                RequireSticker(shader && shader.isSupported);
                stickerArea = new Material(shader) { hideFlags = HideFlags.HideAndDontSave };
            }
            var white = RenderTexture.GetTemporary(exportTarget.descriptor);
            white.filterMode = exportTarget.filterMode;
            try
            {
                stickerCamera.Render(lens, exportTarget, leaves, white);
                ResolveStickerArea(exportTarget, white, exportDisplay, stickerArea, renderWidth, renderHeight, width, height);
            }
            finally
            {
                stickerArea.SetTexture("_StickerWhite", null);
                RenderTexture.ReleaseTemporary(white);
            }
            RequireSticker(ready && !exiting && exporting && liveFailure == null &&
                ReadStickerSession() == stickerSession && director.time == at);
        }

        void ReleaseStickerCamera()
        {
            if (stickerCamera) UnityEngine.Rendering.CoreUtils.Destroy(stickerCamera.gameObject);
            stickerCamera = null;
        }
    }
}
