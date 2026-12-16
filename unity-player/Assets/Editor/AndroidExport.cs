using System;
using System.IO;
using UnityEditor;
using UnityEditor.Build;
using UnityEditor.Build.Reporting;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

namespace Kivotos.Editor
{
    public static class AndroidExport
    {
        [Serializable] class WebPipeline { public CutInBloom.Settings finalBloom; }
        [Serializable] class WebAmbient { public float[] sky, equator, ground, coefficients; }

        // CaptureFrame already targets ARGBHalf, even on the mobile 32-bit HDR preset.
        // URP otherwise strips _ENABLE_ALPHA_OUTPUT and UberPost forces A=1.
        internal static void EnableCaptureAlpha(UniversalRenderPipelineAsset pipeline)
        {
            using var state = new SerializedObject(pipeline);
            var alpha = state.FindProperty("m_AllowPostProcessAlphaOutput");
            if (alpha == null || alpha.propertyType != SerializedPropertyType.Boolean)
                throw new InvalidDataException("URP post-process alpha setting is unavailable.");
            if (!alpha.boolValue)
            {
                alpha.boolValue = true;
                state.ApplyModifiedPropertiesWithoutUndo();
                EditorUtility.SetDirty(pipeline);
            }
            if (!pipeline.allowPostProcessAlphaOutput)
                throw new InvalidDataException("URP would discard transparent capture alpha.");
        }

        public static void Build()
        {
            if (EditorUserBuildSettings.activeBuildTarget != BuildTarget.Android)
                throw new InvalidOperationException("Run the Unity Editor with -buildTarget Android.");

            const string generated = "Assets/PlayerBuild";
            const string scenePath = generated + "/CutInPlayer.unity";
            if (!AssetDatabase.IsValidFolder(generated))
                AssetDatabase.CreateFolder("Assets", "PlayerBuild");

            const string pipelinePath = generated + "/CutInPipeline.asset";
            var pipeline = AssetDatabase.LoadAssetAtPath<UniversalRenderPipelineAsset>(pipelinePath);
            if (!pipeline)
            {
                var renderer = ScriptableObject.CreateInstance<UniversalRendererData>();
                renderer.postProcessData = AssetDatabase.LoadAssetAtPath<PostProcessData>(
                    "Packages/com.unity.render-pipelines.universal/Runtime/Data/PostProcessData.asset");
                AssetDatabase.CreateAsset(renderer, generated + "/CutInRenderer.asset");
                pipeline = UniversalRenderPipelineAsset.Create(renderer);
                AssetDatabase.CreateAsset(pipeline, pipelinePath);
            }
            EnableCaptureAlpha(pipeline);
            var rendererData = AssetDatabase.LoadAssetAtPath<UniversalRendererData>(generated + "/CutInRenderer.asset");
            if (!rendererData.rendererFeatures.Exists(f => f is CutInClock))
            {
                var clock = ScriptableObject.CreateInstance<CutInClock>();
                clock.name = "Cut-in clock";
                AssetDatabase.AddObjectToAsset(clock, rendererData);
                rendererData.rendererFeatures.Add(clock);
                EditorUtility.SetDirty(rendererData);
            }
            var bloom = (CutInBloom)rendererData.rendererFeatures.Find(f => f is CutInBloom);
            if (!bloom)
            {
                bloom = ScriptableObject.CreateInstance<CutInBloom>();
                bloom.name = "MXFinalBloom";
                AssetDatabase.AddObjectToAsset(bloom, rendererData);
                rendererData.rendererFeatures.Add(bloom);
            }
            bloom.shader = WebBloomShader.Import(generated);
            bloom.settings = JsonUtility.FromJson<WebPipeline>(File.ReadAllText("../src/data/jpExRenderPipeline.json")).finalBloom;
            EditorUtility.SetDirty(bloom);
            EditorUtility.SetDirty(rendererData);
            GraphicsSettings.defaultRenderPipeline = pipeline;
            QualitySettings.renderPipeline = pipeline;

            var scene = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);
            var ambient = JsonUtility.FromJson<WebAmbient>(File.ReadAllText("../src/data/jpExCutinDefaults.json"));
            Color Tone(float[] v) => new Color(v[0], v[1], v[2]);
            RenderSettings.ambientMode = AmbientMode.Trilight;
            RenderSettings.ambientSkyColor = Tone(ambient.sky);
            RenderSettings.ambientEquatorColor = Tone(ambient.equator);
            RenderSettings.ambientGroundColor = Tone(ambient.ground);
            var probe = new SphericalHarmonicsL2();
            for (int c = 0; c < 3; c++)
                for (int i = 0; i < 9; i++) probe[c, i] = ambient.coefficients[c * 9 + i];
            RenderSettings.ambientProbe = probe;
            new GameObject("KivotosCutIn", typeof(CutInPlayer));
            if (!EditorSceneManager.SaveScene(scene, scenePath))
                throw new IOException("Could not save the Unity player scene.");

            PlayerSettings.SetApplicationIdentifier(NamedBuildTarget.Android, "io.github.kivotos.studio");
            PlayerSettings.SetScriptingBackend(NamedBuildTarget.Android, ScriptingImplementation.IL2CPP);
            PlayerSettings.Android.applicationEntry = AndroidApplicationEntry.Activity;
            PlayerSettings.Android.targetArchitectures = AndroidArchitecture.ARM64 | AndroidArchitecture.X86_64;
            PlayerSettings.Android.minSdkVersion = AndroidSdkVersions.AndroidApiLevel30;
            PlayerSettings.colorSpace = ColorSpace.Linear;
            PlayerSettings.defaultInterfaceOrientation = UIOrientation.LandscapeLeft;
            PlayerSettings.stripEngineCode = false;
            EditorUserBuildSettings.exportAsGoogleAndroidProject = true;
            AssetDatabase.SaveAssets();

            var export = Environment.GetEnvironmentVariable("KIVOTOS_UNITY_EXPORT");
            if (string.IsNullOrEmpty(export))
                export = Path.Combine(Application.dataPath, "../../android/unity-export");
            var result = BuildPipeline.BuildPlayer(new BuildPlayerOptions
            {
                scenes = new[] { scenePath },
                target = BuildTarget.Android,
                locationPathName = Path.GetFullPath(export),
                options = BuildOptions.None
            });
            if (result.summary.result != BuildResult.Succeeded)
                throw new InvalidOperationException($"Unity Android export failed ({result.summary.totalErrors} errors).");
        }
    }
}
