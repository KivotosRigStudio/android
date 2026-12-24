using UnityEditor;
using UnityEditor.Build;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using System.IO;

public static class NativePipeline
{
    public static void Configure()
    {
        const string dir = "Assets/Settings";
        Directory.CreateDirectory(dir);
        var renderer = AssetDatabase.LoadAssetAtPath<UniversalRendererData>(dir + "/Forward.asset");
        if (!renderer)
        {
            renderer = ScriptableObject.CreateInstance<UniversalRendererData>();
            AssetDatabase.CreateAsset(renderer, dir + "/Forward.asset");
        }
        renderer.renderingMode = RenderingMode.Forward;
        renderer.depthPrimingMode = DepthPrimingMode.Disabled;
        renderer.copyDepthMode = CopyDepthMode.AfterOpaques;
        EditorUtility.SetDirty(renderer);
        var urp = AssetDatabase.LoadAssetAtPath<UniversalRenderPipelineAsset>(dir + "/Studio.asset");
        if (!urp)
        {
            urp = UniversalRenderPipelineAsset.Create(renderer);
            AssetDatabase.CreateAsset(urp, dir + "/Studio.asset");
        }
        urp.supportsHDR = false;
        urp.msaaSampleCount = 1;
        urp.renderScale = 1;
        urp.supportsCameraDepthTexture = false;
        urp.supportsCameraOpaqueTexture = true;
        urp.shadowDistance = 75;
        urp.shadowCascadeCount = 1;
        urp.shadowDepthBias = 0.25f;
        urp.shadowNormalBias = 0.18f;
        var so = new SerializedObject(urp);
        so.FindProperty("m_MainLightShadowsSupported").boolValue = true;
        so.FindProperty("m_MainLightShadowmapResolution").intValue = 2048;
        so.FindProperty("m_AdditionalLightsPerObjectLimit").intValue = 4;
        so.FindProperty("m_AdditionalLightShadowsSupported").boolValue = false;
        so.FindProperty("m_SoftShadowsSupported").boolValue = true;
        so.ApplyModifiedPropertiesWithoutUndo();
        EditorUtility.SetDirty(urp);
        GraphicsSettings.defaultRenderPipeline = urp;
        QualitySettings.renderPipeline = urp;
        QualitySettings.vSyncCount = 0;
        PlayerSettings.companyName = "Kivotos Rig Studio";
        PlayerSettings.productName = "Kivotos Native";
        PlayerSettings.defaultScreenWidth = 1920;
        PlayerSettings.defaultScreenHeight = 1080;
        PlayerSettings.fullScreenMode = FullScreenMode.Windowed;
        PlayerSettings.resizableWindow = true;
        PlayerSettings.runInBackground = true;
        PlayerSettings.colorSpace = ColorSpace.Linear;
        PlayerSettings.SetScriptingBackend(NamedBuildTarget.Standalone, ScriptingImplementation.Mono2x);
        AssetDatabase.SaveAssets();
        Debug.Log("KivotosNative pipeline " + urp.name + ", " + renderer.renderingMode);
    }
}
