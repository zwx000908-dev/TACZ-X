package com.tacz.guns.client.renderer.item;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.tacz.guns.api.item.IAttachment;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.attachment.AttachmentType;
import com.tacz.guns.client.model.BedrockGunModel;
import com.tacz.guns.client.resource.ClientIndexManager;
import com.tacz.guns.client.resource.GunDisplayInstance;
import com.tacz.guns.compat.ar.ARCompat;
import com.tacz.guns.compat.oculus.OculusCompat;
import com.tacz.guns.config.client.RenderConfig;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.joml.Matrix4f;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Static Blaze3D {@link VertexBuffer} ({@link VertexBuffer.Usage#STATIC}) cache pool for static
 * and low-frequency gun models: LOD models, {@link ItemDisplayContext#GROUND},
 * {@link ItemDisplayContext#FIXED}, and distant frozen third-person guns.
 * <p>
 * Never used for first-person dynamic models. Automatically falls back to vanilla
 * {@link MultiBufferSource} when Iris/Oculus shaders, shadow passes, AcceleratedRendering,
 * GUI/preview contexts, or non-default overlays (e.g. hurt flash) are active.
 */
@OnlyIn(Dist.CLIENT)
public final class StaticGunVboCache {
    private static final int MAX_CACHE_ENTRIES = 256;

    private static boolean wasEnabled = false;

    private static final LinkedHashMap<CacheKey, CachedMesh> CACHE = new LinkedHashMap<>(64, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<CacheKey, CachedMesh> eldest) {
            if (size() > MAX_CACHE_ENTRIES) {
                closeMeshSafe(eldest.getValue());
                return true;
            }
            return false;
        }
    };

    private StaticGunVboCache() {
    }

    private record CacheKey(long resourceRevision,
                            ResourceLocation displayId,
                            ItemDisplayContext context,
                            boolean useLod,
                            boolean skipAttachments,
                            int quantizedBlockLight,
                            int quantizedSkyLight,
                            String stateSignature) {
    }

    private record BakedSubMesh(RenderType renderType, VertexBuffer vbo) {
        void close() {
            vbo.close();
        }
    }

    private static final class CachedMesh {
        final List<BakedSubMesh> subMeshes;

        CachedMesh(List<BakedSubMesh> subMeshes) {
            this.subMeshes = subMeshes;
        }

        void close() {
            for (BakedSubMesh subMesh : subMeshes) {
                subMesh.close();
            }
            subMeshes.clear();
        }
    }

    private static final class CapturingBufferSource implements MultiBufferSource {
        final Map<RenderType, BufferBuilder> builders = new LinkedHashMap<>();
        boolean unsupported = false;

        @Override
        public VertexConsumer getBuffer(RenderType renderType) {
            if (renderType.format() != DefaultVertexFormat.NEW_ENTITY || renderType.mode() != VertexFormat.Mode.QUADS) {
                unsupported = true;
            }
            return builders.computeIfAbsent(renderType, rt -> {
                BufferBuilder builder = new BufferBuilder(256);
                builder.begin(rt.mode(), rt.format());
                return builder;
            });
        }

        void discardAll() {
            for (BufferBuilder builder : builders.values()) {
                if (builder.building()) {
                    builder.discard();
                }
            }
            builders.clear();
        }
    }

    /**
     * Attempts to render a static/low-frequency gun model via cached static {@link VertexBuffer}.
     *
     * @return {@code true} if rendered via VBO; {@code false} to fall back to {@link MultiBufferSource}.
     */
    public static boolean tryRender(ItemStack stack,
                                    GunDisplayInstance display,
                                    BedrockGunModel gunModel,
                                    ResourceLocation gunTexture,
                                    ItemDisplayContext transformType,
                                    boolean useLod,
                                    boolean skipAttachments,
                                    boolean isStaticContext,
                                    PoseStack poseStack,
                                    int packedLight,
                                    int packedOverlay) {
        if (!RenderConfig.ENABLE_STATIC_GUN_VBO_CACHE.get()) {
            if (wasEnabled) {
                clearAll();
                wasEnabled = false;
            }
            return false;
        }
        wasEnabled = true;

        // 仅针对静态/低频场景启用（LOD、掉落物、展示框、远距冻结第三人称），绝不触碰第一人称动态模型
        if (!isStaticContext || transformType.firstPerson()) {
            return false;
        }
        // 光影（Iris/Oculus）、阴影通道、AcceleratedRendering、预览/GUI、受击闪红 overlay 自动回退
        if (OculusCompat.isUsingRenderPack()
                || OculusCompat.isRenderShadow()
                || ARCompat.shouldAccelerate()
                || ItemPreviewRenderContext.isPreview()
                || DisplayItemRenderContext.isActive()
                || ScreenItemVboContext.isActive()
                || packedOverlay != OverlayTexture.NO_OVERLAY
                || !RenderSystem.isOnRenderThread()) {
            return false;
        }

        IGun iGun = IGun.getIGunOrNull(stack);
        if (iGun == null || gunTexture == null) {
            return false;
        }

        int blockLight = LightTexture.block(packedLight);
        int skyLight = LightTexture.sky(packedLight);
        int qBlock = blockLight >> 1;
        int qSky = skyLight >> 1;
        int bakedBlock = qBlock == 0 ? 0 : Math.min(15, (qBlock << 1) + 1);
        int bakedSky = qSky == 0 ? 0 : Math.min(15, (qSky << 1) + 1);
        int bakedLight = LightTexture.pack(bakedBlock, bakedSky);

        String stateSignature = buildStateSignature(iGun, stack, skipAttachments);
        CacheKey key = new CacheKey(
                ClientIndexManager.resourceRevision(),
                display.getDisplayId(),
                transformType,
                useLod,
                skipAttachments,
                qBlock,
                qSky,
                stateSignature
        );

        CachedMesh cached = CACHE.get(key);
        if (cached == null) {
            cached = bakeMesh(stack, display, gunModel, gunTexture, transformType, skipAttachments, bakedLight);
            if (cached == null) {
                return false;
            }
            CACHE.put(key, cached);
        }

        drawCachedMesh(cached, poseStack);
        return true;
    }

    @Nullable
    private static CachedMesh bakeMesh(ItemStack stack,
                                       GunDisplayInstance display,
                                       BedrockGunModel gunModel,
                                       ResourceLocation gunTexture,
                                       ItemDisplayContext transformType,
                                       boolean skipAttachments,
                                       int bakedLight) {
        PoseStack localPose = new PoseStack();
        GunItemTransforms.apply(transformType, display.getTransform().getScale(), gunModel, localPose);

        CapturingBufferSource capture = new CapturingBufferSource();
        RenderType baseType = gunModel.hasPolyMesh()
                ? RenderType.entityCutoutNoCull(gunTexture)
                : RenderType.entityCutout(gunTexture);
        try {
            gunModel.render(localPose, stack, transformType, baseType, bakedLight, OverlayTexture.NO_OVERLAY,
                    1.0F, 1.0F, 1.0F, 1.0F, capture, skipAttachments);
        } catch (Throwable t) {
            capture.discardAll();
            return null;
        }

        if (capture.unsupported || capture.builders.isEmpty()) {
            capture.discardAll();
            return null;
        }

        List<BakedSubMesh> subMeshes = new ArrayList<>(capture.builders.size());
        try {
            for (Map.Entry<RenderType, BufferBuilder> entry : capture.builders.entrySet()) {
                BufferBuilder builder = entry.getValue();
                if (!builder.building()) {
                    continue;
                }
                BufferBuilder.RenderedBuffer rendered = builder.endOrDiscardIfEmpty();
                if (rendered == null) {
                    continue;
                }
                VertexBuffer vbo = new VertexBuffer(VertexBuffer.Usage.STATIC);
                vbo.bind();
                vbo.upload(rendered);
                VertexBuffer.unbind();
                subMeshes.add(new BakedSubMesh(entry.getKey(), vbo));
            }
        } catch (Throwable t) {
            for (BakedSubMesh subMesh : subMeshes) {
                subMesh.close();
            }
            capture.discardAll();
            return null;
        }

        if (subMeshes.isEmpty()) {
            return null;
        }
        return new CachedMesh(subMeshes);
    }

    private static void drawCachedMesh(CachedMesh mesh, PoseStack poseStack) {
        Matrix4f modelView = new Matrix4f(RenderSystem.getModelViewMatrix()).mul(poseStack.last().pose());
        Matrix4f projection = RenderSystem.getProjectionMatrix();

        for (BakedSubMesh subMesh : mesh.subMeshes) {
            RenderType renderType = subMesh.renderType();
            renderType.setupRenderState();
            ShaderInstance shader = RenderSystem.getShader();
            if (shader != null) {
                subMesh.vbo().bind();
                subMesh.vbo().drawWithShader(modelView, projection, shader);
                VertexBuffer.unbind();
            }
            renderType.clearRenderState();
        }
    }

    private static String buildStateSignature(IGun iGun, ItemStack stack, boolean skipAttachments) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(iGun.hasBulletInBarrel(stack) ? '1' : '0');
        sb.append(iGun.getCurrentAmmoCount(stack) > 0 ? '1' : '0');
        if (skipAttachments) {
            return sb.toString();
        }
        for (AttachmentType type : AttachmentType.values()) {
            if (type == AttachmentType.NONE) {
                continue;
            }
            ItemStack att = iGun.getAttachment(stack, type);
            if (att.isEmpty()) {
                att = iGun.getBuiltinAttachment(stack, type);
            }
            IAttachment iAttachment = IAttachment.getIAttachmentOrNull(att);
            if (iAttachment != null) {
                sb.append('|').append(type.ordinal()).append('=').append(iAttachment.getAttachmentId(att));
            }
        }
        return sb.toString();
    }

    private static void closeMeshSafe(CachedMesh mesh) {
        if (RenderSystem.isOnRenderThread()) {
            mesh.close();
        } else {
            RenderSystem.recordRenderCall(mesh::close);
        }
    }

    /**
     * Releases all cached GPU {@link VertexBuffer} objects and clears the cache.
     * Must be invoked on resource pack reload and client world logout.
     */
    public static void clearAll() {
        if (CACHE.isEmpty()) {
            return;
        }
        List<CachedMesh> toClose = new ArrayList<>(CACHE.values());
        CACHE.clear();
        Runnable closer = () -> {
            for (CachedMesh mesh : toClose) {
                mesh.close();
            }
        };
        if (RenderSystem.isOnRenderThread()) {
            closer.run();
        } else {
            RenderSystem.recordRenderCall(closer::run);
        }
    }
}
