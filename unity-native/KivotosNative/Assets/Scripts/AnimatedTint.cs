using UnityEngine;

// Animation 2749674 drives real serialized color channels on a renderer slot.
public sealed class AnimatedTint : MonoBehaviour
{
    public Renderer Renderer;
    public int MaterialIndex;
    public bool GetMaterialInstanceNow;
    public string PropertyName;
    public Color Color;
    MaterialPropertyBlock block;

    public void Apply()
    {
        if (!isActiveAndEnabled || !Renderer || MaterialIndex>=Renderer.sharedMaterials.Length) return;
        block ??= new MaterialPropertyBlock();
        Renderer.GetPropertyBlock(block,MaterialIndex);
        block.SetColor(PropertyName,Color);
        Renderer.SetPropertyBlock(block,MaterialIndex);
    }
}
