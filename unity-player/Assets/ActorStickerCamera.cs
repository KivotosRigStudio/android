using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

namespace Kivotos
{
    // Only the disposable, disabled camera has this component. No global callback,
    // scene-camera mutation, materials, forceRenderingOff or post state to unwind.
    internal sealed class ActorStickerCamera : MonoBehaviour
    {
        internal bool sawIsolatedPass;
        bool submitting;

        internal static ActorStickerCamera Create()
        {
            var node = new GameObject("Isolated actor export") { hideFlags = HideFlags.HideAndDontSave };
            try
            {
                node.AddComponent<Camera>().enabled = false;
                var data = node.AddComponent<UniversalAdditionalCameraData>();
                data.renderType = CameraRenderType.Base;
                data.renderPostProcessing = false;
                data.volumeLayerMask = 0;
                data.antialiasing = AntialiasingMode.None;
                data.allowXRRendering = false;
                return node.AddComponent<ActorStickerCamera>();
            }
            catch
            {
                CoreUtils.Destroy(node);
                throw;
            }
        }

        internal static void RequireLens(Camera lens)
        {
            if (!lens || !lens.isActiveAndEnabled || lens.cameraType != CameraType.Game ||
                lens.stereoEnabled || lens.commandBufferCount != 0 ||
                lens.rect != new Rect(0, 0, 1, 1) || !(lens.aspect > 0) || !float.IsFinite(lens.aspect))
                throw new InvalidDataException("Unsupported sticker camera");
            // The isolated base camera takes the main lens only. Its own stack remains empty.
            if (lens.TryGetComponent<UniversalAdditionalCameraData>(out var data) && data.renderType != CameraRenderType.Base)
                throw new InvalidDataException("Overlay camera");
        }

        internal static void RequireLeaf(Renderer leaf)
        {
            // A layer is on a GameObject, not on a Renderer. A second renderer,
            // particle, UI, terrain, command script, etc. cannot hitch a ride.
            if (!leaf || leaf is not (SkinnedMeshRenderer or MeshRenderer) || leaf.isPartOfStaticBatch ||
                leaf.GetComponents<Component>().Any(c => c && c != leaf && c is not (Transform or MeshFilter or Animator)))
                throw new InvalidDataException("Nonexclusive actor leaf");
        }

        internal static void Isolate(Camera lens, Renderer[] permitted, Action<int, float[]> draw)
        {
            var leaves = new List<GameObject>();
            foreach (var item in permitted)
            {
                RequireLeaf(item);
                if (!item.enabled || item.forceRenderingOff || !item.gameObject.activeInHierarchy ||
                    item.shadowCastingMode == ShadowCastingMode.ShadowsOnly ||
                    (lens.cullingMask & (1 << item.gameObject.layer)) == 0) continue;
                leaves.Add(item.gameObject);
            }
            if (leaves.Count != leaves.Distinct().Count()) throw new InvalidDataException("Duplicate leaf");
            int occupied = 0;
            // FindObjectsByType omits HideFlags.DontSave, which is not a rendering guarantee.
            foreach (var item in Resources.FindObjectsOfTypeAll<GameObject>())
                if (item && item.scene.IsValid()) occupied |= 1 << item.layer;
            if (Resources.FindObjectsOfTypeAll<Canvas>().Any(c =>
                c && c.gameObject.scene.IsValid() && c.isActiveAndEnabled && c.renderMode == RenderMode.ScreenSpaceOverlay))
                throw new InvalidDataException("Overlay UI is active");
            var lights = Resources.FindObjectsOfTypeAll<Light>()
                .Where(l => l && l.gameObject.scene.IsValid() && l.isActiveAndEnabled).ToArray();
            var plan = new ActorStickerMask(occupied, leaves.Select(x => x.layer).ToArray(),
                lights.Select(x => x.cullingMask).ToArray());
            var distances = (float[])lens.layerCullDistances.Clone();
            plan.Draw(distances, (i, value) =>
            {
                leaves[i].layer = value;
                if (leaves[i].layer != value) throw new InvalidOperationException("Layer not applied");
            }, (i, value) =>
            {
                lights[i].cullingMask = value;
                if (lights[i].cullingMask != value) throw new InvalidOperationException("Light mask not applied");
            }, mask => draw(mask, distances));
        }

        // Each matte needs its own renderer receipt. A successful white pass
        // cannot attest to a skipped black pass on a reused render target.
        internal void SubmitVerified(Action submit)
        {
            sawIsolatedPass = false;
            submit();
            if (!sawIsolatedPass) throw new InvalidDataException("Not the Studio sticker renderer");
        }

        internal void Render(Camera lens, RenderTexture destination, Renderer[] permitted, RenderTexture white = null)
        {
            RequireLens(lens);
            if (submitting || !destination || destination.format != RenderTextureFormat.ARGBHalf ||
                destination.antiAliasing != 1 ||
                GraphicsSettings.currentRenderPipeline is not UniversalRenderPipelineAsset)
                throw new InvalidDataException("Sticker renderer unavailable");
            var copy = GetComponent<Camera>();
            var data = GetComponent<UniversalAdditionalCameraData>();
            var active = RenderTexture.active;
            bool srgb = GL.sRGBWrite;
            submitting = true;
            try
            {
                copy.CopyFrom(lens);
                copy.enabled = false;
                copy.RemoveAllCommandBuffers();
                copy.targetTexture = destination;
                copy.clearFlags = CameraClearFlags.SolidColor;
                copy.backgroundColor = Color.clear;
                copy.useOcclusionCulling = false;
                copy.allowDynamicResolution = false;
                copy.allowMSAA = false; // sticker resolves its own 2x coverage, never an unresolved MSAA target
                copy.stereoTargetEye = StereoTargetEyeMask.None;
                copy.transform.SetPositionAndRotation(lens.transform.position, lens.transform.rotation);
                copy.aspect = lens.aspect;
                copy.worldToCameraMatrix = lens.worldToCameraMatrix;
                copy.projectionMatrix = lens.projectionMatrix;
                copy.cullingMatrix = lens.cullingMatrix;
                bool extra = lens.TryGetComponent<UniversalAdditionalCameraData>(out var source);
                data.renderShadows = !extra || source.renderShadows;
                data.requiresDepthOption = extra ? source.requiresDepthOption : CameraOverrideOption.UsePipelineSettings;
                data.requiresColorOption = extra ? source.requiresColorOption : CameraOverrideOption.UsePipelineSettings;
                var request = new UniversalRenderPipeline.SingleCameraRequest { destination = destination };
                if (!RenderPipeline.SupportsRenderRequest(copy, request))
                    throw new InvalidDataException("Single camera request unavailable");

                // A failed or skipped draw can never return the previous scene from a reused RT.
                if (!destination.IsCreated() && !destination.Create()) throw new IOException("No sticker target");
                RenderTexture.active = destination;
                GL.Clear(true, true, Color.clear);
                RenderTexture.active = active;
                Isolate(lens, permitted, (mask, distances) =>
                {
                    copy.cullingMask = mask;
                    copy.layerCullDistances = distances;
                    // Synchronous, after the real frame. Never hold a layer across an await, JNI
                    // call, Director evaluation, or the host's normal camera render.
                    SubmitVerified(() => RenderPipeline.SubmitRenderRequest(copy, request));
                    if (white)
                    {
                        // Some character shaders store a lighting mask in alpha. Sample both mattes in one pose.
                        copy.backgroundColor = Color.white;
                        copy.targetTexture = white;
                        request.destination = white;
                        SubmitVerified(() => RenderPipeline.SubmitRenderRequest(copy, request));
                    }
                });
            }
            finally
            {
                submitting = false;
                RenderTexture.active = active;
                GL.sRGBWrite = srgb;
                if (copy) { copy.targetTexture = null; copy.cullingMask = 0; copy.enabled = false; }
            }
        }
    }
}
