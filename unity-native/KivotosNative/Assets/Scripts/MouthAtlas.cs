using System.Linq;
using UnityEngine;

public sealed class MouthAtlas : MonoBehaviour
{
    public Renderer MouthRenderer;
    public int MouthMaterialIndex;
    public Vector2 MouthDefaultUV;
    public int Tile { get; private set; }
    public Vector4 UV { get; private set; }
    MaterialPropertyBlock block;
    struct Atlas
    {
        public Texture texture;
        public Vector4 uv;
        public int columns,rows;
        public Atlas(Material mat)
        {
            texture=mat.GetTexture("_MouthTileTex");
            var scale=mat.GetTextureScale("_MouthTileTex");
            var offset=mat.GetTextureOffset("_MouthTileTex");
            // Several presets address a tile on a repeated copy of the sheet.
            if(offset.x<0 || offset.x>1)offset.x=Mathf.Repeat(offset.x,1);
            if(offset.y<0 || offset.y>1)offset.y=Mathf.Repeat(offset.y,1);
            uv=new Vector4(scale.x,scale.y,offset.x,offset.y);
            columns=Mathf.RoundToInt(mat.GetFloat("_MouthTileCols"));
            rows=Mathf.RoundToInt(mat.GetFloat("_MouthTileRows"));
        }
        public bool Contains(int n)=>n%100<columns && n/100<rows;
    }
    internal Material selectedMouth,motionMouth;
    Atlas preferred;
    internal Vector2Int Grid
    {
        get
        {
            var mat=selectedMouth?selectedMouth:MouthRenderer.sharedMaterials[MouthMaterialIndex];
            return new Vector2Int(Mathf.RoundToInt(mat.GetFloat("_MouthTileCols")),Mathf.RoundToInt(mat.GetFloat("_MouthTileRows")));
        }
    }
    Transform driver;
    SkinnedMeshRenderer faceShape;
    MouthAtlas[] shapeMouths;
    Transform upperL,lowerL,upperR,lowerR;
    SkinnedMeshRenderer[] sourceFaces,targetFaces;
    public bool Applied { get; private set; }
    readonly System.Collections.Generic.Dictionary<Renderer,bool> faceDefaults=new System.Collections.Generic.Dictionary<Renderer,bool>();

    public void SetMouthTile(int tile) => Apply(tile, tile < 0);
    public void SetHorizontallyFlippedMouthTile(int tile) => Apply(tile, true);

    static SkinnedMeshRenderer[] Faces(Transform actor) => actor.Cast<Transform>()
        .Where(t=>t.name.Contains("_Face") && !t.name.Contains("_Face00_"))
        .Select(t=>t.GetComponent<SkinnedMeshRenderer>()).Where(r=>r)
        .OrderByDescending(r=>r.name.EndsWith("_Face_Outline",System.StringComparison.Ordinal))
        .ThenBy(r=>r.name,System.StringComparer.Ordinal).ToArray();

    internal void BindDriver(Transform source)
    {
        if(source==transform)return;
        driver=source;
        faceShape=source.Find("CH0069_Cutin_Face_Outline")?.GetComponent<SkinnedMeshRenderer>();
        if(faceShape)
        {
            shapeMouths=GetComponents<MouthAtlas>();
            upperL=RigCast.Find(gameObject,"Bip001 eye_L");
            lowerL=RigCast.Find(gameObject,"Bip001 bone_eye_D_L");
            upperR=RigCast.Find(gameObject,"Bip001 eye_R");
            lowerR=RigCast.Find(gameObject,"Bip001 bone_eye_D_R");
        }
        targetFaces=Faces(transform);
        if(targetFaces.Length<2)return;
        sourceFaces=Faces(driver);
        foreach(var face in targetFaces)face.gameObject.SetActive(true);
        FollowFace();
    }

    internal void FollowFace()
    {
        // Mika's cut-in animates eyelids and lips with two mesh shapes instead of the standard rig.
        if(faceShape)
        {
            // The eyelash meshes meet before their upper and lower joint centers coincide.
            float blink=faceShape.GetBlendShapeWeight(0)*.008f;
            void CloseLids(Transform upper,Transform lower)
            {
                if(!upper || !lower)return;
                var delta=Vector3.right*((lower.localPosition.x-upper.localPosition.x)*blink);
                upper.localPosition+=delta*.85f;
                lower.localPosition-=delta*.15f;
            }
            CloseLids(upperL,lowerL);
            CloseLids(upperR,lowerR);
            float open=faceShape.GetBlendShapeWeight(1);
            foreach(var mouth in shapeMouths)
                if(mouth.motionMouth || mouth.selectedMouth)mouth.ApplyLipShape(open);
        }
        if(sourceFaces==null)return;
        // A cut can animate Renderer.enabled, the face GameObject, or both.
        int slot=System.Array.FindIndex(sourceFaces,r=>r.enabled && r.gameObject.activeSelf);
        if(slot<0 || slot>=targetFaces.Length)slot=0;
        for(int i=0;i<targetFaces.Length;i++)targetFaces[i].enabled=i==slot;
    }

    void ApplyLipShape(float open)
    {
        // Equal-sized sheets can have different tile orders.
        var (closed,parted,smile)=preferred.texture.name switch
        {
            "Character_Mouth_Black" or "Character_Mouth_Decagramaton"=>(401,402,405),
            "Character_Mouth_High"=>(700,603,506),
            "Character_Mouth_2"=>(500,605,700),
            "Hina_Mouth"=>(300,301,201),
            "Izuna_Mouth"=>(100,103,302),
            "Tsurugi_Mouth"=>(201,300,301),
            "CH0107_Mouth"=>(101,203,201),
            "CH0079_Mouth" or "CH0344_Mouth"=>(202,301,302),
            _=>(401,402,3)
        };
        SetMouthTile(open>65?smile:open>30?parted:closed);
    }

    public void SetFaceMesh(int sibling,bool show)
    {
        // Sibling indices refer only to the animated prefab. A different model can have an arm at that index.
        var actor=driver?driver:transform;
        if(sibling<0 || sibling>=actor.childCount ||
            !actor.GetChild(sibling).TryGetComponent<SkinnedMeshRenderer>(out var child))return;
        faceDefaults.TryAdd(child,child.enabled);
        child.enabled=show;
    }

    public void ResetPose()
    {
        foreach(var pair in faceDefaults) pair.Key.enabled=pair.Value;
        SetMouthTileToDefault();
    }

    public void SetMouthTileToDefault()
    {
        if (!MouthRenderer) return;
        if (block == null)
        {
            var materials = MouthRenderer.sharedMaterials;
            if (MouthMaterialIndex < 0 || MouthMaterialIndex >= materials.Length) return;
            var mat = materials[MouthMaterialIndex];
            if (!mat || !mat.HasProperty("_MouthTileTex")) return;
            // EX tile indices and the resting offset belong to the same sheet.
            preferred=new Atlas(selectedMouth?selectedMouth:motionMouth?motionMouth:mat);
            block = new MaterialPropertyBlock();
        }
        Tile=0;
        UV=preferred.uv;
        if(Applied || selectedMouth || motionMouth)Write(preferred);
        Applied=false;
    }

    void Apply(int tile, bool flip)
    {
        if(block==null) SetMouthTileToDefault();
        if(block==null) return;
        int n = Mathf.Abs(tile);
        var atlas=preferred;
        if(!atlas.Contains(n)){SetMouthTileToDefault();return;}
        Applied=true;
        Tile = tile;
        UV = new Vector4((flip ? -1 : 1) * Mathf.Abs(atlas.uv.x), atlas.uv.y,
            (n % 100 + (flip ? 1f : 0f)) / atlas.columns, (float)(n / 100) / atlas.rows);
        Write(atlas);
    }

    void Write(Atlas atlas)
    {
        MouthRenderer.GetPropertyBlock(block, MouthMaterialIndex);
        if(motionMouth || selectedMouth)block.SetTexture("_MouthTileTex",atlas.texture);
        block.SetVector("_MouthTileTex_ST", UV);
        MouthRenderer.SetPropertyBlock(block, MouthMaterialIndex);
    }
}
