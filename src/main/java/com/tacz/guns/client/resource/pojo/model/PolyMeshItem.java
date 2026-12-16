package com.tacz.guns.client.resource.pojo.model;

import com.google.gson.annotations.SerializedName;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Bedrock geometry {@code poly_mesh} data for arbitrary triangle/quad polygon meshes.
 */
public class PolyMeshItem {
    @SerializedName("normalized_uvs")
    private boolean normalizedUvs = false;

    @SerializedName("positions")
    private List<List<Float>> positions;

    @SerializedName("normals")
    private List<List<Float>> normals;

    @SerializedName("uvs")
    private List<List<Float>> uvs;

    /**
     * Each polygon is a list of vertex index triples {@code [posIdx, normalIdx, uvIdx]}.
     */
    @SerializedName("polys")
    private List<List<List<Integer>>> polys;

    public boolean isNormalizedUvs() {
        return normalizedUvs;
    }

    @Nullable
    public List<List<Float>> getPositions() {
        return positions;
    }

    @Nullable
    public List<List<Float>> getNormals() {
        return normals;
    }

    @Nullable
    public List<List<Float>> getUvs() {
        return uvs;
    }

    @Nullable
    public List<List<List<Integer>>> getPolys() {
        return polys;
    }
}
