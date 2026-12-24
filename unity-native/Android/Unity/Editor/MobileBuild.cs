using System;
using System.IO;
using System.Linq;
using UnityEditor;
using UnityEditor.Build;
using UnityEditor.Build.Reporting;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

public static class MobileBuild
{
    public static void Export()
    {
        if (EditorUserBuildSettings.activeBuildTarget != BuildTarget.Android)
            throw new InvalidOperationException("Use -buildTarget Android");
        NativePipeline.Configure();
        var pipeline = (UniversalRenderPipelineAsset)GraphicsSettings.defaultRenderPipeline;
        pipeline.supportsCameraOpaqueTexture = false;
        pipeline.useSRPBatcher = true;
        using (var data = new SerializedObject(pipeline))
        {
            data.FindProperty("m_AllowPostProcessAlphaOutput").boolValue = true;
            data.ApplyModifiedPropertiesWithoutUndo();
        }
        var renderer = AssetDatabase.LoadAssetAtPath<UniversalRendererData>("Assets/Settings/Forward.asset");
        renderer.postProcessData = null;
        T Feature<T>() where T:ScriptableRendererFeature
        {
            var item=renderer.rendererFeatures.OfType<T>().FirstOrDefault();
            if(!item)
            {
                item=ScriptableObject.CreateInstance<T>();
                item.name=typeof(T).Name;
                AssetDatabase.AddObjectToAsset(item,renderer);
                renderer.rendererFeatures.Add(item);
            }
            EditorUtility.SetDirty(item);
            return item;
        }
        var outline=Feature<RenderObjects>();
        outline.settings.filterSettings.LayerMask=-1;
        outline.settings.filterSettings.PassNames=new[]{"KivotosInk"};
        outline.settings.overrideMode=RenderObjects.RenderObjectsSettings.OverrideMaterialMode.None;
        outline.settings.Event=RenderPassEvent.AfterRenderingOpaques;
        renderer.rendererFeatures.RemoveAll(f=>f is FullScreenPassRendererFeature);
        var effect=Feature<StudioEffects>();
        var shader=Shader.Find("Kivotos/Screen");
        if(!shader)throw new InvalidOperationException("Kivotos/Screen missing");
        if(!effect.passMaterial || effect.passMaterial.shader!=shader)
        {
            effect.passMaterial=AssetDatabase.LoadAllAssetsAtPath(AssetDatabase.GetAssetPath(renderer))
                .OfType<Material>().FirstOrDefault(m=>m.shader==shader);
            if(!effect.passMaterial)
            {
                effect.passMaterial=new Material(shader){name="Studio screen"};
                AssetDatabase.AddObjectToAsset(effect.passMaterial,renderer);
            }
        }
        effect.SetActive(false);
        EditorUtility.SetDirty(renderer);
        var scene = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);
        var studio = new GameObject("Studio").AddComponent<StudioPlayer>();
        studio.outline=outline;
        studio.screenEffects=effect;
        studio.overview = new GameObject("Studio Camera").AddComponent<Camera>();
        studio.overview.tag = "MainCamera";
        studio.overview.clearFlags = CameraClearFlags.SolidColor;
        studio.overview.backgroundColor = StudioPlayer.DefaultBackground;
        studio.overview.nearClipPlane = .01f;
        studio.overview.gameObject.AddComponent<AudioListener>();
        studio.keyLight = new GameObject("Key Light").AddComponent<Light>();
        studio.keyLight.type = LightType.Directional;
        studio.keyLight.transform.rotation = Quaternion.Euler(36,204,0);
        studio.keyLight.shadows = LightShadows.Soft;
        RenderSettings.ambientMode = AmbientMode.Trilight;
        RenderSettings.ambientSkyColor = new Color(1,.96848f,.8915094f);
        RenderSettings.ambientEquatorColor = new Color(.3f,.36638f,.6f);
        RenderSettings.ambientGroundColor = new Color(.22642f,.12787f,.05874f);
        const string path = "Assets/Studio.unity";
        if (!EditorSceneManager.SaveScene(scene,path)) throw new IOException(path);

        PlayerSettings.SetApplicationIdentifier(NamedBuildTarget.Android, "io.github.kivotos.studio.nativeplayer");
        PlayerSettings.SetScriptingBackend(NamedBuildTarget.Android, ScriptingImplementation.IL2CPP);
        PlayerSettings.Android.applicationEntry = AndroidApplicationEntry.Activity;
        PlayerSettings.Android.optimizedFramePacing = true;
        PlayerSettings.Android.targetArchitectures = Environment.GetEnvironmentVariable("KIVOTOS_ABI") switch
        {
            "universal" => AndroidArchitecture.ARM64 | AndroidArchitecture.X86_64,
            "x86_64" => AndroidArchitecture.X86_64,
            _ => AndroidArchitecture.ARM64
        };
        PlayerSettings.Android.minSdkVersion = AndroidSdkVersions.AndroidApiLevel30;
        PlayerSettings.Android.targetSdkVersion = (AndroidSdkVersions)36;
        PlayerSettings.productName = "Kivotos Rig Studio";
        PlayerSettings.runInBackground = false;
        PlayerSettings.defaultInterfaceOrientation = UIOrientation.AutoRotation;
        PlayerSettings.allowedAutorotateToPortrait = true;
        PlayerSettings.allowedAutorotateToPortraitUpsideDown = false;
        PlayerSettings.allowedAutorotateToLandscapeLeft = true;
        PlayerSettings.allowedAutorotateToLandscapeRight = true;
        PlayerSettings.stripEngineCode = false;
        PlayerSettings.allowUnsafeCode = true;
        PlayerSettings.SetUseDefaultGraphicsAPIs(BuildTarget.Android,false);
        PlayerSettings.SetGraphicsAPIs(BuildTarget.Android,new[]{GraphicsDeviceType.OpenGLES3, GraphicsDeviceType.Vulkan});
        EditorUserBuildSettings.exportAsGoogleAndroidProject = true;
        AssetDatabase.SaveAssets();
        var result = BuildPipeline.BuildPlayer(new BuildPlayerOptions {
            scenes = new[]{path}, target = BuildTarget.Android,
            locationPathName = Environment.GetEnvironmentVariable("KIVOTOS_UNITY_EXPORT"),
            options = BuildOptions.StrictMode
        });
        if (result.summary.result!=BuildResult.Succeeded)
            throw new InvalidOperationException($"Android export failed ({result.summary.totalErrors} errors)");
    }
}
