using UnityEngine;

public sealed class MouthAtlas : MonoBehaviour
{
    public Renderer MouthRenderer;
    public int MouthMaterialIndex;
    public Vector2 MouthDefaultUV;
    public int Tile { get; private set; }
    public Vector4 UV { get; private set; }
    MaterialPropertyBlock block;
    Vector2 scale, step;
    Vector4 original;
    public bool Applied { get; private set; }
    readonly System.Collections.Generic.Dictionary<Renderer,bool> faceDefaults=new System.Collections.Generic.Dictionary<Renderer,bool>();

    public void SetMouthTile(int tile) => Apply(tile, tile < 0);
    public void SetHorizontallyFlippedMouthTile(int tile) => Apply(tile, true);

    public void SetFaceMesh(int sibling,bool show)
    {
        if(sibling<0 || sibling>=transform.childCount) return;
        var child=transform.GetChild(sibling);
        if(child.name.Contains("_Face") && child.TryGetComponent<Renderer>(out var face))
        {
            if(!faceDefaults.ContainsKey(face)) faceDefaults.Add(face,face.enabled);
            face.enabled=show;
        }
    }

    public void ResetPose()
    {
        foreach(var pair in faceDefaults) pair.Key.enabled=pair.Value;
        if (!MouthRenderer) return;
        if (block == null)
        {
            var materials = MouthRenderer.sharedMaterials;
            if (MouthMaterialIndex < 0 || MouthMaterialIndex >= materials.Length) return;
            var mat = materials[MouthMaterialIndex];
            if (!mat || !mat.HasProperty("_MouthTileTex")) return;
            scale = mat.GetTextureScale("_MouthTileTex");
            var offset=mat.GetTextureOffset("_MouthTileTex");
            original=new Vector4(scale.x,scale.y,offset.x,offset.y);
            step = new Vector2(1f / mat.GetFloat("_MouthTileCols"), 1f / mat.GetFloat("_MouthTileRows"));
            block = new MaterialPropertyBlock();
        }
        Tile=0;
        UV=original;
        if(Applied)
        {
            MouthRenderer.GetPropertyBlock(block,MouthMaterialIndex);
            block.SetVector("_MouthTileTex_ST",UV);
            MouthRenderer.SetPropertyBlock(block,MouthMaterialIndex);
            Applied=false;
        }
    }

    void Apply(int tile, bool flip)
    {
        if(block==null) ResetPose();
        if(block==null) return;
        Applied=true;
        Tile = tile;
        int n = Mathf.Abs(tile);
        UV = new Vector4((flip ? -1 : 1) * Mathf.Abs(scale.x), scale.y,
            (n % 100 + (flip ? 1 : 0)) * step.x, (n / 100) * step.y);
        MouthRenderer.GetPropertyBlock(block, MouthMaterialIndex);
        block.SetVector("_MouthTileTex_ST", UV);
        MouthRenderer.SetPropertyBlock(block, MouthMaterialIndex);
    }
}
