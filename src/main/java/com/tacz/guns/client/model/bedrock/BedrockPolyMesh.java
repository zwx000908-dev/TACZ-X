package com.tacz.guns.client.model.bedrock;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tacz.guns.client.resource.pojo.model.PolyMeshItem;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

/**
 * Renders Bedrock {@code poly_mesh} geometry (triangles, quads, or convex n-gons) into
 * Blaze3D {@link VertexConsumer} quad streams without per-vertex heap allocations.
 */
public class BedrockPolyMesh implements BedrockCube {
    // Packed quad array: 4 vertices * 8 floats (x, y, z, u, v, nx, ny, nz) = 32 floats per quad
    private static final int FLOATS_PER_VERTEX = 8;
    private static final int FLOATS_PER_QUAD = FLOATS_PER_VERTEX * 4;

    private final float[] quadData;
    private final int quadCount;

    public BedrockPolyMesh(PolyMeshItem mesh, float pivotX, float pivotY, float pivotZ, float texWidth, float texHeight) {
        List<List<Float>> positions = mesh.getPositions();
        List<List<Float>> normals = mesh.getNormals();
        List<List<Float>> uvs = mesh.getUvs();
        List<List<List<Integer>>> polys = mesh.getPolys();

        if (positions == null || polys == null || positions.isEmpty() || polys.isEmpty()) {
            this.quadData = new float[0];
            this.quadCount = 0;
            return;
        }

        boolean normalizedUvs = mesh.isNormalizedUvs();
        float invTexW = normalizedUvs || texWidth <= 0 ? 1.0F : (1.0F / texWidth);
        float invTexH = normalizedUvs || texHeight <= 0 ? 1.0F : (1.0F / texHeight);

        List<float[]> quads = new ArrayList<>(polys.size());
        for (List<List<Integer>> poly : polys) {
            if (poly == null || poly.size() < 3) {
                continue;
            }
            int vCount = poly.size();
            if (vCount == 3) {
                float[] q = buildQuad(positions, normals, uvs, poly.get(0), poly.get(1), poly.get(2), poly.get(2),
                        true, pivotX, pivotY, pivotZ, invTexW, invTexH);
                if (q != null) {
                    quads.add(q);
                }
            } else if (vCount == 4) {
                float[] q = buildQuad(positions, normals, uvs, poly.get(0), poly.get(1), poly.get(2), poly.get(3),
                        false, pivotX, pivotY, pivotZ, invTexW, invTexH);
                if (q != null) {
                    quads.add(q);
                }
            } else {
                // Fan-triangulate convex n-gons into degenerate quads
                List<Integer> v0 = poly.get(0);
                for (int i = 1; i + 1 < vCount; i++) {
                    float[] q = buildQuad(positions, normals, uvs, v0, poly.get(i), poly.get(i + 1), poly.get(i + 1),
                            true, pivotX, pivotY, pivotZ, invTexW, invTexH);
                    if (q != null) {
                        quads.add(q);
                    }
                }
            }
        }

        this.quadCount = quads.size();
        this.quadData = new float[this.quadCount * FLOATS_PER_QUAD];
        for (int i = 0; i < this.quadCount; i++) {
            System.arraycopy(quads.get(i), 0, this.quadData, i * FLOATS_PER_QUAD, FLOATS_PER_QUAD);
        }
    }

    private static float[] buildQuad(List<List<Float>> positions,
                                     List<List<Float>> normals,
                                     List<List<Float>> uvs,
                                     List<Integer> i0, List<Integer> i1, List<Integer> i2, List<Integer> i3,
                                     boolean isTriangle,
                                     float pivotX, float pivotY, float pivotZ,
                                     float invTexW, float invTexH) {
        float[] q = new float[FLOATS_PER_QUAD];
        if (!writeVertex(q, 0, positions, normals, uvs, i0, pivotX, pivotY, pivotZ, invTexW, invTexH)) return null;
        if (!writeVertex(q, 1, positions, normals, uvs, i1, pivotX, pivotY, pivotZ, invTexW, invTexH)) return null;
        if (!writeVertex(q, 2, positions, normals, uvs, i2, pivotX, pivotY, pivotZ, invTexW, invTexH)) return null;
        if (!writeVertex(q, 3, positions, normals, uvs, i3, pivotX, pivotY, pivotZ, invTexW, invTexH)) return null;

        // Compute geometric normal in BedrockPart local space (after Y flip) and ensure outward winding
        float e1x = q[8] - q[0];
        float e1y = q[9] - q[1];
        float e1z = q[10] - q[2];
        float e2x = q[16] - q[0];
        float e2y = q[17] - q[1];
        float e2z = q[18] - q[2];
        float cx = e1y * e2z - e1z * e2y;
        float cy = e1z * e2x - e1x * e2z;
        float cz = e1x * e2y - e1y * e2x;

        float nx = q[5];
        float ny = q[6];
        float nz = q[7];
        if (nx == 0.0F && ny == 0.0F && nz == 0.0F) {
            float len = (float) Math.sqrt(cx * cx + cy * cy + cz * cz);
            if (len > 1.0e-7F) {
                nx = cx / len;
                ny = cy / len;
                nz = cz / len;
                for (int v = 0; v < 4; v++) {
                    q[v * FLOATS_PER_VERTEX + 5] = nx;
                    q[v * FLOATS_PER_VERTEX + 6] = ny;
                    q[v * FLOATS_PER_VERTEX + 7] = nz;
                }
            }
        } else {
            float dot = cx * nx + cy * ny + cz * nz;
            if (dot < 0.0F) {
                if (isTriangle) {
                    // Reverse triangle [v0, v1, v2, v2] -> [v2, v1, v0, v0] so (0,1,2) stays non-degenerate
                    swapVertex(q, 0, 2);
                    System.arraycopy(q, 2 * FLOATS_PER_VERTEX, q, 3 * FLOATS_PER_VERTEX, FLOATS_PER_VERTEX);
                } else {
                    // Reverse quad [v0, v1, v2, v3] -> [v3, v2, v1, v0]
                    swapVertex(q, 0, 3);
                    swapVertex(q, 1, 2);
                }
            }
        }
        return q;
    }

    private static boolean writeVertex(float[] q, int slot,
                                       List<List<Float>> positions,
                                       List<List<Float>> normals,
                                       List<List<Float>> uvs,
                                       List<Integer> indices,
                                       float pivotX, float pivotY, float pivotZ,
                                       float invTexW, float invTexH) {
        if (indices == null || indices.isEmpty()) {
            return false;
        }
        int posIdx = indices.get(0);
        if (posIdx < 0 || posIdx >= positions.size()) {
            return false;
        }
        List<Float> p = positions.get(posIdx);
        if (p == null || p.size() < 3) {
            return false;
        }

        // Convert Bedrock bone-space coordinates into BedrockPart local space (1/16 block, Y down)
        int base = slot * FLOATS_PER_VERTEX;
        q[base] = (p.get(0) - pivotX) / 16.0F;
        q[base + 1] = (pivotY - p.get(1)) / 16.0F;
        q[base + 2] = (p.get(2) - pivotZ) / 16.0F;

        float u = 0.0F;
        float v = 0.0F;
        if (uvs != null && indices.size() >= 3) {
            int uvIdx = indices.get(2);
            if (uvIdx >= 0 && uvIdx < uvs.size()) {
                List<Float> uv = uvs.get(uvIdx);
                if (uv != null && uv.size() >= 2) {
                    u = uv.get(0) * invTexW;
                    v = uv.get(1) * invTexH;
                }
            }
        }
        q[base + 3] = u;
        q[base + 4] = v;

        float nx = 0.0F;
        float ny = 0.0F;
        float nz = 0.0F;
        if (normals != null && indices.size() >= 2) {
            int normIdx = indices.get(1);
            if (normIdx >= 0 && normIdx < normals.size()) {
                List<Float> n = normals.get(normIdx);
                if (n != null && n.size() >= 3) {
                    nx = n.get(0);
                    ny = -n.get(1);
                    nz = n.get(2);
                }
            }
        }
        q[base + 5] = nx;
        q[base + 6] = ny;
        q[base + 7] = nz;
        return true;
    }

    private static void swapVertex(float[] q, int a, int b) {
        int ia = a * FLOATS_PER_VERTEX;
        int ib = b * FLOATS_PER_VERTEX;
        for (int k = 0; k < FLOATS_PER_VERTEX; k++) {
            float tmp = q[ia + k];
            q[ia + k] = q[ib + k];
            q[ib + k] = tmp;
        }
    }

    @Override
    public void compile(PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay, float red, float green, float blue, float alpha) {
        if (quadCount == 0) {
            return;
        }
        Matrix4f m4 = pose.pose();
        Matrix3f m3 = pose.normal();

        float m00 = m4.m00(), m01 = m4.m01(), m02 = m4.m02();
        float m10 = m4.m10(), m11 = m4.m11(), m12 = m4.m12();
        float m20 = m4.m20(), m21 = m4.m21(), m22 = m4.m22();
        float m30 = m4.m30(), m31 = m4.m31(), m32 = m4.m32();

        float n00 = m3.m00(), n01 = m3.m01(), n02 = m3.m02();
        float n10 = m3.m10(), n11 = m3.m11(), n12 = m3.m12();
        float n20 = m3.m20(), n21 = m3.m21(), n22 = m3.m22();

        int totalFloats = quadCount * FLOATS_PER_QUAD;
        for (int i = 0; i < totalFloats; i += FLOATS_PER_VERTEX) {
            float x = quadData[i];
            float y = quadData[i + 1];
            float z = quadData[i + 2];
            float u = quadData[i + 3];
            float v = quadData[i + 4];
            float nx = quadData[i + 5];
            float ny = quadData[i + 6];
            float nz = quadData[i + 7];

            float tx = m00 * x + m10 * y + m20 * z + m30;
            float ty = m01 * x + m11 * y + m21 * z + m31;
            float tz = m02 * x + m12 * y + m22 * z + m32;

            float tnx = n00 * nx + n10 * ny + n20 * nz;
            float tny = n01 * nx + n11 * ny + n21 * nz;
            float tnz = n02 * nx + n12 * ny + n22 * nz;

            consumer.vertex(tx, ty, tz, red, green, blue, alpha, u, v, overlay, light, tnx, tny, tnz);
        }
    }
}
