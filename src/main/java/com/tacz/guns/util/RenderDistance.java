package com.tacz.guns.util;

import com.mojang.blaze3d.vertex.PoseStack;
import com.tacz.guns.client.particle.ThirdPersonMuzzleParticleManager;
import com.tacz.guns.client.renderer.item.ItemPreviewRenderContext;
import com.tacz.guns.client.renderer.item.ScreenItemVboContext;
import com.tacz.guns.config.client.RenderConfig;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.joml.Matrix4f;

import javax.annotation.Nullable;

@OnlyIn(Dist.CLIENT)
public final class RenderDistance {
    public static boolean inRenderHighPolyModelDistance(PoseStack poseStack) {
        // Only the active screen draw bypasses LOD; an open screen still renders the world first.
        if (ScreenItemVboContext.isActive()) {
            return true;
        }
        int distance = RenderConfig.GUN_LOD_RENDER_DISTANCE.get();
        if (distance <= 0) {
            return false;
        }
        Matrix4f matrix4f = poseStack.last().pose();
        float viewDistance = matrix4f.m30() * matrix4f.m30() + matrix4f.m31() * matrix4f.m31() + matrix4f.m32() * matrix4f.m32();
        return viewDistance < distance * distance;
    }

    /**
     * Computes squared distance from the main camera to the target entity without sqrt.
     * Returns -1.0D if entity or camera is unavailable.
     */
    public static double getEntityCameraDistanceSqr(@Nullable LivingEntity entity) {
        if (entity == null) {
            return -1.0D;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameRenderer == null) {
            return -1.0D;
        }
        Camera camera = mc.gameRenderer.getMainCamera();
        Vec3 camPos = camera.getPosition();
        return entity.position().distanceToSqr(camPos);
    }

    /**
     * Computes squared distance for third-person gun rendering: prefers the active LivingEntity's
     * world position against main camera, falling back to PoseStack view-space translation.
     */
    public static double getThirdPersonDistanceSqr(PoseStack poseStack) {
        LivingEntity entity = ThirdPersonMuzzleParticleManager.currentEntity;
        if (entity != null) {
            double distSqr = getEntityCameraDistanceSqr(entity);
            if (distSqr >= 0.0D) {
                return distSqr;
            }
        }
        Matrix4f matrix4f = poseStack.last().pose();
        double dx = matrix4f.m30();
        double dy = matrix4f.m31();
        double dz = matrix4f.m32();
        return dx * dx + dy * dy + dz * dz;
    }

    public static boolean shouldForceThirdPersonLod(double distSqr) {
        if (distSqr < 0.0D || ScreenItemVboContext.isActive() || ItemPreviewRenderContext.isPreview()) {
            return false;
        }
        int lodDist = RenderConfig.THIRD_PERSON_LOD_DISTANCE.get();
        return lodDist > 0 && distSqr > (double) lodDist * lodDist;
    }

    public static boolean shouldSkipThirdPersonAttachments(double distSqr) {
        if (distSqr < 0.0D || ScreenItemVboContext.isActive() || ItemPreviewRenderContext.isPreview()) {
            return false;
        }
        int cullDist = RenderConfig.THIRD_PERSON_ATTACHMENT_CULL_DISTANCE.get();
        return cullDist > 0 && distSqr > (double) cullDist * cullDist;
    }

    public static boolean shouldCullThirdPersonGun(double distSqr) {
        if (distSqr < 0.0D || ScreenItemVboContext.isActive() || ItemPreviewRenderContext.isPreview()) {
            return false;
        }
        int cullDist = RenderConfig.THIRD_PERSON_GUN_CULL_DISTANCE.get();
        return cullDist > 0 && distSqr > (double) cullDist * cullDist;
    }

    public static boolean shouldCullThirdPersonGun(@Nullable LivingEntity entity) {
        if (entity == null || ScreenItemVboContext.isActive() || ItemPreviewRenderContext.isPreview()) {
            return false;
        }
        int cullDist = RenderConfig.THIRD_PERSON_GUN_CULL_DISTANCE.get();
        if (cullDist <= 0) {
            return false;
        }
        double distSqr = getEntityCameraDistanceSqr(entity);
        return distSqr > (double) cullDist * cullDist;
    }

    public static boolean isThirdPersonAnimationFrozen(double distSqr) {
        if (distSqr < 0.0D || !RenderConfig.ENABLE_THIRD_PERSON_ANIMATION_THROTTLING.get()) {
            return false;
        }
        int midDist = RenderConfig.THIRD_PERSON_ANIM_MID_DISTANCE.get();
        return midDist > 0 && distSqr > (double) midDist * midDist;
    }
}
