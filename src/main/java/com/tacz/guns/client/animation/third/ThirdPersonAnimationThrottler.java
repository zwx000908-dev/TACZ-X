package com.tacz.guns.client.animation.third;

import com.tacz.guns.GunMod;
import com.tacz.guns.config.client.RenderConfig;
import com.tacz.guns.util.RenderDistance;
import com.tacz.guns.util.time.GunTime;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Distance-based animation throttler for third-person gun-holding entities (other players and NPCs).
 * <p>
 * Tiers (configurable via {@link RenderConfig}):
 * <ul>
 *     <li>{@code dist <= near} (default 16 blocks): 30 FPS (33 ms interval)</li>
 *     <li>{@code near < dist <= mid} (default 16-32 blocks): 15 FPS (66 ms interval)</li>
 *     <li>{@code dist > mid} (default >32 blocks): freeze non-critical bone updates and reuse cached transforms</li>
 * </ul>
 * First-person animations are never throttled by this class.
 */
@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(value = Dist.CLIENT, modid = GunMod.MOD_ID)
public final class ThirdPersonAnimationThrottler {
    public static final long NEAR_INTERVAL_MS = 33L; // ~30 FPS
    public static final long MID_INTERVAL_MS = 66L;  // ~15 FPS
    public static final long FROZEN_INTERVAL_MS = Long.MAX_VALUE;

    private static final Map<UUID, EntityPoseCache> ENTITY_POSE_CACHE = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> ENTITY_CONTROLLER_LAST_UPDATE = new ConcurrentHashMap<>();
    private static final Map<Object, Long> INSTANCE_LAST_UPDATE = Collections.synchronizedMap(new WeakHashMap<>());

    private ThirdPersonAnimationThrottler() {
    }

    /**
     * Computes the update interval (ms) for a third-person entity based on squared distance to the main camera.
     * Returns {@code 0L} when throttling is disabled, or {@link #FROZEN_INTERVAL_MS} when beyond mid distance.
     */
    public static long getIntervalMs(LivingEntity entity) {
        if (!RenderConfig.ENABLE_THIRD_PERSON_ANIMATION_THROTTLING.get()) {
            return 0L;
        }
        double distSqr = RenderDistance.getEntityCameraDistanceSqr(entity);
        if (distSqr < 0.0D) {
            return NEAR_INTERVAL_MS;
        }
        int nearDist = RenderConfig.THIRD_PERSON_ANIM_NEAR_DISTANCE.get();
        int midDist = RenderConfig.THIRD_PERSON_ANIM_MID_DISTANCE.get();
        if (midDist > 0 && distSqr > (double) midDist * midDist) {
            return FROZEN_INTERVAL_MS;
        }
        if (nearDist > 0 && distSqr > (double) nearDist * nearDist) {
            return MID_INTERVAL_MS;
        }
        return NEAR_INTERVAL_MS;
    }

    /**
     * Checks whether a third-person entity's bone pose should be recalculated this frame.
     * If skipped and a cached pose exists, the cached bone transforms are applied immediately
     * and this method returns {@code false}.
     */
    public static boolean shouldUpdateBonePose(LivingEntity entity, ModelPart rightArm, ModelPart leftArm, ModelPart body, ModelPart head) {
        long intervalMs = getIntervalMs(entity);
        if (intervalMs <= 0L) {
            return true;
        }
        UUID uuid = entity.getUUID();
        long now = GunTime.nowMillis();
        EntityPoseCache cache = ENTITY_POSE_CACHE.computeIfAbsent(uuid, k -> new EntityPoseCache());

        if (cache.hasPose) {
            if (intervalMs == FROZEN_INTERVAL_MS) {
                cache.apply(rightArm, leftArm, body, head);
                return false;
            }
            long elapsed = now - cache.lastUpdateMs;
            if (elapsed >= 0L && elapsed < intervalMs) {
                cache.apply(rightArm, leftArm, body, head);
                return false;
            }
        }
        cache.lastUpdateMs = now;
        return true;
    }

    /**
     * Records the computed bone transforms for reuse on throttled/frozen frames.
     */
    public static void captureBonePose(LivingEntity entity, ModelPart rightArm, ModelPart leftArm, ModelPart body, ModelPart head) {
        if (!RenderConfig.ENABLE_THIRD_PERSON_ANIMATION_THROTTLING.get()) {
            return;
        }
        EntityPoseCache cache = ENTITY_POSE_CACHE.computeIfAbsent(entity.getUUID(), k -> new EntityPoseCache());
        cache.capture(rightArm, leftArm, body, head);
        cache.lastUpdateMs = GunTime.nowMillis();
    }

    /**
     * Distance-throttled update check for per-entity animation controllers/managers (e.g. PlayerAnimator).
     * Returns accumulated elapsed milliseconds (>= 0) when an update should run, or {@code -1L} when skipped.
     */
    public static long tryConsumeEntityUpdateDeltaMs(LivingEntity entity) {
        long intervalMs = getIntervalMs(entity);
        if (intervalMs <= 0L) {
            return 0L;
        }
        UUID uuid = entity.getUUID();
        long now = GunTime.nowMillis();
        Long last = ENTITY_CONTROLLER_LAST_UPDATE.get(uuid);
        if (last == null) {
            ENTITY_CONTROLLER_LAST_UPDATE.put(uuid, now);
            return 0L;
        }
        if (intervalMs == FROZEN_INTERVAL_MS) {
            return -1L;
        }
        long elapsed = now - last;
        if (elapsed >= 0L && elapsed < intervalMs) {
            return -1L;
        }
        ENTITY_CONTROLLER_LAST_UPDATE.put(uuid, now);
        return Math.max(0L, elapsed);
    }

    /**
     * Throttled update check keyed by an animation state machine or controller instance.
     * Returns accumulated elapsed milliseconds (>= 0) when an update should run, or {@code -1L} when skipped.
     */
    public static long tryConsumeInstanceUpdateDeltaMs(@Nullable Object controllerInstance, long intervalMs) {
        if (controllerInstance == null || intervalMs <= 0L || !RenderConfig.ENABLE_THIRD_PERSON_ANIMATION_THROTTLING.get()) {
            return 0L;
        }
        long now = GunTime.nowMillis();
        synchronized (INSTANCE_LAST_UPDATE) {
            Long last = INSTANCE_LAST_UPDATE.get(controllerInstance);
            if (last == null) {
                INSTANCE_LAST_UPDATE.put(controllerInstance, now);
                return 0L;
            }
            if (intervalMs == FROZEN_INTERVAL_MS) {
                return -1L;
            }
            long elapsed = now - last;
            if (elapsed >= 0L && elapsed < intervalMs) {
                return -1L;
            }
            INSTANCE_LAST_UPDATE.put(controllerInstance, now);
            return Math.max(0L, elapsed);
        }
    }

    public static void onEntityUnload(UUID uuid) {
        ENTITY_POSE_CACHE.remove(uuid);
        ENTITY_CONTROLLER_LAST_UPDATE.remove(uuid);
    }

    public static void clearAll() {
        ENTITY_POSE_CACHE.clear();
        ENTITY_CONTROLLER_LAST_UPDATE.clear();
        INSTANCE_LAST_UPDATE.clear();
    }

    @SubscribeEvent
    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            onEntityUnload(event.getEntity().getUUID());
        }
    }

    private static final class EntityPoseCache {
        boolean hasPose;
        long lastUpdateMs;

        float rX, rY, rZ, rXRot, rYRot, rZRot;
        float lX, lY, lZ, lXRot, lYRot, lZRot;
        float bX, bY, bZ, bXRot, bYRot, bZRot;
        float hXRot, hYRot, hZRot;

        void capture(ModelPart rightArm, ModelPart leftArm, ModelPart body, ModelPart head) {
            this.rX = rightArm.x;
            this.rY = rightArm.y;
            this.rZ = rightArm.z;
            this.rXRot = rightArm.xRot;
            this.rYRot = rightArm.yRot;
            this.rZRot = rightArm.zRot;

            this.lX = leftArm.x;
            this.lY = leftArm.y;
            this.lZ = leftArm.z;
            this.lXRot = leftArm.xRot;
            this.lYRot = leftArm.yRot;
            this.lZRot = leftArm.zRot;

            this.bX = body.x;
            this.bY = body.y;
            this.bZ = body.z;
            this.bXRot = body.xRot;
            this.bYRot = body.yRot;
            this.bZRot = body.zRot;

            this.hXRot = head.xRot;
            this.hYRot = head.yRot;
            this.hZRot = head.zRot;
            this.hasPose = true;
        }

        void apply(ModelPart rightArm, ModelPart leftArm, ModelPart body, ModelPart head) {
            rightArm.x = this.rX;
            rightArm.y = this.rY;
            rightArm.z = this.rZ;
            rightArm.xRot = this.rXRot;
            rightArm.yRot = this.rYRot;
            rightArm.zRot = this.rZRot;

            leftArm.x = this.lX;
            leftArm.y = this.lY;
            leftArm.z = this.lZ;
            leftArm.xRot = this.lXRot;
            leftArm.yRot = this.lYRot;
            leftArm.zRot = this.lZRot;

            body.x = this.bX;
            body.y = this.bY;
            body.z = this.bZ;
            body.xRot = this.bXRot;
            body.yRot = this.bYRot;
            body.zRot = this.bZRot;

            head.xRot = this.hXRot;
            head.yRot = this.hYRot;
            head.zRot = this.hZRot;
        }
    }
}
